package ru.kadrai.app

import android.app.Activity
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Bundle
import android.text.InputType
import android.util.Base64
import android.view.Gravity
import android.widget.*
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.UUID
import java.util.concurrent.Executors
import org.json.JSONArray
import org.json.JSONObject

class MainActivity : Activity() {
    private val worker = Executors.newSingleThreadExecutor()
    private var photo: Uri? = null
    private lateinit var preview: ImageView
    private lateinit var prompt: EditText
    private lateinit var token: EditText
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
            hint = "Опиши движение, атмосферу и действия…"
            minLines = 3
            gravity = Gravity.TOP
        }
        root.addView(prompt)
        root.addView(heading("Replicate API token"))
        token = EditText(this).apply {
            hint = "r8_…"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            setSingleLine()
        }
        root.addView(token)
        generate = Button(this).apply {
            text = "Создать видео"
            setOnClickListener { generateVideo() }
        }
        root.addView(generate)
        status = heading("Выбери фото, напиши сценарий и добавь API-токен.")
        root.addView(status)
        root.addView(heading("Wan 2.2 I2V Fast · 720p", 13f))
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
            status.text = "Фото выбрано. Добавь сценарий."
        }
    }

    private fun generateVideo() {
        val image = photo ?: run { status.text = "Сначала выбери фотографию."; return }
        val text = prompt.text.toString().trim()
        val secret = token.text.toString().trim().removePrefix("Bearer ").trim()
        if (text.isEmpty()) { status.text = "Напиши сценарий видео."; return }
        if (secret.isEmpty()) { status.text = "Введи Replicate API token."; return }

        generate.isEnabled = false
        status.text = "Подготавливаю фотографию…"
        worker.execute {
            try {
                val imageData = imageAsDataUri(image)
                runOnUiThread { status.text = "Отправляю запрос в Wan 2.2…" }

                val payload = JSONObject().put("input", JSONObject()
                    .put("image", imageData)
                    .put("prompt", text)
                    .put("num_frames", 81)
                    .put("resolution", "720p")
                    .put("aspect_ratio", "16:9")
                    .put("frames_per_second", 24)
                    .put("go_fast", true))

                val created = apiRequest(
                    "https://api.replicate.com/v1/models/wan-video/wan-2.2-i2v-fast/predictions",
                    "POST", secret, payload.toString()
                )
                val predictionId = created.optString("id")
                if (predictionId.isBlank()) throw Exception("Replicate не вернул ID задачи: $created")

                var prediction = created
                var attempts = 0
                while (prediction.optString("status") !in listOf("succeeded", "failed", "canceled")) {
                    if (attempts++ >= 180) throw Exception("Генерация занимает слишком много времени. Попробуй проверить позже.")
                    val state = prediction.optString("status", "starting")
                    runOnUiThread {
                        status.text = when (state) {
                            "starting" -> "Задача запускается…"
                            "processing" -> "Wan 2.2 генерирует видео…"
                            else -> "Ожидаю запуска модели…"
                        }
                    }
                    Thread.sleep(4000)
                    prediction = apiRequest(
                        "https://api.replicate.com/v1/predictions/$predictionId",
                        "GET", secret, null
                    )
                }

                if (prediction.optString("status") != "succeeded") {
                    throw Exception("Генерация не удалась: " + prediction.optString("error", prediction.optString("status")))
                }
                val videoUrl = outputUrl(prediction.opt("output"))
                    ?: throw Exception("Модель завершилась, но не вернула ссылку на видео.")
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
                    status.text = "Ошибка: " + (e.message ?: e.toString())
                    generate.isEnabled = true
                }
            }
        }
    }

    private fun apiRequest(url: String, method: String, secret: String, body: String?): JSONObject {
        val connection = URL(url).openConnection() as HttpURLConnection
        try {
            connection.requestMethod = method
            connection.connectTimeout = 30000
            connection.readTimeout = 60000
            connection.setRequestProperty("Authorization", "Bearer $secret")
            connection.setRequestProperty("Content-Type", "application/json")
            if (body != null) {
                connection.doOutput = true
                connection.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            }
            val code = connection.responseCode
            val stream = if (code in 200..299) connection.inputStream else connection.errorStream
            val response = stream.bufferedReader().use { it.readText() }
            if (code !in 200..299) throw Exception("HTTP $code: $response")
            return JSONObject(response)
        } finally {
            connection.disconnect()
        }
    }

    private fun outputUrl(output: Any?): String? {
        return when (output) {
            is String -> output.takeIf { it.startsWith("https://") }
            is JSONArray -> (0 until output.length()).firstNotNullOfOrNull { output.optString(it).takeIf { value -> value.startsWith("https://") } }
            else -> null
        }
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
}
