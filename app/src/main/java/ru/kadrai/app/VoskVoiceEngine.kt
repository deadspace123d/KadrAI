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
    private val lifecycleLock = Any()
    @Volatile private var desiredPaused = false

    fun start() = worker.execute {
        try {
            val dir = File(app.filesDir, "vosk-model-ru")
            if (!File(dir, "am/final.mdl").isFile) {
                main.post { if (!closed) callback.status("Загрузка распознавателя: 0.0 / определяется…") }
                downloadModel(dir)
            }
            if (closed) return@execute
            val loaded = Model(dir.absolutePath)
            val speech = synchronized(lifecycleLock) {
                if (closed) { loaded.close(); return@execute }
                model = loaded
                val rec = Recognizer(loaded, 16000.0f)
                recognizer = rec
                SpeechService(rec, 16000.0f).also { service = it }
            }
            main.post {
                synchronized(lifecycleLock) {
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
                speech.setPause(desiredPaused)
                }
            }
        } catch (e: Exception) {
            main.post { if (!closed) callback.error(e.message ?: "Не удалось запустить распознавание") }
        }
    }

    private fun deliver(raw: String?) {
        if (closed || desiredPaused || raw.isNullOrBlank()) return
        val phrase = runCatching { JSONObject(raw).optString("text").trim() }.getOrNull().orEmpty()
        if (phrase.isNotBlank()) callback.text(phrase)
    }

    fun pause(value: Boolean) = synchronized(lifecycleLock) {
        desiredPaused = value
        try { service?.setPause(value) } catch (_: Exception) {}
    }

    fun close() {
        synchronized(lifecycleLock) {
            closed = true
            try { service?.stop(); service?.shutdown() } catch (_: Exception) {}
            service = null
            try { recognizer?.close() } catch (_: Exception) {}
            recognizer = null
            try { model?.close() } catch (_: Exception) {}
            model = null
        }
        worker.shutdownNow()
    }

    private fun downloadModel(destination: File) {
        val zip = File(app.cacheDir, "vosk-ru.zip")
        val connection = URL(MODEL_URL).openConnection() as HttpURLConnection
        try {
            connection.connectTimeout = 15000
            connection.readTimeout = 15000
            connection.instanceFollowRedirects = true
            connection.setRequestProperty("Accept-Encoding", "identity")
            connection.connect()
            val code = connection.responseCode
            if (code !in 200..299) error("HTTP $code при загрузке модели")
            val total = connection.contentLengthLong
            var received = 0L
            var lastUpdate = 0L
            val startedAt = System.currentTimeMillis()
            connection.inputStream.use { input ->
                FileOutputStream(zip).use { output ->
                    val b = ByteArray(65536)
                    while (true) {
                        if (closed) throw InterruptedException("Загрузка остановлена")
                        val n = input.read(b)
                        if (n < 0) break
                        output.write(b, 0, n)
                        received += n
                        val now = System.currentTimeMillis()
                        if (now - lastUpdate >= 250L) {
                            lastUpdate = now
                            val elapsed = (now - startedAt).coerceAtLeast(1L) / 1000.0
                            val speed = received / elapsed
                            val downloaded = "%.1f".format(java.util.Locale.US, received / 1048576.0)
                            val size = if (total > 0) "%.1f".format(java.util.Locale.US, total / 1048576.0) else "?"
                            val percent = if (total > 0) " (${(received * 100 / total).coerceIn(0, 100)}%)" else ""
                            val eta = if (total > received && speed > 0) {
                                val seconds = ((total - received) / speed).toLong()
                                val minutes = seconds / 60
                                if (minutes > 0) " · осталось ${minutes}м ${seconds % 60}с" else " · осталось ${seconds}с"
                            } else ""
                            val rate = "%.1f".format(java.util.Locale.US, speed / 1048576.0)
                            val message = "Загрузка распознавателя: $downloaded / $size МБ$percent · $rate МБ/с$eta"
                            main.post { if (!closed) callback.status(message) }
                        }
                    }
                }
            }
            if (total > 0 && received != total) error("Загрузка прервалась: получено ${received / 1048576} из ${total / 1048576} МБ")
            val downloadedTotal = "%.1f".format(java.util.Locale.US, received / 1048576.0)
            main.post { if (!closed) callback.status("Архив скачан: $downloadedTotal МБ. Распаковка…") }
        } finally { connection.disconnect() }
        val staging = File(app.filesDir, "vosk-extracting")
        staging.deleteRecursively(); staging.mkdirs()
        try {
            main.post { if (!closed) callback.status("Распаковка русского распознавателя…") }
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
            main.post { if (!closed) callback.status("Русская модель установлена. Запускаю микрофон…") }
        } finally { staging.deleteRecursively(); zip.delete() }
    }

    companion object {
        private const val MODEL_URL = "https://alphacephei.com/vosk/models/vosk-model-small-ru-0.22.zip"
    }
}
