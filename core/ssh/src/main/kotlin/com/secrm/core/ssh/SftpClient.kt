package com.secrm.core.ssh

import com.jcraft.jsch.ChannelSftp
import com.jcraft.jsch.SftpException
import com.jcraft.jsch.Session
import com.jcraft.jsch.SftpProgressMonitor
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.async
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

/** A cross-host copy failed; [side] is "reading the source" or "writing the destination", [bytes] how far it got. */
class SftpStreamException(val side: String, val bytes: Long, cause: Throwable) :
    IOException("Copy failed $side after ${SftpClient.sizeText(bytes)} of this try: ${cause.message ?: cause}", cause)

/**
 * A transfer that stopped making progress: [held] bytes of [size] (-1 if unknown) reached the destination in [tries]
 * attempts. What was copied is kept, so the transfer can resume from it.
 */
class TransferIncomplete(val held: Long, val size: Long, val tries: Int, cause: Throwable) : IOException(
    "Stopped at " + (if (size >= 0) "${SftpClient.sizeText(held)} of ${SftpClient.sizeText(size)}" else SftpClient.sizeText(held)) +
        " after $tries ${if (tries == 1) "try" else "tries"}: ${cause.message ?: cause}",
    cause,
)

data class SftpEntry(
    val name: String,
    val path: String,
    val isDir: Boolean,
    val isLink: Boolean,
    val size: Long,
    /** Modified time, Unix seconds. */
    val mtime: Long,
    /** e.g. `rwxr-xr-x`. */
    val perms: String,
)

/**
 * SFTP over its own SSH session to the host in [ssh]; reopens it if the session is replaced. The session is
 * closed after [idleMs] with no SFTP call, so it does not keep its socket and keepalives open, and reopened on the next call.
 */
class SftpClient(private val ssh: SshClientManager, private val idleMs: Long = 60_000L) {
    private val lock = Mutex() // one SFTP request at a time on the channel
    @Volatile private var channel: ChannelSftp? = null
    @Volatile private var aux: Session? = null
    @Volatile private var gen = -1
    private val active = java.util.concurrent.atomic.AtomicInteger()
    private val idleScope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    @Volatile private var idleClose: Job? = null

    /** Whether the SFTP session is open now. */
    internal val isOpen: Boolean get() = aux != null

    private suspend fun <T> run(block: (ChannelSftp) -> T): T {
        active.incrementAndGet()
        idleClose?.cancel()
        try {
            return withContext(Dispatchers.IO) {
                lock.withLock {
                    val ch = channel?.takeIf { it.isConnected && !it.isClosed && gen == ssh.generation } ?: run {
                        closeChannel()
                        val s = ssh.openAuxSession() ?: error("Not connected")
                        aux = s; gen = ssh.generation
                        (s.openChannel("sftp") as ChannelSftp).also { it.connect(10_000); channel = it }
                    }
                    try { block(ch) } catch (t: Throwable) {
                        // A server status (no such file, permission) leaves the channel usable. A local failure can
                        // leave a transfer's unread replies on it, which the next request would take as its own
                        // answer, so the channel is dropped and the next call opens a fresh one.
                        val local = t !is SftpException || t.cause != null
                        val ended = if (local) sessionEnd(ch) else null
                        if (local) closeChannel() else if (!ch.isConnected) channel = null
                        // The session under the channel ended: say why, instead of only JSch's "inputstream is closed".
                        if (ended != null) throw IOException("SFTP session ended: $ended", t)
                        throw t
                    }
                }
            }
        } finally {
            if (active.decrementAndGet() == 0) scheduleIdleClose()
        }
    }

    private fun scheduleIdleClose() {
        idleClose?.cancel()
        idleClose = idleScope.launch {
            delay(idleMs)
            lock.withLock { if (active.get() == 0) closeChannel() }
        }
    }

