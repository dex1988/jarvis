package com.jarvis.auto.voice

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import androidx.annotation.RequiresApi
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.jarvis.auto.R
import java.util.Locale

class WakeWordService : Service() {
    private val handler = Handler(Looper.getMainLooper())
    private var recognizer: SpeechRecognizer? = null
    private var stopping = false
    private var updateStatusOnDestroy = true
    private var recognitionLanguage = Locale.getDefault().toLanguageTag()

    override fun onCreate() {
        super.onCreate()
        activeService = this
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL_ID, "JARVIS wake word", NotificationManager.IMPORTANCE_LOW),
        )
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopListening()
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return START_NOT_STICKY
        }
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) {
            updateStatusOnDestroy = false
            WakeWordStatus.update("Unavailable: on-device recognition requires Android 12+")
            stopSelf()
            return START_NOT_STICKY
        }
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            updateStatusOnDestroy = false
            WakeWordStatus.update("Unavailable: microphone permission is not granted")
            stopSelf()
            return START_NOT_STICKY
        }
        if (!SpeechRecognizer.isOnDeviceRecognitionAvailable(this)) {
            updateStatusOnDestroy = false
            WakeWordStatus.update("Unavailable: no on-device speech recognizer is installed")
            stopSelf()
            return START_NOT_STICKY
        }
        stopping = false
        updateStatusOnDestroy = true
        recognitionLanguage = intent?.getStringExtra(EXTRA_LANGUAGE)?.ifBlank { null }
            ?: Locale.getDefault().toLanguageTag()
        try {
            startForeground(NOTIFICATION_ID, buildNotification())
            WakeWordStatus.update("Listening on-device for “Hey JARVIS”")
            listen()
        } catch (error: SecurityException) {
            updateStatusOnDestroy = false
            WakeWordStatus.update("Unavailable: Android denied microphone foreground service")
            stopSelf()
        }
        return START_NOT_STICKY
    }

    @RequiresApi(Build.VERSION_CODES.S)
    private fun listen() {
        if (stopping) return
        recognizer?.destroy()
        recognizer = SpeechRecognizer.createOnDeviceSpeechRecognizer(this).apply {
            setRecognitionListener(object : RecognitionListener {
                override fun onReadyForSpeech(params: Bundle?) = Unit
                override fun onBeginningOfSpeech() = Unit
                override fun onRmsChanged(rmsdB: Float) = Unit
                override fun onBufferReceived(buffer: ByteArray?) = Unit
                override fun onEndOfSpeech() = Unit
                override fun onPartialResults(partialResults: Bundle?) = Unit
                override fun onEvent(eventType: Int, params: Bundle?) = Unit

                override fun onError(error: Int) {
                    if (!stopping) handler.postDelayed(::listen, RESTART_DELAY_MILLIS)
                }

                override fun onResults(results: Bundle?) {
                    val heard = results
                        ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                        .orEmpty()
                        .any(::isWakePhrase)
                    if (heard) {
                        stopping = true
                        updateStatusOnDestroy = false
                        stopListening(updateStatus = false)
                        WakeWordStatus.update("Wake phrase detected; listening paused for assistant")
                        if (!JarvisVoiceInteractionService.showAssistant()) {
                            WakeWordStatus.update("Wake phrase detected; assistant role is not active")
                        }
                        stopForeground(STOP_FOREGROUND_REMOVE)
                        stopSelf()
                    } else if (!stopping) {
                        handler.post(::listen)
                    }
                }
            })
            startListening(
                Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                    .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                    .putExtra(RecognizerIntent.EXTRA_LANGUAGE, recognitionLanguage)
                    .putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
                    .putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, false),
            )
        }
    }

    private fun stopListening(updateStatus: Boolean = true) {
        stopping = true
        handler.removeCallbacksAndMessages(null)
        recognizer?.cancel()
        recognizer?.destroy()
        recognizer = null
        if (updateStatus) WakeWordStatus.update("Off")
    }

    private fun buildNotification(): Notification =
        NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_jarvis)
            .setContentTitle("JARVIS wake word")
            .setContentText("On-device speech recognition is listening for “Hey JARVIS”.")
            .setOngoing(true)
            .addAction(
                android.R.drawable.ic_media_pause,
                "Stop",
                android.app.PendingIntent.getService(
                    this,
                    9,
                    Intent(this, WakeWordService::class.java).setAction(ACTION_STOP),
                    android.app.PendingIntent.FLAG_UPDATE_CURRENT or android.app.PendingIntent.FLAG_IMMUTABLE,
                ),
            )
            .build()

    override fun onDestroy() {
        stopListening(updateStatus = updateStatusOnDestroy)
        if (activeService === this) activeService = null
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        @Volatile
        private var activeService: WakeWordService? = null

        const val ACTION_START = "com.jarvis.auto.START_WAKE_WORD"
        const val ACTION_STOP = "com.jarvis.auto.STOP_WAKE_WORD"
        const val EXTRA_LANGUAGE = "com.jarvis.auto.WAKE_WORD_LANGUAGE"
        private const val CHANNEL_ID = "jarvis_wake_word"
        private const val NOTIFICATION_ID = 42
        private const val RESTART_DELAY_MILLIS = 500L

        fun stopNow(context: Context) {
            val service = activeService
            if (service == null) {
                context.stopService(Intent(context, WakeWordService::class.java))
                return
            }
            service.stopListening()
            service.stopForeground(STOP_FOREGROUND_REMOVE)
            service.stopSelf()
        }

        fun isWakePhrase(phrase: String): Boolean =
            phrase.lowercase(Locale.ROOT)
                .replace(Regex("[^a-z0-9 ]"), " ")
                .replace(Regex("\\s+"), " ")
                .trim()
                .contains("hey jarvis")
    }
}
