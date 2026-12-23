package com.shivrajtode.superflasher.core

import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

enum class JobStatus { IDLE, RUNNING, SUCCESS, FAILED, CANCELLED }

data class JobState(
    val title: String = "",
    val status: JobStatus = JobStatus.IDLE,
    val progressDone: Long = 0,
    val progressTotal: Long = 0,
    val progressLabel: String = "",
    val log: List<String> = emptyList(),
    val resultMessage: String = "",
    /** True while a partition write is in flight; cancelling needs a warning. */
    val writingPartition: Boolean = false,
    /** Wavy progress notification only for sideload + push/install APK. */
    val wavyNotification: Boolean = false,
) {
    val fraction: Float
        get() = if (progressTotal > 0) (progressDone.toFloat() / progressTotal).coerceIn(0f, 1f) else 0f
}

/** Context handed to job bodies: logging, real progress, cancellation. */
class JobContext internal constructor(
    private val manager: JobManager,
    private val progressMapper: ((Long, Long, String) -> Triple<Long, Long, String>)? = null,
) {
    fun log(line: String) = manager.appendLog(line)
    fun progress(done: Long, total: Long, label: String = "") {
        val mapped = progressMapper?.invoke(done, total, label)
        if (mapped != null) manager.setProgress(mapped.first, mapped.second, mapped.third)
        else manager.setProgress(done, total, label)
    }

    /**
     * Child context whose local progress is mapped into a slice of an
     * overall bar (multi-app install: per-app % inside the total %).
     * [base]..[base]+[weight] of [overallTotal]; label gets [prefix].
     */
    fun subProgress(base: Long, weight: Long, overallTotal: Long, prefix: String): JobContext =
        JobContext(manager) { done, total, label ->
            Triple(
                MultiInstall.overallDone(base, weight, done, total),
                overallTotal.coerceAtLeast(1),
                if (label.isBlank()) prefix else "$prefix · $label",
            )
        }
    fun writingPartition(writing: Boolean) = manager.setWriting(writing)
    fun cancelled(): Boolean = manager.isCancelled()
    fun onCancel(hook: () -> Unit) = manager.setCancelHook(hook)
    fun checkCancelled() {
        if (manager.isCancelled()) throw JobCancelledException()
    }
}

class JobCancelledException : Exception("Cancelled by user")

/**
 * What a persisted job state means at process start:
 *  - RUNNING: process died mid-job -> show Interrupted ONCE, then clear.
 *  - SUCCESS/FAILED/CANCELLED/IDLE: already finished -> never restore the
 *    popup on relaunch; clear persisted state.
 */
object JobRestorePolicy {
    enum class Action { SHOW_INTERRUPTED_ONCE, CLEAR }
    fun actionFor(status: JobStatus): Action =
        if (status == JobStatus.RUNNING) Action.SHOW_INTERRUPTED_ONCE else Action.CLEAR
}

/**
 * One shared job/log system for all modes. Long jobs run under a foreground
 * service with a wake lock. Logs are saved to filesDir/logs for later viewing.
 */