    /**
     * Why the session under [ch] ended, or null if it is still up. The channel sees its input close a moment before
     * JSch's read loop logs the reason, so this waits up to [END_REASON_WAIT_MS] for it (half that when the session
     * still looks up, so a local error on a live session is not held long).
     */
    private fun sessionEnd(ch: ChannelSftp): String? {
        val s = aux ?: return null
        // A write can fail ("Broken pipe") a moment before JSch notices the session is gone, so wait either way.
        val deadline = System.currentTimeMillis() + END_REASON_WAIT_MS
        while (ssh.endReason(s) == null && System.currentTimeMillis() < deadline) {
            if (ch.isConnected && s.isConnected && System.currentTimeMillis() > deadline - END_REASON_WAIT_MS / 2) break
            Thread.sleep(20)
        }
        return ssh.endReason(s) ?: if (s.isConnected) null else "no reason given"
    }

    private fun closeChannel() { runCatching { channel?.disconnect() }; aux?.let(ssh::releaseAux); channel = null; aux = null }

    /** Closes the SFTP session now. A later call opens it again. */
    fun close() { idleClose?.cancel(); idleClose = null; closeChannel() }

    /**
     * Drops the channel and its session without waiting for the call in progress, which then fails and releases the
     * lock. For a transfer that stopped moving: a blocked JSch call never times out on a session that still answers
     * keepalives, and every later call would queue behind it. The next call opens a fresh session.
     */
    fun abort() = closeChannel()

    suspend fun home(): String = run { it.realpath(".") }

    /**
     * The entries of [dir]. A symlink counts as a folder if what it points at is one. Each link costs a round trip
     * to find out, so only the first [MAX_LINK_STATS] are resolved here; the rest show as links and [isDir] resolves
     * one when it is opened.
     */
    suspend fun list(dir: String): List<SftpEntry> = run { ch ->
        var stats = 0
        ch.ls(dir).filterIsInstance<ChannelSftp.LsEntry>()
            .filter { it.filename != "." && it.filename != ".." && '/' !in it.filename && '\u0000' !in it.filename }
            .map { e ->
                val path = join(dir, e.filename)
                val a = e.attrs
                val dirLike = a.isDir || (a.isLink && stats++ < MAX_LINK_STATS && statIsDir(ch, path))
                SftpEntry(e.filename, path, dirLike, a.isLink, a.size, a.mTime.toLong(), a.permissionsString.drop(1))
            }
            .sortedWith(compareByDescending<SftpEntry> { it.isDir }.thenBy { it.name.lowercase() })
    }

    /** Whether [path], followed through symlinks, is a folder. False if it cannot be read. */
    suspend fun isDir(path: String): Boolean = run { statIsDir(it, path) }

    private fun statIsDir(ch: ChannelSftp, path: String) = runCatching { ch.stat(path).isDir }.getOrDefault(false)

    /** [shouldCancel] is polled as data moves; when it turns true the transfer stops and throws. */
    suspend fun download(path: String, out: OutputStream, shouldCancel: () -> Boolean = { false }, onProgress: (Long) -> Unit = {}) =
        run {
            it.get(path, out, monitor(shouldCancel, onProgress))
            throwIfCancelled(shouldCancel)
        }

    /**
     * Like [download], but appends to [out] from byte [from]: continues a partial file from an earlier attempt. With
     * [stallMs] > 0, no bytes for that long breaks the transfer off (see [stallGuard]).
     */
    suspend fun downloadFrom(
        path: String, out: OutputStream, from: Long, shouldCancel: () -> Boolean = { false }, onProgress: (Long) -> Unit = {},
        stallMs: Long = 0,
    ) = stallGuard(stallMs) { moved ->
        run {
            it.get(path, out, monitor(shouldCancel) { n -> moved(); onProgress(n) }, ChannelSftp.RESUME, from)
            throwIfCancelled(shouldCancel)
        }
    }

