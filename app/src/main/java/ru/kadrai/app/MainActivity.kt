package ru.kadrai.app

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.Gravity
import android.widget.*
import java.net.HttpURLConnection
import java.net.URL
import java.util.UUID
import java.io.DataOutputStream
import java.util.concurrent.Executors

class MainActivity : Activity() {
    private val worker = Executors.newSingleThreadExecutor()
    private var photo: Uri? = null
    private lateinit var preview: ImageView
    private lateinit var prompt: EditText
    private lateinit var endpoint: EditText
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
            text = s; textSize = size; setTextColor(-1)
        }
        root.addView(heading("KadrAI", 30f))
        root.addView(heading("Превращай фотографии в видео"))
        preview = ImageView(this).apply {
            setBackgroundColor(0xFF272B38.toInt()); scaleType = ImageView.ScaleType.CENTER_CROP
        }
        root.addView(preview, LinearLayout.LayoutParams(-1, 180).apply { topMargin = 18 })
        root.addView(Button(this).apply {
            text = "Выбрать фотографию"
            setOnClickListener {
                startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                    type = "image/*"; addCategory(Intent.CATEGORY_OPENABLE)
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
                }, 10)
            }
        })
        root.addView(heading("Сценарий видео"))
        prompt = EditText(this).apply { hint = "Опиши движение, атмосферу и действия…"; minLines = 3; gravity = Gravity.TOP }
        root.addView(prompt)
        root.addView(heading("HTTPS API endpoint"))
        endpoint = EditText(this).apply { hint = "https://your-service/generate"; setSingleLine() }
        root.addView(endpoint)
        root.addView(heading("API token (необязательно)"))
        token = EditText(this).apply { hint = "Bearer token"; setSingleLine() }
        root.addView(token)
        generate = Button(this).apply { text = "Создать видео"; setOnClickListener { generateVideo() } }
        root.addView(generate)
        status = heading("Выбери фото и укажи совместимый API.")
        root.addView(status)
        setContentView(ScrollView(this).apply { addView(root) })
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == 10 && resultCode == RESULT_OK) data?.data?.let {
            photo = it
            try { contentResolver.takePersistableUriPermission(it, Intent.FLAG_GRANT_READ_URI_PERMISSION) } catch (_: Exception) {}
            preview.setImageURI(it)
            status.text = "Фото выбрано. Добавь сценарий."
        }
    }

    private fun generateVideo() {
        val image = photo ?: run { status.text = "Сначала выбери фотографию."; return }
        val text = prompt.text.toString().trim()
        val base = endpoint.text.toString().trim().trimEnd('/')
        if (text.isEmpty()) { status.text = "Напиши сценарий видео."; return }
        if (!base.startsWith("https://")) { status.text = "Укажи HTTPS API endpoint."; return }
        val secret = token.text.toString().trim()
        val mimeType = contentResolver.getType(image) ?: "image/jpeg"
        generate.isEnabled = false
        status.text = "Отправляю запрос…"
        worker.execute {
            try {
                val boundary = "KadrAI-" + UUID.randomUUID()
                val conn = URL(base).openConnection() as HttpURLConnection
                conn.requestMethod = "POST"; conn.doOutput = true
                conn.connectTimeout = 30000; conn.readTimeout = 120000
                conn.setRequestProperty("Content-Type", "multipart/form-data; boundary=$boundary")
                if (secret.isNotEmpty()) conn.setRequestProperty("Authorization", if (secret.startsWith("Bearer ")) secret else "Bearer $secret")
                DataOutputStream(conn.outputStream).use { out ->
                    out.writeBytes("--$boundary\r\nContent-Disposition: form-data; name=\"prompt\"\r\n\r\n$text\r\n")
                    out.writeBytes("--$boundary\r\nContent-Disposition: form-data; name=\"image\"; filename=\"photo.jpg\"\r\nContent-Type: application/octet-stream\r\n\r\n")
                    contentResolver.openInputStream(image)!!.use { it.copyTo(out) }
                    out.writeBytes("\r\n--$boundary--\r\n")
                }
                val code = conn.responseCode
                val stream = if (code in 200..299) conn.inputStream else conn.errorStream
                val body = stream.bufferedReader().use { it.readText() }
                conn.disconnect()
                if (code !in 200..299) throw Exception("HTTP $code: $body")
                val video = org.json.JSONObject(body).optString("video_url")
                if (video.isNullOrBlank()) throw Exception("Ответ API не содержит video_url. Нужен синхронный API или адаптер.")
                runOnUiThread {
                    generate.isEnabled = true
                    status.text = "Видео готово!"
                    val view = VideoView(this)
                    val dialog = android.app.AlertDialog.Builder(this).setTitle("Ваше видео").setView(view).setPositiveButton("Закрыть", null).create()
                    dialog.show()
                    view.layoutParams = android.view.ViewGroup.LayoutParams(-1, 600)
                    view.setVideoURI(Uri.parse(video))
                    view.setOnPreparedListener { view.start() }
                }
            } catch (e: Exception) {
                runOnUiThread { status.text = "Ошибка: " + e.toString(); generate.isEnabled = true }
            }
        }
    }
}