class JobManager private constructor(
    private val appContext: Context,
    @Volatile private var showMessage: (String) -> Unit,
) {
    // Last line of defence: a stray exception in any job coroutine
    // (persist, notification, save-log) must never crash the app.
    private val scope = CoroutineScope(
        SupervisorJob() + Dispatchers.Main.immediate +
            CoroutineExceptionHandler { _, e ->
                try { Log.w("SuperFlasher", "Job coroutine error swallowed", e) }
                catch (_: Throwable) {}
            },
    )
    @Volatile private var cancelRequested = false
    @Volatile private var cancelHook: (() -> Unit)? = null

    private val _state = MutableStateFlow(restoreState())
    val state: StateFlow<JobState> = _state

    /**
     * Persisted job state (filesDir/job-state.txt): reopening the app
     * after leaving/swiping it away restores status, % and log tail.
     * A RUNNING state found at process start means the process died
     * mid-job: report it interrupted, never fake success.
     */
    private fun restoreState(): JobState {
        return try {
            val file = File(appContext.filesDir, "job-state.txt")
            if (!file.exists()) return JobState()
            val lines = file.readLines()
            // Consume the persisted state immediately: whatever we decide
            // now, the next relaunch must not show this popup again.
            file.delete()
            if (lines.size < 6) return JobState()
            val status = runCatching { JobStatus.valueOf(lines[1]) }.getOrDefault(JobStatus.IDLE)
            if (JobRestorePolicy.actionFor(status) == JobRestorePolicy.Action.CLEAR) {
                // Finished job: popup/notification must not come back.
                JobNotifications.cancelAll(appContext)
                return JobState()
            }
            val log = lines.drop(6).takeLast(300).map { it.take(500) }
            JobState(
                title = lines[0].take(120).ifBlank { "Job" },
                status = JobStatus.FAILED,
                progressDone = lines[2].toLongOrNull() ?: 0,
                progressTotal = lines[3].toLongOrNull() ?: 0,
                progressLabel = lines[4],
                resultMessage = "Interrupted: the app process was stopped during this job. " +
                    "Check the target screen before retrying.",
                log = log + "[--:--:--] Interrupted: app process stopped during job",
                wavyNotification = JobNotificationPolicy.isWavyTitle(lines[0]),
            )
        } catch (t: Throwable) {
            JobState()
        }
    }

    @Volatile private var lastPersistMs = 0L
    internal fun persistState(force: Boolean = false) {
        val now = System.currentTimeMillis()
        if (!force && now - lastPersistMs < 2_000) return
        lastPersistMs = now
        val s = _state.value
        scope.launch(Dispatchers.IO) {
            try {
                val clean = { v: String -> v.replace("\n", " ") }
                val text = buildString {
                    appendLine(clean(s.title))
                    appendLine(s.status.name)
                    appendLine(s.progressDone)
                    appendLine(s.progressTotal)
                    appendLine(clean(s.progressLabel))
                    appendLine(clean(s.resultMessage))
                    s.log.takeLast(300).forEach { appendLine(clean(it)) }
                }
                val file = File(appContext.filesDir, "job-state.txt")
                if (s.status == JobStatus.RUNNING) file.writeText(text) else file.delete()
            } catch (e: Exception) { /* persistence must never crash a job */ }
        }
    }

    fun isCancelled(): Boolean = cancelRequested
    fun isRunning(): Boolean = _state.value.status == JobStatus.RUNNING

    fun setCancelHook(hook: (() -> Unit)?) {
        cancelHook = hook
        if (cancelRequested) {
            try { hook?.invoke() } catch (_: Throwable) {}
        }
    }

    // Cached: creating a SimpleDateFormat per log line (patch/flash
    // logs can be thousands of lines) wasted CPU on low-end phones.
    private val logStampFormat = ThreadLocal.withInitial {
        SimpleDateFormat("HH:mm:ss", Locale.US)
    }

    // vc57: log lines are batched. Patch/flash logs arrive in bursts of
    // hundreds of lines; one state update (popup recomposition) per line
    // lagged the whole UI. Lines coalesce for ~120ms, then flush as one
    // update. flushLog() runs before Done/failure so nothing is lost.
    private val pendingLog = ArrayDeque<String>()
    @Volatile private var logFlushScheduled = false

    internal fun appendLog(line: String) {
        val stamp = logStampFormat.get()!!.format(Date())
        val schedule = synchronized(pendingLog) {
            pendingLog.addLast("[$stamp] $line")
            if (logFlushScheduled) false else { logFlushScheduled = true; true }
        }
        if (schedule) {
            scope.launch {
                delay(120)
                flushLog()
            }
        }
    }

    internal fun flushLog() {
        val lines = synchronized(pendingLog) {
            logFlushScheduled = false
            if (pendingLog.isEmpty()) return
            val copy = pendingLog.toList()
            pendingLog.clear()
            copy
        }
        _state.update { state ->
            // Amortized trim: copying/trimming a 2000-line list on
            // every line is O(n) per line; only cut when well over.
            val grown = state.log + lines
            state.copy(log = if (grown.size > 2400) grown.takeLast(2000) else grown)
        }
        persistState()
    }

    internal fun setProgress(done: Long, total: Long, label: String) {
        val current = _state.value
        if (current.progressDone == done && current.progressTotal == total &&
            (label.isBlank() || label == current.progressLabel)
        ) return // identical tick: skip recomposition churn
        // vc57: throttle progress state updates to ~10/s. Binary
        // adb/fastboot can tick far faster; each tick recomposes the
        // popup + wavy bar. Final (done>=total) and label changes
        // always pass immediately.
        val nowMs = System.currentTimeMillis()
        val isFinal = total > 0 && done >= total
        val labelChanged = label.isNotBlank() && label != current.progressLabel
        if (!isFinal && !labelChanged && nowMs - lastProgressMs < 100) return
        lastProgressMs = nowMs
        _state.update { state ->
            state.copy(progressDone = done, progressTotal = total, progressLabel = label.ifBlank { state.progressLabel })
        }
        if (total > 0 && JobService.running) {
            val pct = ((done.toFloat() / total) * 100).toInt().coerceIn(0, 100)
            if (pct != lastNotifPct) {
                lastNotifPct = pct
                scope.launch { JobService.updateProgress(appContext, this@JobManager) }
            }
        }
    }
    @Volatile private var lastNotifPct = -1
    @Volatile private var lastProgressMs = 0L

    internal fun setWriting(writing: Boolean) {
        _state.update { it.copy(writingPartition = writing) }
    }

    /**
     * Run [body] as the current job. [onSuccess] runs on the main thread
     * after success (e.g. sideload auto-return home).
     */
    fun run(
        title: String,
        onSuccess: (() -> Unit)? = null,
        body: suspend (JobContext) -> String,
    ) {
        scope.launch {
            if (isRunning()) {
                showMessage("Another job is already running. Wait or cancel it first.")
                return@launch
            }
            cancelHook = null
            cancelRequested = false
            lastNotifPct = -1
            lastProgressMs = 0L
            _state.value = JobState(title = title, status = JobStatus.RUNNING,
                wavyNotification = JobNotificationPolicy.isWavyTitle(title))
            persistState(force = true)
            if (JobNotificationPolicy.isWavyTitle(title) && !JobNotifications.bubblesAllowed(appContext)) {
                appendLog(
                    "Bubble not enabled for this app: progress shows in the notification. " +
                        "To get the floating bubble, allow Bubbles for Super Flasher Advanced " +
                        "in system Settings > Apps > Notifications.",
                )
            }
            // FGS + wake lock from the first second: a delayed start left
            // long sideload/flash ops unprotected against process reaping
            // and USB suspend (mid-flash disconnects in Shizuku/non-root).
            try {
                JobService.start(appContext, this@JobManager)
            } catch (e: Exception) {
                appendLog("Foreground service unavailable: ${e.message}")
                showMessage("$title is running without a foreground service. Keep the app open.")
            }
            val (status, message) = try {
                appendLog("Started: $title")
                val result = withContext(Dispatchers.IO) {
                    // Pause detector polling on every other thread while
                    // this job owns the USB link (OpGate).
                    OpGate.withOp {
                        try {
                            body(JobContext(this@JobManager))
                        } finally {
                            cancelHook = null
                        }
                    }
                }
                JobStatus.SUCCESS to result
            } catch (e: Throwable) {
                // Throwable, not just Exception: an Error in a job body
                // (e.g. NoClassDefFoundError) must show FAILED in the
                // popup, not kill the whole app.
                if (cancelRequested || e is JobCancelledException || e is CancellationException) {
                    JobStatus.CANCELLED to "Cancelled"
                } else {
                    JobStatus.FAILED to (e.message ?: e.javaClass.simpleName)
                }
            } finally {
                try { JobService.stop(appContext, this@JobManager) }
                catch (_: Throwable) {}
            }
            appendLog(when (status) {
                JobStatus.SUCCESS -> "Done: $message"
                JobStatus.CANCELLED -> "Cancelled by user"
                else -> "FAILED: $message"
            })
            flushLog() // vc57: no batched line may be lost at Done
            val finished = _state.value.copy(status = status, resultMessage = message, writingPartition = false)
            _state.value = finished
            persistState(force = true)
            // Completion notification: user may have left the app.
            if (status == JobStatus.SUCCESS || status == JobStatus.FAILED) {
                try { JobNotifications.postDone(appContext, finished) }
                catch (_: Throwable) {}
            }
            launch(Dispatchers.IO) { saveLog(title, finished.log) }
            if (status == JobStatus.SUCCESS) {
                try {
                    onSuccess?.invoke()
                } catch (e: Throwable) {
                    try {
                        showMessage("$title finished, but the follow-up failed: ${e.message ?: e.javaClass.simpleName}")
                    } catch (_: Throwable) {}
                }
            }
        }
    }

    fun cancel() {
        if (!isRunning() || cancelRequested) return
        cancelRequested = true
        try { cancelHook?.invoke() } catch (_: Throwable) {}
        appendLog("Cancel requested…")
    }

    /** Dismiss popup: clear state, persisted file and notifications. */
    fun clear() {
        if (!isRunning()) {
            _state.value = JobState()
            try { File(appContext.filesDir, "job-state.txt").delete() } catch (e: Exception) {}
            JobNotifications.cancelAll(appContext)
        }
    }

    /** Quit completely: same cleanup even if a job state is showing. */
    fun clearForQuit() {
        _state.value = JobState()
        try { File(appContext.filesDir, "job-state.txt").delete() } catch (e: Exception) {}
        JobNotifications.cancelAll(appContext)
    }

    companion object {
        @Volatile private var instance: JobManager? = null

        /**
         * Process-wide singleton: the job (and its state) survives the
         * activity being closed/swiped away while the FGS keeps the
         * process alive; reopening reattaches to the same manager.
         */
        fun get(context: Context, showMessage: ((String) -> Unit)? = null): JobManager {
            val manager = instance ?: synchronized(this) {
                instance ?: JobManager(context.applicationContext, showMessage ?: {}).also { instance = it }
            }
            if (showMessage != null) manager.showMessage = showMessage
            return manager
        }
    }

    private fun saveLog(title: String, lines: List<String>) {
        try {
            val dir = File(appContext.filesDir, "logs").apply { mkdirs() }
            val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
            val safe = title.replace(Regex("[^A-Za-z0-9]+"), "-").trim('-').ifBlank { "job" }
            File(dir, "$stamp-$safe.log").writeText(lines.joinToString("\n"))
            // Keep the newest 30 logs.
            dir.listFiles()?.sortedByDescending { it.lastModified() }?.drop(30)?.forEach { it.delete() }
        } catch (e: Exception) {
            // Logging must never crash the job.
        }
    }

    fun savedLogs(): List<File> {
        return try {
            File(appContext.filesDir, "logs").listFiles()?.sortedByDescending { it.lastModified() }.orEmpty()
        } catch (e: Exception) {
            showMessage("Could not read saved logs: ${e.message}")
            emptyList()
        }
    }
}

