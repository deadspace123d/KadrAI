package ru.kadrai.app

import android.Manifest
import android.app.Activity
import android.content.pm.PackageManager
import android.os.Bundle
import android.view.Gravity
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import android.speech.SpeechRecognizer

class MainActivity : Activity() {
    private lateinit var status: TextView
    private var agentEnabled = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(48, 48, 48, 48)
        }
        layout.addView(TextView(this).apply { text = "JARVIS"; textSize = 32f })
        status = TextView(this).apply { text = "Агент выключен"; textSize = 18f }
        layout.addView(status)
        val toggle = Button(this).apply { text = "Включить агента" }
        layout.addView(toggle)
        toggle.setOnClickListener {
            if (agentEnabled) {
                agentEnabled = false
                status.text = "Агент выключен"
                toggle.text = "Включить агента"
            } else if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 1)
            } else {
                agentEnabled = true
                toggle.text = "Выключить агента"
                status.text = if (SpeechRecognizer.isRecognitionAvailable(this)) "Агент включён. Голосовой движок ещё не подключён." else "Агент включён. Голосовой движок недоступен."
            }
        }
        setContentView(layout)
    }

    override fun onDestroy() {
        agentEnabled = false
        super.onDestroy()
    }
}
