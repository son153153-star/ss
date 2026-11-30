package com.hanmadi.livesubtitle

import android.app.*
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.media.*
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.view.*
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.app.NotificationCompat

class SubtitleOverlayService : Service() {

    private var windowManager: WindowManager? = null
    private var overlayView: View? = null
    private var tvOrig: TextView? = null
    private var tvKo: TextView? = null
    private var mediaProjection: MediaProjection? = null
    private var audioRecord: AudioRecord? = null
    private var captureThread: Thread? = null
    private var pipeline: GeminiLivePipeline? = null
    private val mainHandler = Handler(Looper.getMainLooper())

    @Volatile
    private var capturing = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }

        val resultCodeCheck = intent?.getIntExtra("resultCode", Activity.RESULT_CANCELED) ?: Activity.RESULT_CANCELED
        startForegroundWithNotification(useMediaProjection = (resultCodeCheck == Activity.RESULT_OK))
        val apiKey = intent?.getStringExtra("apiKey").orEmpty()
        val langCode = intent?.getStringExtra("langCode") ?: "en-US"
        val langName = intent?.getStringExtra("langName") ?: "영어"
        val model = intent?.getStringExtra("model") ?: "gemini-3.8-flash"
        val systemPrompt = intent?.getStringExtra("systemPrompt").orEmpty()
        val fontSize = intent?.getFloatExtra("fontSize", 20f) ?: 20f
        val showOrig = intent?.getBooleanExtra("showOrig", true) ?: true
        val resultCode = intent?.getIntExtra("resultCode", Activity.RESULT_CANCELED) ?: Activity.RESULT_CANCELED
        val resultData: Intent? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent?.getParcelableExtra("resultData", Intent::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent?.getParcelableExtra("resultData")
        }

        createDraggableOverlay(fontSize, showOrig)

        pipeline = GeminiLivePipeline(
            apiKey = apiKey,
            sourceLangCode = langCode,
            sourceLangName = langName,
            translationModel = model,
            systemPrompt = systemPrompt,
            onSubtitleUpdate = { orig, ko, _ ->
                mainHandler.post {
                    if (showOrig) tvOrig?.text = orig
                    if (!ko.isNullOrBlank()) tvKo?.text = ko
                }
            },
            onStatusChange = { status ->
                mainHandler.post {
                    if (tvKo?.text.isNullOrBlank()) tvKo?.text = status
                }
            }
        ).also { it.start() }

        startAudioStream(resultCode, resultData)
        return START_NOT_STICKY
    }

    private fun createDraggableOverlay(fontSizeSp: Float, showOrig: Boolean) {
        if (overlayView != null) return
        windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager

        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(36, 24, 36, 28)
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = 36f
                setColor(Color.argb(205, 10, 14, 26))
                setStroke(2, Color.argb(110, 52, 211, 153))
            }
        }

        val headerRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        val badge = TextView(this).apply {
            text = "한마디 구어체 자막 (드래그하여 위치 이동)"
            textSize = 11f
            setTextColor(Color.rgb(52, 211, 153))
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }

        val closeBtn = TextView(this).apply {
            text = " ✕ 닫기 "
            textSize = 12f
            setTextColor(Color.rgb(248, 113, 113))
            setOnClickListener { stopSelf() }
        }

        headerRow.addView(badge)
        headerRow.addView(closeBtn)
        container.addView(headerRow)

        tvOrig = TextView(this).apply {
            text = "음성 대기 중..."
            textSize = 13f
            setTextColor(Color.rgb(103, 232, 249))
            visibility = if (showOrig) View.VISIBLE else View.GONE
            setPadding(0, 8, 0, 4)
        }
        container.addView(tvOrig)

        tvKo = TextView(this).apply {
            text = "영상을 재생하면 한국어 구어체 자막이 표시됩니다."
            textSize = fontSizeSp
            setTextColor(Color.WHITE)
            setShadowLayer(6f, 0f, 2f, Color.BLACK)
        }
        container.addView(tvKo)

        val params = WindowManager.LayoutParams(
            (resources.displayMetrics.widthPixels * 0.92).toInt(),
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            y = 140
        }

        container.setOnTouchListener(object : View.OnTouchListener {
            private var initialX = 0
            private var initialY = 0
            private var touchX = 0f
            private var touchY = 0f

            override fun onTouch(v: View, event: MotionEvent): Boolean {
                when (event.action) {
                    MotionEvent.ACTION_DOWN -> {
                        initialX = params.x
                        initialY = params.y
                        touchX = event.rawX
                        touchY = event.rawY
                        return true
                    }
                    MotionEvent.ACTION_MOVE -> {
                        params.x = initialX + (event.rawX - touchX).toInt()
                        params.y = initialY - (event.rawY - touchY).toInt()
                        windowManager?.updateViewLayout(container, params)
                        return true
                    }
                }
                return false
            }
        })

        overlayView = container
        windowManager?.addView(container, params)
    }

    private fun startAudioStream(resultCode: Int, resultData: Intent?) {
        val sampleRate = 16000
        val minBuf = AudioRecord.getMinBufferSize(
            sampleRate,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        ).coerceAtLeast(3200)

        val audioFormat = AudioFormat.Builder()
            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
            .setSampleRate(sampleRate)
            .setChannelMask(AudioFormat.CHANNEL_IN_MONO)
            .build()

        audioRecord = try {
            if (resultCode == Activity.RESULT_OK && resultData != null) {
                val mpm = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
                mediaProjection = mpm.getMediaProjection(resultCode, resultData)
                val captureConfig = AudioPlaybackCaptureConfiguration.Builder(mediaProjection!!)
                    .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
                    .addMatchingUsage(AudioAttributes.USAGE_GAME)
                    .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN)
                    .build()
                AudioRecord.Builder()
                    .setAudioFormat(audioFormat)
                    .setBufferSizeInBytes(minBuf * 2)
                    .setAudioPlaybackCaptureConfig(captureConfig)
                    .build()
            } else {
                AudioRecord(
                    MediaRecorder.AudioSource.MIC,
                    sampleRate,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT,
                    minBuf * 2
                )
            }
        } catch (_: SecurityException) {
            null
        }

        if (audioRecord?.state != AudioRecord.STATE_INITIALIZED) {
            mainHandler.post { tvKo?.text = "오디오 권한을 확인해 주세요." }
            return
        }

        capturing = true
        audioRecord?.startRecording()
        captureThread = Thread {
            val chunk = ByteArray(3200)
            while (capturing) {
                val read = audioRecord?.read(chunk, 0, chunk.size) ?: 0
                if (read > 0) {
                    pipeline?.sendPcm16kChunk(chunk, read)
                }
            }
        }.apply { start() }
    }

    private fun startForegroundWithNotification(useMediaProjection: Boolean) {
        val channelId = "hanmadi_live_sub_channel"
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val channel = NotificationChannel(
            channelId,
            "한마디 실시간 자막 서비스",
            NotificationManager.IMPORTANCE_LOW
        )
        nm.createNotificationChannel(channel)

        val stopIntent = Intent(this, SubtitleOverlayService::class.java).apply { action = ACTION_STOP }
        val stopPending = PendingIntent.getService(
            this, 1, stopIntent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val notif = NotificationCompat.Builder(this, channelId)
            .setContentTitle("한마디 실시간 구어체 자막 실행 중")
            .setContentText("다른 앱 화면 위에서 실시간 한국어 자막이 작동하고 있습니다.")
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, "자막 종료", stopPending)
            .setOngoing(true)
            .build()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val fgType = if (useMediaProjection) {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
            } else {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
            }
            startForeground(1001, notif, fgType)
        } else {
            startForeground(1001, notif)
        }
    }

    override fun onDestroy() {
        capturing = false
        try { captureThread?.join(400) } catch (_: Exception) {}
        try { audioRecord?.stop(); audioRecord?.release() } catch (_: Exception) {}
        audioRecord = null
        mediaProjection?.stop()
        mediaProjection = null
        pipeline?.stop()
        pipeline = null
        overlayView?.let { windowManager?.removeView(it) }
        overlayView = null
        super.onDestroy()
    }

    companion object {
        const val ACTION_STOP = "com.hanmadi.livesubtitle.STOP"
    }
}