    /**
     * Runs a transfer [block] that calls `moved()` as bytes go. When none move for [stallMs] (0 = never), [onStall]
     * runs (by default [abort], which makes the blocked JSch call fail) and the transfer fails with "no data moved for
     * N s", an [IOException] that [retrying] resumes. A stuck call would otherwise hold the request lock with no error.
     */
    internal suspend fun <T> stallGuard(
        stallMs: Long, onStall: () -> Unit = ::abort, block: suspend (moved: () -> Unit) -> T,
    ): T {
        if (stallMs <= 0) return block {}
        return coroutineScope {
            val last = java.util.concurrent.atomic.AtomicLong(System.nanoTime())
            val stalled = java.util.concurrent.atomic.AtomicBoolean()
            val watch = launch(Dispatchers.IO) {
                while (true) {
                    delay(minOf(1_000L, stallMs))
                    if ((System.nanoTime() - last.get()) / 1_000_000 >= stallMs) { stalled.set(true); runCatching(onStall); break }
                }
            }
            try {
                val r = block { last.set(System.nanoTime()) }
                if (stalled.get()) throw IOException("no data moved for ${stallMs / 1000} s")
                r
            } catch (t: Throwable) {
                if (stalled.get() && t !is kotlinx.coroutines.CancellationException) {
                    throw IOException("no data moved for ${stallMs / 1000} s", t)
                }
                throw t
            } finally {
                watch.cancel()
            }
        }
    }

    /** Size of a remote file, or -1 if it does not exist. */
    suspend fun sizeOf(path: String): Long = run { ch -> runCatching { ch.stat(path).size }.getOrDefault(-1L) }

    /**
     * Writes [input] to [path], appending when [offset] > 0. The caller has already skipped the first [offset]
     * bytes of [input], which must match what the remote file already holds.
     */
    suspend fun uploadPart(
        input: InputStream, path: String, offset: Long, shouldCancel: () -> Boolean = { false }, onProgress: (Long) -> Unit = {},
        stallMs: Long = 0,
    ) = stallGuard(stallMs) { moved ->
        run {
            it.put(input, path, monitor(shouldCancel) { n -> moved(); onProgress(n) }, if (offset > 0) ChannelSftp.APPEND else ChannelSftp.OVERWRITE)
            throwIfCancelled(shouldCancel)
        }
    }

    suspend fun upload(input: InputStream, path: String, shouldCancel: () -> Boolean = { false }, onProgress: (Long) -> Unit = {}) =
        run {
            it.put(input, path, monitor(shouldCancel, onProgress), ChannelSftp.OVERWRITE)
            throwIfCancelled(shouldCancel)
        }

    /** [local] is every file of the copy on the phone, written now or kept from an earlier run. */
    data class TreeResult(val files: Int, val kept: Int, val bytes: Long, val local: List<File> = emptyList())

    /**
     * Copies [path], a file or a folder with everything under it, into [dest]. Symlinks are skipped, so a link loop
     * cannot recurse. A file already in [dest] at the remote size is kept, so a rerun resumes. Over [maxFiles] or
     * [maxBytes] it fails before transferring anything. Files are written as `.part` and renamed when complete.
     */
    suspend fun downloadTree(path: String, dest: File, maxFiles: Int, maxBytes: Long, shouldCancel: () -> Boolean = { false }): TreeResult =
        run { ch ->
            val top = ch.lstat(path)
            require(!top.isLink) { "$path is a symlink; give the path it points to" }
            val name = path.trimEnd('/').substringAfterLast('/')
            val plan = ArrayList<Triple<String, File, Long>>()
            fun walk(remote: String, local: File) {
                for (e in ch.ls(remote).filterIsInstance<ChannelSftp.LsEntry>()) {
                    val n = e.filename
                    if (n == "." || n == ".." || '/' in n || '\u0000' in n || e.attrs.isLink) continue
                    val r = join(remote, n)
                    if (e.attrs.isDir) walk(r, File(local, n))
                    else if (e.attrs.isReg) {
                        plan += Triple(r, File(local, n), e.attrs.size)
                        require(plan.size <= maxFiles) { "More than $maxFiles files under $path" }
                    }
                }
            }
            if (top.isDir) walk(path, dest) else if (top.isReg && name.isNotEmpty() && name != "." && name != "..") plan += Triple(path, File(dest, name), top.size)
            else error("$path is not a regular file or folder")
            val total = plan.sumOf { it.third }
            require(total <= maxBytes) { "$path holds $total bytes, over the $maxBytes limit" }
            var kept = 0
            for ((remote, local, size) in plan) {
                if (local.length() == size && local.isFile) { kept++; continue }
                local.parentFile?.mkdirs()
                val part = File(local.path + ".part")
                try {
                    part.outputStream().use { ch.get(remote, it, monitor(shouldCancel) {}) }
                    throwIfCancelled(shouldCancel)
                } catch (t: Throwable) { part.delete(); throw t }
                if (!part.renameTo(local)) throw java.io.IOException("Could not save ${local.path}")
            }
            TreeResult(plan.size, kept, total, plan.map { it.second })
        }

