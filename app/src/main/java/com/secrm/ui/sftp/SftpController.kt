package com.secrm.ui.sftp

import com.secrm.core.domain.toHex
import com.secrm.core.domain.sha256Hex
import com.secrm.core.domain.sha256
import android.app.Application
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import androidx.documentfile.provider.DocumentFile
import com.secrm.HostSessions
import com.secrm.core.ssh.SftpClient
import com.secrm.core.ssh.SftpEntry
import com.secrm.core.ssh.SshClientManager
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class Transfer(val upload: Boolean, val name: String, val done: Long, val total: Long, val index: Int, val count: Int)

/** Items copied or cut on [host], waiting to be pasted into a folder on any connected host. */
data class Clip(val host: String, val entries: List<SftpEntry>, val cut: Boolean)

data class SftpUiState(
    val path: String? = null,
    val entries: List<SftpEntry> = emptyList(),
    /** A listing is in flight. */
    val loading: Boolean = false,
    /** Why the last listing failed; the list is then empty or stale. */
    val loadError: String? = null,
    /** A quick change (create, rename, delete, paste) is in flight. */
    val working: String? = null,
    val transfer: Transfer? = null,
    /** Transfers waiting behind [transfer], which run one after another. */
    val queued: Int = 0,
    /** Paths picked in multi-select; empty when not selecting. */
    val selected: Set<String> = emptySet(),
)

/** Lets a progress update through at most once per [intervalNs], and always the last one. */
internal class ProgressGate(private val intervalNs: Long = 100_000_000L) {
    @Volatile private var passedAt: Long? = null

    fun pass(nowNs: Long, last: Boolean): Boolean {
        val before = passedAt
        if (!last && before != null && nowNs - before < intervalNs) return false
        passedAt = nowNs
        return true
    }
}

/** A one-off message for the snackbar, with an optional action (Retry, or Resume for a stopped transfer). */
data class SftpMessage(val text: String, val retry: (() -> Unit)? = null, val actionLabel: String = "Retry")

/**
 * Holds the file browser's state for [host] (the SSH session in [ssh]): screens render [state] and call
 * the methods below (unidirectional flow). It lives in the app, so path and listing survive tab changes;
 * [sync] resets it when a new SSH session replaces the one it was browsing.
 */
