package com.ideagram.autoreact.service

import android.app.*
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import com.ideagram.autoreact.MainActivity
import com.ideagram.autoreact.engine.RenderEngine
import com.ideagram.autoreact.model.RenderJobRequest
import com.ideagram.autoreact.model.RenderProgressState
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

class RenderForegroundService : Service() {

    companion object {
        private const val CHANNEL_ID = "autoreact_render_channel"
        private const val NOTIF_ID = 4101
        const val ACTION_START = "com.ideagram.autoreact.ACTION_START_RENDER"
        const val ACTION_CANCEL = "com.ideagram.autoreact.ACTION_CANCEL_RENDER"

        @Volatile
        var pendingJob: RenderJobRequest? = null

        @Volatile
        private var fallbackEngine: RenderEngine? = null
        private val fallbackScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

        private val _progress = MutableStateFlow(RenderProgressState())
        val progress: StateFlow<RenderProgressState> = _progress.asStateFlow()

        fun startRender(context: Context, job: RenderJobRequest) {
            pendingJob = job
            val appCtx = context.applicationContext
            val intent = Intent(appCtx, RenderForegroundService::class.java).apply {
                action = ACTION_START
            }
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    appCtx.startForegroundService(intent)
                } else {
                    appCtx.startService(intent)
                }
            } catch (t: Throwable) {
                // OEM Android 12+ fallback: run directly in background coroutine instead of crashing!
                pendingJob = null
                runFallbackInProcess(appCtx, job, "سرویس پس‌زمینه محدود شد (${t.javaClass.simpleName}) — اجرا در حالت مستقیم")
            }
        }

        fun cancelRender(context: Context) {
            fallbackEngine?.cancel()
            try {
                val intent = Intent(context.applicationContext, RenderForegroundService::class.java).apply {
                    action = ACTION_CANCEL
                }
                context.applicationContext.startService(intent)
            } catch (_: Throwable) {}
        }

        private fun appendLogShared(line: String) {
            _progress.update { st -> st.copy(logs = (st.logs + line).takeLast(150)) }
        }

        private fun runFallbackInProcess(appCtx: Context, job: RenderJobRequest, reason: String) {
            _progress.value = RenderProgressState(
                isRunning = true,
                progressPct = 0,
                statusText = "در حال شروع موتور FFmpeg...",
                logs = listOf("⚠️ $reason", "🚀 شروع صف رندر (${job.targets.size} خروجی)")
            )
            val engine = RenderEngine(
                context = appCtx,
                onProgress = { pct, status, detail, segIdx, segTotal ->
                    _progress.update {
                        it.copy(
                            isRunning = true,
                            progressPct = pct,
                            statusText = status,
                            detailText = detail,
                            currentSegment = segIdx,
                            totalSegments = segTotal
                        )
                    }
                },
                onLog = { appendLogShared(it) }
            )
            fallbackEngine = engine
            fallbackScope.launch {
                executeJobSafe(engine, job, onNotify = { _, _ -> })
                fallbackEngine = null
            }
        }

        internal fun executeJobSafe(
            engine: RenderEngine,
            job: RenderJobRequest,
            onNotify: (String, Int) -> Unit
        ) {
            try {
                var lastUri = _progress.value.lastOutputUri
                var lastName = _progress.value.lastOutputName
                var lastSize = 0.0

                for ((ti, target) in job.targets.withIndex()) {
                    if (job.targets.size > 1) {
                        appendLogShared("=== خروجی ${ti + 1} از ${job.targets.size}: ${target.title} ===")
                    }
                    val (uri, sizeMb) = engine.renderTarget(
                        target = target,
                        guestUri = job.guestUri,
                        talkUriOrPath = job.talkUriOrPath,
                        listenUriOrPath = job.listenUriOrPath,
                        settings = job.settings,
                        maxTestSec = job.maxTestSec
                    )
                    lastUri = uri
                    lastName = if (job.maxTestSec != null) {
                        target.outputFilename.replace(Regex("\\.mp4$", RegexOption.IGNORE_CASE), "_TEST12S.mp4")
                    } else target.outputFilename
                    lastSize = sizeMb
                }

                _progress.update {
                    it.copy(
                        isRunning = false,
                        progressPct = 100,
                        statusText = "✅ رندر کامل شد و در گالری ذخیره شد!",
                        lastOutputUri = lastUri,
                        lastOutputName = lastName,
                        lastOutputSizeMb = lastSize,
                        errorMessage = null
                    )
                }
                onNotify("✅ رندر کامل شد: ${lastName ?: "MP4"}", 100)
            } catch (t: Throwable) {
                val causeTxt = t.cause?.let { " | Cause: ${it.javaClass.simpleName}: ${it.message}" } ?: ""
                val msg = "${t.javaClass.simpleName}: ${t.message ?: "خطای ناشناخته در رندر"}$causeTxt"
                appendLogShared("❌ $msg")
                _progress.update {
                    it.copy(
                        isRunning = false,
                        statusText = "❌ رندر متوقف شد",
                        errorMessage = msg
                    )
                }
            }
        }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var activeEngine: RenderEngine? = null
    private var wakeLock: PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        runCatching { createChannel() }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        try {
            when (intent?.action) {
                ACTION_CANCEL -> {
                    activeEngine?.cancel()
                    appendLogShared("⛔ درخواست لغو رندر ثبت شد...")
                    return START_NOT_STICKY
                }
                ACTION_START -> {
                    val job = pendingJob ?: return START_NOT_STICKY
                    pendingJob = null
                    try {
                        val notif = buildNotification("در حال آماده‌سازی رندر...", 0)
                        val fgsType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                            ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
                        } else 0
                        ServiceCompat.startForeground(this, NOTIF_ID, notif, fgsType)
                    } catch (t: Throwable) {
                        appendLogShared("⚠️ نوتیفیکیشن پس‌زمینه: ${t.message}")
                    }
                    runCatching { acquireWakeLock() }
                    runRenderJob(job)
                }
            }
        } catch (t: Throwable) {
            val msg = "ServiceError (${t.javaClass.simpleName}): ${t.message}"
            appendLogShared("❌ $msg")
            _progress.update { it.copy(isRunning = false, statusText = "❌ خطای سرویس", errorMessage = msg) }
            stopSelf()
        }
        return START_NOT_STICKY
    }

    private fun runRenderJob(job: RenderJobRequest) {
        _progress.value = RenderProgressState(
            isRunning = true,
            progressPct = 0,
            statusText = "در حال شروع موتور FFmpeg...",
            logs = listOf("🚀 شروع صف رندر (${job.targets.size} خروجی)")
        )

        val engine = RenderEngine(
            context = applicationContext,
            onProgress = { pct, status, detail, segIdx, segTotal ->
                _progress.update {
                    it.copy(
                        isRunning = true,
                        progressPct = pct,
                        statusText = status,
                        detailText = detail,
                        currentSegment = segIdx,
                        totalSegments = segTotal
                    )
                }
                runCatching { updateNotification(status, pct) }
            },
            onLog = { msg -> appendLogShared(msg) }
        )
        activeEngine = engine

        scope.launch {
            try {
                executeJobSafe(engine, job, onNotify = { txt, pct -> runCatching { updateNotification(txt, pct) } })
            } finally {
                releaseWakeLock()
                runCatching { stopForeground(STOP_FOREGROUND_DETACH) }
                stopSelf()
            }
        }
    }

    private fun acquireWakeLock() {
        val pm = getSystemService(POWER_SERVICE) as PowerManager
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "AutoReact::RenderWakeLock").apply {
            acquire(3 * 60 * 60 * 1000L)
        }
    }

    private fun releaseWakeLock() {
        runCatching { if (wakeLock?.isHeld == true) wakeLock?.release() }
        wakeLock = null
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val ch = NotificationChannel(
                CHANNEL_ID,
                "AutoReact Video Render",
                NotificationManager.IMPORTANCE_LOW
            )
            getSystemService(NotificationManager::class.java).createNotificationChannel(ch)
        }
    }

    private fun buildNotification(text: String, pct: Int): Notification {
        val openIntent = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val cancelIntent = PendingIntent.getService(
            this, 1, Intent(this, RenderForegroundService::class.java).apply { action = ACTION_CANCEL },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setContentTitle("AutoReact Studio • رندر MP4")
            .setContentText(text)
            .setProgress(100, pct, pct == 0)
            .setOngoing(pct < 100)
            .setContentIntent(openIntent)
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, "لغو", cancelIntent)
            .build()
    }

    private fun updateNotification(text: String, pct: Int) {
        val nm = getSystemService(NotificationManager::class.java)
        nm.notify(NOTIF_ID, buildNotification(text, pct))
    }

    override fun onDestroy() {
        scope.cancel()
        releaseWakeLock()
        super.onDestroy()
    }
}