    // The progress monitor only asks the library to stop; whether that surfaces as an error depends on the
    // library version. Checking here makes a cancelled transfer always fail, so callers clean up.
    private fun throwIfCancelled(shouldCancel: () -> Boolean) {
        if (shouldCancel()) throw java.io.IOException(CANCELLED)
    }

    /** Removes a file, ignoring failure (used to clean up a cancelled upload). */
    suspend fun removeQuietly(path: String) { runCatching { run { it.rm(path) } } }

    suspend fun mkdir(path: String) = run { it.mkdir(path) }
    suspend fun rename(from: String, to: String) = run { it.rename(from, to) }

    /** Copies a file or folder on the host itself (SFTP has no copy), so nothing passes through the phone. */
    suspend fun copy(from: String, to: String) {
        val r = ssh.execResult("cp -a -- ${shellQuote(from)} ${shellQuote(to)}")
        if (r.exitCode != 0) error(r.stderr.trim().ifEmpty { "Copy failed" })
    }

    /** Deletes a file, or a folder with everything in it. */
    suspend fun delete(e: SftpEntry) = run { rm(it, e.path, e.isDir && !e.isLink) }

    private fun rm(ch: ChannelSftp, path: String, dir: Boolean) {
        if (!dir) return ch.rm(path)
        for (c in ch.ls(path).filterIsInstance<ChannelSftp.LsEntry>()) {
            if (c.filename == "." || c.filename == "..") continue
            rm(ch, join(path, c.filename), c.attrs.isDir)
        }
        ch.rmdir(path)
    }

    private fun monitor(shouldCancel: () -> Boolean, onProgress: (Long) -> Unit) = object : SftpProgressMonitor {
        var total = 0L
        override fun init(op: Int, src: String?, dest: String?, max: Long) {}
        override fun count(n: Long): Boolean { total += n; onProgress(total); return !shouldCancel() }
        override fun end() {}
    }

