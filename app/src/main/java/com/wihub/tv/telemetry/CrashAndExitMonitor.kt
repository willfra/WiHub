package com.wihub.tv.telemetry

import android.app.Activity
import android.app.ActivityManager
import android.app.Application
import android.app.ApplicationExitInfo
import android.content.Context
import android.os.Build
import android.os.Bundle
import android.os.Debug
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import com.wihub.tv.player.DeviceCodecCapabilities
import org.json.JSONObject
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * Lightweight, zero-SDK stability monitor for Android TV (including 1 GB RAM Android 9/10 devices):
 * 1) UncaughtExceptionHandler writing atomically to `pending_crash.json` before delegating to system.
 * 2) Android 11+ (API 30+) `ActivityManager.getHistoricalProcessExitReasons` capturing ANR & LMK kills.
 * 3) Foreground-only MainThread ANR Watchdog (>4s) for Android 9/10 (and 11+) with zero false positives:
 *    pauses when app leaves foreground, ignores when debugger is attached, and emits at most 1 report
 *    per continuous stall.
 * 4) One-shot per versionCode hardware/codec capabilities snapshot + aggregated memory trim counters.
 */
object CrashAndExitMonitor : Application.ActivityLifecycleCallbacks {

    private const val TAG = "WiHubStability"
    private const val PREFS_NAME = "wihub_telemetry_prefs"
    private const val KEY_LAST_EXIT_TS = "last_exit_reason_ts"
    private const val KEY_LAST_HW_CAPS_VC = "last_hw_caps_version_code"

    private const val WATCHDOG_POLL_MS = 1_500L
    private const val ANR_THRESHOLD_MS = 4_000L

    @Volatile
    private var initialized = false

    @Volatile
    private var appContext: Context? = null

    @Volatile
    private var lastActivityName: String = ""

    private val startedActivities = AtomicInteger(0)
    private val foregroundLock = Object()

    // Aggregated memory pressure counters (flushed once when app goes to background)
    private val lowMemoryCount = AtomicInteger(0)
    private val trimBackgroundCount = AtomicInteger(0)
    private val trimUiHiddenCount = AtomicInteger(0)

    // Watchdog state
    private val mainHandler by lazy { Handler(Looper.getMainLooper()) }
    private val tickCounter = AtomicLong(0L)
    private val watchdogRunning = AtomicBoolean(false)

    fun init(application: Application) {
        if (initialized) return
        initialized = true
        val ctx = application.applicationContext
        appContext = ctx

        application.registerActivityLifecycleCallbacks(this)
        installUncaughtExceptionHandler(ctx)

        if (TelemetryReporter.isEnabled()) {
            flushPendingCrashFromDisk(ctx)
            inspectHistoricalExitReasons(ctx)
            scheduleHardwareCapsSnapshotIfNeeded(ctx)
        }
        startAnrWatchdogThread()
    }

    fun clearPending(context: Context? = null) {
        val ctx = context ?: appContext ?: return
        runCatching {
            File(ctx.filesDir, TelemetryBufferStore.PENDING_CRASH_FILE_NAME).delete()
            File(ctx.filesDir, "${TelemetryBufferStore.PENDING_CRASH_FILE_NAME}.tmp").delete()
        }
    }

    fun recordTrimMemory(level: Int) {
        if (!TelemetryReporter.isEnabled()) return
        @Suppress("DEPRECATION")
        when {
            level >= android.content.ComponentCallbacks2.TRIM_MEMORY_BACKGROUND ->
                trimBackgroundCount.incrementAndGet()
            level >= android.content.ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN ->
                trimUiHiddenCount.incrementAndGet()
        }
    }

    fun recordLowMemory() {
        if (!TelemetryReporter.isEnabled()) return
        lowMemoryCount.incrementAndGet()
    }

    // -------------------------------------------------------------------------
    // ActivityLifecycleCallbacks (tracks foreground state + flushes on background)
    // -------------------------------------------------------------------------

    override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {
        lastActivityName = activity.javaClass.simpleName
    }

