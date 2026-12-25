package ru.kadrai.app

import android.content.Context
import android.os.Handler
import android.os.Looper
import org.json.JSONObject
import org.vosk.Model
import org.vosk.Recognizer
import org.vosk.android.RecognitionListener
import org.vosk.android.SpeechService
import java.io.*
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors
import java.util.zip.ZipInputStream

class VoskVoiceEngine(context: Context, private val callback: Callback) {
    interface Callback {
        fun status(value: String)
        fun text(value: String)
        fun error(value: String)
    }
    private val app = context.applicationContext
    private val main = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor()
    @Volatile private var closed = false
    private var model: Model? = null
    private var recognizer: Recognizer? = null
    private var service: SpeechService? = null

    fun start() = worker.execute {
        try {
            val dir = File(app.filesDir, "vosk-model-ru")
            if (!File(dir, "am/final.mdl").isFile) {
                main.post { if (!closed) callback.status("Загрузка русского распознавания (45 МБ)…") }
                downloadModel(dir)
            }
            if (closed) return@execute
            val loaded = Model(dir.absolutePath)
            if (closed) { loaded.close(); return@execute }
            model = loaded
            val rec = Recognizer(loaded, 16000.0f)
            recognizer = rec
            val speech = SpeechService(rec, 16000.0f)
            service = speech
            main.post {
                if (closed) return@post
                callback.status("Микрофон слушает непрерывно")
                speech.startListening(object : RecognitionListener {
                    override fun onPartialResult(hypothesis: String?) {}
                    override fun onResult(hypothesis: String?) = deliver(hypothesis)
                    override fun onFinalResult(hypothesis: String?) = deliver(hypothesis)
                    override fun onError(exception: Exception?) {
                        if (!closed) callback.error(exception?.message ?: "Ошибка аудиораспознавания")
                    }
                    override fun onTimeout() {
                        if (!closed) callback.status("Микрофон слушает непрерывно")
                    }
                })
            }
        } catch (e: Exception) {
            main.post { if (!closed) callback.error(e.message ?: "Не удалось запустить распознавание") }
        }
    }

    private fun deliver(raw: String?) {
        if (closed || raw.isNullOrBlank()) return
        val phrase = runCatching { JSONObject(raw).optString("text").trim() }.getOrNull().orEmpty()
        if (phrase.isNotBlank()) callback.text(phrase)
    }

    fun pause(value: Boolean) { try { service?.setPause(value) } catch (_: Exception) {} }

    fun close() {
        closed = true
        try { service?.stop(); service?.shutdown() } catch (_: Exception) {}
        service = null
        try { recognizer?.close() } catch (_: Exception) {}
        recognizer = null
        try { model?.close() } catch (_: Exception) {}
        model = null
        worker.shutdownNow()
    }

    private fun downloadModel(destination: File) {
        val zip = File(app.cacheDir, "vosk-ru.zip")
        val connection = URL(MODEL_URL).openConnection() as HttpURLConnection
        try {
            connection.connectTimeout = 20000
            connection.readTimeout = 60000
            connection.instanceFollowRedirects = true
            connection.connect()
            if (connection.responseCode !in 200..299) error("HTTP ${connection.responseCode} при загрузке модели")
            connection.inputStream.use { input ->
                FileOutputStream(zip).use { output ->
                    val b = ByteArray(65536)
                    while (true) {
                        if (closed) throw InterruptedException("Загрузка остановлена")
                        val n = input.read(b); if (n < 0) break
                        output.write(b, 0, n)
                    }
                }
            }
        } finally { connection.disconnect() }
        val staging = File(app.filesDir, "vosk-extracting")
        staging.deleteRecursively(); staging.mkdirs()
        try {
            ZipInputStream(BufferedInputStream(FileInputStream(zip))).use { input ->
                val b = ByteArray(65536)
                while (true) {
                    if (closed) throw InterruptedException("Распаковка остановлена")
                    val entry = input.nextEntry ?: break
                    val out = File(staging, entry.name)
                    require(out.canonicalPath.startsWith(staging.canonicalPath + File.separator)) { "Некорректный архив модели" }
                    if (entry.isDirectory) out.mkdirs() else {
                        out.parentFile?.mkdirs()
                        FileOutputStream(out).use { output ->
                            while (true) { val n = input.read(b); if (n < 0) break; output.write(b, 0, n) }
                        }
                    }
                    input.closeEntry()
                }
            }
            val unpacked = File(staging, "vosk-model-small-ru-0.22")
            check(File(unpacked, "am/final.mdl").isFile) { "В архиве не найдена русская модель" }
            destination.deleteRecursively()
            check(unpacked.renameTo(destination)) { "Не удалось установить модель" }
        } finally { staging.deleteRecursively(); zip.delete() }
    }

    companion object {
        private const val MODEL_URL = "https://alphacephei.com/vosk/models/vosk-model-small-ru-0.22.zip"
    }
}
