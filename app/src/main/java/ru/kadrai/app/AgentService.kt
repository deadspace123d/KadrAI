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

class AgentService : Service() {
    private var recognizer: SpeechRecognizer? = null
    private val handler = Handler(Looper.getMainLooper())
    companion object { @Volatile var running = false; private set }
    private var active = false
    private val retry = Runnable { listen() }
    private val commandTimeout = Runnable { commandMode = false; getSystemService(NotificationManager::class.java).cancel(2) }
    private var commandMode = false
    private var waitingForSpeech = false
    private var wakeLock: PowerManager.WakeLock? = null
    private var tts: TextToSpeech? = null
    override fun onBind(intent: Intent?): IBinder? = null
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == "STOP") { stopForeground(STOP_FOREGROUND_REMOVE); active = false; running = false; stopSelf(); return START_NOT_STICKY }
        val channel = "jarvis_agent"
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel(channel, "JARVIS", NotificationManager.IMPORTANCE_LOW))
        val stop = PendingIntent.getService(this, 1, Intent(this, AgentService::class.java).setAction("STOP"), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val launch = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val notification = Notification.Builder(this, channel).setContentIntent(launch).setSmallIcon(android.R.drawable.ic_btn_speak_now).setContentTitle("JARVIS активен").setContentText("Агент включён вручную").addAction(Notification.Action.Builder(null, "Выключить", stop).build()).build()
        startForeground(1, notification)
        if (!active) { active = true; running = true; sendBroadcast(Intent("ru.kadrai.app.AGENT_STOPPED").setPackage(packageName)); wakeLock = (getSystemService(POWER_SERVICE) as PowerManager).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "JARVIS:Agent"); wakeLock?.acquire(); tts = TextToSpeech(this) { code -> if (code == TextToSpeech.SUCCESS) tts?.language = Locale.forLanguageTag("ru-RU") }; listen() }
        return START_NOT_STICKY
    }
    private fun listen() {
        if (!active || waitingForSpeech) return
        handler.removeCallbacks(retry)
        if (wakeLock?.isHeld == false) {
            try { wakeLock?.acquire() } catch (_: Exception) {}
        }
        try {
            recognizer?.destroy()
            if (!SpeechRecognizer.isRecognitionAvailable(this)) {
                active = false
                running = false
                stopSelf()
                return
            }
            recognizer = SpeechRecognizer.createSpeechRecognizer(this).also { r ->
                r.setRecognitionListener(object : RecognitionListener {
                    override fun onReadyForSpeech(params: Bundle?) {}
                    override fun onBeginningOfSpeech() {}
                    override fun onRmsChanged(rmsdB: Float) {}
                    override fun onBufferReceived(buffer: ByteArray?) {}
                    override fun onEndOfSpeech() {}
                    override fun onError(error: Int) {
                        if (recognizer !== r || waitingForSpeech) return
                        if (active) handler.postDelayed(retry, 1200)
                    }
                    override fun onResults(results: Bundle?) {
                        if (recognizer !== r || !active) return
                        val phrase = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull().orEmpty()
                        val wake = Regex("(?iu)\\b(джарвис|jarvis)\\b")
                        if (commandMode) {
                            commandMode = false
                            handler.removeCallbacks(commandTimeout)
                            getSystemService(NotificationManager::class.java).cancel(2)
                            executeCommand(phrase)
                        } else if (wake.containsMatchIn(phrase)) {
                            val command = wake.replaceFirst(phrase, "").trim(' ', ',', '.', '!')
                            if (command.isNotEmpty()) executeCommand(command) else {
                                commandMode = true
                                handler.removeCallbacks(commandTimeout)
                                handler.postDelayed(commandTimeout, 10000)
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
                        if (active && !waitingForSpeech) handler.postDelayed(retry, 500)
                    }
                    override fun onPartialResults(partialResults: Bundle?) {}
                    override fun onEvent(eventType: Int, params: Bundle?) {}
                })
                val request = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                    .putExtra(RecognizerIntent.EXTRA_LANGUAGE, "ru-RU")
                    .putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, "ru-RU")
                    .putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, false)
                r.startListening(request)
            }
        } catch (_: SecurityException) {
            active = false
            running = false
            stopSelf()
        } catch (_: Exception) {
            recognizer?.destroy()
            recognizer = null
            if (active) handler.postDelayed(retry, 1500)
        }
    }
    private fun executeCommand(raw: String) {
        val command = raw.lowercase(Locale.ROOT)
        when {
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
            command.contains("громче") || command.contains("увеличь громкость") -> {
                (getSystemService(AUDIO_SERVICE) as android.media.AudioManager)
                    .adjustStreamVolume(android.media.AudioManager.STREAM_MUSIC, android.media.AudioManager.ADJUST_RAISE, android.media.AudioManager.FLAG_SHOW_UI)
            }
            command.contains("тише") || command.contains("уменьши громкость") -> {
                (getSystemService(AUDIO_SERVICE) as android.media.AudioManager)
                    .adjustStreamVolume(android.media.AudioManager.STREAM_MUSIC, android.media.AudioManager.ADJUST_LOWER, android.media.AudioManager.FLAG_SHOW_UI)
            }
            command.contains("поиск") -> {
                val query = raw.replace(Regex("(?iu)^.*?поиск"), "").trim()
                if (query.isNotEmpty()) open(Intent(Intent.ACTION_VIEW, Uri.parse("https://www.google.com/search?q=" + Uri.encode(query))))
            }
            else -> speak("Команда пока не поддерживается")
        }
    }
    private fun open(intent: Intent) {
        try { intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK); startActivity(intent) }
        catch (_: Exception) { speak("Не удалось открыть") }
    }
    private fun speak(text: String) {
        handler.removeCallbacks(retry)
        waitingForSpeech = true
        recognizer?.cancel()
        tts?.setOnUtteranceProgressListener(object : android.speech.tts.UtteranceProgressListener() {
            override fun onStart(id: String?) {}
            override fun onDone(id: String?) { handler.post { if (active) { waitingForSpeech = false; listen() } } }
            @Deprecated("Deprecated in Java") override fun onError(id: String?) { onDone(id) }
        })
        if (tts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, "jarvis") != TextToSpeech.SUCCESS) { waitingForSpeech = false; handler.postDelayed({ listen() }, 500) }
    }
    override fun onDestroy() {
        active = false
        running = false
        sendBroadcast(Intent("ru.kadrai.app.AGENT_STOPPED").setPackage(packageName))
        handler.removeCallbacksAndMessages(null)
        recognizer?.cancel()
        recognizer?.destroy()
        tts?.stop()
        tts?.shutdown()
        if (wakeLock?.isHeld == true) wakeLock?.release()
        wakeLock = null
        getSystemService(NotificationManager::class.java).cancel(2)
        super.onDestroy()
    }
}