    override fun onActivityStarted(activity: Activity) {
        lastActivityName = activity.javaClass.simpleName
        val count = startedActivities.incrementAndGet()
        if (count == 1) {
            synchronized(foregroundLock) {
                foregroundLock.notifyAll()
            }
        }
    }

    override fun onActivityResumed(activity: Activity) {
        lastActivityName = activity.javaClass.simpleName
    }

    override fun onActivityPaused(activity: Activity) = Unit

    override fun onActivityStopped(activity: Activity) {
        val remaining = startedActivities.decrementAndGet().coerceAtLeast(0)
        if (remaining == 0) {
            // App transitioned to background: emit aggregated trim summary & flush buffered telemetry
            val lm = lowMemoryCount.getAndSet(0)
            val tb = trimBackgroundCount.getAndSet(0)
            val tu = trimUiHiddenCount.getAndSet(0)
            TelemetryReporter.recordMemoryTrimSummary(lm, tb, tu)
            TelemetryReporter.flushAsync(force = true)
        }
    }

    override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
    override fun onActivityDestroyed(activity: Activity) = Unit

    // -------------------------------------------------------------------------
    // 1. Uncaught Exception Handler (local atomic dump -> sent on next boot)
    // -------------------------------------------------------------------------

    private fun installUncaughtExceptionHandler(ctx: Context) {
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            try {
                if (TelemetryReporter.isEnabled()) {
                    val sw = StringWriter()
                    throwable.printStackTrace(PrintWriter(sw))
                    val stack = sw.toString().take(16 * 1024)
                    val obj = JSONObject().apply {
                        put("kind", "crash")
                        put("exceptionClass", throwable.javaClass.name.take(180))
                        put("message", (throwable.message ?: "").take(500))
                        put("stacktrace", stack)
                        put("activityName", lastActivityName.take(120))
                        put("threadName", thread.name.take(64))
                        put("isLowRam", isLowRamDevice(ctx))
                        put("occurredAtMs", System.currentTimeMillis())
                    }
                    val target = File(ctx.filesDir, TelemetryBufferStore.PENDING_CRASH_FILE_NAME)
                    val tmp = File(ctx.filesDir, "${TelemetryBufferStore.PENDING_CRASH_FILE_NAME}.tmp")
                    tmp.writeText(obj.toString(), Charsets.UTF_8)
                    if (!tmp.renameTo(target)) {
                        target.writeText(obj.toString(), Charsets.UTF_8)
                        tmp.delete()
                    }
                }
            } catch (_: Throwable) {
                // Never throw inside uncaught exception handler
            } finally {
                previous?.uncaughtException(thread, throwable)
            }
        }
    }

    private fun flushPendingCrashFromDisk(ctx: Context) {
        val file = File(ctx.filesDir, TelemetryBufferStore.PENDING_CRASH_FILE_NAME)
        if (!file.exists()) return
        runCatching {
            val raw = file.readText(Charsets.UTF_8)
            file.delete()
            if (raw.isBlank()) return
            val obj = JSONObject(raw)
            TelemetryReporter.recordCrashReport(
                kind = obj.optString("kind", "crash"),
                exceptionClass = obj.optString("exceptionClass", "UnknownException"),
                message = obj.optString("message", ""),
                stacktrace = obj.optString("stacktrace", ""),
                activityName = obj.optString("activityName", ""),
                isLowRam = obj.optBoolean("isLowRam", isLowRamDevice(ctx)),
                occurredAtMs = obj.optLong("occurredAtMs", System.currentTimeMillis())
            )
            TelemetryReporter.flushAsync(force = true)
        }.onFailure { t ->
            runCatching { Log.w(TAG, "Failed reading pending crash: ${t.message}") }
            runCatching { file.delete() }
        }
    }

    // -------------------------------------------------------------------------
    // 2. Android 11+ (API 30+) Historical Process Exit Reasons (ANR & LMK)
    // -------------------------------------------------------------------------

    private fun inspectHistoricalExitReasons(ctx: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return
        runCatching {
            val am = ctx.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager ?: return
            val prefs = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val lastReportedTs = prefs.getLong(KEY_LAST_EXIT_TS, 0L)
            val reasons = am.getHistoricalProcessExitReasons(ctx.packageName, 0, 5)
            var newestTs = lastReportedTs
            val lowRam = isLowRamDevice(ctx)

            for (info in reasons) {
                val ts = info.timestamp
                if (ts <= lastReportedTs) continue
                if (ts > newestTs) newestTs = ts

                when (info.reason) {
                    ApplicationExitInfo.REASON_ANR -> {
                        val trace = runCatching {
                            info.traceInputStream?.bufferedReader()?.use { it.readText().take(12 * 1024) }.orEmpty()
                        }.getOrDefault("")
                        TelemetryReporter.recordCrashReport(
                            kind = "anr",
                            exceptionClass = "ApplicationExitInfo.REASON_ANR",
                            message = (info.description ?: "ANR detected by Android").take(400),
                            stacktrace = trace,
                            activityName = "",
                            isLowRam = lowRam,
                            occurredAtMs = ts
                        )
                    }
                    ApplicationExitInfo.REASON_LOW_MEMORY -> {
                        val rssMb = info.rss / 1024L
                        val pssMb = info.pss / 1024L
                        TelemetryReporter.recordCrashReport(
                            kind = "lmk",
                            exceptionClass = "ApplicationExitInfo.REASON_LOW_MEMORY",
                            message = "LMK kill (importance=${info.importance}, pss=${pssMb}MB, rss=${rssMb}MB) ${info.description.orEmpty()}".take(400),
                            stacktrace = "",
                            activityName = "",
                            isLowRam = lowRam,
                            occurredAtMs = ts
                        )
                    }
                }
            }

            if (newestTs > lastReportedTs) {
                prefs.edit().putLong(KEY_LAST_EXIT_TS, newestTs).apply()
            }
        }.onFailure { t ->
            runCatching { Log.w(TAG, "ExitReasons check failed: ${t.message}") }
        }
    }

    // -------------------------------------------------------------------------
    // 3. Foreground-Only MainThread ANR Watchdog (>4s) — Android 9/10 & 11+
    // -------------------------------------------------------------------------

    private fun startAnrWatchdogThread() {
        if (!watchdogRunning.compareAndSet(false, true)) return
        val t = Thread({
            var stallStartElapsedMs = 0L
            var reportedCurrentStall = false
            var expectedTick = 0L
            var awaitingTick = false

            while (watchdogRunning.get()) {
                try {
                    // Pause completely while app is NOT in foreground (zero CPU / zero false positives)
                    if (startedActivities.get() <= 0) {
                        awaitingTick = false
                        stallStartElapsedMs = 0L
                        reportedCurrentStall = false
                        synchronized(foregroundLock) {
                            while (startedActivities.get() <= 0 && watchdogRunning.get()) {
                                foregroundLock.wait()
                            }
                        }
                        continue
                    }

                    // Ignore whenever debugger is attached or diagnostics are disabled
                    if (Debug.isDebuggerConnected() || !TelemetryReporter.isEnabled()) {
                        awaitingTick = false
                        stallStartElapsedMs = 0L
                        reportedCurrentStall = false
                        Thread.sleep(WATCHDOG_POLL_MS)
                        continue
                    }

                    if (!awaitingTick) {
                        expectedTick = tickCounter.get() + 1L
                        val targetTick = expectedTick
                        awaitingTick = true
                        stallStartElapsedMs = SystemClock.uptimeMillis()
                        mainHandler.post { tickCounter.set(targetTick) }
                    }

                    Thread.sleep(WATCHDOG_POLL_MS)

                    // Re-check foreground & debugger right after sleeping
                    if (startedActivities.get() <= 0 || Debug.isDebuggerConnected()) {
                        awaitingTick = false
                        stallStartElapsedMs = 0L
                        reportedCurrentStall = false
                        continue
                    }

                    if (tickCounter.get() >= expectedTick) {
                        // MainThread responded normally: reset stall state
                        awaitingTick = false
                        stallStartElapsedMs = 0L
                        reportedCurrentStall = false
                    } else {
                        val blockedMs = SystemClock.uptimeMillis() - stallStartElapsedMs
                        if (blockedMs >= ANR_THRESHOLD_MS && !reportedCurrentStall) {
                            reportedCurrentStall = true
                            val mainThread = Looper.getMainLooper().thread
                            val stack = mainThread.stackTrace.joinToString("\n") { "\tat $it" }
                            val ctx = appContext
                            TelemetryReporter.recordCrashReport(
                                kind = "anr",
                                exceptionClass = "MainThreadWatchdogANR",
                                message = "MainThread blocked for ${blockedMs}ms in $lastActivityName",
                                stacktrace = "MainThreadWatchdogANR (${blockedMs}ms):\n$stack",
                                activityName = lastActivityName,
                                isLowRam = ctx?.let { isLowRamDevice(it) } ?: false
                            )
                        }
                    }
                } catch (_: InterruptedException) {
                    break
                } catch (_: Throwable) {
                    // Keep watchdog resilient
                }
            }
        }, "wihub-anr-watchdog")
        t.isDaemon = true
        t.priority = Thread.MIN_PRIORITY
        t.start()
    }

    // -------------------------------------------------------------------------
    // 4. One-Shot Hardware & Codec Capabilities Snapshot per versionCode
    // -------------------------------------------------------------------------

    @Suppress("DEPRECATION")
    private fun scheduleHardwareCapsSnapshotIfNeeded(ctx: Context) {
        runCatching {
            val pi = ctx.packageManager.getPackageInfo(ctx.packageName, 0)
            val versionCode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                pi.longVersionCode.toInt()
            } else {
                pi.versionCode
            }
            val prefs = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            if (prefs.getInt(KEY_LAST_HW_CAPS_VC, -1) == versionCode) return

            val am = ctx.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
            val memInfo = ActivityManager.MemoryInfo().also { am?.getMemoryInfo(it) }
            val totalRamMb = (memInfo.totalMem / (1024L * 1024L)).toInt().coerceAtLeast(0)
            val caps = DeviceCodecCapabilities.inspect(ctx)

            val hwJson = JSONObject().apply {
                if (totalRamMb > 0) put("deviceRamMb", totalRamMb)
                put("isLowRam", caps.isLowRam)
                put("androidApi", Build.VERSION.SDK_INT)
                put("supports4k", caps.supports4kVideo)
                put("diagnosticsEnabled", TelemetryReporter.isEnabled())
                put(
                    "codecCaps",
                    JSONObject().apply {
                        put("maxVideoWidth", caps.maxVideoWidth)
                        put("maxVideoHeight", caps.maxVideoHeight)
                        put("supportsHevc4k", caps.supportsHevc4k)
                        put("supportsHevcMain10_4k", caps.supportsHevcMain10_4k)
                        put("supportsAvc4k", caps.supportsAvc4k)
                        put("supportsDts", caps.supportsDtsAudio)
                        put("supportsTrueHd", caps.supportsTrueHdAudio)
                        put("supportsAc3", caps.supportsAc3Audio)
                        put("supportsEac3", caps.supportsEac3Audio)
                    }
                )
            }
            TelemetryReporter.attachHardwareCapsForNextFlush(hwJson)
            prefs.edit().putInt(KEY_LAST_HW_CAPS_VC, versionCode).apply()
        }.onFailure { t ->
            runCatching { Log.w(TAG, "Hardware caps snapshot skipped: ${t.message}") }
        }
    }

    private fun isLowRamDevice(ctx: Context): Boolean {
        val am = ctx.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        val memInfo = ActivityManager.MemoryInfo().also { am?.getMemoryInfo(it) }
        return (am?.isLowRamDevice == true) || (memInfo.totalMem in 1L..(1_400L * 1024L * 1024L))
    }
}
