package com.ideagram.autoreact.service

import android.app.*
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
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

        private val _progress = MutableStateFlow(RenderProgressState())
        val progress: StateFlow<RenderProgressState> = _progress.asStateFlow()

        fun startRender(context: Context, job: RenderJobRequest) {
            pendingJob = job
            val intent = Intent(context, RenderForegroundService::class.java).apply {
                action = ACTION_START
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }

        fun cancelRender(context: Context) {
            val intent = Intent(context, RenderForegroundService::class.java).apply {
                action = ACTION_CANCEL
            }
            context.startService(intent)
        }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var activeEngine: RenderEngine? = null
    private var wakeLock: PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        createChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_CANCEL -> {
                activeEngine?.cancel()
                appendLog("⛔ درخواست لغو رندر ثبت شد...")
                return START_NOT_STICKY
            }
            ACTION_START -> {
                val job = pendingJob ?: return START_NOT_STICKY
                pendingJob = null
                startForeground(NOTIF_ID, buildNotification("در حال آماده‌سازی رندر...", 0))
                acquireWakeLock()
                runRenderJob(job)
            }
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
                updateNotification(status, pct)
            },
            onLog = { msg -> appendLog(msg) }
        )
        activeEngine = engine

        scope.launch {
            try {
                var lastUri = _progress.value.lastOutputUri
                var lastName = _progress.value.lastOutputName
                var lastSize = 0.0

                for ((ti, target) in job.targets.withIndex()) {
                    if (job.targets.size > 1) {
                        appendLog("=== خروجی ${ti + 1} از ${job.targets.size}: ${target.title} ===")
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
                updateNotification("✅ رندر کامل شد: ${lastName ?: "MP4"}", 100)
            } catch (e: Exception) {
                val msg = e.message ?: "خطای ناشناخته در رندر"
                appendLog("❌ $msg")
                _progress.update {
                    it.copy(
                        isRunning = false,
                        statusText = "❌ رندر متوقف شد",
                        errorMessage = msg
                    )
                }
            } finally {
                releaseWakeLock()
                stopForeground(STOP_FOREGROUND_DETACH)
                stopSelf()
            }
        }
    }

    private fun appendLog(line: String) {
        _progress.update { state ->
            state.copy(logs = (state.logs + line).takeLast(120))
        }
    }

    private fun acquireWakeLock() {
        val pm = getSystemService(POWER_SERVICE) as PowerManager
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "AutoReact::RenderWakeLock").apply {
            acquire(3 * 60 * 60 * 1000L) // up to 3 hours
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
