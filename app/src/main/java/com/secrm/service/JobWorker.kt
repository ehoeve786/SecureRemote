package com.secrm.service

import android.app.NotificationManager
import android.content.Context
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.secrm.R
import com.secrm.SecureRemoteApp
import com.secrm.core.ssh.tools.authFor
import com.secrm.core.ssh.tools.Redact
import com.secrm.core.ssh.tools.SavedConnection
import com.secrm.core.ssh.tools.connectSaved
import com.secrm.data.Job
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.withTimeout

/** Runs the due scheduled jobs and notifies the owner. Scheduled by [JobScheduling]. */
class JobWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val app = applicationContext as SecureRemoteApp
        val now = System.currentTimeMillis()
        // The worker wakes once per shortest interval, a little early or late; without slack a job it wakes for
        // just before its time would wait a whole extra period.
        val due = app.jobs.list().filter { now - it.lastRun >= it.intervalMinutes * 60_000L - DUE_SLACK_MS }
        // One SSH session per host, shared by that host's due jobs, instead of one each.
        for ((host, jobs) in due.groupBy { it.connection }) {
            runOnHost(app, host, jobs) { job, ok, summary ->
                app.jobs.recordRun(job.id, now, summary)
                if (!ok || job.notifyAlways) notify(job, ok, summary)
            }
        }
        return Result.success()
    }

    /** Connects like the owner's app does (pinned host key, no network search) and runs each job's command once. */
    private suspend fun runOnHost(
        app: SecureRemoteApp, host: String, jobs: List<Job>, done: (Job, Boolean, String) -> Unit,
    ) {
        fun failAll(why: String) = jobs.forEach { done(it, false, why) }
        val conn: SavedConnection = app.connections.find(host) ?: return failAll("Connection '$host' no longer exists")
        val auth = app.connections.authFor(conn) ?: return failAll("Credentials are missing for ${conn.name}")
        val secrets = Redact.secretsOf(auth)
        val client = app.newClient()
        try {
            val connected = runCatching { client.connectSaved(conn, auth, app.connections, allowRediscover = false) }
            if (connected.getOrDefault(false) != true) {
                return failAll(connected.exceptionOrNull()?.let { Redact.text(it.message ?: "job failed", secrets) }
                    ?: "Could not connect to ${conn.host}")
            }
            for (job in jobs) {
                val (ok, summary) = try {
                    val r = withTimeout(JOB_TIMEOUT_MS) { client.execResult(job.command) }
                    val output = Redact.text(r.stdout + r.stderr, secrets).trim()
                    // A missing exit status is not a failure: the command ran and its output is shown.
                    val status = if (r.exitKnown) "exit ${r.exitCode}" else "exit status unknown"
                    (!r.exitKnown || r.exitCode == 0) to status + if (output.isEmpty()) "" else ": ${output.take(200)}"
                } catch (t: Exception) {
                    false to Redact.text(t.message ?: "job failed", secrets)
                }
                done(job, ok, summary)
            }
        } finally {
            client.shutdown()
        }
    }

    private fun notify(job: Job, ok: Boolean, summary: String) {
        val ctx = applicationContext
        ctx.ensureChannel(CHANNEL, "Scheduled jobs", NotificationManager.IMPORTANCE_DEFAULT)
        val n = NotificationCompat.Builder(ctx, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_secrm)
            .setContentTitle(if (ok) "${job.name}: ok" else "${job.name}: failed")
            .setContentText("${job.connection}: $summary")
            .setStyle(NotificationCompat.BigTextStyle().bigText("${job.connection}: $summary"))
            .setAutoCancel(true)
            .build()
        // Without the notification permission the result is still recorded in the job list.
        runCatching { NotificationManagerCompat.from(ctx).notify(job.id.hashCode(), n) }
    }

    companion object {
        const val CHANNEL = "secrm_jobs"
        private const val JOB_TIMEOUT_MS = 120_000L
        private const val DUE_SLACK_MS = 5 * 60_000L
    }
}

/** Keeps one periodic worker queued while any job exists, and cancels it when none does. */
object JobScheduling {
    private const val NAME = "secrm_jobs"

    /** How often the worker wakes: the shortest job interval, and never under WorkManager's 15-minute floor. */
    fun periodMinutes(jobs: List<Job>): Long? = jobs.minOfOrNull { it.intervalMinutes }?.coerceAtLeast(15)

    fun sync(ctx: Context, jobs: List<Job>) {
        val wm = WorkManager.getInstance(ctx)
        val period = periodMinutes(jobs) ?: run { wm.cancelUniqueWork(NAME); return }
        val request = PeriodicWorkRequestBuilder<JobWorker>(period, TimeUnit.MINUTES)
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .build()
        wm.enqueueUniquePeriodicWork(NAME, ExistingPeriodicWorkPolicy.UPDATE, request)
    }
}
