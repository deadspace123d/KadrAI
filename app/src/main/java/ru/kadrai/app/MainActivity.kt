package ru.kadrai.app

import android.app.Activity
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Bundle
import android.util.Base64
import android.view.Gravity
import android.widget.*
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors
import org.json.JSONArray
import org.json.JSONObject

class MainActivity : Activity() {
    private val worker = Executors.newSingleThreadExecutor()
    private var photo: Uri? = null
    private lateinit var preview: ImageView
    private lateinit var prompt: EditText
    private lateinit var status: TextView
    private lateinit var generate: Button

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(22, 24, 22, 20)
            setBackgroundColor(0xFF11131C.toInt())
        }
        fun heading(s: String, size: Float = 16f) = TextView(this).apply {
            text = s
            textSize = size
            setTextColor(-1)
        }
        root.addView(heading("KadrAI", 30f))
        root.addView(heading("Превращай фотографии в видео"))
        preview = ImageView(this).apply {
            setBackgroundColor(0xFF272B38.toInt())
            scaleType = ImageView.ScaleType.CENTER_CROP
        }
        root.addView(preview, LinearLayout.LayoutParams(-1, 180).apply { topMargin = 18 })
        root.addView(Button(this).apply {
            text = "Выбрать фотографию"
            setOnClickListener {
                startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                    type = "image/*"
                    addCategory(Intent.CATEGORY_OPENABLE)
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
                }, 10)
            }
        })
        root.addView(heading("Сценарий видео"))
        prompt = EditText(this).apply {
            hint = "Например: камера плавно приближается, волосы развеваются ветром…"
            minLines = 3
            gravity = Gravity.TOP
        }
        root.addView(prompt)
        generate = Button(this).apply {
            text = "Создать видео бесплатно"
            setOnClickListener { generateVideo() }
        }
        root.addView(generate)
        status = heading("Выбери фото и опиши, какое движение должно появиться.")
        root.addView(status)
        root.addView(heading("Wan 2.2 · бесплатный общий GPU-сервер", 13f))
        root.addView(heading("Оплата и API-токен не нужны. Возможны очередь, ожидание и временная недоступность сервера.", 12f))
        setContentView(ScrollView(this).apply { addView(root) })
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
                val imageDataUri = imageAsDataUri(image)
                val imageBytes = Base64.decode(imageDataUri.substringAfter(","), Base64.NO_WRAP)
                runOnUiThread { status.text = "Отправляю фото в бесплатную очередь Wan 2.2…" }
                val videoUrl = submitFreeGeneration(imageBytes, text)
                runOnUiThread {
                    generate.isEnabled = true
                    status.text = "Видео готово!"
                    val view = VideoView(this)
                    val dialog = android.app.AlertDialog.Builder(this)
                        .setTitle("Ваше видео")
                        .setView(view)
                        .setPositiveButton("Закрыть", null)
                        .create()
                    dialog.show()
                    view.layoutParams = android.view.ViewGroup.LayoutParams(-1, 600)
                    view.setVideoURI(Uri.parse(videoUrl))
                    view.setOnPreparedListener { view.start() }
                }
            } catch (e: Exception) {
                runOnUiThread {
                    status.text = "Не получилось: " + (e.message ?: e.toString())
                    generate.isEnabled = true
                }
            }
        }
    }

    private fun submitFreeGeneration(imageBytes: ByteArray, promptText: String): String {
        val boundary = "----KadrAI" + System.currentTimeMillis()
        val connection = URL(FREE_WORKER_URL).openConnection() as HttpURLConnection
        try {
            connection.requestMethod = "POST"
            connection.connectTimeout = 30000
            connection.readTimeout = 240000
            connection.doOutput = true
            connection.setRequestProperty("Content-Type", "multipart/form-data; boundary=$boundary")
            connection.setRequestProperty("Accept", "text/event-stream")

            DataOutputStream(connection.outputStream).use { out ->
                out.writeBytes("--$boundary\r\n")
                out.writeBytes("Content-Disposition: form-data; name=\"image\"; filename=\"kadrai.jpg\"\r\n")
                out.writeBytes("Content-Type: image/jpeg\r\n\r\n")
                out.write(imageBytes)
                out.writeBytes("\r\n--$boundary\r\n")
                out.writeBytes("Content-Disposition: form-data; name=\"params\"\r\n")
                out.writeBytes("Content-Type: application/json; charset=utf-8\r\n\r\n")
                val params = JSONObject()
                    .put("prompt", promptText)
                    .put("duration_seconds", 3.5)
                    .put("steps", 6)
                out.write(params.toString().toByteArray(Charsets.UTF_8))
                out.writeBytes("\r\n--$boundary--\r\n")
                out.flush()
            }

            val code = connection.responseCode
            if (code !in 200..299) {
                val stream = connection.errorStream ?: connection.inputStream
                val message = stream.bufferedReader().use { it.readText() }
                throw Exception("Сервер ответил HTTP $code: $message")
            }

            var eventName = "message"
            val dataLines = mutableListOf<String>()
            connection.inputStream.bufferedReader(Charsets.UTF_8).use { reader ->
                while (true) {
                    val line = reader.readLine() ?: break
                    if (line.isEmpty()) {
                        if (eventName == "complete") {
                            val payload = JSONArray(dataLines.joinToString("\n"))
                            val first = payload.opt(0)
                            return extractVideoUrl(first)
                                ?: throw Exception("Сервер завершил работу, но не вернул ссылку на MP4.")
                        }
                        if (eventName == "error") {
                            val raw = dataLines.joinToString("\n")
                            throw Exception("Ошибка модели: $raw")
                        }
                        if (eventName == "generating") {
                            runOnUiThread { status.text = "Wan 2.2 генерирует видео. Ждём…" }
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
            throw Exception("Соединение завершилось до получения видео. Возможно, сервер перегружен — попробуй ещё раз.")
        } finally {
            connection.disconnect()
        }
    }

    private fun extractVideoUrl(value: Any?): String? {
        if (value is JSONObject) {
            val url = value.optString("url")
            if (url.startsWith("https://")) return url
            val path = value.optString("path")
            if (path.isNotBlank()) return "$HF_SPACE_BASE/gradio_api/file=$path"
        }
        if (value is String && value.startsWith("https://")) return value
        return null
    }

    private fun imageAsDataUri(uri: Uri): String {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        contentResolver.openInputStream(uri).use { BitmapFactory.decodeStream(it, null, bounds) }
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) throw Exception("Не удалось прочитать фотографию.")
        var sample = 1
        while (bounds.outWidth / sample > 1024 || bounds.outHeight / sample > 1024) sample *= 2
        val options = BitmapFactory.Options().apply { inSampleSize = sample }
        var bitmap = contentResolver.openInputStream(uri).use {
            BitmapFactory.decodeStream(it, null, options)
        } ?: throw Exception("Не удалось открыть фотографию.")
        val maxSide = maxOf(bitmap.width, bitmap.height)
        if (maxSide > 1024) {
            val scale = 1024f / maxSide
            val resized = Bitmap.createScaledBitmap(bitmap, (bitmap.width * scale).toInt(), (bitmap.height * scale).toInt(), true)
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
        if (bytes.size() > 1_000_000) throw Exception("Фотография слишком большая после сжатия. Выбери другое изображение.")
        return "data:image/jpeg;base64," + Base64.encodeToString(bytes.toByteArray(), Base64.NO_WRAP)
    }

    companion object {
        private const val FREE_WORKER_URL = "https://nifty-vid.niftyvid.workers.dev/generate"
        private const val HF_SPACE_BASE = "https://cbensimon-wan2-2-fp8da-aoti-preview2.hf.space"
    }
}