/** Foreground service + wake lock while a job runs. */
class JobService : Service() {
    private var wakeLock: PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_CANCEL) {
            (activeManager ?: JobManager.get(applicationContext)).cancel()
            return START_STICKY
        }
        val manager = activeManager ?: JobManager.get(applicationContext).also { activeManager = it }
        val state = manager.state.value
        if (intent == null && state.status != JobStatus.RUNNING) {
            // Sticky restart after process death with no live job: the
            // persisted state already reports the interruption honestly.
            stopSelf()
            return START_NOT_STICKY
        }
        running = true
        val notification = JobNotifications.build(
            this,
            if (state.title.isBlank()) state.copy(title = intent?.getStringExtra(EXTRA_TITLE) ?: "Working…") else state,
        )
        try {
            if (Build.VERSION.SDK_INT >= 34) {
                startForeground(JobNotifications.NOTIF_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
            } else {
                startForeground(JobNotifications.NOTIF_ID, notification)
            }
        } catch (e: Exception) {
            // Never leave a started-but-not-foreground service: Android
            // kills the whole app if startForeground is not called in time.
            running = false
            stopSelf()
            return START_NOT_STICKY
        }
        val pm = getSystemService(POWER_SERVICE) as PowerManager
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "SuperFlasher:job").apply {
            setReferenceCounted(false)
            acquire(60 * 60 * 1000L)
        }
        // STICKY: if the system kills us mid-job it restarts the service;
        // persisted state then reports the job interrupted, not success.
        return START_STICKY
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        // User swiped the app from Recents: the job keeps running under
        // the foreground service + wake lock. Do NOT stopSelf here.
        activeManager?.appendLog("App removed from Recents; job continues in background")
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        running = false
        try { if (wakeLock?.isHeld == true) wakeLock?.release() } catch (e: Exception) { /* ignore */ }
        super.onDestroy()
    }

    companion object {
        private const val EXTRA_TITLE = "title"
        const val ACTION_CANCEL = "com.shivrajtode.superflasher.CANCEL_JOB"
        @Volatile var running: Boolean = false
            private set
        @Volatile private var activeManager: JobManager? = null

        /** Update the existing notification only; never start a new FGS. */
        fun updateProgress(context: Context, manager: JobManager) {
            if (!running) return
            try {
                val n = JobNotifications.build(context, manager.state.value)
                context.getSystemService(NotificationManager::class.java)
                    ?.notify(JobNotifications.NOTIF_ID, n)
            } catch (e: Exception) { /* notification update must never crash a job */ }
        }

        fun start(context: Context, manager: JobManager) {
            activeManager = manager
            val intent = Intent(context, JobService::class.java)
                .putExtra(EXTRA_TITLE, manager.state.value.title)
            if (Build.VERSION.SDK_INT >= 26) context.startForegroundService(intent)
            else context.startService(intent)
        }

        fun stop(context: Context, manager: JobManager) {
            if (activeManager === manager) activeManager = null
            try { context.stopService(Intent(context, JobService::class.java)) } catch (e: Exception) { /* ignore */ }
        }
    }
}
