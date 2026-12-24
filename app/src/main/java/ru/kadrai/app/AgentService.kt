package ru.kadrai.app

import android.app.Service
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Intent
import android.os.IBinder
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.SpeechRecognizer
import android.speech.RecognizerIntent
import android.speech.RecognitionListener

class AgentService : Service() {
    private var recognizer: SpeechRecognizer? = null
    private val handler = Handler(Looper.getMainLooper())
    private var active = false
    override fun onBind(intent: Intent?): IBinder? = null
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == "STOP") { stopForeground(STOP_FOREGROUND_REMOVE); active = false; stopSelf(); return START_NOT_STICKY }
        val channel = "jarvis_agent"
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel(channel, "JARVIS", NotificationManager.IMPORTANCE_LOW))
        val stop = PendingIntent.getService(this, 1, Intent(this, AgentService::class.java).setAction("STOP"), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val notification = Notification.Builder(this, channel).setSmallIcon(android.R.drawable.ic_btn_speak_now).setContentTitle("JARVIS активен").setContentText("Агент включён вручную").addAction(Notification.Action.Builder(null, "Выключить", stop).build()).build()
        startForeground(1, notification)
        if (!active) { active = true; listen() }
        return START_NOT_STICKY
    }
    private fun listen() {
        if (!active) return
        recognizer?.destroy()
        if (!SpeechRecognizer.isRecognitionAvailable(this)) { stopSelf(); return }
        recognizer = SpeechRecognizer.createSpeechRecognizer(this).also { r ->
            r.setRecognitionListener(object : RecognitionListener {
                override fun onReadyForSpeech(params: Bundle?) {}
                override fun onBeginningOfSpeech() {}
                override fun onRmsChanged(rmsdB: Float) {}
                override fun onBufferReceived(buffer: ByteArray?) {}
                override fun onEndOfSpeech() {}
                override fun onError(error: Int) { if (active) handler.postDelayed({ listen() }, 1000) }
                override fun onResults(results: Bundle?) {
                    val phrase = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull().orEmpty()
                    if (phrase.contains("джарвис", true) || phrase.contains("jarvis", true)) {
                        getSystemService(NotificationManager::class.java).notify(2, Notification.Builder(this@AgentService, "jarvis_agent").setSmallIcon(android.R.drawable.ic_btn_speak_now).setContentTitle("JARVIS").setContentText("Слушаю команду").build())
                    }
                    if (active) handler.postDelayed({ listen() }, 500)
                }
                override fun onPartialResults(partialResults: Bundle?) {}
                override fun onEvent(eventType: Int, params: Bundle?) {}
            })
            r.startListening(Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).putExtra(RecognizerIntent.EXTRA_LANGUAGE, "ru-RU"))
        }
    }
    override fun onDestroy() {
        active = false
        sendBroadcast(Intent("ru.kadrai.app.AGENT_STOPPED").setPackage(packageName))
        handler.removeCallbacksAndMessages(null)
        recognizer?.cancel()
        recognizer?.destroy()
        super.onDestroy()
    }
}
