package ru.kadrai.app

import android.Manifest
import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.os.Bundle
import android.view.Gravity
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import android.speech.SpeechRecognizer

class MainActivity : Activity() {
    private lateinit var status: TextView
    private lateinit var toggle: Button
    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) { refresh() }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(48, 48, 48, 48)
        }
        layout.addView(TextView(this).apply { text = "JARVIS"; textSize = 32f })
        status = TextView(this).apply { textSize = 18f }
        toggle = Button(this)
        layout.addView(status)
        layout.addView(toggle)
        toggle.setOnClickListener {
            if (AgentService.running) {
                startService(Intent(this, AgentService::class.java).setAction("STOP"))
            } else {
                val missing = mutableListOf<String>()
                if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) missing.add(Manifest.permission.RECORD_AUDIO)
                if (android.os.Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) missing.add(Manifest.permission.POST_NOTIFICATIONS)
                if (missing.isNotEmpty()) requestPermissions(missing.toTypedArray(), 1) else enable()
            }
        }
        setContentView(layout)
        val stoppedFilter = IntentFilter("ru.kadrai.app.AGENT_STOPPED")
        if (android.os.Build.VERSION.SDK_INT >= 33) {
            registerReceiver(receiver, stoppedFilter, RECEIVER_NOT_EXPORTED)
        } else {
            @Suppress("DEPRECATION")
            registerReceiver(receiver, stoppedFilter)
        }
        refresh()
    }

    override fun onResume() { super.onResume(); if (::status.isInitialized) refresh() }

    private fun refresh() {
        status.text = if (AgentService.running) "Агент включён" else "Агент выключен"
        toggle.text = if (AgentService.running) "Выключить агента" else "Включить агента"
    }

    private fun refreshToggleOnly() {
        toggle.text = if (AgentService.running) "Выключить агента" else "Включить агента"
    }

    private fun enable() {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) return
        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            status.text = "Голосовой движок недоступен"
            return
        }
        try {
            startForegroundService(Intent(this, AgentService::class.java))
            status.text = "Запускаю агента"
        } catch (_: Exception) { status.text = "Не удалось запустить агента" }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == 1) {
            val audioGranted = checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
            if (audioGranted) {
                enable()
            } else {
                status.text = "Для работы JARVIS нужен доступ к микрофону"
                refreshToggleOnly()
            }
        }
    }

    override fun onDestroy() { unregisterReceiver(receiver); super.onDestroy() }
}
