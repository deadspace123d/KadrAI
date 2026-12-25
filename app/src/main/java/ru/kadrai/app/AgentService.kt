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
        @Volatile var modelStatus = "Ð¤Ð°Ð¹Ð» Ð²ÑÐ±ÑÐ°Ð½, Ð¼Ð¾Ð´ÐµÐ»Ñ ÐµÑÑ Ð½Ðµ Ð·Ð°Ð³ÑÑÐ¶ÐµÐ½Ð°"
        @Volatile var voiceStatus = "ÐÐ¸ÐºÑÐ¾ÑÐ¾Ð½ Ð²ÑÐºÐ»ÑÑÐµÐ½"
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
        if (uri == loadedModelUri && localAiEngine?.isReady == true) { reportModelStatus("ÐÐµÐ¹ÑÐ¾ÑÐµÑÑ Ð·Ð°Ð³ÑÑÐ¶ÐµÐ½Ð° Ð¸ Ð³Ð¾ÑÐ¾Ð²Ð°"); return }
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
            speak("ÐÐ±ÑÐ°Ð±Ð¾ÑÐºÐ° Ð·Ð°Ð½ÑÐ»Ð° ÑÐ»Ð¸ÑÐºÐ¾Ð¼ Ð¼Ð½Ð¾Ð³Ð¾ Ð²ÑÐµÐ¼ÐµÐ½Ð¸. ÐÐ¾Ð´ÐµÐ»Ñ Ð¼Ð¾Ð¶ÐµÑ ÐµÑÑ Ð·Ð°Ð²ÐµÑÑÐ°ÑÑ Ð¿ÑÐµÐ´ÑÐ´ÑÑÐ¸Ð¹ Ð·Ð°Ð¿ÑÐ¾Ñ.")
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
        val notification = Notification.Builder(this, channel).setContentIntent(launch).setSmallIcon(android.R.drawable.ic_btn_speak_now).setContentTitle("JARVIS Ð°ÐºÑÐ¸Ð²ÐµÐ½").setContentText("ÐÐ³ÐµÐ½Ñ Ð²ÐºÐ»ÑÑÑÐ½ Ð²ÑÑÑÐ½ÑÑ").addAction(Notification.Action.Builder(null, "ÐÑÐºÐ»ÑÑÐ¸ÑÑ", stop).build()).build()
        startForeground(1, notification)
        if (!active) { active = true; running = true; sendBroadcast(Intent("ru.kadrai.app.AGENT_STOPPED").setPackage(packageName)); wakeLock = (getSystemService(POWER_SERVICE) as PowerManager).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "JARVIS:Agent"); wakeLock?.acquire(); tts = TextToSpeech(this) { code -> if (code == TextToSpeech.SUCCESS) tts?.language = Locale.forLanguageTag("ru-RU"); tts?.setSpeechRate(0.94f); tts?.setPitch(0.88f) }; prepareLocalModel(); listen() }
        return START_NOT_STICKY
    }
    private fun listen() {
        if (!active || waitingForSpeech) return
        val engine = voiceEngine
        if (engine != null) { engine.pause(false); reportVoiceStatus("ÐÐ¸ÐºÑÐ¾ÑÐ¾Ð½ ÑÐ»ÑÑÐ°ÐµÑ Ð½ÐµÐ¿ÑÐµÑÑÐ²Ð½Ð¾"); return }
        reportVoiceStatus("ÐÐ¾Ð´Ð³Ð¾ÑÐ¾Ð²ÐºÐ° Ð¾ÑÐ»Ð°Ð¹Ð½-ÑÐ°ÑÐ¿Ð¾Ð·Ð½Ð°Ð²Ð°Ð½Ð¸Ñâ¦")
        lateinit var created: VoskVoiceEngine
        created = VoskVoiceEngine(this, object : VoskVoiceEngine.Callback {
            override fun status(value: String) { if (active && voiceEngine === created) reportVoiceStatus(value) }
            override fun text(value: String) { handler.post { if (active && voiceEngine === created && !waitingForSpeech) handleRecognizedPhrase(value) } }
            override fun error(value: String) {
                handler.post {
                    if (active && voiceEngine === created) {
                        reportVoiceStatus("ÐÑÐ¸Ð±ÐºÐ° ÑÐ°ÑÐ¿Ð¾Ð·Ð½Ð°Ð²Ð°Ð½Ð¸Ñ: $value")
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
        val wake = Regex("(?iu)\\b(Ð´Ð¶Ð°ÑÐ²Ð¸Ñ|Ð´Ð¶Ð°ÑÐ²ÐµÑ|Ð´Ð¶Ð°ÑÐ²Ð¸Ð·|Ð´Ð¶ÐµÑÐ²Ð¸Ñ|Ð´Ð¶ÐµÑÐ²ÐµÑ|Ð´Ð¶Ð°ÑÐ²Ð¸ÑÑ|Ð´Ð¶Ð°ÑÐ²Ð¸ÑÐ¾Ð¼|Ð´Ð¶Ð°Ñ Ð²Ð¸Ñ|Ð´Ð¶Ð°Ñ Ð²ÐµÑ|Ð¶Ð°ÑÐ²Ð¸Ñ|jarvis)\\b")
        reportVoiceStatus(if (phrase.isBlank()) "Ð ÐµÑÑ Ð½Ðµ ÑÐ°ÑÐ¿Ð¾Ð·Ð½Ð°Ð½Ð°" else "Ð Ð°ÑÐ¿Ð¾Ð·Ð½Ð°Ð½Ð¾: $phrase")
        if (commandMode) {
            if (phrase.isBlank()) { reportVoiceStatus("ÐÐ¾Ð¼Ð°Ð½Ð´Ð° Ð½Ðµ ÑÐ°ÑÐ¿Ð¾Ð·Ð½Ð°Ð½Ð°, Ð¿Ð¾Ð¿ÑÐ¾Ð±ÑÐ¹ ÐµÑÑ ÑÐ°Ð·"); return }
            handler.removeCallbacks(commandTimeout)
            getSystemService(NotificationManager::class.java).cancel(2)
            executeCommand(phrase.replaceFirst(wake, "").trim(' ', ',', '.', '!', ':'))
        } else if (wake.containsMatchIn(phrase)) {
            enterCommandMode()
            val command = phrase.substring(wake.find(phrase)?.range?.last?.plus(1) ?: 0).trim(' ', ',', '.', '!', ':')
            if (command.isNotEmpty()) executeCommand(command) else {
                getSystemService(NotificationManager::class.java).notify(2,
                    Notification.Builder(this, "jarvis_agent").setSmallIcon(android.R.drawable.ic_btn_speak_now)
                        .setContentTitle("JARVIS").setContentText("Ð¡Ð»ÑÑÐ°Ñ ÐºÐ¾Ð¼Ð°Ð½Ð´Ñ").build())
            }
        }
    }

    private fun executeCommand(raw: String) {
        if (!active || waitingForSpeech) return
        try { executeCommandInternal(raw) } catch (e: Exception) {
            speak("ÐÐµ ÑÐ´Ð°Ð»Ð¾ÑÑ Ð²ÑÐ¿Ð¾Ð»Ð½Ð¸ÑÑ ÐºÐ¾Ð¼Ð°Ð½Ð´Ñ. ÐÐ¾Ð¿ÑÐ¾Ð±ÑÐ¹ ÐµÑÑ ÑÐ°Ð·.")
        }
    }

    private fun executeCommandInternal(raw: String) {
        reportVoiceStatus("ÐÑÐ¿Ð¾Ð»Ð½ÑÑ: $raw")
        if (raw.isBlank()) return
        handler.removeCallbacks(commandTimeout)
        val command = raw.lowercase(Locale.ROOT).replace(Regex("[^\\p{L}\\p{N}]+"), " ").trim().replace(Regex("^(Ð¿Ð¾Ð¶Ð°Ð»ÑÐ¹ÑÑÐ°|Ð¼Ð¾Ð¶ÐµÑÑ|Ð½Ðµ Ð¼Ð¾Ð³ Ð±Ñ ÑÑ|Ð´Ð°Ð²Ð°Ð¹|Ð±ÑÐ´Ñ Ð´Ð¾Ð±Ñ)\\s+"), "")
        when {
            command in setOf("ÑÑÐ¾ Ð½Ð° ÑÐºÑÐ°Ð½Ðµ", "Ð¿ÑÐ¾ÑÐ¸ÑÐ°Ð¹ ÑÐºÑÐ°Ð½", "Ð¾Ð¿Ð¸ÑÐ¸ ÑÐºÑÐ°Ð½") -> speak(ScreenAgent.instance?.describeScreen() ?: "ÐÐºÐ»ÑÑÐ¸ ÑÐ¿ÑÐ°Ð²Ð»ÐµÐ½Ð¸Ðµ ÑÐºÑÐ°Ð½Ð¾Ð¼ Ð² ÑÐ¿ÐµÑÐ¸Ð°Ð»ÑÐ½ÑÑ Ð²Ð¾Ð·Ð¼Ð¾Ð¶Ð½Ð¾ÑÑÑÑ.")
            command in setOf("Ð½Ð°Ð¶Ð¼Ð¸ Ð¿ÐµÑÐ²ÑÐ¹", "Ð²ÑÐ±ÐµÑÐ¸ Ð¿ÐµÑÐ²ÑÐ¹", "Ð¾ÑÐºÑÐ¾Ð¹ Ð¿ÐµÑÐ²ÑÐ¹", "Ð½Ð°Ð¶Ð¼Ð¸ Ð¿ÐµÑÐ²ÑÐ¹ Ð¿ÑÐ½ÐºÑ", "Ð²ÑÐ±ÐµÑÐ¸ Ð¿ÐµÑÐ²ÑÐ¹ Ð¿ÑÐ½ÐºÑ", "Ð¾ÑÐºÑÐ¾Ð¹ Ð¿ÐµÑÐ²ÑÐ¹ Ð¿ÑÐ½ÐºÑ", "Ð½Ð°Ð¶Ð¼Ð¸ Ð²ÑÐ¾ÑÐ¾Ð¹", "Ð²ÑÐ±ÐµÑÐ¸ Ð²ÑÐ¾ÑÐ¾Ð¹", "Ð¾ÑÐºÑÐ¾Ð¹ Ð²ÑÐ¾ÑÐ¾Ð¹", "Ð½Ð°Ð¶Ð¼Ð¸ Ð²ÑÐ¾ÑÐ¾Ð¹ Ð¿ÑÐ½ÐºÑ", "Ð²ÑÐ±ÐµÑÐ¸ Ð²ÑÐ¾ÑÐ¾Ð¹ Ð¿ÑÐ½ÐºÑ", "Ð¾ÑÐºÑÐ¾Ð¹ Ð²ÑÐ¾ÑÐ¾Ð¹ Ð¿ÑÐ½ÐºÑ", "Ð½Ð°Ð¶Ð¼Ð¸ ÑÑÐµÑÐ¸Ð¹", "Ð²ÑÐ±ÐµÑÐ¸ ÑÑÐµÑÐ¸Ð¹", "Ð¾ÑÐºÑÐ¾Ð¹ ÑÑÐµÑÐ¸Ð¹", "Ð½Ð°Ð¶Ð¼Ð¸ ÑÑÐµÑÐ¸Ð¹ Ð¿ÑÐ½ÐºÑ", "Ð²ÑÐ±ÐµÑÐ¸ ÑÑÐµÑÐ¸Ð¹ Ð¿ÑÐ½ÐºÑ", "Ð¾ÑÐºÑÐ¾Ð¹ ÑÑÐµÑÐ¸Ð¹ Ð¿ÑÐ½ÐºÑ") -> {
                val ordinal = when { command.contains("Ð¿ÐµÑÐ²ÑÐ¹") -> 0; command.contains("Ð²ÑÐ¾ÑÐ¾Ð¹") -> 1; else -> 2 }
                speak(ScreenAgent.instance?.clickOrdinal(ordinal) ?: "ÐÐºÐ»ÑÑÐ¸ ÑÐ¿ÑÐ°Ð²Ð»ÐµÐ½Ð¸Ðµ ÑÐºÑÐ°Ð½Ð¾Ð¼ Ð² ÑÐ¿ÐµÑÐ¸Ð°Ð»ÑÐ½ÑÑ Ð²Ð¾Ð·Ð¼Ð¾Ð¶Ð½Ð¾ÑÑÑÑ.")
            }
            command == "Ð½Ð°Ð·Ð°Ð´" || command == "Ð²ÐµÑÐ½Ð¸ÑÑ Ð½Ð°Ð·Ð°Ð´" -> speak(ScreenAgent.instance?.back() ?: "ÐÐºÐ»ÑÑÐ¸ ÑÐ¿ÑÐ°Ð²Ð»ÐµÐ½Ð¸Ðµ ÑÐºÑÐ°Ð½Ð¾Ð¼ Ð² ÑÐ¿ÐµÑÐ¸Ð°Ð»ÑÐ½ÑÑ Ð²Ð¾Ð·Ð¼Ð¾Ð¶Ð½Ð¾ÑÑÑÑ.")
            isScrollDownCommand(command.trimEnd('.', '!', '?', ',')) -> speak(ScreenAgent.instance?.scroll(true) ?: "ÐÐºÐ»ÑÑÐ¸ ÑÐ¿ÑÐ°Ð²Ð»ÐµÐ½Ð¸Ðµ ÑÐºÑÐ°Ð½Ð¾Ð¼ Ð² ÑÐ¿ÐµÑÐ¸Ð°Ð»ÑÐ½ÑÑ Ð²Ð¾Ð·Ð¼Ð¾Ð¶Ð½Ð¾ÑÑÑÑ.")
            isScrollUpCommand(command.trimEnd('.', '!', '?', ',')) -> speak(ScreenAgent.instance?.scroll(false) ?: "ÐÐºÐ»ÑÑÐ¸ ÑÐ¿ÑÐ°Ð²Ð»ÐµÐ½Ð¸Ðµ ÑÐºÑÐ°Ð½Ð¾Ð¼ Ð² ÑÐ¿ÐµÑÐ¸Ð°Ð»ÑÐ½ÑÑ Ð²Ð¾Ð·Ð¼Ð¾Ð¶Ð½Ð¾ÑÑÑÑ.")
            command.contains("Ð¾ÑÐºÑÐ¾Ð¹ ÑÐµÐ»ÐµÑÐ¾Ð½Ð½ÑÑ ÐºÐ½Ð¸Ð³Ñ") || command.contains("Ð¾ÑÐºÑÐ¾Ð¹ ÐºÐ¾Ð½ÑÐ°ÐºÑÑ") -> open(Intent(Intent.ACTION_VIEW, android.provider.ContactsContract.Contacts.CONTENT_URI))
            command in setOf("Ð¾ÑÐºÑÐ¾Ð¹ Ð½Ð°ÑÑÑÐ¾Ð¹ÐºÐ¸", "Ð¾ÑÐºÑÐ¾Ð¹ Ð¿ÑÐ¸Ð»Ð¾Ð¶ÐµÐ½Ð¸Ðµ Ð½Ð°ÑÑÑÐ¾Ð¹ÐºÐ¸", "Ð¿ÐµÑÐµÐ¹Ð´Ð¸ Ð² Ð½Ð°ÑÑÑÐ¾Ð¹ÐºÐ¸", "Ð·Ð°Ð¹Ð´Ð¸ Ð² Ð½Ð°ÑÑÑÐ¾Ð¹ÐºÐ¸", "Ð·Ð°Ð¿ÑÑÑÐ¸ Ð½Ð°ÑÑÑÐ¾Ð¹ÐºÐ¸", "Ð¿Ð¾ÐºÐ°Ð¶Ð¸ Ð½Ð°ÑÑÑÐ¾Ð¹ÐºÐ¸") -> open(Intent(Settings.ACTION_SETTINGS))
            command in setOf("Ð¾ÑÐºÑÐ¾Ð¹ Ð¾ ÑÐµÐ»ÐµÑÐ¾Ð½Ðµ", "Ð¾ÑÐºÑÐ¾Ð¹ Ð¿ÑÐ½ÐºÑ Ð¾ ÑÐµÐ»ÐµÑÐ¾Ð½Ðµ", "Ð¾ÑÐºÑÐ¾Ð¹ ÑÐ°Ð·Ð´ÐµÐ» Ð¾ ÑÐµÐ»ÐµÑÐ¾Ð½Ðµ", "Ð¿ÐµÑÐµÐ¹Ð´Ð¸ Ð² Ð¾ ÑÐµÐ»ÐµÑÐ¾Ð½Ðµ", "Ð¿Ð¾ÐºÐ°Ð¶Ð¸ Ð¾ ÑÐµÐ»ÐµÑÐ¾Ð½Ðµ") -> open(Intent(Settings.ACTION_DEVICE_INFO_SETTINGS))
            command.contains("Ð¾ÑÐºÑÐ¾Ð¹ wi-fi") || command.contains("Ð¾ÑÐºÑÐ¾Ð¹ Ð²Ð°Ð¹ÑÐ°Ð¹") -> open(Intent(Settings.ACTION_WIFI_SETTINGS))
            command.contains("Ð¾ÑÐºÑÐ¾Ð¹ bluetooth") || command.contains("Ð¾ÑÐºÑÐ¾Ð¹ Ð±Ð»ÑÑÑÐ·") -> open(Intent(Settings.ACTION_BLUETOOTH_SETTINGS))
            command.contains("Ð¾ÑÐºÑÐ¾Ð¹ ÐºÐ°Ð¼ÐµÑÑ") -> open(Intent("android.media.action.IMAGE_CAPTURE"))
            command.contains("Ð¾ÑÐºÑÐ¾Ð¹ youtube") || command.contains("Ð¾ÑÐºÑÐ¾Ð¹ ÑÑÑÐ±") -> open(Intent(Intent.ACTION_VIEW, Uri.parse("https://www.youtube.com")))
            command.contains("Ð¾ÑÐºÑÐ¾Ð¹ Ð±ÑÐ°ÑÐ·ÐµÑ") || command.contains("Ð¾ÑÐºÑÐ¾Ð¹ Ð¸Ð½ÑÐµÑÐ½ÐµÑ") -> open(Intent(Intent.ACTION_VIEW, Uri.parse("https://www.google.com")))
            command in setOf("Ð´Ð¾Ð¼Ð¾Ð¹", "Ð½Ð° Ð³Ð»Ð°Ð²Ð½ÑÐ¹ ÑÐºÑÐ°Ð½", "Ð²ÑÐ²ÐµÐ´Ð¸ Ð½Ð° Ð³Ð»Ð°Ð²Ð½ÑÐ¹ ÑÐºÑÐ°Ð½", "Ð²ÐµÑÐ½Ð¸ÑÑ Ð½Ð° Ð³Ð»Ð°Ð²Ð½ÑÐ¹ ÑÐºÑÐ°Ð½") -> open(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME))
            command.startsWith("Ð²ÑÐ±ÐµÑÐ¸ Ð¿ÑÐ½ÐºÑ ") || command.startsWith("Ð½Ð°Ð¶Ð¼Ð¸ ") ||
                command.startsWith("Ð¾ÑÐºÑÐ¾Ð¹ Ð¿ÑÐ½ÐºÑ ") || command.startsWith("Ð¾ÑÐºÑÐ¾Ð¹ ÑÐ°Ð·Ð´ÐµÐ» ") ||
                command.startsWith("Ð¾ÑÐºÑÐ¾Ð¹ ") || command.startsWith("Ð¿ÐµÑÐµÐ¹Ð´Ð¸ Ð² ") ||
                command.startsWith("Ð¿Ð¾ÐºÐ°Ð¶Ð¸ ") || command.startsWith("Ð·Ð°Ð¹Ð´Ð¸ Ð² ") -> {
                val label = command.replace(
                    Regex("^(Ð²ÑÐ±ÐµÑÐ¸ Ð¿ÑÐ½ÐºÑ|Ð½Ð°Ð¶Ð¼Ð¸|Ð¾ÑÐºÑÐ¾Ð¹ Ð¿ÑÐ½ÐºÑ|Ð¾ÑÐºÑÐ¾Ð¹ ÑÐ°Ð·Ð´ÐµÐ»|Ð¾ÑÐºÑÐ¾Ð¹|Ð¿ÐµÑÐµÐ¹Ð´Ð¸ Ð²|Ð¿Ð¾ÐºÐ°Ð¶Ð¸|Ð·Ð°Ð¹Ð´Ð¸ Ð²)\\s+"), ""
                )
                speak(ScreenAgent.instance?.clickLabel(label) ?: "ÐÐºÐ»ÑÑÐ¸ ÑÐ¿ÑÐ°Ð²Ð»ÐµÐ½Ð¸Ðµ ÑÐºÑÐ°Ð½Ð¾Ð¼ Ð² ÑÐ¿ÐµÑÐ¸Ð°Ð»ÑÐ½ÑÑ Ð²Ð¾Ð·Ð¼Ð¾Ð¶Ð½Ð¾ÑÑÑÑ.")
            }
            command.matches(Regex("^(Ð´Ð¶Ð°ÑÐ²Ð¸Ñ[, ]*)?(Ð¾ÑÐ±Ð¾Ð¹|ÑÐ¿Ð°ÑÑ|Ð¾ÑÐ¼ÐµÐ½Ð°|ÑÑÐ¾Ð¿)[.! ]*$")) -> { leaveCommandMode(); speak("ÐÐµÑÐµÑÐ¾Ð¶Ñ Ð² ÑÐµÐ¶Ð¸Ð¼ Ð¾Ð¶Ð¸Ð´Ð°Ð½Ð¸Ñ.") }
            command.contains("ÐºÐ¾ÑÐ¾ÑÑÐ¹ ÑÐ°Ñ") || command.contains("ÑÐºÐ¾Ð»ÑÐºÐ¾ Ð²ÑÐµÐ¼ÐµÐ½Ð¸") -> speak("Ð¡ÐµÐ¹ÑÐ°Ñ " + java.text.SimpleDateFormat("HH:mm", Locale.getDefault()).format(java.util.Date()))
            command.contains("ÐºÐ°ÐºÐ°Ñ Ð´Ð°ÑÐ°") || command.contains("ÐºÐ°ÐºÐ¾Ðµ ÑÐµÐ³Ð¾Ð´Ð½Ñ ÑÐ¸ÑÐ»Ð¾") || command.contains("ÑÐµÐ³Ð¾Ð´Ð½ÑÑÐ½ÑÑ Ð´Ð°ÑÐ°") -> speak(java.text.SimpleDateFormat("d MMMM yyyy Ð³Ð¾Ð´Ð°", Locale.forLanguageTag("ru-RU")).format(java.util.Date()))
            command.contains("Ð·Ð°ÑÑÐ´ Ð±Ð°ÑÐ°ÑÐµÐ¸") || command.contains("ÑÐºÐ¾Ð»ÑÐºÐ¾ Ð±Ð°ÑÐ°ÑÐµÐ¸") || command.contains("ÑÑÐ¾Ð²ÐµÐ½Ñ Ð·Ð°ÑÑÐ´Ð°") -> {
                val battery = (getSystemService(BATTERY_SERVICE) as android.os.BatteryManager)
                    .getIntProperty(android.os.BatteryManager.BATTERY_PROPERTY_CAPACITY)
                speak(if (battery in 0..100) "ÐÐ°ÑÑÐ´ Ð±Ð°ÑÐ°ÑÐµÐ¸ $battery Ð¿ÑÐ¾ÑÐµÐ½ÑÐ¾Ð²" else "ÐÐµ ÑÐ´Ð°Ð»Ð¾ÑÑ Ð¾Ð¿ÑÐµÐ´ÐµÐ»Ð¸ÑÑ Ð·Ð°ÑÑÐ´ Ð±Ð°ÑÐ°ÑÐµÐ¸")
            }
            command.contains("Ð¿Ð¾Ð¼Ð¾ÑÑ") || command.contains("ÑÑÐ¾ ÑÑ ÑÐ¼ÐµÐµÑÑ") || command.contains("ÑÐ¿Ð¸ÑÐ¾Ðº ÐºÐ¾Ð¼Ð°Ð½Ð´") -> speak("Ð¯ ÑÐ¼ÐµÑ Ð¾ÑÐºÑÑÐ²Ð°ÑÑ Ð½Ð°ÑÑÑÐ¾Ð¹ÐºÐ¸, Wi-Fi, Bluetooth, ÐºÐ°Ð¼ÐµÑÑ, YouTube Ð¸ Ð±ÑÐ°ÑÐ·ÐµÑ; ÑÐ¾Ð¾Ð±ÑÐ°ÑÑ Ð²ÑÐµÐ¼Ñ, Ð´Ð°ÑÑ Ð¸ Ð·Ð°ÑÑÐ´ Ð±Ð°ÑÐ°ÑÐµÐ¸; ÑÐ¿ÑÐ°Ð²Ð»ÑÑÑ Ð³ÑÐ¾Ð¼ÐºÐ¾ÑÑÑÑ Ð¸ Ð¸ÑÐºÐ°ÑÑ Ð¸Ð½ÑÐ¾ÑÐ¼Ð°ÑÐ¸Ñ Ð² Ð¸Ð½ÑÐµÑÐ½ÐµÑÐµ.")
            command.contains("Ð³ÑÐ¾Ð¼ÑÐµ") || command.contains("Ð¿ÑÐ¸Ð±Ð°Ð²Ñ Ð·Ð²ÑÐº") || command.contains("Ð´Ð¾Ð±Ð°Ð²Ñ Ð·Ð²ÑÐº") || command.contains("ÑÐ²ÐµÐ»Ð¸ÑÑ Ð·Ð²ÑÐº") || command.contains("ÑÐ²ÐµÐ»Ð¸ÑÑ Ð³ÑÐ¾Ð¼ÐºÐ¾ÑÑÑ") -> {
                (getSystemService(AUDIO_SERVICE) as android.media.AudioManager)
                    .adjustStreamVolume(android.media.AudioManager.STREAM_MUSIC, android.media.AudioManager.ADJUST_RAISE, android.media.AudioManager.FLAG_SHOW_UI)
            }
            command.contains("ÑÐ¸ÑÐµ") || command.contains("Ð¿ÑÐ¸Ð³Ð»ÑÑÐ¸ Ð·Ð²ÑÐº") || command.contains("ÑÐ±Ð°Ð²Ñ Ð³ÑÐ¾Ð¼ÐºÐ¾ÑÑÑ") || command.contains("ÑÐ±Ð°Ð²Ñ Ð·Ð²ÑÐº") || command.contains("ÑÐ±ÐµÑÐ¸ Ð³ÑÐ¾Ð¼ÐºÐ¾ÑÑÑ") || command.contains("ÑÐ¼ÐµÐ½ÑÑÐ¸ Ð·Ð²ÑÐº") || command.contains("ÑÐ¼ÐµÐ½ÑÑÐ¸ Ð³ÑÐ¾Ð¼ÐºÐ¾ÑÑÑ") || command.contains("ÑÐ½Ð¸Ð·Ñ Ð³ÑÐ¾Ð¼ÐºÐ¾ÑÑÑ") -> {
                (getSystemService(AUDIO_SERVICE) as android.media.AudioManager)
                    .adjustStreamVolume(android.media.AudioManager.STREAM_MUSIC, android.media.AudioManager.ADJUST_LOWER, android.media.AudioManager.FLAG_SHOW_UI)
            }
            command.contains("Ð¿Ð¾Ð¸ÑÐº") -> {
                if (!AiConfigStore.isOnlineEnabled(this)) {
                    speak("ÐÐ»Ñ Ð¿Ð¾Ð¸ÑÐºÐ° Ð² Ð¸Ð½ÑÐµÑÐ½ÐµÑÐµ ÑÐ½Ð°ÑÐ°Ð»Ð° Ð²ÐºÐ»ÑÑÐ¸ Ð¾Ð½Ð»Ð°Ð¹Ð½-ÑÐµÐ¶Ð¸Ð¼.")
                } else {
                    val query = raw.replace(Regex("(?iu)^.*?Ð¿Ð¾Ð¸ÑÐº"), "").trim()
                    if (query.isNotEmpty()) open(Intent(Intent.ACTION_VIEW, Uri.parse("https://www.google.com/search?q=" + Uri.encode(query))))
                    else speak("Ð£ÑÐ¾ÑÐ½Ð¸, ÑÑÐ¾ Ð¸Ð¼ÐµÐ½Ð½Ð¾ Ð½Ð°Ð¹ÑÐ¸.")
                }
            }
            else -> if (AiConfigStore.isOnlineEnabled(this)) askOnlineAi(raw) else askLocalAi(raw)
        }
    }

    private fun normalizeScrollCommand(command: String): String =
        command.lowercase(Locale.ROOT)
            .replace('Ñ', 'Ðµ')
            .replace(Regex("[^\\p{L}\\p{N}\\s]+"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()

    private fun isScrollDownCommand(command: String): Boolean {
        val c = normalizeScrollCommand(command)
        return Regex("^(?:(?:Ð´Ð¶Ð°ÑÐ²Ð¸Ñ )?(?:Ð¿ÑÐ¾Ð»Ð¸ÑÑÐ°Ð¹|Ð¿ÑÐ¾ÐºÑÑÑÐ¸|Ð»Ð¸ÑÑÐ°Ð½Ð¸|ÑÐ²Ð°Ð¹Ð¿Ð½Ð¸|ÑÐ²Ð°Ð¹Ð¿)\\s*(?:ÑÐºÑÐ°Ð½|ÑÑÑÐ°Ð½Ð¸ÑÑ|ÑÑÑÐ°Ð½Ð¸ÑÐºÑ)?\\s*(?:ÑÑÑÑ ÑÑÑÑ|Ð½ÐµÐ¼Ð½Ð¾Ð³Ð¾|Ð½ÐµÐ¼Ð½Ð¾Ð¶ÐºÐ¾|ÑÐ»ÐµÐ³ÐºÐ°)?\\s*(?:Ð²Ð½Ð¸Ð·|Ð½Ð¸Ð¶Ðµ)?|(?:Ð¾Ð¿ÑÑÑÐ¸|ÑÐ´Ð²Ð¸Ð½Ñ)\\s*(?:ÑÐºÑÐ°Ð½|ÑÑÑÐ°Ð½Ð¸ÑÑ)?\\s*(?:Ð²Ð½Ð¸Ð·|Ð½Ð¸Ð¶Ðµ)|(?:ÑÑÑÑ|Ð½ÐµÐ¼Ð½Ð¾Ð³Ð¾|ÐµÑÐµ) Ð½Ð¸Ð¶Ðµ)$").matches(c) &&
            (c.contains("Ð²Ð½Ð¸Ð·") || c.contains("Ð½Ð¸Ð¶Ðµ") || c.contains("Ð¿ÑÐ¾Ð»Ð¸ÑÑÐ°Ð¹") || c.contains("Ð¿ÑÐ¾ÐºÑÑÑÐ¸") || c.contains("Ð»Ð¸ÑÑÐ°Ð½Ð¸") || c.contains("ÑÐ²Ð°Ð¹Ð¿") || c == "ÑÑÑÑ Ð½Ð¸Ð¶Ðµ" || c == "Ð½ÐµÐ¼Ð½Ð¾Ð³Ð¾ Ð½Ð¸Ð¶Ðµ" || c == "ÐµÑÐµ Ð½Ð¸Ð¶Ðµ")
    }

    private fun isScrollUpCommand(command: String): Boolean {
        val c = normalizeScrollCommand(command)
        return Regex("^(?:(?:Ð´Ð¶Ð°ÑÐ²Ð¸Ñ )?(?:Ð¿ÑÐ¾Ð»Ð¸ÑÑÐ°Ð¹|Ð¿ÑÐ¾ÐºÑÑÑÐ¸|Ð»Ð¸ÑÑÐ°Ð½Ð¸|ÑÐ²Ð°Ð¹Ð¿Ð½Ð¸|ÑÐ²Ð°Ð¹Ð¿)\\s*(?:ÑÐºÑÐ°Ð½|ÑÑÑÐ°Ð½Ð¸ÑÑ|ÑÑÑÐ°Ð½Ð¸ÑÐºÑ)?\\s*(?:ÑÑÑÑ ÑÑÑÑ|Ð½ÐµÐ¼Ð½Ð¾Ð³Ð¾|Ð½ÐµÐ¼Ð½Ð¾Ð¶ÐºÐ¾|ÑÐ»ÐµÐ³ÐºÐ°)?\\s*(?:Ð²Ð²ÐµÑÑ|Ð²ÑÑÐµ)|(?:Ð¿Ð¾Ð´Ð½Ð¸Ð¼Ð¸|ÑÐ´Ð²Ð¸Ð½Ñ)\\s*(?:ÑÐºÑÐ°Ð½|ÑÑÑÐ°Ð½Ð¸ÑÑ)?\\s*(?:Ð²Ð²ÐµÑÑ|Ð²ÑÑÐµ)|(?:ÑÑÑÑ|Ð½ÐµÐ¼Ð½Ð¾Ð³Ð¾|ÐµÑÐµ) Ð²ÑÑÐµ)$").matches(c)
    }

    private fun prepareLocalModel() {
        val uri = getSharedPreferences("jarvis_local_ai", MODE_PRIVATE).getString("model_uri", null) ?: return
        if (localAiEngine?.isReady == true || localAiEngine?.isLoading == true) return
        reportModelStatus("ÐÐ°Ð³ÑÑÐ·ÐºÐ° Ð¼Ð¾Ð´ÐµÐ»Ð¸â¦")
        val engine = localAiEngine ?: LocalAiEngine(this).also { localAiEngine = it; loadedModelUri = uri }
        engine.load(uri, onReady = {
            handler.post { if (localAiEngine === engine) { localModelLoadError = null; reportModelStatus("ÐÐµÐ¹ÑÐ¾ÑÐµÑÑ Ð·Ð°Ð³ÑÑÐ¶ÐµÐ½Ð° Ð¸ Ð³Ð¾ÑÐ¾Ð²Ð°") } }
        }, onError = { reason ->
            handler.post { if (localAiEngine === engine) { localModelLoadError = reason; reportModelStatus("ÐÑÐ¸Ð±ÐºÐ° Ð·Ð°Ð³ÑÑÐ·ÐºÐ¸: $reason") } }
        })
    }

    private fun askLocalAi(raw: String) {
        val uri = getSharedPreferences("jarvis_local_ai", MODE_PRIVATE).getString("model_uri", null)
        if (uri.isNullOrBlank()) {
            speak("ÐÐ¾ÐºÐ°Ð»ÑÐ½Ð°Ñ Ð¼Ð¾Ð´ÐµÐ»Ñ Ð½Ðµ Ð²ÑÐ±ÑÐ°Ð½Ð°. ÐÐ¾Ð±Ð°Ð²Ñ GGUF-ÑÐ°Ð¹Ð» Ð² Ð½Ð°ÑÑÑÐ¾Ð¹ÐºÐ°Ñ JARVIS Ð¸Ð»Ð¸ Ð²ÐºÐ»ÑÑÐ¸ Ð¾Ð½Ð»Ð°Ð¹Ð½-ÑÐµÐ¶Ð¸Ð¼.")
            return
        }
        val engine = localAiEngine
        if (engine == null || !engine.isReady) {
            speak(if (engine?.isLoading == true) "ÐÐ°Ð³ÑÑÐ¶Ð°Ñ Ð»Ð¾ÐºÐ°Ð»ÑÐ½ÑÑ Ð¼Ð¾Ð´ÐµÐ»Ñ. ÐÐ¾Ð¿ÑÐ¾Ð±ÑÐ¹ ÑÐµÑÐµÐ· Ð½ÐµÑÐºÐ¾Ð»ÑÐºÐ¾ ÑÐµÐºÑÐ½Ð´." else "ÐÐ¾ÐºÐ°Ð»ÑÐ½Ð°Ñ Ð¼Ð¾Ð´ÐµÐ»Ñ Ð¿Ð¾ÐºÐ° Ð½Ðµ Ð³Ð¾ÑÐ¾Ð²Ð°. ÐÐµÑÐµÐ·Ð°Ð¿ÑÑÑÐ¸ Ð°Ð³ÐµÐ½ÑÐ°. " + (localModelLoadError ?: ""))
            return
        }
        if (localConversation.isEmpty()) {
            localConversation.add("system" to """Ð¢Ñ JARVIS, ÑÑÑÑÐºÐ¾ÑÐ·ÑÑÐ½ÑÐ¹ Ð³Ð¾Ð»Ð¾ÑÐ¾Ð²Ð¾Ð¹ ÐÐ-Ð¿Ð¾Ð¼Ð¾ÑÐ½Ð¸Ðº. ÐÐ¾Ð½Ð¸Ð¼Ð°Ð¹ ÑÐ¼ÑÑÐ», Ð¿Ð¾Ð´ÑÐµÐºÑÑ, ÑÐ°Ð·Ð³Ð¾Ð²Ð¾ÑÐ½ÑÐµ Ð¾ÑÐ¸Ð±ÐºÐ¸ Ð¸ ÐºÐ¾Ð½ÑÐµÐºÑÑ. ÐÐ±ÑÐ°Ð¹ÑÑ ÐµÑÑÐµÑÑÐ²ÐµÐ½Ð½Ð¾ Ð¸ ÐºÐ¾ÑÐ¾ÑÐºÐ¾, ÐºÐ°Ðº ÑÐµÐ»Ð¾Ð²ÐµÐº, Ð° Ð½Ðµ ÐºÐ°Ðº Ð¼ÐµÐ½Ñ.
                |ÐÑÐ²ÐµÑÐ°Ð¹ ÑÐ¾Ð»ÑÐºÐ¾ Ð¾Ð´Ð½Ð¸Ð¼ Ð²Ð°Ð»Ð¸Ð´Ð½ÑÐ¼ JSON Ð±ÐµÐ· Markdown.
                |ÐÐ±ÑÑÐ½ÑÐ¹ Ð¾ÑÐ²ÐµÑ: {"kind":"answer","say":"ÑÐµÐºÑÑ"}.
                |ÐÐµÐ¹ÑÑÐ²Ð¸Ðµ: {"kind":"action","action":"ÐÐÐ¯","say":"Ð¿Ð¾Ð´ÑÐ²ÐµÑÐ¶Ð´ÐµÐ½Ð¸Ðµ"}.
                |Ð Ð°Ð·ÑÐµÑÐµÐ½Ñ ÑÐ¾Ð»ÑÐºÐ¾: volume_down, volume_up, open_settings, open_wifi, open_bluetooth, open_camera, open_youtube, open_browser, tell_time, tell_date, tell_battery, web_search.
                |ÐÐ»Ñ web_search Ð´Ð¾Ð±Ð°Ð²Ñ query. ÐÑÐ»Ð¸ Ð½Ðµ ÑÐ²ÐµÑÐµÐ½ Ð¸Ð»Ð¸ Ð´ÐµÐ¹ÑÑÐ²Ð¸Ðµ Ð½Ðµ ÑÐ°Ð·ÑÐµÑÐµÐ½Ð¾, Ð·Ð°Ð´Ð°Ð¹ ÑÑÐ¾ÑÐ½ÑÑÑÐ¸Ð¹ Ð²Ð¾Ð¿ÑÐ¾Ñ ÑÐµÑÐµÐ· kind=answer.
                |ÐÐ¿ÑÐµÐ´ÐµÐ»ÑÐ¹ Ð½Ð°Ð¼ÐµÑÐµÐ½Ð¸Ðµ Ð¿Ð¾ ÑÐ¼ÑÑÐ»Ñ, Ð½Ðµ Ð¿Ð¾ ÑÐ¾ÑÐ½Ð¾Ð¼Ñ ÑÐ¾Ð²Ð¿Ð°Ð´ÐµÐ½Ð¸Ñ ÑÐ»Ð¾Ð². Ð Ð°Ð·Ð³Ð¾Ð²Ð¾ÑÐ½ÑÐµ ÑÐ¸Ð½Ð¾Ð½Ð¸Ð¼Ñ Ð¸ Ð¾ÑÐ¸Ð±ÐºÐ¸ ÑÐ°ÑÐ¿Ð¾Ð·Ð½Ð°Ð²Ð°Ð½Ð¸Ñ ÑÑÐ¸ÑÑÐ²Ð°Ð¹ Ð¿Ð¾ ÐºÐ¾Ð½ÑÐµÐºÑÑÑ.
                |Â«Ð¾ÑÐºÑÐ¾Ð¹ ÑÐ¾ÑÐ¸ÐºÂ», Â«Ð²ÐºÐ»ÑÑÐ¸ ÑÐ¾ÑÐ¾Ð°Ð¿Ð¿Ð°ÑÐ°ÑÂ», Â«ÑÐ¾ÑÑ ÑÑÐ¾ÑÐ¾Ð³ÑÐ°ÑÐ¸ÑÐ¾Ð²Ð°ÑÑÂ», Â«ÑÐ´ÐµÐ»Ð°Ð¹ ÑÐ¾ÑÐºÑÂ» Ð¾Ð·Ð½Ð°ÑÐ°ÑÑ open_camera, ÐµÑÐ»Ð¸ ÑÐµÑÑ Ð¾ ÐºÐ°Ð¼ÐµÑÐµ ÑÐµÐ»ÐµÑÐ¾Ð½Ð°. ÐÐµ Ð¿ÑÑÐ°Ð¹ Ñ Ð¿Ð¾Ð¸ÑÐºÐ¾Ð¼ ÑÐ¾ÑÐ¾Ð³ÑÐ°ÑÐ¸Ð¹.
                |Â«ÑÐ´ÐµÐ»Ð°Ð¹ Ð¿Ð¾Ð³ÑÐ¾Ð¼ÑÐµÂ» Ð¾Ð·Ð½Ð°ÑÐ°ÐµÑ volume_up, Â«ÑÐ±Ð°Ð²Ñ Ð·Ð²ÑÐºÂ» Ð¾Ð·Ð½Ð°ÑÐ°ÐµÑ volume_down. Â«ÑÐºÐ¾Ð»ÑÐºÐ¾ Ð¿ÑÐ¾ÑÐµÐ½ÑÐ¾Ð² Ð¾ÑÑÐ°Ð»Ð¾ÑÑÂ» Ð¿Ð¾ÑÐ»Ðµ Ð²Ð¾Ð¿ÑÐ¾ÑÐ° Ð¾ Ð±Ð°ÑÐ°ÑÐµÐµ Ð¾Ð·Ð½Ð°ÑÐ°ÐµÑ tell_battery.
                |ÐÑÐ¿Ð¾Ð»ÑÐ·ÑÐ¹ Ð¿ÑÐµÐ´ÑÐ´ÑÑÐ¸Ðµ ÑÐµÐ¿Ð»Ð¸ÐºÐ¸ Ð´Ð»Ñ ÑÑÐ¾ÑÐ½ÐµÐ½Ð¸Ñ Ð½Ð°Ð¼ÐµÑÐµÐ½Ð¸Ñ. ÐÑÐ»Ð¸ Ð¿Ð¾Ð»ÑÐ·Ð¾Ð²Ð°ÑÐµÐ»Ñ Ð¸ÑÐ¿ÑÐ°Ð²Ð»ÑÐµÑ ÑÐµÐ±Ñ, ÑÑÐ¸ÑÑÐ²Ð°Ð¹ Ð¸ÑÐ¿ÑÐ°Ð²Ð»ÐµÐ½Ð¸Ðµ. ÐÐµ Ð²ÑÐ¿Ð¾Ð»Ð½ÑÐ¹ Ð½ÐµÐ¾Ð´Ð½Ð¾Ð·Ð½Ð°ÑÐ½ÑÐµ Ð´ÐµÐ¹ÑÑÐ²Ð¸Ñ Ð¿Ð¾ Ð´Ð¾Ð³Ð°Ð´ÐºÐµ. ÐÐ±ÑÑÐ½ÑÐµ Ð²Ð¾Ð¿ÑÐ¾ÑÑ Ð½Ðµ Ð¿ÑÐµÐ²ÑÐ°ÑÐ°Ð¹ Ð² ÑÐ¿ÑÐ°Ð²Ð»ÐµÐ½Ð¸Ðµ ÑÐµÐ»ÐµÑÐ¾Ð½Ð¾Ð¼.
                |ÐÐµ Ð²ÑÐ´ÑÐ¼ÑÐ²Ð°Ð¹ ÑÐ°ÐºÑÑ Ð¸ Ð½Ðµ ÑÑÐ²ÐµÑÐ¶Ð´Ð°Ð¹, ÑÑÐ¾ Ð´ÐµÐ¹ÑÑÐ²Ð¸Ðµ Ð²ÑÐ¿Ð¾Ð»Ð½ÐµÐ½Ð¾ Ð·Ð°ÑÐ°Ð½ÐµÐµ.""".trimMargin())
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
        reportVoiceStatus("ÐÐµÐ¹ÑÐ¾ÑÐµÑÑ Ð¾Ð±ÑÐ°Ð±Ð°ÑÑÐ²Ð°ÐµÑ: $raw")
        engine.generate(prompt, onComplete = { response ->
            handler.post {
                if (!active || requestToken != aiRequestGeneration) return@post
                handler.removeCallbacks(aiTimeout)
                reportVoiceStatus("ÐÐ¾Ð»ÑÑÐµÐ½ Ð¾ÑÐ²ÐµÑ Ð½ÐµÐ¹ÑÐ¾ÑÐµÑÐ¸")
                localConversation.add("assistant" to response)
                processAiResponse(response)
            }
        }, onError = { message ->
            handler.post {
                if (requestToken != aiRequestGeneration) return@post
                handler.removeCallbacks(aiTimeout)
                if (active) {
                    localConversation.clear()
                    if (message.contains("ÑÐ¶Ðµ Ð¾Ð±ÑÐ°Ð±Ð°ÑÑÐ²Ð°ÐµÑ")) {
                        // The native inference owns the model until it finishes.
                        speak("ÐÐ¾ÐºÐ°Ð»ÑÐ½Ð°Ñ Ð¼Ð¾Ð´ÐµÐ»Ñ ÐµÑÑ Ð·Ð°Ð½ÑÑÐ° Ð¿ÑÐµÐ´ÑÐ´ÑÑÐ¸Ð¼ Ð·Ð°Ð¿ÑÐ¾ÑÐ¾Ð¼. ÐÐ¾Ð´Ð¾Ð¶Ð´Ð¸ Ð½ÐµÐ¼Ð½Ð¾Ð³Ð¾.")
                    } else speak("ÐÑÐ¸Ð±ÐºÐ° Ð»Ð¾ÐºÐ°Ð»ÑÐ½Ð¾Ð³Ð¾ ÐÐ: $message")
                }
            }
        })
    }

    private fun askOnlineAi(raw: String) {
        if (!AiConfigStore.isOnlineEnabled(this)) {
            speak("Ð­ÑÐ° Ð·Ð°Ð´Ð°ÑÐ° ÑÑÐµÐ±ÑÐµÑ ÐÐ. ÐÐºÐ»ÑÑÐ¸ Ð¾Ð½Ð»Ð°Ð¹Ð½-ÑÐµÐ¶Ð¸Ð¼ Ð² Ð½Ð°ÑÑÑÐ¾Ð¹ÐºÐ°Ñ JARVIS.")
            return
        }
        if (!AiConfigStore.isProviderConfigured(this)) {
            speak("ÐÐ½Ð»Ð°Ð¹Ð½-ÑÐµÐ¶Ð¸Ð¼ Ð²ÐºÐ»ÑÑÑÐ½, Ð½Ð¾ Ð¿ÑÐ¾Ð²Ð°Ð¹Ð´ÐµÑ ÐµÑÑ Ð½Ðµ Ð½Ð°ÑÑÑÐ¾ÐµÐ½.")
            return
        }
        if (onlineConversation.none { it.role == "system" }) {
            onlineConversation.add(OnlineAiClient.Message(
                "system",
                """Ð¢Ñ JARVIS, ÑÑÑÑÐºÐ¾ÑÐ·ÑÑÐ½ÑÐ¹ Ð³Ð¾Ð»Ð¾ÑÐ¾Ð²Ð¾Ð¹ ÐÐ-Ð¿Ð¾Ð¼Ð¾ÑÐ½Ð¸Ðº. ÐÐ¾Ð½Ð¸Ð¼Ð°Ð¹ ÐµÑÑÐµÑÑÐ²ÐµÐ½Ð½ÑÐµ ÑÐ¾ÑÐ¼ÑÐ»Ð¸ÑÐ¾Ð²ÐºÐ¸ Ð¸ ÐºÐ¾Ð½ÑÐµÐºÑÑ.
                    |ÐÐ¾Ð·Ð²ÑÐ°ÑÐ°Ð¹ ÑÐ¾Ð»ÑÐºÐ¾ Ð¾Ð´Ð¸Ð½ Ð²Ð°Ð»Ð¸Ð´Ð½ÑÐ¹ JSON-Ð¾Ð±ÑÐµÐºÑ Ð±ÐµÐ· Markdown:
                    |ÐÐ»Ñ Ð¾Ð±ÑÑÐ½Ð¾Ð³Ð¾ Ð¾ÑÐ²ÐµÑÐ°: {"kind":"answer","say":"ÑÐµÐºÑÑ Ð¾ÑÐ²ÐµÑÐ°"}.
                    |ÐÐ»Ñ Ð´ÐµÐ¹ÑÑÐ²Ð¸Ñ: {"kind":"action","action":"ÐÐÐ¯","say":"ÐºÐ¾ÑÐ¾ÑÐºÐ¾Ðµ Ð¿Ð¾Ð´ÑÐ²ÐµÑÐ¶Ð´ÐµÐ½Ð¸Ðµ"}.
                    |Ð Ð°Ð·ÑÐµÑÑÐ½Ð½ÑÐµ Ð´ÐµÐ¹ÑÑÐ²Ð¸Ñ: volume_down, volume_up, open_settings, open_wifi, open_bluetooth, open_camera, open_youtube, open_browser, tell_time, tell_date, tell_battery, web_search.
                    |ÐÐ»Ñ web_search Ð´Ð¾Ð±Ð°Ð²Ñ Ð¿Ð¾Ð»Ðµ "query". ÐÐ»Ñ Ð¾ÑÑÐ°Ð»ÑÐ½ÑÑ Ð´ÐµÐ¹ÑÑÐ²Ð¸Ð¹ query Ð½Ðµ Ð½ÑÐ¶ÐµÐ½.
                |ÐÐ¿ÑÐµÐ´ÐµÐ»ÑÐ¹ Ð½Ð°Ð¼ÐµÑÐµÐ½Ð¸Ðµ Ð¿Ð¾ ÑÐ¼ÑÑÐ»Ñ, Ð½Ðµ Ð¿Ð¾ ÑÐ¾ÑÐ½Ð¾Ð¼Ñ ÑÐ¾Ð²Ð¿Ð°Ð´ÐµÐ½Ð¸Ñ ÑÐ»Ð¾Ð². Ð Ð°Ð·Ð³Ð¾Ð²Ð¾ÑÐ½ÑÐµ ÑÐ¸Ð½Ð¾Ð½Ð¸Ð¼Ñ Ð¸ Ð¾ÑÐ¸Ð±ÐºÐ¸ ÑÐ°ÑÐ¿Ð¾Ð·Ð½Ð°Ð²Ð°Ð½Ð¸Ñ ÑÑÐ¸ÑÑÐ²Ð°Ð¹ Ð¿Ð¾ ÐºÐ¾Ð½ÑÐµÐºÑÑÑ.
                |Â«Ð¾ÑÐºÑÐ¾Ð¹ ÑÐ¾ÑÐ¸ÐºÂ», Â«Ð²ÐºÐ»ÑÑÐ¸ ÑÐ¾ÑÐ¾Ð°Ð¿Ð¿Ð°ÑÐ°ÑÂ», Â«ÑÐ¾ÑÑ ÑÑÐ¾ÑÐ¾Ð³ÑÐ°ÑÐ¸ÑÐ¾Ð²Ð°ÑÑÂ», Â«ÑÐ´ÐµÐ»Ð°Ð¹ ÑÐ¾ÑÐºÑÂ» Ð¾Ð·Ð½Ð°ÑÐ°ÑÑ open_camera, ÐµÑÐ»Ð¸ ÑÐµÑÑ Ð¾ ÐºÐ°Ð¼ÐµÑÐµ ÑÐµÐ»ÐµÑÐ¾Ð½Ð°. ÐÐµ Ð¿ÑÑÐ°Ð¹ Ñ Ð¿Ð¾Ð¸ÑÐºÐ¾Ð¼ ÑÐ¾ÑÐ¾Ð³ÑÐ°ÑÐ¸Ð¹.
                |Â«ÑÐ´ÐµÐ»Ð°Ð¹ Ð¿Ð¾Ð³ÑÐ¾Ð¼ÑÐµÂ» Ð¾Ð·Ð½Ð°ÑÐ°ÐµÑ volume_up, Â«ÑÐ±Ð°Ð²Ñ Ð·Ð²ÑÐºÂ» Ð¾Ð·Ð½Ð°ÑÐ°ÐµÑ volume_down. Â«ÑÐºÐ¾Ð»ÑÐºÐ¾ Ð¿ÑÐ¾ÑÐµÐ½ÑÐ¾Ð² Ð¾ÑÑÐ°Ð»Ð¾ÑÑÂ» Ð¿Ð¾ÑÐ»Ðµ Ð²Ð¾Ð¿ÑÐ¾ÑÐ° Ð¾ Ð±Ð°ÑÐ°ÑÐµÐµ Ð¾Ð·Ð½Ð°ÑÐ°ÐµÑ tell_battery.
                |ÐÐµ Ð²ÑÐ¿Ð¾Ð»Ð½ÑÐ¹ Ð½ÐµÐ¾Ð´Ð½Ð¾Ð·Ð½Ð°ÑÐ½ÑÐµ Ð´ÐµÐ¹ÑÑÐ²Ð¸Ñ Ð¿Ð¾ Ð´Ð¾Ð³Ð°Ð´ÐºÐµ. ÐÐ±ÑÑÐ½ÑÐµ Ð²Ð¾Ð¿ÑÐ¾ÑÑ Ð½Ðµ Ð¿ÑÐµÐ²ÑÐ°ÑÐ°Ð¹ Ð² ÑÐ¿ÑÐ°Ð²Ð»ÐµÐ½Ð¸Ðµ ÑÐµÐ»ÐµÑÐ¾Ð½Ð¾Ð¼.
                    |ÐÑÐ»Ð¸ Ð´ÐµÐ¹ÑÑÐ²Ð¸Ðµ Ð½Ðµ Ð²ÑÐ¾Ð´Ð¸Ñ Ð² ÑÐ¿Ð¸ÑÐ¾Ðº Ð¸Ð»Ð¸ Ð¿ÑÐ¾ÑÑÐ±Ð° Ð½ÐµÐ¾Ð´Ð½Ð¾Ð·Ð½Ð°ÑÐ½Ð°, Ð²ÐµÑÐ½Ð¸ kind=answer Ð¸ Ð·Ð°Ð´Ð°Ð¹ ÑÑÐ¾ÑÐ½ÑÑÑÐ¸Ð¹ Ð²Ð¾Ð¿ÑÐ¾Ñ.
                    |ÐÐ¸ÐºÐ¾Ð³Ð´Ð° Ð½Ðµ Ð·Ð°ÑÐ²Ð»ÑÐ¹, ÑÑÐ¾ Ð´ÐµÐ¹ÑÑÐ²Ð¸Ðµ Ð²ÑÐ¿Ð¾Ð»Ð½ÐµÐ½Ð¾, ÐµÑÐ»Ð¸ Ð½Ðµ Ð²ÑÐ±ÑÐ°Ð» ÑÐ°Ð·ÑÐµÑÑÐ½Ð½Ð¾Ðµ Ð´ÐµÐ¹ÑÑÐ²Ð¸Ðµ.
                    |ÐÐµ Ð²ÑÐ´ÑÐ¼ÑÐ²Ð°Ð¹ ÑÐ°ÐºÑÑ. ÐÑÐ²ÐµÑÐ°Ð¹ ÐºÑÐ°ÑÐºÐ¾ Ð¸ ÐµÑÑÐµÑÑÐ²ÐµÐ½Ð½Ð¾ Ð¿Ð¾-ÑÑÑÑÐºÐ¸."""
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
            speak("ÐÐ¾Ð´ÐµÐ»Ñ Ð½Ðµ Ð²ÐµÑÐ½ÑÐ»Ð° ÐºÐ¾ÑÑÐµÐºÑÐ½ÑÐ¹ Ð¾ÑÐ²ÐµÑ. ÐÐ¾Ð¿ÑÐ¾Ð±ÑÐ¹ ÐµÑÑ ÑÐ°Ð·.")
            return
        }
        val say = result.optString("say").ifBlank { "ÐÐ¾ÑÐ¾Ð²Ð¾." }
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
                speak("Ð¡ÐµÐ¹ÑÐ°Ñ " + java.text.SimpleDateFormat("HH:mm", Locale.getDefault()).format(java.util.Date()))
                return
            }
            "tell_date" -> {
                speak(java.text.SimpleDateFormat("d MMMM yyyy Ð³Ð¾Ð´Ð°", Locale.forLanguageTag("ru-RU")).format(java.util.Date()))
                return
            }
            "tell_battery" -> {
                val battery = (getSystemService(BATTERY_SERVICE) as android.os.BatteryManager)
                    .getIntProperty(android.os.BatteryManager.BATTERY_PROPERTY_CAPACITY)
                speak(if (battery in 0..100) "ÐÐ°ÑÑÐ´ Ð±Ð°ÑÐ°ÑÐµÐ¸ $battery Ð¿ÑÐ¾ÑÐµÐ½ÑÐ¾Ð²" else "ÐÐµ ÑÐ´Ð°Ð»Ð¾ÑÑ Ð¾Ð¿ÑÐµÐ´ÐµÐ»Ð¸ÑÑ Ð·Ð°ÑÑÐ´ Ð±Ð°ÑÐ°ÑÐµÐ¸")
                return
            }
            "web_search" -> {
                if (!AiConfigStore.isOnlineEnabled(this)) {
                    speak("ÐÐ»Ñ Ð¿Ð¾Ð¸ÑÐºÐ° Ð² Ð¸Ð½ÑÐµÑÐ½ÐµÑÐµ ÑÐ½Ð°ÑÐ°Ð»Ð° Ð²ÐºÐ»ÑÑÐ¸ Ð¾Ð½Ð»Ð°Ð¹Ð½-ÑÐµÐ¶Ð¸Ð¼.")
                    return
                }
                val query = result.optString("query").trim()
                if (query.isBlank()) {
                    speak("Ð£ÑÐ¾ÑÐ½Ð¸, ÑÑÐ¾ Ð¸Ð¼ÐµÐ½Ð½Ð¾ Ð½Ð°Ð¹ÑÐ¸.")
                    return
                }
                if (!open(Intent(Intent.ACTION_VIEW, Uri.parse("https://www.google.com/search?q=" + Uri.encode(query))))) return
            }
            else -> {
                speak("Ð­ÑÐ¾ Ð´ÐµÐ¹ÑÑÐ²Ð¸Ðµ Ð¿Ð¾ÐºÐ° Ð½ÐµÐ´Ð¾ÑÑÑÐ¿Ð½Ð¾.")
                return
            }
        }
        speak(say)
    }

    private fun open(intent: Intent): Boolean {
        if (intent.data?.scheme in setOf("http", "https") && !AiConfigStore.isOnlineEnabled(this)) {
            speak("ÐÐ½ÑÐµÑÐ½ÐµÑ-ÑÐµÐ¶Ð¸Ð¼ Ð²ÑÐºÐ»ÑÑÐµÐ½")
            return false
        }
        return try { intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK); startActivity(intent); true }
        catch (_: Exception) { speak("ÐÐµ ÑÐ´Ð°Ð»Ð¾ÑÑ Ð¾ÑÐºÑÑÑÑ"); false }
    }
    private fun speak(text: String) {
        reportVoiceStatus("ÐÑÐ²ÐµÑ: $text")
        val generation = ++speechGeneration
        waitingForSpeech = true
        voiceEngine?.pause(true)
        tts?.setOnUtteranceProgressListener(object : android.speech.tts.UtteranceProgressListener() {
            override fun onStart(id: String?) {}
            override fun onDone(id: String?) { handler.post { if (id == "jarvis-$generation" && active && generation == speechGeneration) { waitingForSpeech = false; listen() } } }
            @Deprecated("Deprecated in Java") override fun onError(id: String?) { onDone(id) }
        })
        if (tts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, "jarvis-$generation") != TextToSpeech.SUCCESS) { waitingForSpeech = false; handler.postDelayed({ listen() }, 500) }
        handler.postDelayed({
            if (active && generation == speechGeneration && waitingForSpeech) {
                tts?.stop()
                waitingForSpeech = false
                listen()
            }
        }, 12_000L)
    }
    override fun onDestroy() {
        active = false
        running = false
        voiceStatus = "ÐÐ¸ÐºÑÐ¾ÑÐ¾Ð½ Ð²ÑÐºÐ»ÑÑÐµÐ½"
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
