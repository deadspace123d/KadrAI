package ru.kadrai.app

import android.app.Activity
import android.app.DownloadManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Bundle
import android.os.Environment
import android.view.Gravity
import android.view.ViewGroup
import android.widget.*
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors

class MainActivity : Activity() {
    private val worker = Executors.newSingleThreadExecutor()
    private var photo: Uri? = null
    private lateinit var preview: ImageView
    private lateinit var prompt: EditText
    private lateinit var status: TextView
    private lateinit var generate: Button

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = 0xFF0B0D16.toInt()
        window.navigationBarColor = 0xFF0B0D16.toInt()

        fun panel(color: Int, radius: Float = 22f, stroke: Int = 0): android.graphics.drawable.GradientDrawable =
            android.graphics.drawable.GradientDrawable().apply {
                setColor(color)
                cornerRadius = radius * resources.displayMetrics.density
                if (stroke != 0) setStroke((1 * resources.displayMetrics.density).toInt(), stroke)
            }
        fun text(value: String, size: Float, color: Int, bold: Boolean = false) =
            TextView(this).apply {
                text = value
                textSize = size
                setTextColor(color)
                if (bold) setTypeface(typeface, android.graphics.Typeface.BOLD)
                includeFontPadding = false
            }
        fun space(height: Int) = android.view.View(this).apply {
            layoutParams = LinearLayout.LayoutParams(1, (height * resources.displayMetrics.density).toInt())
        }
        fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()
        val white = 0xFFF4F5FF.toInt()
        val muted = 0xFF9DA3B8.toInt()
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(18), dp(20), dp(28))
            setBackgroundColor(0xFF0B0D16.toInt())
        }

        val brandRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val brand = text("Kadr", 29f, white, true)
        val ai = text("AI", 29f, 0xFF9C8CFF.toInt(), true)
        brandRow.addView(brand)
        brandRow.addView(ai)
        val free = text("FREE", 10f, 0xFFB9AEFF.toInt(), true).apply {
            setPadding(dp(10), dp(6), dp(10), dp(6))
            background = panel(0xFF24203D.toInt(), 30f)
        }
        brandRow.addView(free, LinearLayout.LayoutParams(-2, -2).apply { leftMargin = dp(12) })
        root.addView(brandRow)
        root.addView(space(8))
        root.addView(text("Оживи свои фотографии", 23f, white, true))
        root.addView(space(5))
        root.addView(text("Создавай короткие AI-видео из одного кадра", 14f, muted))

        root.addView(space(22))
        val previewCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(14), dp(14), dp(14), dp(14))
            background = panel(0xFF171A28.toInt(), 24f, 0xFF292D42.toInt())
        }
        preview = ImageView(this).apply {
            setBackground(panel(0xFF24283A.toInt(), 18f))
            scaleType = ImageView.ScaleType.CENTER_CROP
            contentDescription = "Предпросмотр выбранной фотографии"
        }
        previewCard.addView(preview, LinearLayout.LayoutParams(-1, dp(210)))
        val choose = Button(this).apply {
            text = "＋   Выбрать фотографию"
            isAllCaps = false
            textSize = 15f
            setTextColor(white)
            background = panel(0xFF343052.toInt(), 16f)
            setPadding(dp(14), dp(10), dp(14), dp(10))
            setOnClickListener {
                startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                    type = "image/*"
                    addCategory(Intent.CATEGORY_OPENABLE)
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
                }, 10)
            }
        }
        previewCard.addView(choose, LinearLayout.LayoutParams(-1, dp(52)).apply { topMargin = dp(12) })
        root.addView(previewCard)

        root.addView(space(22))
        root.addView(text("01  ·  ТВОЙ СЦЕНАРИЙ", 12f, 0xFFB9AEFF.toInt(), true))
        root.addView(space(9))
        prompt = EditText(this).apply {
            hint = "Например: камера плавно приближается, волосы развеваются на ветру…"
            setHintTextColor(0xFF777E95.toInt())
            setTextColor(white)
            textSize = 15f
            minLines = 4
            gravity = Gravity.TOP
            setPadding(dp(16), dp(15), dp(16), dp(15))
            background = panel(0xFF171A28.toInt(), 18f, 0xFF30344B.toInt())
        }
        root.addView(prompt, LinearLayout.LayoutParams(-1, -2))

        root.addView(space(18))
        generate = Button(this).apply {
            text = "✦   Создать видео"
            isAllCaps = false
            textSize = 17f
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            setTextColor(0xFF111020.toInt())
            background = android.graphics.drawable.GradientDrawable(
                android.graphics.drawable.GradientDrawable.Orientation.LEFT_RIGHT,
                intArrayOf(0xFFB9A7FF.toInt(), 0xFF8F80F5.toInt())
            ).apply { cornerRadius = dp(18).toFloat() }
            setOnClickListener { generateVideo() }
        }
        root.addView(generate, LinearLayout.LayoutParams(-1, dp(58)))

        root.addView(space(16))
        val statusCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(14), dp(16), dp(14))
            background = panel(0xFF171A28.toInt(), 18f)
        }
        status = text("Выбери фото и опиши движение, которое хочешь увидеть.", 14f, white)
        statusCard.addView(text("СТАТУС", 10f, muted, true))
        statusCard.addView(space(7))
        statusCard.addView(status)
        root.addView(statusCard)

        root.addView(space(18))
        val note = text("WAN 2.2  ·  БЕСПЛАТНАЯ ГЕНЕРАЦИЯ\nБез платного API и пополнения баланса. Возможны очередь и временные ограничения бесплатного сервера.", 12f, muted)
        note.gravity = Gravity.CENTER
        note.setLineSpacing(dp(4).toFloat(), 1f)
        root.addView(note)

        setContentView(ScrollView(this).apply {
            isFillViewport = true
            clipToPadding = false
            setBackgroundColor(0xFF0B0D16.toInt())
            addView(root)
        })
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == 10 && resultCode == RESULT_OK) data?.data?.let {
            photo = it
            try {
                contentResolver.takePersistableUriPermission(it, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            } catch (_: Exception) {}
            preview.setImageURI(it)
            status.text = "Фото выбрано. Теперь напиши сценарий."
        }
    }

    private fun generateVideo() {
        val image = photo ?: run { status.text = "Сначала выбери фотографию."; return }
        val text = prompt.text.toString().trim()
        if (text.isEmpty()) { status.text = "Напиши сценарий видео."; return }

        generate.isEnabled = false
        status.text = "Подготавливаю фотографию…"
        worker.execute {
            try {
                val imageBytes = imageAsJpegBytes(image)
                runOnUiThread { status.text = "Загружаю фотографию в Hugging Face…" }
                val imagePath = uploadImage(imageBytes)
                runOnUiThread { status.text = "Фото загружено. Ставлю задачу в очередь Wan 2.2…" }
                val eventId = submitGeneration(imagePath, text, imageBytes.size)
                runOnUiThread { status.text = "Задача принята. Ожидаю свободный GPU…" }
                val videoUrl = waitForVideo(eventId)
                runOnUiThread {
                    generate.isEnabled = true
                    status.text = "Видео готово! Можно посмотреть или сохранить MP4."
                    showVideo(videoUrl)
                }
            } catch (e: Exception) {
                runOnUiThread {
                    status.text = "Не получилось: " + (e.message ?: e.toString())
                    generate.isEnabled = true
                }
            }
        }
    }

    private fun imageAsJpegBytes(uri: Uri): ByteArray {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        contentResolver.openInputStream(uri).use { BitmapFactory.decodeStream(it, null, bounds) }
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
            throw Exception("Не удалось прочитать фотографию.")
        }
        var sample = 1
        while (bounds.outWidth / sample > 1024 || bounds.outHeight / sample > 1024) sample *= 2
        val options = BitmapFactory.Options().apply { inSampleSize = sample }
        var bitmap = contentResolver.openInputStream(uri).use {
            BitmapFactory.decodeStream(it, null, options)
        } ?: throw Exception("Не удалось открыть фотографию.")
        val maxSide = maxOf(bitmap.width, bitmap.height)
        if (maxSide > 1024) {
            val scale = 1024f / maxSide
            val resized = Bitmap.createScaledBitmap(
                bitmap,
                (bitmap.width * scale).toInt().coerceAtLeast(1),
                (bitmap.height * scale).toInt().coerceAtLeast(1),
                true
            )
            bitmap.recycle()
            bitmap = resized
        }
        val bytes = ByteArrayOutputStream()
        var quality = 88
        do {
            bytes.reset()
            bitmap.compress(Bitmap.CompressFormat.JPEG, quality, bytes)
            quality -= 6
        } while (bytes.size() > 900_000 && quality >= 46)
        bitmap.recycle()
        if (bytes.size() > 1_000_000) {
            throw Exception("Фотография слишком большая после сжатия. Выбери другое изображение.")
        }
        return bytes.toByteArray()
    }

    // Upload directly to the public Gradio Space. Android does not have browser CORS restrictions.
    private fun uploadImage(imageBytes: ByteArray): String {
        val boundary = "----KadrAI" + System.currentTimeMillis()
        val connection = openConnection("$HF_SPACE_BASE/gradio_api/upload")
        try {
            connection.requestMethod = "POST"
            connection.connectTimeout = 30_000
            connection.readTimeout = 60_000
            connection.doOutput = true
            connection.setRequestProperty("Content-Type", "multipart/form-data; boundary=$boundary")
            DataOutputStream(connection.outputStream).use { out ->
                out.writeBytes("--$boundary\r\n")
                out.writeBytes("Content-Disposition: form-data; name=\"files\"; filename=\"kadrai.jpg\"\r\n")
                out.writeBytes("Content-Type: image/jpeg\r\n\r\n")
                out.write(imageBytes)
                out.writeBytes("\r\n--$boundary--\r\n")
                out.flush()
            }
            val code = connection.responseCode
            val body = readBody(connection, code)
            if (code !in 200..299) throw Exception("Ошибка загрузки фото (HTTP $code): $body")
            val paths = JSONArray(body)
            val path = paths.optString(0)
            if (path.isBlank() || path == "null") throw Exception("Сервер не вернул путь загруженного фото.")
            return path
        } finally {
            connection.disconnect()
        }
    }

    private fun submitGeneration(imagePath: String, promptText: String, imageSize: Int): String {
        val file = JSONObject()
            .put("path", imagePath)
            .put("url", "$HF_SPACE_BASE/gradio_api/file=$imagePath")
            .put("orig_name", "kadrai.jpg")
            .put("size", imageSize)
            .put("mime_type", "image/jpeg")
            .put("meta", JSONObject().put("_type", "gradio.FileData"))

        // Input order is taken from the Space's public app.py generate_video UI.
        val data = JSONArray()
            .put(file)
            .put(JSONObject.NULL) // optional last keyframe
            .put(promptText)
            .put(6) // inference steps
            .put(DEFAULT_NEGATIVE_PROMPT)
            .put(3.5) // seconds
            .put(1.0) // guidance scale
            .put(1.0) // guidance scale 2
            .put(42) // seed
            .put(true) // randomize seed
            .put(6) // output quality
            .put("UniPCMultistep")
            .put(3.0) // flow shift
            .put(16) // native 16 fps, no interpolation
            .put(false) // safe mode
            .put(true) // return video component

        val connection = openConnection("$HF_SPACE_BASE/gradio_api/call/generate_video")
        try {
            connection.requestMethod = "POST"
            connection.connectTimeout = 30_000
            connection.readTimeout = 60_000
            connection.doOutput = true
            connection.setRequestProperty("Content-Type", "application/json; charset=utf-8")
            connection.setRequestProperty("Accept", "application/json")
            connection.outputStream.use {
                it.write(JSONObject().put("data", data).toString().toByteArray(Charsets.UTF_8))
            }
            val code = connection.responseCode
            val body = readBody(connection, code)
            if (code !in 200..299) throw Exception("Не удалось отправить задачу (HTTP $code): $body")
            val eventId = JSONObject(body).optString("event_id")
            if (eventId.isBlank() || eventId == "null") {
                throw Exception("Сервер не вернул номер задачи: $body")
            }
            return eventId
        } finally {
            connection.disconnect()
        }
    }

    private fun waitForVideo(eventId: String): String {
        val connection = openConnection("$HF_SPACE_BASE/gradio_api/call/generate_video/$eventId")
        try {
            connection.requestMethod = "GET"
            connection.connectTimeout = 30_000
            connection.readTimeout = 20 * 60_000
            connection.setRequestProperty("Accept", "text/event-stream")
            val code = connection.responseCode
            if (code !in 200..299) {
                throw Exception("Не удалось получить результат (HTTP $code): " + readBody(connection, code))
            }

            var eventName = "message"
            val dataLines = mutableListOf<String>()
            val eventTrace = mutableListOf<String>()
            connection.inputStream.bufferedReader(Charsets.UTF_8).use { reader ->
                while (true) {
                    val line = reader.readLine() ?: break
                    if (line.isEmpty()) {
                        val raw = dataLines.joinToString("\n")
                        eventTrace.add("event=" + eventName + " data=" + raw.take(1200))
                        if (eventTrace.size > 12) eventTrace.removeAt(0)
                        when (eventName) {
                            "complete" -> {
                                val payload = JSONArray(raw)
                                // Gradio Video may wrap its file in {video: FileData, subtitles: ...};
                                // the second output is a plain File component and is a reliable fallback.
                                val url = extractVideoUrl(payload.opt(0))
                                    ?: extractVideoUrl(payload.opt(1))
                                return url ?: throw Exception("Генерация завершилась, но сервер не вернул ссылку на MP4. Ответ: $raw")
                            }
                            "error" -> {
                                val parsed = try {
                                    JSONTokener(raw).nextValue()
                                } catch (_: Exception) {
                                    raw
                                }
                                val message = when (parsed) {
                                    null, JSONObject.NULL -> "Сервер вернул пустую ошибку."
                                    is JSONObject -> parsed.optString("message")
                                        .takeIf { it.isNotBlank() && it != "null" }
                                        ?: parsed.optString("error")
                                            .takeIf { it.isNotBlank() && it != "null" }
                                        ?: "Сервер Wan 2.2 отклонил задачу без подробностей. Попробуй повторить позже."
                                    is String -> parsed.takeIf { it.isNotBlank() && it != "null" }
                                        ?: "Сервер Wan 2.2 вернул пустую ошибку. Попробуй повторить позже."
                                    else -> parsed.toString().takeIf { it.isNotBlank() && it != "null" }
                                        ?: "Сервер Wan 2.2 вернул пустую ошибку. Попробуй повторить позже."
                                }
                                throw Exception(message + "\nДиагностика SSE: " + eventTrace.joinToString(" | "))
                            }
                            "generating" -> runOnUiThread {
                                status.text = "Wan 2.2 генерирует видео. Это может занять несколько минут…"
                            }
                            "estimation" -> runOnUiThread {
                                status.text = "Ожидаю GPU в бесплатной очереди Hugging Face…"
                            }
                        }
                        eventName = "message"
                        dataLines.clear()
                    } else if (line.startsWith("event:")) {
                        eventName = line.substringAfter(":").trim()
                    } else if (line.startsWith("data:")) {
                        dataLines.add(line.substringAfter(":").trim())
                    }
                }
            }
            throw Exception("Соединение завершилось до получения видео. Возможно, очередь перегружена — попробуй ещё раз.")
        } finally {
            connection.disconnect()
        }
    }

    private fun extractVideoUrl(value: Any?): String? {
        if (value is JSONObject) {
            // Gradio 6 VideoData: { video: { path, url, ... }, subtitles: null }
            for (key in listOf("video", "path", "url", "value")) {
                val nested = value.opt(key)
                if (nested != null && nested !== JSONObject.NULL) {
                    val found = extractVideoUrl(nested)
                    if (found != null) return found
                }
            }
        }
        if (value is String) {
            if (value.startsWith("https://") || value.startsWith("http://")) return value
            if (value.startsWith("/")) return "$HF_SPACE_BASE/gradio_api/file=$value"
        }
        return null
    }

    private fun showVideo(videoUrl: String) {
        val density = resources.displayMetrics.density
        val video = VideoView(this).apply {
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                (230 * density).toInt()
            )
            setVideoURI(Uri.parse(videoUrl))
            setMediaController(MediaController(this@MainActivity).also { it.setAnchorView(this) })
            setOnPreparedListener { it.isLooping = true; start() }
        }
        android.app.AlertDialog.Builder(this)
            .setTitle("Ваше видео")
            .setView(video)
            .setNeutralButton("Сохранить MP4") { _, _ -> downloadVideo(videoUrl) }
            .setPositiveButton("Закрыть", null)
            .show()
    }

    private fun downloadVideo(videoUrl: String) {
        try {
            val request = DownloadManager.Request(Uri.parse(videoUrl))
                .setTitle("KadrAI — готовое видео")
                .setDescription("Сохранение MP4 в папку Загрузки")
                .setMimeType("video/mp4")
                .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
                .setDestinationInExternalPublicDir(
                    Environment.DIRECTORY_DOWNLOADS,
                    "KadrAI_" + System.currentTimeMillis() + ".mp4"
                )
                .setAllowedOverMetered(true)
                .setAllowedOverRoaming(true)
            val manager = getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
            manager.enqueue(request)
            Toast.makeText(this, "Скачивание MP4 началось. Проверь папку «Загрузки».", Toast.LENGTH_LONG).show()
        } catch (e: Exception) {
            Toast.makeText(this, "Не удалось скачать видео: " + (e.message ?: ""), Toast.LENGTH_LONG).show()
        }
    }

    private fun openConnection(address: String): HttpURLConnection =
        (URL(address).openConnection() as HttpURLConnection).apply {
            useCaches = false
            setRequestProperty("User-Agent", "KadrAI-Android/1.1")
        }

    private fun readBody(connection: HttpURLConnection, code: Int): String {
        val stream = if (code in 200..299) connection.inputStream else connection.errorStream
        return stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() } ?: ""
    }

    override fun onDestroy() {
        worker.shutdownNow()
        super.onDestroy()
    }

    companion object {
        private const val HF_SPACE_BASE = "https://cbensimon-wan2-2-fp8da-aoti-preview2.hf.space"
        private const val DEFAULT_NEGATIVE_PROMPT =
            "色调艳丽, 过曝, 静态, 细节模糊不清, 字幕, 风格, 作品, 画作, 画面, 静止, 整体发灰, " +
            "最差质量, 低质量, JPEG压缩残留, 丑陋的, 残缺的, 多余的手指, 画得不好的手部, " +
            "画得不好的脸部, 畸形的, 毁容的, 形态畸形的肢体, 手指融合, 静止不动的画面, " +
            "杂乱的背景, 三条腿, 背景人很多, 倒着走"
    }
}
