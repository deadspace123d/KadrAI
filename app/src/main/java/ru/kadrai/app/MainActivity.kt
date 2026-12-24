package ru.kadrai.app

import android.Manifest
import android.app.Activity
import android.content.pm.PackageManager
import android.os.Bundle
import android.content.BroadcastReceiver
import android.content.Context
import android.content.IntentFilter
import android.view.Gravity
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import android.speech.SpeechRecognizer
import android.speech.RecognizerIntent
import android.speech.RecognitionListener
import android.content.Intent
import android.os.Handler
import android.os.Looper

class MainActivity : Activity() {
    private lateinit var status: TextView
    private var agentEnabled = false
    private lateinit var toggleButton: Button
    private val stateReceiver = object : BroadcastReceiver() { override fun onReceive(context: Context?, intent: Intent?) { if (intent?.action == "ru.kadrai.app.AGENT_STOPPED") { agentEnabled = false; if (::status.isInitialized) status.text = "Агент выключен"; if (::toggleButton.isInitialized) toggleButton.text = "Включить агента" } } }
    private var recognizer: SpeechRecognizer? = null
    private val handler = Handler(Looper.getMainLooper())
    private var speaking = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        registerReceiver(stateReceiver, IntentFilter("ru.kadrai.app.AGENT_STOPPED"), RECEIVER_NOT_EXPORTED)
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(48, 48, 48, 48)
        }
        layout.addView(TextView(this).apply { text = "JARVIS"; textSize = 32f })
        status = TextView(this).apply { text = "Агент выключен"; textSize = 18f }
        layout.addView(status)
        val toggle = Button(this).apply { text = "Включить агента" }
        toggleButton = toggle
        layout.addView(toggle)
        toggle.setOnClickListener {
            if (agentEnabled) {
                startService(Intent(this, AgentService::class.java).setAction("STOP"))
                agentEnabled = false
                status.text = "Агент выключен"
                toggle.text = "Включить агента"
            } else if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 1)
            } else {
                agentEnabled = true
                toggle.text = "Выключить агента"
                if (SpeechRecognizer.isRecognitionAvailable(this)) { startForegroundService(Intent(this, AgentService::class.java)); status.text = "Агент включён" } else { agentEnabled = false; toggle.text = "Включить агента"; status.text = "Голосовой движок недоступен" }
            }
        }
        setContentView(layout)
    }

    private fun startListening() {
        if (!agentEnabled) return
        recognizer?.destroy()
        recognizer = SpeechRecognizer.createSpeechRecognizer(this).also { r ->
            r.setRecognitionListener(object : RecognitionListener {
                override fun onReadyForSpeech(params: Bundle?) { status.text = if (speaking) "Слушаю команду" else "Жду кодовое слово JARVIS" }
                override fun onBeginningOfSpeech() {}
                override fun onRmsChanged(rmsdB: Float) {}
                override fun onBufferReceived(buffer: ByteArray?) {}
                override fun onEndOfSpeech() {}
                override fun onError(error: Int) { if (agentEnabled) handler.postDelayed({ startListening() }, 1000) }
                override fun onResults(results: Bundle?) {
                    val words = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull().orEmpty()
                    if (words.contains("джарвис", true) || words.contains("jarvis", true)) { speaking = true; status.text = "Слушаю команду"; handler.postDelayed({ speaking = false }, 10000) }
                    else if (speaking) status.text = "Распознано: $words"
                    if (agentEnabled) handler.postDelayed({ startListening() }, 300)
                }
                override fun onPartialResults(partialResults: Bundle?) {}
                override fun onEvent(eventType: Int, params: Bundle?) {}
            })
            r.startListening(Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).putExtra(RecognizerIntent.EXTRA_LANGUAGE, "ru-RU").putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, false))
        }
    }

    private fun stopAgent() {
        agentEnabled = false
        handler.removeCallbacksAndMessages(null)
        recognizer?.cancel()
        recognizer?.destroy()
        recognizer = null
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == 1 && grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED) {
            startForegroundService(Intent(this, AgentService::class.java))
            agentEnabled = true
            status.text = "Агент включён"
            if (::toggleButton.isInitialized) toggleButton.text = "Выключить агента"
        }
    }

    override fun onDestroy() {
        unregisterReceiver(stateReceiver)
        stopAgent()
        super.onDestroy()
    }
}