    companion object {
        /** In-memory buffer between the two hosts in [stream]. */
        const val PIPE_BYTES = 256 * 1024
        /** The message of the error a cancelled transfer ends with. */
        const val CANCELLED = "Transfer cancelled"
        private const val END_REASON_WAIT_MS = 2_000L

        /**
         * Copies [path] on [src] to [to] on [dst] through an in-memory pipe, so the phone holds no copy. [src] and [dst]
         * must be different clients: each runs one request at a time, so one client would wait on itself.
         * A failure names the side that failed and how far the copy got.
         */
        suspend fun stream(
            src: SftpClient, path: String, dst: SftpClient, to: String,
            shouldCancel: () -> Boolean = { false }, onProgress: (Long) -> Unit = {},
        ) = pipe(
            produce = { out -> src.download(path, out, shouldCancel) },
            consume = { input -> dst.upload(input, to, shouldCancel, onProgress) },
        )

        /** A transfer gives up after this many failed attempts in a row that added nothing to the destination. */
        const val STALL_LIMIT = 3

        /** Longest wait between attempts. */
        const val MAX_BACKOFF_MS = 30_000L

        /** Wait before the next attempt: 1 s after an attempt that made progress, then 2, 4, 8 … s, at most 30 s. */
        fun backoffMs(stalls: Int): Long = minOf(MAX_BACKOFF_MS, 1_000L shl stalls.coerceIn(0, 15))

        /**
         * Whether a failed transfer is worth resuming: a lost or reset connection is; a cancel, a missing file or a
         * denied permission is not, since trying again would fail the same way.
         */
        fun retryable(t: Throwable): Boolean {
            var c: Throwable? = t
            while (c != null) {
                if (c is kotlinx.coroutines.CancellationException || c.message == CANCELLED) return false
                if (c is SftpException && (c.id == ChannelSftp.SSH_FX_NO_SUCH_FILE || c.id == ChannelSftp.SSH_FX_PERMISSION_DENIED)) return false
                c = c.cause?.takeIf { it !== c }
            }
            return true
        }

        /**
         * Runs [attempt] (numbered from 0) until it succeeds. A [retryable] failure is tried again for as long as
         * attempts keep moving [held] (bytes the destination holds) forward; after [stallLimit] failed attempts in a
         * row that added nothing, it gives up with [TransferIncomplete]. Each attempt resumes from what the earlier
         * ones left. [size] is the full size, for the message (-1 if unknown).
         */
        suspend fun <T> retrying(
            shouldCancel: () -> Boolean = { false },
            onRetry: (attempt: Int, cause: Throwable) -> Unit = { _, _ -> },
            held: suspend () -> Long = { -1L },
            size: Long = -1L,
            stallLimit: Int = STALL_LIMIT,
            backoffMs: (stalls: Int) -> Long = ::backoffMs,
            attempt: suspend (Int) -> T,
        ): T {
            suspend fun measure() = runCatching { held() }.getOrDefault(-1L)
            var best = measure().coerceAtLeast(0L)
            var n = 0
            var stalls = 0
            while (true) {
                try {
                    return attempt(n)
                } catch (t: Throwable) {
                    if (shouldCancel() || !retryable(t)) throw t
                    n++
                    val now = measure()
                    if (now > best) { best = now; stalls = 0 } else stalls++
                    if (stalls >= stallLimit) throw TransferIncomplete(best, size, n, t)
                    onRetry(n, t)
                    kotlinx.coroutines.delay(backoffMs(stalls))
                }
            }
        }

        /**
         * [stream] that survives a lost connection: each retry continues from what [to] already holds (downloading
         * [path] from that offset and appending to [to]), for as long as retries make progress (see [retrying]), and the
         * copy counts only once [to] holds [size] bytes. SFTP servers apply writes in order, so what [to] holds is always
         * a prefix of [path]. With [resume], the first attempt also continues a partial copy left by an earlier run; one
         * larger than [size] is not a prefix and starts over.
         */
        suspend fun streamResuming(
            src: SftpClient, path: String, dst: SftpClient, to: String, size: Long,
            shouldCancel: () -> Boolean = { false }, onProgress: (Long) -> Unit = {},
            onRetry: (attempt: Int, cause: Throwable) -> Unit = { _, _ -> },
            resume: Boolean = false,
            stallLimit: Int = STALL_LIMIT, backoffMs: (Int) -> Long = ::backoffMs,
            stallMs: Long = STALLED_MS,
        ) = retrying(shouldCancel, onRetry, held = { dst.sizeOf(to) }, size = size, stallLimit = stallLimit, backoffMs = backoffMs) { n ->
            val from = if (n == 0 && !resume) 0L else dst.sizeOf(to).takeIf { it in 0..size } ?: 0L
            if (from < size || size == 0L) pipe(
                produce = { out -> src.downloadFrom(path, out, from, shouldCancel) },
                consume = { input -> dst.uploadPart(input, to, from, shouldCancel, { b -> onProgress(from + b) }) },
                stallMs = stallMs,
                onStall = { src.abort(); dst.abort() },
            )
            if (shouldCancel()) return@retrying
            val got = dst.sizeOf(to)
            if (got != size) throw IOException("Copy holds $got of $size bytes")
        }

        /** "107.3 MB": the sizes the Files tab shows. */
        fun sizeText(b: Long): String = when {
            b >= 1L shl 30 -> "%.1f GB".format(java.util.Locale.US, b / (1L shl 30).toDouble())
            b >= 1L shl 20 -> "%.1f MB".format(java.util.Locale.US, b / (1L shl 20).toDouble())
            b >= 1L shl 10 -> "%.1f KB".format(java.util.Locale.US, b / 1024.0)
            else -> "$b B"
        }

        /**
         * Runs [produce] (writing) and [consume] (reading) on the two ends of an in-memory pipe and reports the side that
         * failed first, with the bytes that crossed the pipe. Closing one end makes the other side's next call fail with
         * "Pipe closed", which is a consequence, not the cause:
         * - [consume] failed: its own error is thrown.
         * - [produce] failed: [consume] reads to the end and returns; [produce]'s error is thrown, so a short copy never
         *   counts as done.
         * - [consume] returned while [produce] was still writing: the destination stopped early. That is thrown as its
         *   own failure instead of the writer's "Pipe closed".
         */
        internal suspend fun pipe(
            produce: suspend (java.io.OutputStream) -> Unit,
            consume: suspend (java.io.InputStream) -> Unit,
            bufferBytes: Int = PIPE_BYTES,
            stallMs: Long = 0,
            onStall: () -> Unit = {},
        ) = supervisorScope {
            val input = java.io.PipedInputStream(bufferBytes)
            val output = java.io.PipedOutputStream(input)
            val crossed = java.util.concurrent.atomic.AtomicLong()
            val counted = object : java.io.FilterInputStream(input) {
                override fun read(): Int = super.read().also { if (it >= 0) crossed.incrementAndGet() }
                override fun read(b: ByteArray, off: Int, len: Int): Int =
                    super.read(b, off, len).also { if (it > 0) crossed.addAndGet(it.toLong()) }
            }
            val produced = java.util.concurrent.atomic.AtomicBoolean()
            // With [stallMs], no bytes across the pipe for that long counts as a stall: [onStall] breaks the blocked
            // calls (both ends then fail) and the error says so, instead of the copy hanging with no error at all.
            val stalled = java.util.concurrent.atomic.AtomicBoolean()
            val watch = if (stallMs <= 0) null else launch(Dispatchers.IO) {
                var seen = -1L
                var since = System.nanoTime()
                while (true) {
                    delay(minOf(1_000L, stallMs))
                    val now = crossed.get()
                    if (now != seen) { seen = now; since = System.nanoTime() }
                    else if ((System.nanoTime() - since) / 1_000_000 >= stallMs) {
                        stalled.set(true)
                        runCatching { onStall() }
                        runCatching { input.close() }
                        break
                    }
                }
            }
            fun stallOr(e: Throwable): Throwable =
                if (stalled.get()) IOException("no data moved for ${stallMs / 1000} s").apply { addSuppressed(e) } else e
            // Supervised: a failed writer must not cancel this scope and replace the reader's own error.
            val writing = async(Dispatchers.IO) { output.use { produce(it) }; produced.set(true) }
            val read = runCatching { counted.use { consume(it) } }
            read.exceptionOrNull()?.let { e ->
                writing.cancel()
                watch?.cancel()
                throw SftpStreamException("writing the destination", crossed.get(), stallOr(e))
            }
            val endedEarly = !writing.isCompleted
            val wrote = runCatching { writing.await() }
            watch?.cancel()
            wrote.exceptionOrNull()?.let { e0 ->
                val e = stallOr(e0)
                if (stalled.get()) throw SftpStreamException("moving data", crossed.get(), e)
                if (endedEarly && !produced.get()) throw SftpStreamException(
                    "writing the destination", crossed.get(),
                    // The writer's "Pipe closed" is kept as suppressed, not as the cause, so the message names the real problem.
                    IOException("the destination stopped reading before the source finished").apply { addSuppressed(e) },
                )
                throw SftpStreamException("reading the source", crossed.get(), e)
            }
            // Both ends can return normally once the stall broke them (the reader then sees end of stream): still a failure.
            if (stalled.get()) throw SftpStreamException("moving data", crossed.get(), IOException("no data moved for ${stallMs / 1000} s"))
        }

        /** A paste attempt with no bytes moving for this long is broken off and resumed (see [pipe]). */
        const val STALLED_MS = 60_000L

        /** Symlinks resolved per listing; a folder of many links would otherwise cost a round trip for each. */
        const val MAX_LINK_STATS = 32
        fun join(dir: String, name: String) = if (dir.endsWith("/")) dir + name else "$dir/$name"
        fun parent(path: String) = path.trimEnd('/').substringBeforeLast('/', "").ifEmpty { "/" }
    }
}
