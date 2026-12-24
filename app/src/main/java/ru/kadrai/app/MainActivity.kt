package ru.kadrai.app

import android.Manifest
import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.speech.SpeechRecognizer
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast

class MainActivity : Activity() {
    private lateinit var status: TextView
    private lateinit var toggle: Button
    private lateinit var onlineSwitch: Switch
    private lateinit var baseUrlInput: EditText
    private lateinit var modelInput: EditText
    private lateinit var apiKeyInput: EditText
    private lateinit var localModelStatus: TextView

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) { refresh() }
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    private fun label(text: String, size: Float = 14f) = TextView(this).apply {
        this.text = text
        textSize = size
        setTextColor(Color.rgb(220, 226, 238))
    }

    private fun field(hintText: String, inputTypeValue: Int = InputType.TYPE_CLASS_TEXT) =
        EditText(this).apply {
            hint = hintText
            textSize = 14f
            setSingleLine(true)
            inputType = inputTypeValue
            setTextColor(Color.WHITE)
            setHintTextColor(Color.rgb(130, 142, 160))
            setPadding(dp(14), dp(12), dp(14), dp(12))
            setBackgroundColor(Color.rgb(39, 48, 64))
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val page = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(24), dp(20), dp(28))
            setBackgroundColor(Color.rgb(15, 20, 29))
        }
        page.addView(TextView(this).apply {
            text = "JARVIS"
            textSize = 32f
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            setTextColor(Color.WHITE)
        })
        page.addView(label("Персональный ИИ-ассистент", 14f).apply {
            setTextColor(Color.rgb(143, 162, 190))
        })
        status = label("Агент выключен", 16f).apply {
            setPadding(0, dp(22), 0, dp(12))
        }
        page.addView(status)

        toggle = Button(this).apply { text = "Включить агента" }
        page.addView(toggle, LinearLayout.LayoutParams(-1, dp(52)))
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

        page.addView(label("ЛОКАЛЬНАЯ МОДЕЛЬ GGUF", 12f).apply {
            setTextColor(Color.rgb(112, 174, 255))
            setPadding(0, dp(28), 0, dp(8))
        })
        localModelStatus = label("Модель не выбрана", 13f).apply {\n            setTextColor(Color.rgb(143, 162, 190))\n            setPadding(0, dp(4), 0, dp(8))\n        }\n        page.addView(localModelStatus)\n        val chooseModel = Button(this).apply { text = "Выбрать GGUF-модель" }\n        page.addView(chooseModel, LinearLayout.LayoutParams(-1, dp(48)))\n        chooseModel.setOnClickListener {\n            val picker = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {\n                addCategory(Intent.CATEGORY_OPENABLE)\n                type = "*/*"\n            }\n            startActivityForResult(picker, 42)\n        }\n        getSharedPreferences("jarvis_local_ai", MODE_PRIVATE).getString("model_uri", null)?.let {\n            localModelStatus.text = "Локальная GGUF-модель выбрана"\n        }\n\n        page.addView(label("РЕЖИМ ИНТЕЛЛЕКТА", 12f).apply {
            text = "Мощный онлайн-ИИ"
            textSize = 16f
            setTextColor(Color.WHITE)
            isChecked = AiConfigStore.isOnlineEnabled(this@MainActivity)
        }
        page.addView(onlineSwitch)
        page.addView(label("Онлайн-ИИ выключен: JARVIS не отправляет диалог своему ИИ-провайдеру. Распознавание речи зависит от системного голосового движка Android. При включении диалог передаётся выбранному провайдеру через HTTPS.", 13f).apply {
            setTextColor(Color.rgb(143, 162, 190))
            setPadding(0, dp(4), 0, dp(14))
        })

        page.addView(label("ПОДКЛЮЧЕНИЕ ИИ", 12f).apply {
            setTextColor(Color.rgb(112, 174, 255))
            setPadding(0, dp(16), 0, dp(10))
        })
        baseUrlInput = field("Адрес API, например https://api.example.com/v1", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI)
        modelInput = field("Название модели")
        apiKeyInput = field("API-ключ (сохранённый ключ не показывается)", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD)
        page.addView(baseUrlInput, LinearLayout.LayoutParams(-1, dp(50)))
        page.addView(modelInput, LinearLayout.LayoutParams(-1, dp(50)).apply { topMargin = dp(8) })
        page.addView(apiKeyInput, LinearLayout.LayoutParams(-1, dp(50)).apply { topMargin = dp(8) })

        val save = Button(this).apply { text = "Сохранить подключение" }
        page.addView(save, LinearLayout.LayoutParams(-1, dp(48)).apply { topMargin = dp(10) })
        save.setOnClickListener {
            val url = baseUrlInput.text.toString().trim()
            val model = modelInput.text.toString().trim()
            val key = apiKeyInput.text.toString()
            if (!url.startsWith("https://") || model.isBlank()) {
                Toast.makeText(this, "Укажи HTTPS-адрес API и название модели", Toast.LENGTH_LONG).show()
            } else {
                AiConfigStore.saveProvider(this, url, model, key)
                apiKeyInput.text.clear()
                Toast.makeText(this, "Настройки подключения сохранены", Toast.LENGTH_SHORT).show()
            }
        }

        onlineSwitch.setOnCheckedChangeListener { _, checked ->
            if (checked && !AiConfigStore.isProviderConfigured(this)) {
                onlineSwitch.isChecked = false
                Toast.makeText(this, "Сначала сохрани HTTPS-адрес, модель и API-ключ", Toast.LENGTH_LONG).show()
            } else {
                AiConfigStore.setOnlineEnabled(this, checked)
            }
        }

        val scroll = ScrollView(this).apply {
            isFillViewport = true
            addView(page)
        }
        setContentView(scroll)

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
        if (!::status.isInitialized) return
        status.text = if (AgentService.running) "● Агент активен и слушает ключевое слово" else "○ Агент выключен"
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
            status.text = "Запускаю агента…"
        } catch (_: Exception) { status.text = "Не удалось запустить агента" }
    }

    @Deprecated("Deprecated in Java")\n    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {\n        super.onActivityResult(requestCode, resultCode, data)\n        if (requestCode == 42 && resultCode == RESULT_OK) {\n            data?.data?.let { uri ->\n                try {\n                    contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)\n                    getSharedPreferences("jarvis_local_ai", MODE_PRIVATE).edit().putString("model_uri", uri.toString()).apply()\n                    localModelStatus.text = "GGUF-модель выбрана. Она загрузится при включении агента."\n                } catch (_: Exception) {\n                    localModelStatus.text = "Не удалось сохранить доступ к файлу модели"\n                }\n            }\n        }\n    }\n\n    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == 1) {
            if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) enable()
            else {
                status.text = "Для работы JARVIS нужен доступ к микрофону"
                refresh()
            }
        }
    }

    override fun onDestroy() {
        unregisterReceiver(receiver)
        super.onDestroy()
    }
}