class SftpController(
    private val app: Application,
    private val ssh: SshClientManager,
    private val host: String,
    private val sessions: HostSessions,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var client = SftpClient(ssh)
    /** The SFTP client, for copying between hosts. */
    internal val sftp: SftpClient get() = client
    private var generation = -1
    private var listing: Job? = null
    private var home: String? = null
    @Volatile private var cancelRequested = false
    /** The owner chose to delete what a cancelled transfer had copied. */
    @Volatile private var dropOnCancel = false
    /** Starts the running transfer again from the file it is on; set as it moves on. Null when nothing can resume. */
    @Volatile private var resumeAction: (() -> Unit)? = null
    /** Deletes the partial copy of the file being transferred; null once that file is complete. */
    @Volatile private var dropPartial: (suspend () -> Unit)? = null
    /** Transfers run one at a time, in the order they were asked for. */
    private val jobs = Channel<suspend () -> Unit>(Channel.UNLIMITED)

    private val _state = MutableStateFlow(SftpUiState())
    val state: StateFlow<SftpUiState> = _state.asStateFlow()
    private val _messages = MutableSharedFlow<SftpMessage>(extraBufferCapacity = 8)
    val messages: SharedFlow<SftpMessage> = _messages.asSharedFlow()

    init { scope.launch { for (job in jobs) job() } }

    /** Stops any transfer and frees the browser and its SFTP session; for when its host is closed. */
    fun close() {
        cancelRequested = true
        jobs.close()
        scope.cancel()
        client.close()
    }

    companion object {
        private const val TAG = "SftpController"
        private const val RESUMING = " (resuming, "
        private const val PARTIAL_DIR = "sftp-partial"
        private const val PARTIAL_MAX_AGE_MS = 7 * 24 * 60 * 60_000L

        /** How long a partial kept for Resume (a stopped download or save) survives the start-up prune. */
        internal const val KEPT_PARTIAL_MAX_AGE_MS = 30 * 24 * 60 * 60_000L
        private const val KEEP_SUFFIX = ".keep"

        /**
         * At app start: deletes partial downloads untouched for 7 days (a changed remote file leaves its old partial
         * behind, a crash leaves an abandoned one). A partial whose transfer stopped and was kept for Resume carries a
         * marker ([markKept]) and lasts 30 days, so downloading the same file again still continues it.
         */
        fun prunePartials(cacheDir: java.io.File, now: Long = System.currentTimeMillis()) {
            val files = java.io.File(cacheDir, PARTIAL_DIR).listFiles() ?: return
            for (f in files) {
                if (!f.isFile) continue
                if (f.name.endsWith(KEEP_SUFFIX)) {
                    if (!java.io.File(f.path.removeSuffix(KEEP_SUFFIX)).exists()) f.delete() // its partial is gone
                    continue
                }
                val marker = keepMarker(f)
                val maxAge = if (marker.exists()) KEPT_PARTIAL_MAX_AGE_MS else PARTIAL_MAX_AGE_MS
                if (now - f.lastModified() > maxAge) { f.delete(); marker.delete() }
            }
        }

        private fun keepMarker(partial: java.io.File) = java.io.File(partial.path + KEEP_SUFFIX)

        /** Marks [partial] as kept for Resume: its transfer stopped and the owner may start it again. */
        internal fun markKept(partial: java.io.File) { if (partial.exists()) runCatching { keepMarker(partial).createNewFile() } }

        /** Deletes [partial] and its marker: the file is complete, or the owner deleted the partial. */
        internal fun discardPartial(partial: java.io.File) { partial.delete(); keepMarker(partial).delete() }
    }

    /** Call when the screen shows: starts at the home folder for a new session, otherwise keeps what it had. */
    fun sync() {
        if (generation == ssh.generation) return
        generation = ssh.generation
        client.close(); client = SftpClient(ssh); home = null
        _state.value = SftpUiState()
        goHome()
    }

    fun goHome() { scope.launch {
        val h = home ?: runCatching { client.home() }.getOrElse { return@launch fail(it) { goHome() } }.also { home = it }
        open(h)
    } }
    fun up() { _state.value.path?.let { open(SftpClient.parent(it)) } }
    fun refresh() { _state.value.path?.let(::open) ?: goHome() }

    /** Opens [e], a symlink the listing did not resolve: as a folder if it points at one, else [asFile]. */
    fun openLink(e: SftpEntry, asFile: () -> Unit) {
        scope.launch { if (runCatching { client.isDir(e.path) }.getOrDefault(false)) open(e.path) else asFile() }
    }

    /** A listing resolves only some symlinks (SftpClient.MAX_LINK_STATS), so an unresolved one is checked here. */
    private suspend fun linkToFolder(on: SftpClient, e: SftpEntry) = e.isLink && (e.isDir || on.isDir(e.path))

    fun open(dir: String) {
        listing?.cancel()
        listing = scope.launch {
            _state.update { it.copy(loading = true, selected = if (dir == it.path) it.selected else emptySet()) }
            runCatching { client.list(dir) }
                .onSuccess { list -> _state.update { s ->
                    s.copy(path = dir, entries = list, loading = false, loadError = null,
                        selected = s.selected.filterTo(HashSet()) { p -> list.any { it.path == p } })
                } }
                .onFailure { t -> _state.update { it.copy(loading = false, loadError = t.message ?: t.toString()) } }
        }
    }

    fun mkdir(name: String) = change("Creating folder") { client.mkdir(SftpClient.join(dir(), requireName(name))) }
    fun rename(e: SftpEntry, name: String) = change("Renaming") { client.rename(e.path, SftpClient.join(dir(), requireName(name))) }

    /** A name is one path component: no separators, NULs, or the special '.' and '..' entries. */
    private fun requireName(name: String): String {
        val n = name.trim()
        require(n.isNotEmpty() && n != "." && n != ".." && '/' !in n && '\u0000' !in n) { "Invalid name" }
        return n
    }
    fun delete(items: List<SftpEntry>) = change(if (items.size == 1) "Deleting ${items[0].name}" else "Deleting ${items.size} items") {
        items.forEach { client.delete(it) }
    }
    /** Stops the running transfer and clears the waiting ones. */
    /** Stops the running transfer and drops the queue. What was copied is kept for Resume unless [deletePartial]. */
    fun cancelTransfer(deletePartial: Boolean = false) { dropOnCancel = deletePartial; cancelRequested = true }

    // Selection

    fun toggle(e: SftpEntry) = _state.update { s -> s.copy(selected = if (e.path in s.selected) s.selected - e.path else s.selected + e.path) }
    fun selectAll() = _state.update { s -> s.copy(selected = s.entries.mapTo(HashSet()) { it.path }) }
    fun clearSelection() = _state.update { it.copy(selected = emptySet()) }
    private fun picked(): List<SftpEntry> = _state.value.let { s -> s.entries.filter { it.path in s.selected } }

    /** Copies (or cuts) [items]; paste them into any folder with [paste]. */
    fun copy(items: List<SftpEntry>, cut: Boolean) {
        if (items.isEmpty()) return
        sessions.setClip(Clip(host, items, cut))
        _state.update { it.copy(selected = emptySet()) }
        _messages.tryEmit(SftpMessage("${items.size} ${if (cut) "cut" else "copied"}. Open the folder and tap Paste."))
    }

    fun clearClip() = sessions.setClip(null)

    /**
     * Pastes the clipboard into the open folder. On this host: a move for cut (a rename), a copy on the
     * host for copied items. From another host: the files are streamed across the phone.
     */
    fun paste() {
        val clip = sessions.clip.value ?: return
        val dir = _state.value.path ?: return
        if (clip.host != host) return pasteFrom(clip, dir)
        change(if (clip.cut) "Moving" else "Copying") {
            val taken = _state.value.entries.mapTo(HashSet()) { it.name }
            for (e in clip.entries) {
                if (clip.cut && SftpClient.parent(e.path) == dir) continue // already in this folder
                val name = uniqueName(e.name, taken).also { taken += it }
                val to = SftpClient.join(dir, name)
                if (clip.cut) client.rename(e.path, to) else client.copy(e.path, to)
            }
            sessions.setClip(null)
        }
    }

    private fun pasteFrom(clip: Clip, dir: String) = runPaste(clip, dir, clip.entries, names = null, resume = false)

    /**
     * Streams [entries] from the clip's host into [dir]. [names] are the names chosen by an earlier run (null: choose new
     * ones). With [resume], the first entry continues what that run left: a partial file is appended to, and in a
     * folder, files already complete are kept.
     */
    private fun runPaste(clip: Clip, dir: String, entries: List<SftpEntry>, names: List<String>?, resume: Boolean) {
        val source = sessions.find(clip.host)?.files
            ?: return fail(IllegalStateException("${clip.host} is no longer connected"))
        transfer(Transfer(true, entries.singleOrNull()?.name ?: "${entries.size} items", 0, 0, 1, entries.size)) { _ ->
            withContext(Dispatchers.IO) {
                val chosen = names ?: _state.value.entries.mapTo(HashSet()) { it.name }.let { taken ->
                    entries.map { uniqueName(it.name, taken).also { n -> taken += n } }
                }
                for ((i, e) in entries.withIndex()) {
                    if (cancelRequested) break
                    _state.update { it.copy(transfer = it.transfer?.copy(index = i + 1)) }
                    resumeAction = { runPaste(clip, dir, entries.drop(i), chosen.drop(i), resume = true) }
                    importEntry(source.sftp, e, dir, chosen[i], resume = resume && i == 0)
                    // Checked again before removing the source: a cancel can end the copy early.
                    if (clip.cut && !cancelRequested) source.sftp.delete(e)
                }
            }
            if (!cancelRequested) sessions.setClip(null)
            source.refresh()
        }
    }

    /**
     * Copies [e] from [src] into [dir] as [name], folders recursively, streamed with nothing stored on the phone.
     * A file that stops part way stays on this host as a partial copy, for Resume. With [resume], a file already
     * complete there is kept and a shorter one is continued.
     */
    private suspend fun importEntry(src: SftpClient, e: SftpEntry, dir: String, name: String, resume: Boolean) {
        // A link to a folder is skipped: following it can loop back into the tree being copied.
        if (linkToFolder(src, e)) return
        val to = SftpClient.join(dir, name)
        if (e.isDir) {
            runCatching { client.mkdir(to) } // already there is fine
            for (c in src.list(e.path)) { if (cancelRequested) return; importEntry(src, c, to, c.name, resume) }
        } else {
            _state.update { it.copy(transfer = it.transfer?.copy(name = e.name, done = 0, total = e.size)) }
            if (resume && client.sizeOf(to) == e.size) return
            dropPartial = { client.removeQuietly(to) }
            streamCopy(src, e, to, resume)
            dropPartial = null
        }
    }

    /**
     * Streams [e] on [src] straight into [to] on this host; the hosts differ (same-host paste copies on the host).
     * A lost connection is resumed from what [to] already holds, for as long as attempts make progress.
     */
    private suspend fun streamCopy(src: SftpClient, e: SftpEntry, to: String, resume: Boolean) =
        SftpClient.streamResuming(src, e.path, client, to, e.size, { cancelRequested }, { n -> progress(n) }, ::noteRetry, resume)

    /** Shows that a transfer lost its connection and is resuming, e.g. "big.bin (resuming, try 7)". */
    private fun noteRetry(attempt: Int, cause: Throwable) {
        android.util.Log.w(TAG, "Transfer resuming after: ${cause.message}")
        _state.update { s ->
            s.copy(transfer = s.transfer?.let { t ->
                t.copy(name = t.name.substringBefore(RESUMING) + RESUMING + "try ${attempt + 1})")
            })
        }
    }

    // Transfers

    /**
     * Downloads into a partial file in the app cache, so a failed or cancelled download resumes from where it
     * stopped. The partial is copied to [dest] only when complete. The partial is keyed by remote path and size,
     * so a changed remote file starts over. [dest] stays after a failure or a kept cancel, for Resume.
     */
    fun download(e: SftpEntry, dest: Uri) {
        transfer(Transfer(false, e.name, 0, e.size, 1, 1)) { setProgress ->
            val partial = partialFile(e)
            resumeAction = { download(e, dest) }
            dropPartial = {
                discardPartial(partial)
                runCatching { DocumentsContract.deleteDocument(app.contentResolver, dest) }
            }
            fetchPartial(e, partial, setProgress)
            if (cancelRequested) return@transfer
            withContext(Dispatchers.IO) {
                app.contentResolver.openOutputStream(dest)!!.use { out -> partial.inputStream().use { it.copyTo(out) } }
            }
            discardPartial(partial)
            dropPartial = null
        }
    }

    /**
     * Brings [partial] up to all of [e], continuing what it holds; a lost connection is resumed for as long as
     * attempts make progress.
     */
    private suspend fun fetchPartial(e: SftpEntry, partial: java.io.File, setProgress: (Long) -> Unit) = try {
        fetchPartialOnce(e, partial, setProgress)
    } catch (t: Throwable) {
        // Stopped with bytes kept: Resume (or the same download later) continues it, so the start-up prune keeps it longer.
        markKept(partial)
        throw t
    }

    private suspend fun fetchPartialOnce(e: SftpEntry, partial: java.io.File, setProgress: (Long) -> Unit) =
        SftpClient.retrying({ cancelRequested }, ::noteRetry, held = { partial.length() }, size = e.size) { _ ->
            if (e.size > 0 && partial.length() == e.size) return@retrying
            val resume = partial.length().takeIf { it in 1 until e.size } ?: 0L
            if (resume == 0L) partial.delete()
            setProgress(resume)
            withContext(Dispatchers.IO) {
                java.io.FileOutputStream(partial, resume > 0).use { out ->
                    client.downloadFrom(e.path, out, resume, { cancelRequested }, { n -> setProgress(resume + n) }, SftpClient.STALLED_MS)
                }
            }
        }

    private fun partialFile(e: SftpEntry): java.io.File {
        val dir = java.io.File(app.cacheDir, PARTIAL_DIR).apply { mkdirs() }
        val key = sha256Hex("${e.path}|${e.size}|${e.mtime}")
        return java.io.File(dir, key)
    }

    /**
     * Saves files and folders (folders recursively) into the folder the user picked. Each file is fetched into a
     * partial in the app cache and written to the folder only when complete. With [resume], files already saved
     * there are kept.
     */
    fun downloadInto(items: List<SftpEntry>, folder: Uri, resume: Boolean = false) {
        val root = DocumentFile.fromTreeUri(app, folder) ?: return fail(IllegalStateException("Can't write to that folder"))
        val label = if (items.size == 1) items[0].name else "${items.size} items"
        transfer(Transfer(false, label, 0, 0, 1, 1)) { setProgress ->
            resumeAction = { downloadInto(items, folder, resume = true) }
            withContext(Dispatchers.IO) {
                val have = if (resume) savedFiles(root.uri) else emptyMap()
                items.forEach { if (!cancelRequested) saveTo(it, root.uri, setProgress, resume, have) }
            }
        }
        clearSelection()
    }

    /** Files directly in [folder] by name, with their sizes. */
    private fun savedFiles(folder: Uri) = childrenOf(folder).filter { !it.isDir }.associate { it.name to it.size }

    /** [parent] is a folder document inside the picked tree; [have] is its files when resuming. */
    private suspend fun saveTo(e: SftpEntry, parent: Uri, setProgress: (Long) -> Unit, resume: Boolean, have: Map<String, Long>) {
        // A link to a folder is skipped: following it can loop back into the tree being saved.
        if (linkToFolder(client, e)) return
        val resolver = app.contentResolver
        if (e.isDir) {
            val d = childrenOf(parent).firstOrNull { it.isDir && it.name == e.name }?.uri
                ?: DocumentsContract.createDocument(resolver, parent, DocumentsContract.Document.MIME_TYPE_DIR, e.name)
                ?: error("Couldn't create ${e.name}")
            val inside = if (resume) savedFiles(d) else emptyMap()
            for (c in client.list(e.path)) { if (cancelRequested) return; saveTo(c, d, setProgress, resume, inside) }
        } else {
            if (resume && have[e.name] == e.size) return
            val partial = partialFile(e)
            dropPartial = { discardPartial(partial) }
            fetchPartial(e, partial, setProgress)
            if (cancelRequested) return
            // Created only now, so a stopped save never leaves a truncated file in the folder the user picked.
            val f = DocumentsContract.createDocument(resolver, parent, "application/octet-stream", e.name)
                ?: error("Couldn't create ${e.name}")
            try {
                resolver.openOutputStream(f)!!.use { out -> partial.inputStream().use { it.copyTo(out) } }
            } catch (t: Throwable) {
                runCatching { DocumentsContract.deleteDocument(resolver, f) }
                throw t
            }
            discardPartial(partial)
            dropPartial = null
        }
    }

    /** One entry of a picked folder. */
    private class DocChild(val uri: Uri, val name: String, val isDir: Boolean, val size: Long)

    /**
     * The children of [folder] (a document inside a picked tree), with name, type and size read in one provider query.
     * DocumentFile asks the provider again for each property of each file.
     */
    private fun childrenOf(folder: Uri): List<DocChild> {
        val query = DocumentsContract.buildChildDocumentsUriUsingTree(folder, DocumentsContract.getDocumentId(folder))
        val cols = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE, DocumentsContract.Document.COLUMN_SIZE,
        )
        return app.contentResolver.query(query, cols, null, null, null)?.use { c ->
            buildList {
                while (c.moveToNext()) {
                    val id = c.getString(0) ?: continue
                    val name = c.getString(1) ?: continue
                    add(DocChild(DocumentsContract.buildDocumentUriUsingTree(folder, id), name,
                        c.getString(2) == DocumentsContract.Document.MIME_TYPE_DIR, if (c.isNull(3)) 0L else c.getLong(3)))
                }
            }
        }.orEmpty()
    }

    fun upload(uris: List<Uri>) {
        val dir = _state.value.path ?: return
        // A new name for every upload: an upload never replaces a file already in the folder. The name is
        // chosen when the upload runs, not when it is queued, so an earlier queued upload's file is already counted.
        // Bytes go to a partial file first; an interrupted upload resumes from it, and it is renamed when complete.
        transfer(null) { _ ->
            val taken = client.list(dir).mapTo(HashSet()) { it.name }
            uris.forEachIndexed { i, u ->
                if (cancelRequested) return@forEachIndexed
                // Content-provider queries block, and transfers run on the main dispatcher.
                val (given, size) = withContext(Dispatchers.IO) { describe(u) }
                val name = uniqueName(safeName(given), taken).also { taken += it }
                _state.update { it.copy(transfer = Transfer(true, name, 0, size, i + 1, uris.size)) }
                val part = SftpClient.join(dir, withContext(Dispatchers.IO) { partialName(u, size) })
                // The partial name depends only on the file, so uploading the rest again continues this one.
                resumeAction = { upload(uris.drop(i)) }
                dropPartial = { client.removeQuietly(part) }
                putPartial(u, part, size)
                // A cancel or failure above keeps the partial file, so the next attempt resumes it.
                if (cancelRequested) return@forEachIndexed
                client.rename(part, SftpClient.join(dir, name))
                dropPartial = null
            }
        }
    }

    /**
     * Brings the remote [part] up to all [size] bytes of [u], continuing what it holds; a lost connection is resumed
     * for as long as attempts make progress.
     */
    private suspend fun putPartial(u: Uri, part: String, size: Long) =
        SftpClient.retrying({ cancelRequested }, ::noteRetry, held = { client.sizeOf(part) }, size = size) { _ ->
            val offset = client.sizeOf(part).takeIf { it in 1 until size } ?: 0L
            if (offset == 0L) client.removeQuietly(part)
            withContext(Dispatchers.IO) {
                app.contentResolver.openInputStream(u)!!.use { input ->
                    skipFully(input, offset)
                    client.uploadPart(input, part, offset, { cancelRequested }, { n -> progress(offset + n) }, SftpClient.STALLED_MS)
                }
            }
        }

    /**
     * Remote name for an upload's partial file: the same source, size and modified time always map to the same name,
     * so a file edited since the last attempt starts over instead of resuming onto old bytes. A provider that
     * reports no modified time gives 0, and then only source and size are matched, as before.
     */
    private fun partialName(u: Uri, size: Long): String {
        val modified = runCatching { DocumentFile.fromSingleUri(app, u)?.lastModified() }.getOrNull() ?: 0L
        val key = sha256("$u|$size|$modified".toByteArray()).copyOf(8).toHex()
        return ".secrm-$key.part"
    }

    private fun skipFully(input: java.io.InputStream, bytes: Long) {
        var left = bytes
        while (left > 0) {
            val skipped = input.skip(left)
            if (skipped <= 0) break
            left -= skipped
        }
    }

    /**
     * Uploads a whole folder the user picked, into the open folder. [into] resumes an earlier run into the folder it
     * created: files already complete there are kept.
     */
    fun uploadFolder(tree: Uri, into: String? = null) {
        val dir = _state.value.path ?: return
        val root = DocumentFile.fromTreeUri(app, tree) ?: return fail(IllegalStateException("Can't read that folder"))
        val given = root.name ?: return fail(IllegalStateException("Can't read that folder"))
        // The folder gets a new name too, so its files cannot be mixed into one already there.
        val name = into ?: uniqueName(safeName(given), _state.value.entries.mapTo(HashSet()) { it.name })
        transfer(Transfer(true, name, 0, 0, 1, 1)) { _ ->
            resumeAction = { uploadFolder(tree, into = name) }
            withContext(Dispatchers.IO) { putTree(DocChild(root.uri, given, isDir = true, size = 0), dir, name, resume = into != null) }
        }
    }

    private suspend fun putTree(src: DocChild, dir: String, name: String, resume: Boolean) {
        val remote = SftpClient.join(dir, name)
        if (src.isDir) {
            runCatching { client.mkdir(remote) } // already there is fine
            for (c in childrenOf(src.uri)) { if (cancelRequested) return; putTree(c, remote, safeName(c.name), resume) }
        } else {
            _state.update { it.copy(transfer = it.transfer?.copy(name = name, done = 0, total = src.size)) }
            if (resume && client.sizeOf(remote) == src.size) return
            // Through a partial file, renamed when complete, so a stopped upload leaves no truncated file under its name.
            val part = SftpClient.join(dir, partialName(src.uri, src.size))
            dropPartial = { client.removeQuietly(part) }
            putPartial(src.uri, part, src.size)
            if (cancelRequested) return
            client.rename(part, remote)
            dropPartial = null
        }
    }

    private val progressGate = ProgressGate()

    /** Called for every SFTP packet; the screen is told about ten times a second, and always of the last byte. */
    private fun progress(done: Long) {
        val total = _state.value.transfer?.total ?: 0L
        if (!progressGate.pass(System.nanoTime(), last = total > 0 && done >= total)) return
        _state.update { s -> s.copy(transfer = s.transfer?.copy(done = done)) }
    }

    /** Queues a transfer behind any already running. Cancel stops the running one and drops the rest. */
    private fun transfer(first: Transfer?, block: suspend ((Long) -> Unit) -> Unit) {
        _state.update { it.copy(queued = it.queued + 1) }
        jobs.trySend {
            _state.update { it.copy(queued = it.queued - 1) }
            if (cancelRequested) {
                if (_state.value.queued == 0) { cancelRequested = false; dropOnCancel = false }
                return@trySend
            }
            _state.update { it.copy(transfer = first ?: Transfer(true, "", 0, 0, 1, 1)) }
            resumeAction = null
            dropPartial = null
            val result = runCatching { block(::progress) }
            _state.update { it.copy(transfer = null) }
            val t = result.exceptionOrNull()
            val resume = resumeAction
            val partial = dropPartial
            resumeAction = null
            dropPartial = null
            when {
                cancelRequested && dropOnCancel -> {
                    partial?.let { runCatching { it() } }
                    _messages.tryEmit(SftpMessage(if (partial != null) "Transfer cancelled; partial copy deleted" else "Transfer cancelled"))
                }
                cancelRequested -> _messages.tryEmit(
                    if (partial != null) SftpMessage("Transfer stopped; the part copied so far is kept", resume, "Resume")
                    else SftpMessage("Transfer cancelled"),
                )
                t != null && partial != null && resume != null -> {
                    android.util.Log.w(TAG, "Transfer stopped", t)
                    _messages.tryEmit(SftpMessage("${t.message ?: t}. The part copied so far is kept.", resume, "Resume"))
                }
                t != null -> fail(t, resume)
                else -> _messages.tryEmit(SftpMessage("Transfer complete"))
            }
            if (_state.value.queued == 0) { cancelRequested = false; dropOnCancel = false }
            refresh()
        }
    }

    private fun change(label: String, block: suspend () -> Unit) {
        scope.launch {
            _state.update { it.copy(working = label) }
            runCatching { block() }.onFailure { fail(it) }
            _state.update { it.copy(working = null) }
            refresh()
        }
    }

    private fun dir() = _state.value.path ?: error("No folder open")

    private fun fail(t: Throwable, retry: (() -> Unit)? = null) {
        _state.update { it.copy(loadError = if (it.path == null) t.message ?: t.toString() else it.loadError) }
        _messages.tryEmit(SftpMessage(t.message ?: t.toString(), retry))
    }

    /** "name", then "name copy", "name copy 2", … keeping the extension, so nothing is overwritten. */
    private fun uniqueName(name: String, taken: Set<String>): String {
        if (name !in taken) return name
        val dot = name.lastIndexOf('.').takeIf { it > 0 } ?: name.length
        val stem = name.substring(0, dot)
        val ext = name.substring(dot)
        var n = 1
        var candidate = "$stem copy$ext"
        while (candidate in taken) { n++; candidate = "$stem copy $n$ext" }
        return candidate
    }

    /**
     * A name supplied by a picker or a content provider, reduced to one path component: separators and NULs
     * become underscores, and "." and ".." (or an empty name) fall back to a plain name. The upload then
     * stays inside the folder the user is browsing.
     */
    private fun safeName(name: String): String {
        val cleaned = name.replace('/', '_').replace('\u0000', '_').trim()
        return if (cleaned.isEmpty() || cleaned == "." || cleaned == "..") "upload" else cleaned
    }

    private fun describe(u: Uri): Pair<String, Long> {
        app.contentResolver.query(u, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use {
            if (it.moveToFirst()) return (it.getString(0) ?: "upload") to (if (it.isNull(1)) 0L else it.getLong(1))
        }
        return (u.lastPathSegment?.substringAfterLast('/') ?: "upload") to 0L
    }
}
