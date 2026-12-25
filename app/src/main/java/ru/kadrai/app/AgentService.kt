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
import android.speech.SpeechRecognizer
import android.speech.RecognizerIntent
import android.speech.RecognitionListener
import okhttp3.Call

class AgentService : Service() {
    private var recognizer: SpeechRecognizer? = null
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
    private var listening = false
    // Discard completed sessions: Android speech services may leave a recognizer stuck after errors.
    private fun discardRecognizer(expected: SpeechRecognizer? = null) {
        val current = recognizer ?: return
        if (expected != null && current !== expected) return
        recognizer = null
        listening = false
        try { current.destroy() } catch (_: Exception) {}
    }
    private fun reportModelStatus(value: String) {
        modelStatus = value
        sendBroadcast(Intent("ru.kadrai.app.AGENT_STOPPED").setPackage(packageName))
    }
    private var active = false
    private val retry = Runnable { listen() }
    private val commandTimeout = Runnable { commandMode = false; getSystemService(NotificationManager::class.java).cancel(2) }
    private var commandMode = false
    private var speechGeneration = 0
    private fun enterCommandMode() { commandMode = true }
    private fun leaveCommandMode() {
        commandMode = false
        getSystemService(NotificationManager::class.java).cancel(2)
    }
    private var waitingForSpeech = false
    private var wakeLock: PowerManager.WakeLock? = null
    private var tts: TextToSpeech? = null
    private val onlineConversation = mutableListOf<OnlineAiClient.Message>()
    private val localConversation = mutableListOf<Pair<String, String>>()
    private var localAiEngine: LocalAiEngine? = null
    private var localModelLoadError: String? = null
    private var activeAiCall: Call? = null
    private var aiRequestGeneration = 0L
    private val aiTimeout = Runnable {
        if (active && waitingForSpeech) {
            aiRequestGeneration++
            activeAiCall?.cancel()
            activeAiCall = null
            waitingForSpeech = false
            speak("Обработка заняла слишком много времени. Попробуй ещё раз.")
        }
    }
    override fun onBind(intent: Intent?): IBinder? = null
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == "STOP") { active = false; running = false; aiRequestGeneration++; handler.removeCallbacks(aiTimeout); activeAiCall?.cancel(); activeAiCall = null; if (listening) recognizer?.cancel(); handler.removeCallbacksAndMessages(null); stopForeground(STOP_FOREGROUND_REMOVE); stopSelf(); return START_NOT_STICKY }
        if (intent?.action == "PRELOAD_MODEL") {
            // A newly selected file replaces the previous engine and conversation.
            localAiEngine?.release()
            localAiEngine = null
            localConversation.clear()
            localModelLoadError = null
            prepareLocalModel()
            return START_NOT_STICKY
        }
        val channel = "jarvis_agent"
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel(channel, "JARVIS", NotificationManager.IMPORTANCE_LOW))
        val stop = PendingIntent.getService(this, 1, Intent(this, AgentService::class.java).setAction("STOP"), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val launch = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val notification = Notification.Builder(this, channel).setContentIntent(launch).setSmallIcon(android.R.drawable.ic_btn_speak_now).setContentTitle("JARVIS активен").setContentText("Агент включён вручную").addAction(Notification.Action.Builder(null, "Выключить", stop).build()).build()
        startForeground(1, notification)
        if (!active) { active = true; running = true; sendBroadcast(Intent("ru.kadrai.app.AGENT_STOPPED").setPackage(packageName)); wakeLock = (getSystemService(POWER_SERVICE) as PowerManager).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "JARVIS:Agent"); wakeLock?.acquire(); tts = TextToSpeech(this) { code -> if (code == TextToSpeech.SUCCESS) tts?.language = Locale.forLanguageTag("ru-RU") }; prepareLocalModel(); listen() }
        return START_NOT_STICKY
    }
    private fun listen() {
        if (!active || waitingForSpeech || listening) return
        handler.removeCallbacks(retry)
        if (wakeLock?.isHeld == false) {
            try { wakeLock?.acquire() } catch (_: Exception) {}
        }
        try {
            if (android.os.Build.VERSION.SDK_INT < 31 || !SpeechRecognizer.isOnDeviceRecognitionAvailable(this)) {
                active = false
                running = false
                reportVoiceStatus("Офлайн-распознавание речи недоступно")
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
                return
            }
            recognizer = (recognizer ?: SpeechRecognizer.createOnDeviceSpeechRecognizer(this)).also { r ->
                r.setRecognitionListener(object : RecognitionListener {
                    override fun onReadyForSpeech(params: Bundle?) { reportVoiceStatus("Микрофон слушает") }
                    override fun onBeginningOfSpeech() {}
                    override fun onRmsChanged(rmsdB: Float) {}
                    override fun onBufferReceived(buffer: ByteArray?) {}
                    override fun onEndOfSpeech() {}
                    override fun onError(error: Int) {
                        if (recognizer !== r) return
                        discardRecognizer(r)
                        if (waitingForSpeech || !active) return
                        val reason = when (error) {
                            SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "Речь не распознана"
                            SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> "Распознаватель занят"
                            SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "Нет разрешения на микрофон"
                            SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> "Ошибка службы распознавания"
                            SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED -> "Русский язык не поддерживается службой распознавания"
                            SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE -> "Скачай русский язык для офлайн-распознавания"
                            SpeechRecognizer.ERROR_SERVER_DISCONNECTED -> "Служба распознавания отключилась"
                            else -> "Ошибка распознавания ($error)"
                        }
                        reportVoiceStatus(reason)
                        if (error == SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS || error == SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED || error == SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE) {
                            active = false
                            running = false
                            stopForeground(STOP_FOREGROUND_REMOVE)
                            stopSelf()
                            return
                        }
                        handler.postDelayed(retry, when (error) {
                            SpeechRecognizer.ERROR_RECOGNIZER_BUSY, SpeechRecognizer.ERROR_CLIENT -> 5000L
                            SpeechRecognizer.ERROR_SERVER_DISCONNECTED -> 10000L
                            else -> 3000L
                        })
                    }
                    override fun onResults(results: Bundle?) {
                        if (recognizer !== r || !active) return
                        discardRecognizer(r)
                        val alternatives = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION).orEmpty()
                        val wake = Regex("(?iu)\\b(джарвис|джарвес|джарвиз|джервис|джервес|джарвису|джарвисом|джар вис|джар вес|жарвис|jarvis)\\b")
                        val phrase = alternatives.firstOrNull { wake.containsMatchIn(it) } ?: alternatives.firstOrNull().orEmpty()
                        reportVoiceStatus(if (phrase.isBlank()) "Речь не распознана" else "Распознано: $phrase")
                        if (commandMode && phrase.isBlank()) {
                            reportVoiceStatus("Команда не распознана, попробуй ещё раз")
                        } else if (commandMode) {
                            handler.removeCallbacks(commandTimeout)
                            getSystemService(NotificationManager::class.java).cancel(2)
                            executeCommand(phrase.replaceFirst(wake, "").trim(' ', ',', '.', '!', ':'))
                        } else if (wake.containsMatchIn(phrase)) {
                            enterCommandMode()
                            val command = phrase.substring(wake.find(phrase)?.range?.last?.plus(1) ?: 0).trim(' ', ',', '.', '!', ':')
                            if (command.isNotEmpty()) executeCommand(command) else {
                                enterCommandMode()
                                handler.removeCallbacks(commandTimeout)
                                // Диалог остаётся активным до команды отбоя.
                                getSystemService(NotificationManager::class.java).notify(
                                    2,
                                    Notification.Builder(this@AgentService, "jarvis_agent")
                                        .setSmallIcon(android.R.drawable.ic_btn_speak_now)
                                        .setContentTitle("JARVIS")
                                        .setContentText("Слушаю команду")
                                        .build()
                                )
                            }
                        }
                        if (active && !waitingForSpeech) handler.postDelayed(retry, 350)
                    }
                    override fun onPartialResults(partialResults: Bundle?) {}
                    override fun onEvent(eventType: Int, params: Bundle?) {}
                })
                val request = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                    .putExtra(RecognizerIntent.EXTRA_LANGUAGE, "ru-RU")
                    .putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, "ru-RU")
                    .putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, false)
                    // Keep one recognition session open through ordinary pauses. This avoids
                    // repeatedly opening/closing the microphone and reduces system start beeps.
                    .putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 6000)
                    .putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 4000)
                    .putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_MINIMUM_LENGTH_MILLIS, 500)
                    .putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
                listening = true
                r.startListening(request)
            }
        } catch (_: SecurityException) {
            discardRecognizer()
            listening = false
            reportVoiceStatus("Нет разрешения на микрофон")
            active = false
            running = false
            stopSelf()
        } catch (e: Exception) {
            discardRecognizer()
            listening = false
            reportVoiceStatus("Не удалось запустить распознавание: ${e.message ?: "ошибка"}")
            if (active) handler.postDelayed(retry, 1500)
        }
    }
    private fun executeCommand(raw: String) {
        reportVoiceStatus("Выполняю: $raw")
        if (raw.isBlank()) return
        val command = raw.lowercase(Locale.ROOT)
        when {
            command in setOf("что на экране", "прочитай экран", "опиши экран") -> speak(ScreenAgent.instance?.describeScreen() ?: "Включи управление экраном в специальных возможностях.")
            command in setOf("нажми первый", "выбери первый", "открой первый", "нажми первый пункт", "выбери первый пункт", "открой первый пункт", "нажми второй", "выбери второй", "открой второй", "нажми второй пункт", "выбери второй пункт", "открой второй пункт", "нажми третий", "выбери третий", "открой третий", "нажми третий пункт", "выбери третий пункт", "открой третий пункт") -> {
                val ordinal = when { command.contains("первый") -> 0; command.contains("второй") -> 1; else -> 2 }
                speak(ScreenAgent.instance?.clickOrdinal(ordinal) ?: "Включи управление экраном в специальных возможностях.")
            }
            command == "назад" || command == "вернись назад" -> speak(ScreenAgent.instance?.back() ?: "Включи управление экраном в специальных возможностях.")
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
            command.contains("открой телефонную книгу") || command.contains("открой контакты") -> open(Intent(Intent.ACTION_VIEW, android.provider.ContactsContract.Contacts.CONTENT_URI))
            command.contains("открой настройки") -> open(Intent(Settings.ACTION_SETTINGS))
            command.contains("открой wi-fi") || command.contains("открой вайфай") -> open(Intent(Settings.ACTION_WIFI_SETTINGS))
            command.contains("открой bluetooth") || command.contains("открой блютуз") -> open(Intent(Settings.ACTION_BLUETOOTH_SETTINGS))
            command.contains("открой камеру") -> open(Intent("android.media.action.IMAGE_CAPTURE"))
            command.contains("который час") || command.contains("сколько времени") -> speak("Сейчас " + java.text.SimpleDateFormat("HH:mm", Locale.getDefault()).format(java.util.Date()))
            command.contains("какая дата") || command.contains("какое сегодня число") || command.contains("сегодняшняя дата") -> speak(java.text.SimpleDateFormat("d MMMM yyyy года", Locale.forLanguageTag("ru-RU")).format(java.util.Date()))
            command.contains("заряд батареи") || command.contains("сколько батареи") || command.contains("уровень заряда") -> {
                val battery = (getSystemService(BATTERY_SERVICE) as android.os.BatteryManager)
                    .getIntProperty(android.os.BatteryManager.BATTERY_PROPERTY_CAPACITY)
                speak(if (battery in 0..100) "Заряд батареи $battery процентов" else "Не удалось определить заряд батареи")
            }
            command.contains("помощь") || command.contains("что ты умеешь") || command.contains("список команд") -> speak("Я умею открывать настройки, Wi-Fi, Bluetooth, камеру, YouTube и браузер; сообщать время, дату и заряд батареи; управлять громкостью и искать информацию в интернете.")
            command.contains("открой youtube") || command.contains("открой ютуб") -> open(Intent(Intent.ACTION_VIEW, Uri.parse("https://www.youtube.com")))
            command.contains("открой браузер") || command.contains("открой интернет") -> open(Intent(Intent.ACTION_VIEW, Uri.parse("https://www.google.com")))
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

    private fun prepareLocalModel() {
        val uri = getSharedPreferences("jarvis_local_ai", MODE_PRIVATE).getString("model_uri", null) ?: return
        if (localAiEngine?.isReady == true || localAiEngine?.isLoading == true) return
        reportModelStatus("Загрузка модели…")
        val engine = localAiEngine ?: LocalAiEngine(this).also { localAiEngine = it }
        engine.load(uri, onReady = {
            handler.post { localModelLoadError = null; reportModelStatus("Нейросеть загружена и готова") }
        }, onError = { reason ->
            handler.post { localModelLoadError = reason; reportModelStatus("Ошибка загрузки: $reason") }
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
            localConversation.add("system" to """Ты JARVIS, русскоязычный голосовой ИИ-помощник. Понимай естественную речь и контекст.
                |Отвечай только одним валидным JSON без Markdown.
                |Обычный ответ: {"kind":"answer","say":"текст"}.
                |Действие: {"kind":"action","action":"ИМЯ","say":"подтверждение"}.
                |Разрешены только: volume_down, volume_up, open_settings, open_wifi, open_bluetooth, open_camera, open_youtube, open_browser, tell_time, tell_date, tell_battery, web_search.
                |Для web_search добавь query. Если не уверен или действие не разрешено, задай уточняющий вопрос через kind=answer.
                |Определяй намерение по смыслу, не по точному совпадению слов. Разговорные синонимы и ошибки распознавания учитывай по контексту.
                |«открой фотик», «включи фотоаппарат», «хочу сфотографировать», «сделай фотку» означают open_camera, если речь о камере телефона. Не путай с поиском фотографий.
                |«сделай погромче» означает volume_up, «убавь звук» означает volume_down. «сколько процентов осталось» после вопроса о батарее означает tell_battery.
                |Не выполняй неоднозначные действия по догадке. Обычные вопросы не превращай в управление телефоном.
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
        handler.removeCallbacks(retry)
        if (listening) recognizer?.cancel()
        listening = false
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
                if (active) speak("Ошибка локального ИИ: $message")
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
        handler.removeCallbacks(retry)
        if (listening) recognizer?.cancel()
        listening = false
        activeAiCall = OnlineAiClient.send(this, onlineConversation, object : OnlineAiClient.Listener {
            override fun onResponse(text: String) {
                handler.post {
                    activeAiCall = null
                    if (!active || requestToken != aiRequestGeneration) return@post
                    handler.removeCallbacks(aiTimeout)
                    onlineConversation.add(OnlineAiClient.Message("assistant", text))
                    processAiResponse(text)
                }
            }
            override fun onError(message: String) {
                handler.post {
                    activeAiCall = null
                    if (requestToken != aiRequestGeneration) return@post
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
            speak(raw.trim().ifBlank { "Не удалось получить ответ от модели." })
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
        handler.removeCallbacks(retry)
        waitingForSpeech = true
        // Do not cancel and then reuse the same SpeechRecognizer instance.
        discardRecognizer()
        tts?.setOnUtteranceProgressListener(object : android.speech.tts.UtteranceProgressListener() {
            override fun onStart(id: String?) {}
            override fun onDone(id: String?) { handler.post { if (active && generation == speechGeneration) { waitingForSpeech = false; listen() } } }
            @Deprecated("Deprecated in Java") override fun onError(id: String?) { onDone(id) }
        })
        if (tts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, "jarvis") != TextToSpeech.SUCCESS) { waitingForSpeech = false; handler.postDelayed({ listen() }, 500) }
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
        discardRecognizer()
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
