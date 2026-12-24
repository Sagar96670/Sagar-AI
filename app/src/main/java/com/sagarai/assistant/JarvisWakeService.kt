package com.sagarai.assistant

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.graphics.PixelFormat
import android.graphics.Color
import android.view.Gravity
import android.view.WindowManager
import android.widget.TextView
import android.speech.tts.TextToSpeech
import java.util.Locale
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat

/** Foreground wake-word listener with bounded, error-aware recognizer cooldowns. */
class JarvisWakeService : Service() {
    private val handler = Handler(Looper.getMainLooper())
    private var recognizer: SpeechRecognizer? = null
    private var listeningEnabled = true
    private var waitingForCommand = false
    private var awaitingCommand = false
    private var wakeWord = "jarvis"
    private var overlayView: TextView? = null
    private var overlayManager: WindowManager? = null
    private var overlayTts: TextToSpeech? = null
    private var recognitionActive = false
    private var retryCount = 0
    private val restartRunnable = Runnable { startWakeListening() }

    override fun onCreate() {
        super.onCreate()
        listeningEnabled = !getSharedPreferences(PREFS, MODE_PRIVATE).getBoolean(KEY_PAUSED, false)
        wakeWord = getSharedPreferences(PREFS, MODE_PRIVATE).getString(KEY_WAKE_WORD, "jarvis") ?: "jarvis"
        overlayTts = TextToSpeech(this) { status -> if (status == TextToSpeech.SUCCESS) overlayTts?.language = Locale.forLanguageTag("hi-IN") }
        if (ContextCompat.checkSelfPermission(this, android.Manifest.permission.RECORD_AUDIO) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            stopSelf()
            return
        }
        createNotificationChannel()
        startInForeground()
        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            listeningEnabled = false
            updateNotification()
            return
        }
        recognizer = SpeechRecognizer.createSpeechRecognizer(this).apply {
            setRecognitionListener(object : RecognitionListener {
                override fun onReadyForSpeech(params: Bundle?) { recognitionActive = true }
                override fun onBeginningOfSpeech() = Unit
                override fun onRmsChanged(rmsdB: Float) = Unit
                override fun onBufferReceived(buffer: ByteArray?) = Unit
                override fun onEndOfSpeech() = Unit
                override fun onError(error: Int) {
                    recognitionActive = false
                    scheduleAfterError(error)
                }
                override fun onResults(results: Bundle?) {
                    recognitionActive = false
                    retryCount = 0
                    val phrase = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                        ?.firstOrNull().orEmpty()
                    if (awaitingCommand) onCommandCaptured(phrase)
                    else if (containsWakeWord(phrase)) onWakeWordDetected()
                    else scheduleListening(NORMAL_COOLDOWN_MS)
                }
                override fun onPartialResults(partialResults: Bundle?) = Unit
                override fun onEvent(eventType: Int, params: Bundle?) = Unit
            })
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_PAUSE -> setListeningEnabled(false)
            ACTION_RESUME -> setListeningEnabled(true)
            ACTION_ACTIVE_SESSION -> { waitingForCommand = true; awaitingCommand = false; stopRecognition(); updateNotification() }
            ACTION_SLEEP_SESSION -> { waitingForCommand = false; awaitingCommand = false; hideWakeOverlay(); if (listeningEnabled) scheduleListening(START_COOLDOWN_MS); updateNotification() }
            ACTION_REFRESH_WAKE_WORD -> { wakeWord = getSharedPreferences(PREFS, MODE_PRIVATE).getString(KEY_WAKE_WORD, "jarvis") ?: "jarvis"; waitingForCommand = false; awaitingCommand = false; stopRecognition(); scheduleListening(START_COOLDOWN_MS); updateNotification() }
            ACTION_TOGGLE -> setListeningEnabled(!listeningEnabled)
            else -> if (listeningEnabled && recognizer != null) scheduleListening(START_COOLDOWN_MS)
        }
        return START_STICKY
    }

    private fun setListeningEnabled(enabled: Boolean) {
        listeningEnabled = enabled
        getSharedPreferences(PREFS, MODE_PRIVATE).edit().putBoolean(KEY_PAUSED, !enabled).apply()
        waitingForCommand = false
        retryCount = 0
        handler.removeCallbacks(restartRunnable)
        if (enabled) scheduleListening(START_COOLDOWN_MS) else stopRecognition()
        updateNotification()
    }

    private fun startInForeground() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIFICATION_ID, buildNotification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
        } else startForeground(NOTIFICATION_ID, buildNotification())
    }

    private fun buildNotification(): Notification {
        val openApp = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
            putExtra(EXTRA_WAKE_WORD, true)
        }
        val contentPending = PendingIntent.getActivity(
            this, 71, openApp, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val togglePending = PendingIntent.getService(
            this, 72, Intent(this, JarvisWakeService::class.java).setAction(ACTION_TOGGLE),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle("Sagar-AI · $wakeWord")
            .setContentText(when { !listeningEnabled -> "Sleeping · listener paused."; waitingForCommand -> "Active session · assistant listening."; else -> "Sleeping · say $wakeWord." })
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setContentIntent(contentPending)
            .addAction(
                if (listeningEnabled) android.R.drawable.ic_media_pause else android.R.drawable.ic_media_play,
                if (listeningEnabled) "Pause Listening" else "Resume Listening",
                togglePending
            )
            .build()
    }

    private fun updateNotification() {
        getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, buildNotification())
    }

    private fun startWakeListening() {
        if (!listeningEnabled || waitingForCommand || recognitionActive || recognizer == null ||
            ContextCompat.checkSelfPermission(this, android.Manifest.permission.RECORD_AUDIO) != android.content.pm.PackageManager.PERMISSION_GRANTED
        ) return
        val speechIntent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, "hi-IN")
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, "hi-IN")
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, false)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 3)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 1200L)
        }
        try {
            recognitionActive = true
            recognizer?.startListening(speechIntent)
        } catch (_: SecurityException) {
            recognitionActive = false
            setListeningEnabled(false)
        } catch (_: RuntimeException) {
            recognitionActive = false
            scheduleAfterError(SpeechRecognizer.ERROR_RECOGNIZER_BUSY)
        }
    }

    private fun scheduleAfterError(error: Int) {
        if (!listeningEnabled || waitingForCommand) return
        retryCount++
        if (retryCount > MAX_CONSECUTIVE_RETRIES) {
            retryCount = 0
            scheduleListening(LONG_COOLDOWN_MS)
            return
        }
        // Android's public SDK names error code 8 ERROR_RECOGNIZER_BUSY (often called ERROR_BUSY).
        val delay = when (error) {
            SpeechRecognizer.ERROR_NO_MATCH -> NO_MATCH_COOLDOWN_MS
            SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> SILENCE_COOLDOWN_MS
            SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> BUSY_COOLDOWN_MS
            SpeechRecognizer.ERROR_CLIENT -> CLIENT_COOLDOWN_MS
            else -> ERROR_COOLDOWN_MS
        }
        scheduleListening(delay)
    }

    private fun scheduleListening(delayMs: Long) {
        if (!listeningEnabled || waitingForCommand) return
        handler.removeCallbacks(restartRunnable)
        handler.postDelayed(restartRunnable, delayMs)
    }

    private fun stopRecognition() {
        handler.removeCallbacks(restartRunnable)
        val wasActive = recognitionActive
        recognitionActive = false
        if (wasActive) try { recognizer?.cancel() } catch (_: RuntimeException) { }
    }

    private fun onWakeWordDetected() {
        stopRecognition()
        waitingForCommand = true
        showWakeOverlay()
        overlayTts?.speak("Haan Sagar, main kya madad karun?", TextToSpeech.QUEUE_FLUSH, null, "wake-greeting")
        updateNotification()
        handler.postDelayed({
            waitingForCommand = false
            awaitingCommand = true
            scheduleListening(300L)
        }, 2200L)
    }

    private fun onCommandCaptured(command: String) {
        awaitingCommand = false
        waitingForCommand = true
        hideWakeOverlay()
        val launch = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
            putExtra(EXTRA_WAKE_WORD, true)
            putExtra(EXTRA_WAKE_TRANSCRIPT, command)
        }
        try { startActivity(launch) } catch (_: Exception) {
            waitingForCommand = false
            scheduleListening(LONG_COOLDOWN_MS)
        }
        updateNotification()
    }

    private fun showWakeOverlay() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M || !android.provider.Settings.canDrawOverlays(this)) {
            updateNotification()
            return
        }
        try {
            val manager = getSystemService(WINDOW_SERVICE) as WindowManager
            overlayManager = manager
            val banner = TextView(this).apply {
                text = "Haan Sagar, main kya madad karun?"
                setTextColor(Color.WHITE)
                textSize = 16f
                setPadding(28, 22, 28, 22)
                setBackgroundColor(Color.rgb(16, 42, 67))
                gravity = Gravity.CENTER
                elevation = 12f
            }
            val params = WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.WRAP_CONTENT,
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY else WindowManager.LayoutParams.TYPE_SYSTEM_ALERT,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
                PixelFormat.TRANSLUCENT
            ).apply { gravity = Gravity.TOP; y = 24 }
            manager.addView(banner, params)
            overlayView = banner
            handler.postDelayed({ hideWakeOverlay() }, 6500L)
        } catch (_: Exception) { hideWakeOverlay() }
    }

    private fun hideWakeOverlay() {
        val view = overlayView ?: return
        try { overlayManager?.removeView(view) } catch (_: Exception) { }
        overlayView = null
    }

    private fun containsWakeWord(phrase: String): Boolean {
        val saved = getSharedPreferences(PREFS, MODE_PRIVATE).getString(KEY_WAKE_WORD, "jarvis") ?: "jarvis"
        wakeWord = saved
        return Regex("(?i)(^|[^\\p{L}\\p{N}])" + Regex.escape(saved) + "([^\\p{L}\\p{N}]|$)").containsMatchIn(phrase) ||
            (saved == "jarvis" && Regex("(?i)जार्विस|जारविस").containsMatchIn(phrase))
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(CHANNEL_ID, "Custom wake word", NotificationManager.IMPORTANCE_LOW)
            getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        }
    }

    override fun onDestroy() {
        listeningEnabled = false
        stopRecognition()
        handler.removeCallbacksAndMessages(null)
        recognizer?.destroy()
        recognizer = null
        hideWakeOverlay()
        overlayTts?.stop()
        overlayTts?.shutdown()
        overlayTts = null
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        const val ACTION_RESUME = "com.sagarai.assistant.action.RESUME_WAKE"
        const val ACTION_PAUSE = "com.sagarai.assistant.action.PAUSE_WAKE"
        const val ACTION_TOGGLE = "com.sagarai.assistant.action.TOGGLE_WAKE"
        const val ACTION_ACTIVE_SESSION = "com.sagarai.assistant.action.ACTIVE_SESSION"
        const val ACTION_SLEEP_SESSION = "com.sagarai.assistant.action.SLEEP_SESSION"
        const val ACTION_REFRESH_WAKE_WORD = "com.sagarai.assistant.action.REFRESH_WAKE_WORD"
        const val EXTRA_WAKE_WORD = "jarvis_wake_word_detected"
        const val EXTRA_WAKE_TRANSCRIPT = "jarvis_wake_transcript"
        const val KEY_WAKE_WORD = "wake_word"
        private const val PREFS = "sagar_ai_local_state"
        private const val KEY_PAUSED = "jarvis_listener_paused"
        private const val CHANNEL_ID = "sagar_ai_jarvis_wake"
        private const val NOTIFICATION_ID = 7101
        private const val START_COOLDOWN_MS = 900L
        private const val NORMAL_COOLDOWN_MS = 1800L
        private const val NO_MATCH_COOLDOWN_MS = 3500L
        private const val SILENCE_COOLDOWN_MS = 4000L
        private const val BUSY_COOLDOWN_MS = 5000L
        private const val CLIENT_COOLDOWN_MS = 6000L
        private const val ERROR_COOLDOWN_MS = 5000L
        private const val LONG_COOLDOWN_MS = 30000L
        private const val MAX_CONSECUTIVE_RETRIES = 5
    }
}
