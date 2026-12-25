package ru.kadrai.app

import android.app.Service
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Intent
import android.os.IBinder
import android.speech.tts.TextToSpeech
import android.provider.Settings
import android.net.Uri
import java.util.Locale
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import okhttp3.Call

class AgentService : Service() {
    private var voiceEngine: VoskVoiceEngine? = null
    private val handler = Handler(Looper.getMainLooper())
    companion object {
        @Volatile var running = false; private set
        @Volatile var modelStatus = "Файл выбран, модель ещё не загружена"
        @Volatile var voiceStatus = "Микрофон выключен"
    }
    private fun reportVoiceStatus(value: String) {
        if (voiceStatus == value) return
        voiceStatus = value
        sendBroadcast(Intent("ru.kadrai.app.AGENT_STOPPED").setPackage(packageName))
    }
    private fun reportModelStatus(value: String) {
        modelStatus = value
        sendBroadcast(Intent("ru.kadrai.app.AGENT_STOPPED").setPackage(packageName))
    }
    private var active = false
    private val commandTimeout = Runnable { commandMode = false; getSystemService(NotificationManager::class.java).cancel(2) }
    private var commandMode = false
    private var speechGeneration = 0
    private fun enterCommandMode() { commandMode = true }
    private fun leaveCommandMode() {
        commandMode = false
        handler.removeCallbacks(commandTimeout)
        getSystemService(NotificationManager::class.java).cancel(2)
    }
    private var waitingForSpeech = false
    private var wakeLock: PowerManager.WakeLock? = null
    private var tts: TextToSpeech? = null
    private val onlineConversation = mutableListOf<OnlineAiClient.Message>()
    private val localConversation = mutableListOf<Pair<String, String>>()
    private var localAiEngine: LocalAiEngine? = null
    private var loadedModelUri: String? = null
    private var modelReloadGeneration = 0L
    private fun reloadSelectedModel() {
        val token = ++modelReloadGeneration
        val uri = getSharedPreferences("jarvis_local_ai", MODE_PRIVATE).getString("model_uri", null) ?: return
        if (uri == loadedModelUri && localAiEngine?.isReady == true) { reportModelStatus("Нейросеть загружена и готова"); return }
        fun attempt() {
            if (token != modelReloadGeneration) return
            if (waitingForSpeech || localAiEngine?.isBusy == true) { handler.postDelayed({ attempt() }, 500); return }
            localAiEngine?.release()
            localAiEngine = null
            loadedModelUri = null
            localConversation.clear()
            localModelLoadError = null
            prepareLocalModel()
        }
        attempt()
    }
    private var localModelLoadError: String? = null
    private var activeAiCall: Call? = null
    private var aiRequestGeneration = 0L
    private val aiTimeout = Runnable {
        if (active && waitingForSpeech) {
            aiRequestGeneration++
            activeAiCall?.cancel()
            activeAiCall = null
            // Do not create a second native engine while the old inference may still run.
            localConversation.clear()
            waitingForSpeech = false
            speak("Обработка заняла слишком много времени. Модель может ещё завершать предыдущий запрос.")
        }
    }
    override fun onBind(intent: Intent?): IBinder? = null
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == "STOP") { active = false; running = false; aiRequestGeneration++; handler.removeCallbacks(aiTimeout); activeAiCall?.cancel(); activeAiCall = null; voiceEngine?.close(); voiceEngine = null; handler.removeCallbacksAndMessages(null); stopForeground(STOP_FOREGROUND_REMOVE); stopSelf(); return START_NOT_STICKY }
        if (intent?.action == "PRELOAD_MODEL") {
            reloadSelectedModel()
            return START_NOT_STICKY
        }
        val channel = "jarvis_agent"
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel(channel, "JARVIS", NotificationManager.IMPORTANCE_LOW))
        val stop = PendingIntent.getService(this, 1, Intent(this, AgentService::class.java).setAction("STOP"), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val launch = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val notification = Notification.Builder(this, channel).setContentIntent(launch).setSmallIcon(android.R.drawable.ic_btn_speak_now).setContentTitle("JARVIS активен").setContentText("Агент включён вручную").addAction(Notification.Action.Builder(null, "Выключить", stop).build()).build()
        startForeground(1, notification)
        if (!active) { active = true; running = true; sendBroadcast(Intent("ru.kadrai.app.AGENT_STOPPED").setPackage(packageName)); wakeLock = (getSystemService(POWER_SERVICE) as PowerManager).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "JARVIS:Agent"); wakeLock?.acquire(); tts = TextToSpeech(this) { code -> if (code == TextToSpeech.SUCCESS) tts?.language = Locale.forLanguageTag("ru-RU"); tts?.setSpeechRate(0.94f); tts?.setPitch(0.88f) }; prepareLocalModel(); listen() }
        return START_NOT_STICKY
    }
    private fun listen() {
        if (!active || waitingForSpeech) return
        val engine = voiceEngine
        if (engine != null) { engine.pause(false); reportVoiceStatus("Микрофон слушает непрерывно"); return }
        reportVoiceStatus("Подготовка офлайн-распознавания…")
        lateinit var created: VoskVoiceEngine
        created = VoskVoiceEngine(this, object : VoskVoiceEngine.Callback {
            override fun status(value: String) { if (active && voiceEngine === created) reportVoiceStatus(value) }
            override fun text(value: String) { handler.post { if (active && voiceEngine === created && !waitingForSpeech) handleRecognizedPhrase(value) } }
            override fun error(value: String) {
                handler.post {
                    if (active && voiceEngine === created) {
                        reportVoiceStatus("Ошибка распознавания: $value")
                        voiceEngine?.close(); voiceEngine = null
                        handler.postDelayed({ if (active && !waitingForSpeech) listen() }, 5000)
                    }
                }
            }
        })
        voiceEngine = created
        created.start()
    }

    private fun handleRecognizedPhrase(phrase: String) {
        if (!active || waitingForSpeech) return
        val wake = Regex("(?iu)\\b(джарвис|джарвес|джарвиз|джервис|джервес|джарвису|джарвисом|джар вис|джар вес|жарвис|jarvis)\\b")
        reportVoiceStatus(if (phrase.isBlank()) "Речь не распознана" else "Распознано: $phrase")
        if (commandMode) {
            if (phrase.isBlank()) { reportVoiceStatus("Команда не распознана, попробуй ещё раз"); return }
            handler.removeCallbacks(commandTimeout)
            getSystemService(NotificationManager::class.java).cancel(2)
            executeCommand(phrase.replaceFirst(wake, "").trim(' ', ',', '.', '!', ':'))
        } else if (wake.containsMatchIn(phrase)) {
            enterCommandMode()
            val command = phrase.substring(wake.find(phrase)?.range?.last?.plus(1) ?: 0).trim(' ', ',', '.', '!', ':')
            if (command.isNotEmpty()) executeCommand(command) else {
                getSystemService(NotificationManager::class.java).notify(2,
                    Notification.Builder(this, "jarvis_agent").setSmallIcon(android.R.drawable.ic_btn_speak_now)
                        .setContentTitle("JARVIS").setContentText("Слушаю команду").build())
            }
        }
    }

    private fun executeCommand(raw: String) {
        if (!active || waitingForSpeech) return
        try { executeCommandInternal(raw) } catch (e: Exception) {
            speak("Не удалось выполнить команду. Попробуй ещё раз.")
        }
    }

    private fun executeCommandInternal(raw: String) {
        reportVoiceStatus("Выполняю: $raw")
        if (raw.isBlank()) return
        handler.removeCallbacks(commandTimeout)
        val command = raw.lowercase(Locale.ROOT).replace(Regex("[^\\p{L}\\p{N}]+"), " ").trim().replace(Regex("^(пожалуйста|можешь|не мог бы ты|давай|будь добр)\\s+"), "")
        when {
            command in setOf("что на экране", "прочитай экран", "опиши экран") -> speak(ScreenAgent.instance?.describeScreen() ?: "Включи управление экраном в специальных возможностях.")
            command in setOf("нажми первый", "выбери первый", "открой первый", "нажми первый пункт", "выбери первый пункт", "открой первый пункт", "нажми второй", "выбери второй", "открой второй", "нажми второй пункт", "выбери второй пункт", "открой второй пункт", "нажми третий", "выбери третий", "открой третий", "нажми третий пункт", "выбери третий пункт", "открой третий пункт") -> {
                val ordinal = when { command.contains("первый") -> 0; command.contains("второй") -> 1; else -> 2 }
                speak(ScreenAgent.instance?.clickOrdinal(ordinal) ?: "Включи управление экраном в специальных возможностях.")
            }
            command == "назад" || command == "вернись назад" -> speak(ScreenAgent.instance?.back() ?: "Включи управление экраном в специальных возможностях.")
            isScrollDownCommand(command.trimEnd('.', '!', '?', ',')) -> speak(ScreenAgent.instance?.scroll(true) ?: "Включи управление экраном в специальных возможностях.")
            isScrollUpCommand(command.trimEnd('.', '!', '?', ',')) -> speak(ScreenAgent.instance?.scroll(false) ?: "Включи управление экраном в специальных возможностях.")
            command.contains("открой телефонную книгу") || command.contains("открой контакты") -> open(Intent(Intent.ACTION_VIEW, android.provider.ContactsContract.Contacts.CONTENT_URI))
            command in setOf("открой настройки", "открой приложение настройки", "перейди в настройки", "зайди в настройки", "запусти настройки", "покажи настройки") -> open(Intent(Settings.ACTION_SETTINGS))
            command in setOf("открой о телефоне", "открой пункт о телефоне", "открой раздел о телефоне", "перейди в о телефоне", "покажи о телефоне") -> open(Intent(Settings.ACTION_DEVICE_INFO_SETTINGS))
            command.contains("открой wi-fi") || command.contains("открой вайфай") -> open(Intent(Settings.ACTION_WIFI_SETTINGS))
            command.contains("открой bluetooth") || command.contains("открой блютуз") -> open(Intent(Settings.ACTION_BLUETOOTH_SETTINGS))
            command.contains("открой камеру") -> open(Intent("android.media.action.IMAGE_CAPTURE"))
            command.contains("открой youtube") || command.contains("открой ютуб") -> open(Intent(Intent.ACTION_VIEW, Uri.parse("https://www.youtube.com")))
            command.contains("открой браузер") || command.contains("открой интернет") -> open(Intent(Intent.ACTION_VIEW, Uri.parse("https://www.google.com")))
            command in setOf("домой", "на главный экран", "выведи на главный экран", "вернись на главный экран") -> open(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME))
            command.startsWith("выбери пункт ") || command.startsWith("нажми ") ||
                command.startsWith("открой пункт ") || command.startsWith("открой раздел ") ||
                command.startsWith("открой ") || command.startsWith("перейди в ") ||
                command.startsWith("покажи ") || command.startsWith("зайди в ") -> {
                val label = command.replace(
                    Regex("^(выбери пункт|нажми|открой пункт|открой раздел|открой|перейди в|покажи|зайди в)\\s+"), ""
                )
                speak(ScreenAgent.instance?.clickLabel(label) ?: "Включи управление экраном в специальных возможностях.")
            }
            command.matches(Regex("^(джарвис[, ]*)?(отбой|спать|отмена|стоп)[.! ]*$")) -> { leaveCommandMode(); speak("Перехожу в режим ожидания.") }
            command.contains("который час") || command.contains("сколько времени") -> speak("Сейчас " + java.text.SimpleDateFormat("HH:mm", Locale.getDefault()).format(java.util.Date()))
            command.contains("какая дата") || command.contains("какое сегодня число") || command.contains("сегодняшняя дата") -> speak(java.text.SimpleDateFormat("d MMMM yyyy года", Locale.forLanguageTag("ru-RU")).format(java.util.Date()))
            command.contains("заряд батареи") || command.contains("сколько батареи") || command.contains("уровень заряда") -> {
                val battery = (getSystemService(BATTERY_SERVICE) as android.os.BatteryManager)
                    .getIntProperty(android.os.BatteryManager.BATTERY_PROPERTY_CAPACITY)
                speak(if (battery in 0..100) "Заряд батареи $battery процентов" else "Не удалось определить заряд батареи")
            }
            command.contains("помощь") || command.contains("что ты умеешь") || command.contains("список команд") -> speak("Я умею открывать настройки, Wi-Fi, Bluetooth, камеру, YouTube и браузер; сообщать время, дату и заряд батареи; управлять громкостью и искать информацию в интернете.")
            command.contains("громче") || command.contains("прибавь звук") || command.contains("добавь звук") || command.contains("увеличь звук") || command.contains("увеличь громкость") -> {
                (getSystemService(AUDIO_SERVICE) as android.media.AudioManager)
                    .adjustStreamVolume(android.media.AudioManager.STREAM_MUSIC, android.media.AudioManager.ADJUST_RAISE, android.media.AudioManager.FLAG_SHOW_UI)
            }
            command.contains("тише") || command.contains("приглуши звук") || command.contains("убавь громкость") || command.contains("убавь звук") || command.contains("убери громкость") || command.contains("уменьши звук") || command.contains("уменьши громкость") || command.contains("снизь громкость") -> {
                (getSystemService(AUDIO_SERVICE) as android.media.AudioManager)
                    .adjustStreamVolume(android.media.AudioManager.STREAM_MUSIC, android.media.AudioManager.ADJUST_LOWER, android.media.AudioManager.FLAG_SHOW_UI)
            }
            command.contains("поиск") -> {
                if (!AiConfigStore.isOnlineEnabled(this)) {
                    speak("Для поиска в интернете сначала включи онлайн-режим.")
                } else {
                    val query = raw.replace(Regex("(?iu)^.*?поиск"), "").trim()
                    if (query.isNotEmpty()) open(Intent(Intent.ACTION_VIEW, Uri.parse("https://www.google.com/search?q=" + Uri.encode(query))))
                    else speak("Уточни, что именно найти.")
                }
            }
            else -> if (AiConfigStore.isOnlineEnabled(this)) askOnlineAi(raw) else askLocalAi(raw)
        }
    }

    private fun normalizeScrollCommand(command: String): String =
        command.lowercase(Locale.ROOT)
            .replace('ё', 'е')
            .replace(Regex("[^\\p{L}\\p{N}\\s]+"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()

    private fun isScrollDownCommand(command: String): Boolean {
        val c = normalizeScrollCommand(command)
        return Regex("^(?:(?:джарвис )?(?:пролистай|прокрути|листани|свайпни|свайп)\\s*(?:экран|страницу|страничку)?\\s*(?:чуть чуть|немного|немножко|слегка)?\\s*(?:вниз|ниже)?|(?:опусти|сдвинь)\\s*(?:экран|страницу)?\\s*(?:вниз|ниже)|(?:чуть|немного|еще) ниже)$").matches(c) &&
            (c.contains("вниз") || c.contains("ниже") || c.contains("пролистай") || c.contains("прокрути") || c.contains("листани") || c.contains("свайп") || c == "чуть ниже" || c == "немного ниже" || c == "еще ниже")
    }

    private fun isScrollUpCommand(command: String): Boolean {
        val c = normalizeScrollCommand(command)
        return Regex("^(?:(?:джарвис )?(?:пролистай|прокрути|листани|свайпни|свайп)\\s*(?:экран|страницу|страничку)?\\s*(?:чуть чуть|немного|немножко|слегка)?\\s*(?:вверх|выше)|(?:подними|сдвинь)\\s*(?:экран|страницу)?\\s*(?:вверх|выше)|(?:чуть|немного|еще) выше)$").matches(c)
    }

    private fun prepareLocalModel() {
        val uri = getSharedPreferences("jarvis_local_ai", MODE_PRIVATE).getString("model_uri", null) ?: return
        if (localAiEngine?.isReady == true || localAiEngine?.isLoading == true) return
        reportModelStatus("Загрузка модели…")
        val engine = localAiEngine ?: LocalAiEngine(this).also { localAiEngine = it; loadedModelUri = uri }
        engine.load(uri, onReady = {
            handler.post { if (localAiEngine === engine) { localModelLoadError = null; reportModelStatus("Нейросеть загружена и готова") } }
        }, onError = { reason ->
            handler.post { if (localAiEngine === engine) { localModelLoadError = reason; reportModelStatus("Ошибка загрузки: $reason") } }
        })
    }

    private fun askLocalAi(raw: String) {
        val uri = getSharedPreferences("jarvis_local_ai", MODE_PRIVATE).getString("model_uri", null)
        if (uri.isNullOrBlank()) {
            speak("Локальная модель не выбрана. Добавь GGUF-файл в настройках JARVIS или включи онлайн-режим.")
            return
        }
        val engine = localAiEngine
        if (engine == null || !engine.isReady) {
            speak(if (engine?.isLoading == true) "Загружаю локальную модель. Попробуй через несколько секунд." else "Локальная модель пока не готова. Перезапусти агента. " + (localModelLoadError ?: ""))
            return
        }
        if (localConversation.isEmpty()) {
            localConversation.add("system" to """Ты JARVIS, русскоязычный голосовой ИИ-помощник. Понимай смысл, подтекст, разговорные ошибки и контекст. Общайся естественно и коротко, как человек, а не как меню.
                |Отвечай только одним валидным JSON без Markdown.
                |Обычный ответ: {"kind":"answer","say":"текст"}.
                |Действие: {"kind":"action","action":"ИМЯ","say":"подтверждение"}.
                |Разрешены только: volume_down, volume_up, open_settings, open_wifi, open_bluetooth, open_camera, open_youtube, open_browser, tell_time, tell_date, tell_battery, web_search.
                |Для web_search добавь query. Если не уверен или действие не разрешено, задай уточняющий вопрос через kind=answer.
                |Определяй намерение по смыслу, не по точному совпадению слов. Разговорные синонимы и ошибки распознавания учитывай по контексту.
                |«открой фотик», «включи фотоаппарат», «хочу сфотографировать», «сделай фотку» означают open_camera, если речь о камере телефона. Не путай с поиском фотографий.
                |«сделай погромче» означает volume_up, «убавь звук» означает volume_down. «сколько процентов осталось» после вопроса о батарее означает tell_battery.
                |Используй предыдущие реплики для уточнения намерения. Если пользователь исправляет себя, учитывай исправление. Не выполняй неоднозначные действия по догадке. Обычные вопросы не превращай в управление телефоном.
                |Не выдумывай факты и не утверждай, что действие выполнено заранее.""".trimMargin())
        }
        localConversation.add("user" to raw)
        while (localConversation.size > 13) localConversation.removeAt(1)
        val prompt = buildString {
            localConversation.forEach { (role, content) ->
                append(if (role == "system") "System" else if (role == "user") "User" else "Assistant")
                append(": ")
                append(content)
                append("\n")
            }
            append("Assistant: ")
        }
        waitingForSpeech = true
        val requestToken = ++aiRequestGeneration
        handler.removeCallbacks(aiTimeout)
        handler.postDelayed(aiTimeout, 60_000L)
        voiceEngine?.pause(true)
        reportVoiceStatus("Нейросеть обрабатывает: $raw")
        engine.generate(prompt, onComplete = { response ->
            handler.post {
                if (!active || requestToken != aiRequestGeneration) return@post
                handler.removeCallbacks(aiTimeout)
                reportVoiceStatus("Получен ответ нейросети")
                localConversation.add("assistant" to response)
                processAiResponse(response)
            }
        }, onError = { message ->
            handler.post {
                if (requestToken != aiRequestGeneration) return@post
                handler.removeCallbacks(aiTimeout)
                if (active) {
                    localConversation.clear()
                    if (message.contains("уже обрабатывает")) {
                        // The native inference owns the model until it finishes.
                        speak("Локальная модель ещё занята предыдущим запросом. Подожди немного.")
                    } else speak("Ошибка локального ИИ: $message")
                }
            }
        })
    }

    private fun askOnlineAi(raw: String) {
        if (!AiConfigStore.isOnlineEnabled(this)) {
            speak("Эта задача требует ИИ. Включи онлайн-режим в настройках JARVIS.")
            return
        }
        if (!AiConfigStore.isProviderConfigured(this)) {
            speak("Онлайн-режим включён, но провайдер ещё не настроен.")
            return
        }
        if (onlineConversation.none { it.role == "system" }) {
            onlineConversation.add(OnlineAiClient.Message(
                "system",
                """Ты JARVIS, русскоязычный голосовой ИИ-помощник. Понимай естественные формулировки и контекст.
                    |Возвращай только один валидный JSON-объект без Markdown:
                    |Для обычного ответа: {"kind":"answer","say":"текст ответа"}.
                    |Для действия: {"kind":"action","action":"ИМЯ","say":"короткое подтверждение"}.
                    |Разрешённые действия: volume_down, volume_up, open_settings, open_wifi, open_bluetooth, open_camera, open_youtube, open_browser, tell_time, tell_date, tell_battery, web_search.
                    |Для web_search добавь поле "query". Для остальных действий query не нужен.
                |Определяй намерение по смыслу, не по точному совпадению слов. Разговорные синонимы и ошибки распознавания учитывай по контексту.
                |«открой фотик», «включи фотоаппарат», «хочу сфотографировать», «сделай фотку» означают open_camera, если речь о камере телефона. Не путай с поиском фотографий.
                |«сделай погромче» означает volume_up, «убавь звук» означает volume_down. «сколько процентов осталось» после вопроса о батарее означает tell_battery.
                |Не выполняй неоднозначные действия по догадке. Обычные вопросы не превращай в управление телефоном.
                    |Если действие не входит в список или просьба неоднозначна, верни kind=answer и задай уточняющий вопрос.
                    |Никогда не заявляй, что действие выполнено, если не выбрал разрешённое действие.
                    |Не выдумывай факты. Отвечай кратко и естественно по-русски."""
                    .trimMargin()
            ))
        }
        onlineConversation.add(OnlineAiClient.Message("user", raw))
        while (onlineConversation.size > 18) onlineConversation.removeAt(1)
        waitingForSpeech = true
        val requestToken = ++aiRequestGeneration
        handler.removeCallbacks(aiTimeout)
        handler.postDelayed(aiTimeout, 60_000L)
        voiceEngine?.pause(true)
        activeAiCall = OnlineAiClient.send(this, onlineConversation, object : OnlineAiClient.Listener {
            override fun onResponse(text: String) {
                handler.post {
                    if (!active || requestToken != aiRequestGeneration) return@post
                    activeAiCall = null
                    handler.removeCallbacks(aiTimeout)
                    onlineConversation.add(OnlineAiClient.Message("assistant", text))
                    processAiResponse(text)
                }
            }
            override fun onError(message: String) {
                handler.post {
                    if (requestToken != aiRequestGeneration) return@post
                    activeAiCall = null
                    handler.removeCallbacks(aiTimeout)
                    onlineConversation.removeLastOrNull()
                    if (active) speak(message)
                }
            }
        })
    }

    private fun processAiResponse(raw: String) {
        val cleaned = raw.trim()
            .removePrefix("```json")
            .removePrefix("```")
            .removeSuffix("```")
            .trim()
        val jsonText = if (cleaned.startsWith("{")) cleaned else {
            val start = cleaned.indexOf('{')
            val end = cleaned.lastIndexOf('}')
            if (start >= 0 && end > start) cleaned.substring(start, end + 1) else cleaned
        }
        val result = runCatching { org.json.JSONObject(jsonText) }.getOrNull()
        if (result == null) {
            speak("Модель не вернула корректный ответ. Попробуй ещё раз.")
            return
        }
        val say = result.optString("say").ifBlank { "Готово." }
        if (result.optString("kind") != "action") {
            speak(say)
            return
        }
        when (result.optString("action")) {
            "volume_down" -> (getSystemService(AUDIO_SERVICE) as android.media.AudioManager)
                .adjustStreamVolume(android.media.AudioManager.STREAM_MUSIC, android.media.AudioManager.ADJUST_LOWER, android.media.AudioManager.FLAG_SHOW_UI)
            "volume_up" -> (getSystemService(AUDIO_SERVICE) as android.media.AudioManager)
                .adjustStreamVolume(android.media.AudioManager.STREAM_MUSIC, android.media.AudioManager.ADJUST_RAISE, android.media.AudioManager.FLAG_SHOW_UI)
            "open_settings" -> { if (!open(Intent(Settings.ACTION_SETTINGS))) return }
            "open_wifi" -> { if (!open(Intent(Settings.ACTION_WIFI_SETTINGS))) return }
            "open_bluetooth" -> { if (!open(Intent(Settings.ACTION_BLUETOOTH_SETTINGS))) return }
            "open_camera" -> { if (!open(Intent("android.media.action.IMAGE_CAPTURE"))) return }
            "open_youtube" -> { if (!open(Intent(Intent.ACTION_VIEW, Uri.parse("https://www.youtube.com")))) return }
            "open_browser" -> { if (!open(Intent(Intent.ACTION_VIEW, Uri.parse("https://www.google.com")))) return }
            "tell_time" -> {
                speak("Сейчас " + java.text.SimpleDateFormat("HH:mm", Locale.getDefault()).format(java.util.Date()))
                return
            }
            "tell_date" -> {
                speak(java.text.SimpleDateFormat("d MMMM yyyy года", Locale.forLanguageTag("ru-RU")).format(java.util.Date()))
                return
            }
            "tell_battery" -> {
                val battery = (getSystemService(BATTERY_SERVICE) as android.os.BatteryManager)
                    .getIntProperty(android.os.BatteryManager.BATTERY_PROPERTY_CAPACITY)
                speak(if (battery in 0..100) "Заряд батареи $battery процентов" else "Не удалось определить заряд батареи")
                return
            }
            "web_search" -> {
                if (!AiConfigStore.isOnlineEnabled(this)) {
                    speak("Для поиска в интернете сначала включи онлайн-режим.")
                    return
                }
                val query = result.optString("query").trim()
                if (query.isBlank()) {
                    speak("Уточни, что именно найти.")
                    return
                }
                if (!open(Intent(Intent.ACTION_VIEW, Uri.parse("https://www.google.com/search?q=" + Uri.encode(query))))) return
            }
            else -> {
                speak("Это действие пока недоступно.")
                return
            }
        }
        speak(say)
    }

    private fun open(intent: Intent): Boolean {
        if (intent.data?.scheme in setOf("http", "https") && !AiConfigStore.isOnlineEnabled(this)) {
            speak("Интернет-режим выключен")
            return false
        }
        return try { intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK); startActivity(intent); true }
        catch (_: Exception) { speak("Не удалось открыть"); false }
    }
    private fun speak(text: String) {
        reportVoiceStatus("Ответ: $text")
        val generation = ++speechGeneration
        waitingForSpeech = true
        voiceEngine?.pause(true)
        tts?.setOnUtteranceProgressListener(object : android.speech.tts.UtteranceProgressListener() {
            override fun onStart(id: String?) {}
            override fun onDone(id: String?) { handler.post { if (id == "jarvis-$generation" && active && generation == speechGeneration) { waitingForSpeech = false; listen() } } }
            @Deprecated("Deprecated in Java") override fun onError(id: String?) { onDone(id) }
        })
        if (tts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, "jarvis-$generation") != TextToSpeech.SUCCESS) { waitingForSpeech = false; handler.postDelayed({ listen() }, 500) }
        val speechTimeoutMs = (12_000L + text.length * 150L).coerceAtMost(120_000L)
        handler.postDelayed({
            if (active && generation == speechGeneration && waitingForSpeech) {
                tts?.stop()
                waitingForSpeech = false
                listen()
            }
        }, speechTimeoutMs)
    }
    override fun onDestroy() {
        active = false
        running = false
        voiceStatus = "Микрофон выключен"
        sendBroadcast(Intent("ru.kadrai.app.AGENT_STOPPED").setPackage(packageName))
        handler.removeCallbacksAndMessages(null)
        aiRequestGeneration++
        activeAiCall?.cancel()
        activeAiCall = null
        voiceEngine?.close()
        voiceEngine = null
        tts?.stop()
        tts?.shutdown()
        localAiEngine?.release()
        localAiEngine = null
        if (wakeLock?.isHeld == true) wakeLock?.release()
        wakeLock = null
        getSystemService(NotificationManager::class.java).cancel(2)
        super.onDestroy()
    }
}
