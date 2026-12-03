package ru.kadrai.app

import android.app.Activity
import android.content.ContentValues
import android.content.Intent
import android.content.SharedPreferences
import android.text.InputType
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Bundle
import android.os.Environment
import android.provider.MediaStore
import android.view.Gravity
import android.view.ViewGroup
import android.widget.*
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import okhttp3.ConnectionPool
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.MultipartBody

class MainActivity : Activity() {
    private class ReplicaChangedException(message: String) : Exception(message)
    private val worker = Executors.newSingleThreadExecutor()
    // One persistent HTTP/2 pool keeps upload, queue, SSE and MP4 download on the same HF replica.
    private val httpClient = OkHttpClient.Builder()
        .protocols(listOf(okhttp3.Protocol.HTTP_2, okhttp3.Protocol.HTTP_1_1))
        .connectionPool(ConnectionPool(1, 10, TimeUnit.MINUTES))
        .connectTimeout(30, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.MINUTES)
        .writeTimeout(2, TimeUnit.MINUTES)
        .callTimeout(22, TimeUnit.MINUTES)
        .retryOnConnectionFailure(false)
        .build()
    private var photo: Uri? = null
    private var pinnedReplica: String? = null
    private lateinit var preview: ImageView
    private lateinit var prompt: EditText
    private lateinit var status: TextView
    private lateinit var generate: Button
    private lateinit var quotaButton: Button
    private lateinit var hfTokenInput: EditText
    private lateinit var securePrefs: SharedPreferences
    private lateinit var durationSpinner: Spinner
    private lateinit var settingsPrefs: SharedPreferences

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        securePrefs = EncryptedSharedPreferences.create(
            this,
            "kadrai_secure",
            MasterKey.Builder(this).setKeyScheme(MasterKey.KeyScheme.AES256_GCM).build(),
            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
        )
        settingsPrefs = getSharedPreferences("kadrai_settings", MODE_PRIVATE)
        // 0 — violet night, 1 — light, 2 — ocean blue, 3 — emerald, 4 — rose.
        val themeIndex = settingsPrefs.getInt("theme_index", 0).coerceIn(0, 4)
        val isLightTheme = themeIndex == 1
        val pageBackground = when (themeIndex) {
            1 -> 0xFFF4F5FA.toInt()
            2 -> 0xFF081522.toInt()
            3 -> 0xFF0B1916.toInt()
            4 -> 0xFF1B1019.toInt()
            else -> 0xFF0B0D16.toInt()
        }
        window.statusBarColor = pageBackground
        window.navigationBarColor = pageBackground
        window.decorView.systemUiVisibility = if (isLightTheme)
            android.view.View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR or android.view.View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR else 0

        fun themed(value: Int): Int {
            val accent = when (themeIndex) {
                1 -> 0xFF705CCB.toInt()
                2 -> 0xFF62B6FF.toInt()
                3 -> 0xFF55D6A0.toInt()
                4 -> 0xFFFF83B5.toInt()
                else -> 0xFFB9AEFF.toInt()
            }
            return when (value) {
                0xFF0B0D16.toInt() -> pageBackground
                0xFF171A28.toInt() -> when (themeIndex) {
                    1 -> 0xFFFFFFFF.toInt()
                    2 -> 0xFF102338.toInt()
                    3 -> 0xFF122820.toInt()
                    4 -> 0xFF2A1723.toInt()
                    else -> value
                }
                0xFF24283A.toInt() -> when (themeIndex) {
                    1 -> 0xFFEEF0F7.toInt()
                    2 -> 0xFF19334D.toInt()
                    3 -> 0xFF1B3A30.toInt()
                    4 -> 0xFF402236.toInt()
                    else -> value
                }
                0xFF292D42.toInt(), 0xFF30344B.toInt() -> when (themeIndex) {
                    1 -> 0xFFDDE1EC.toInt()
                    2 -> 0xFF244762.toInt()
                    3 -> 0xFF285344.toInt()
                    4 -> 0xFF60334D.toInt()
                    else -> value
                }
                0xFFF4F5FF.toInt() -> if (isLightTheme) 0xFF202235.toInt() else 0xFFF4F5FF.toInt()
                0xFF9DA3B8.toInt() -> if (isLightTheme) 0xFF73798D.toInt() else 0xFFB3C0D2.toInt()
                0xFF777E95.toInt() -> if (isLightTheme) 0xFF858B9D.toInt() else 0xFF8799AD.toInt()
                0xFFB9AEFF.toInt(), 0xFF9C8CFF.toInt() -> accent
                0xFF24203D.toInt() -> when (themeIndex) {
                    1 -> 0xFFECE9FA.toInt()
                    2 -> 0xFF18334D.toInt()
                    3 -> 0xFF18392D.toInt()
                    4 -> 0xFF402036.toInt()
                    else -> value
                }
                0xFF343052.toInt() -> when (themeIndex) {
                    1 -> 0xFFE7E1FF.toInt()
                    2 -> 0xFF214D72.toInt()
                    3 -> 0xFF20533F.toInt()
                    4 -> 0xFF63304A.toInt()
                    else -> value
                }
                else -> value
            }
        }
        fun panel(color: Int, radius: Float = 22f, stroke: Int = 0): android.graphics.drawable.GradientDrawable =
            android.graphics.drawable.GradientDrawable().apply {
                setColor(themed(color))
                cornerRadius = radius * resources.displayMetrics.density
                if (stroke != 0) setStroke((1 * resources.displayMetrics.density).toInt(), themed(stroke))
            }
        fun text(value: String, size: Float, color: Int, bold: Boolean = false) =
            TextView(this).apply {
                text = value
                textSize = size
                setTextColor(themed(color))
                typeface = android.graphics.Typeface.create(if (bold) "sans-serif-medium" else "sans-serif", android.graphics.Typeface.NORMAL)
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
            setBackgroundColor(pageBackground)
        }

        val brandRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val brand = text("Kadr", 29f, white, true)
        val ai = text("AI", 29f, 0xFF9C8CFF.toInt(), true)
        brandRow.addView(brand)
        brandRow.addView(ai)
        val themeButton = Button(this).apply {
            text = "🎨"
            contentDescription = "Выбрать оформление приложения"
            isAllCaps = false
            textSize = 18f
            setTextColor(themed(white))
            background = panel(0xFF24283A.toInt(), 14f)
            setOnClickListener {
                val themes = arrayOf("Фиолетовая ночь", "Светлая", "Океанская синяя", "Изумрудная", "Розовая")
                android.app.AlertDialog.Builder(this@MainActivity)
                    .setTitle("Оформление KadrAI")
                    .setSingleChoiceItems(themes, themeIndex) { dialog, which ->
                        settingsPrefs.edit().putInt("theme_index", which).apply()
                        dialog.dismiss()
                        recreate()
                    }
                    .setNegativeButton("Отмена", null)
                    .show()
            }
        }
        brandRow.addView(android.view.View(this), LinearLayout.LayoutParams(0, 1, 1f))
        brandRow.addView(themeButton, LinearLayout.LayoutParams(dp(46), dp(42)))
        root.addView(brandRow)
        root.addView(space(18))
        root.addView(text("Оживи свои фотографии", 23f, white, true))

        // Model picker is always available on the main screen. Only end-to-end verified
        // free providers are selectable; experimental providers are shown as pending.
        val modelName = settingsPrefs.getString("model_name_wan22", "Wan 2.2 Fast").orEmpty()
        val modelButton = Button(this).apply {
            isAllCaps = false
            textSize = 14f
            gravity = Gravity.CENTER_VERTICAL
            setTextColor(themed(white))
            background = panel(0xFF24203D.toInt(), 18f, 0xFF343052.toInt())
            setPadding(dp(16), dp(8), dp(16), dp(8))
            text = "✦   ${modelName}   ▾"
            contentDescription = "Выбрать или переименовать нейросеть"
        }
        modelButton.setOnClickListener {
            modelButton.animate().scaleX(0.985f).scaleY(0.985f).setDuration(80).withEndAction {
                modelButton.animate().scaleX(1f).scaleY(1f).setDuration(110).start()
            }.start()
            val chooser = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(18), dp(8), dp(18), dp(8))
            }
            val activeCard = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(15), dp(14), dp(15), dp(14))
                background = panel(0xFF24203D.toInt(), 18f, 0xFF9C8CFF.toInt())
            }
            activeCard.addView(text("✦   ${settingsPrefs.getString("model_name_wan22", "Wan 2.2 Fast")}", 17f, white, true))
            activeCard.addView(space(6))
            activeCard.addView(text("Проверенная модель · бесплатная очередь Hugging Face", 12f, muted))
            activeCard.addView(space(8))
            activeCard.addView(text("Активна. Генерация использует официальный Wan 2.2 Fast Space.", 12f, 0xFFB9AEFF.toInt()))
            chooser.addView(activeCard)
            chooser.addView(space(14))
            chooser.addView(text("СЛЕДУЮЩИЕ КАНДИДАТЫ", 11f, muted, true))
            chooser.addView(space(7))
            val candidates = listOf(
                "LTX-Video" to "Ищем бесплатный сервер и проверяем image-to-video",
                "CogVideoX" to "Проверяем доступность GPU и API генерации",
                "HunyuanVideo" to "Проверяем требования к памяти и бесплатный хостинг"
            )
            candidates.forEach { (name, detail) ->
                val row = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(dp(13), dp(11), dp(13), dp(11))
                    background = panel(0xFF171A28.toInt(), 14f)
                    alpha = 0.72f
                }
                row.addView(text(name, 14f, white, true))
                row.addView(space(4))
                row.addView(text("Проверяется · $detail", 11f, muted))
                chooser.addView(row, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(7) })
            }
            chooser.addView(text("Непроверенные модели не включаются в генерацию, чтобы приложение не отправляло запросы на неработающие серверы.", 11f, muted))
            android.app.AlertDialog.Builder(this@MainActivity)
                .setTitle("Нейросеть для генерации")
                .setView(chooser)
                .setNeutralButton("Переименовать") { _, _ ->
                    val editor = EditText(this@MainActivity).apply {
                        setSingleLine(true)
                        setText(settingsPrefs.getString("model_name_wan22", "Wan 2.2 Fast"))
                        setSelection(text.length)
                        hint = "Название нейросети"
                    }
                    android.app.AlertDialog.Builder(this@MainActivity)
                        .setTitle("Своё название")
                        .setView(editor)
                        .setNegativeButton("Отмена", null)
                        .setPositiveButton("Сохранить") { _, _ ->
                            val customName = editor.text.toString().trim().take(32)
                            if (customName.isNotEmpty()) {
                                settingsPrefs.edit().putString("model_name_wan22", customName).apply()
                                modelButton.text = "✦   $customName   ▾"
                            }
                        }
                        .show()
                }
                .setPositiveButton("Готово", null)
                .show()
        }
        root.addView(modelButton, LinearLayout.LayoutParams(-1, dp(54)).apply { topMargin = dp(14) })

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
            setTextColor(themed(white))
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
            setHintTextColor(themed(0xFF777E95.toInt()))
            setTextColor(themed(white))
            textSize = 15f
            minLines = 4
            gravity = Gravity.TOP
            setPadding(dp(16), dp(15), dp(16), dp(15))
            background = panel(0xFF171A28.toInt(), 18f, 0xFF30344B.toInt())
        }
        prompt.typeface = android.graphics.Typeface.create("sans-serif", android.graphics.Typeface.NORMAL)
        root.addView(prompt, LinearLayout.LayoutParams(-1, -2))

        root.addView(space(18))
        root.addView(text("ДЛИТЕЛЬНОСТЬ ВИДЕО", 12f, 0xFFB9AEFF.toInt(), true))
        root.addView(space(8))
        val durationLabels = arrayOf("2,5 секунды", "3,5 секунды", "5 секунд")
        durationSpinner = Spinner(this).apply {
            adapter = object : ArrayAdapter<String>(this@MainActivity, android.R.layout.simple_spinner_item, durationLabels) {
                override fun getView(position: Int, convertView: android.view.View?, parent: android.view.ViewGroup): android.view.View {
                    return (super.getView(position, convertView, parent) as TextView).apply {
                        setTextColor(themed(white))
                        textSize = 14f
                        setPadding(dp(16), dp(8), dp(16), dp(8))
                    }
                }
                override fun getDropDownView(position: Int, convertView: android.view.View?, parent: android.view.ViewGroup): android.view.View {
                    return (super.getDropDownView(position, convertView, parent) as TextView).apply {
                        setTextColor(themed(white))
                        setBackgroundColor(themed(0xFF171A28.toInt()))
                        textSize = 14f
                        setPadding(dp(16), dp(12), dp(16), dp(12))
                    }
                }
            }.also { it.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item) }
            setSelection(settingsPrefs.getInt("duration_index", 0).coerceIn(0, 2))
            background = panel(0xFF171A28.toInt(), 16f, 0xFF30344B.toInt())
            onItemSelectedListener = object : android.widget.AdapterView.OnItemSelectedListener {
                override fun onNothingSelected(parent: android.widget.AdapterView<*>?) {}
                override fun onItemSelected(parent: android.widget.AdapterView<*>?, view: android.view.View?, position: Int, id: Long) {
                    settingsPrefs.edit().putInt("duration_index", position).apply()
                }
            }
        }
        root.addView(durationSpinner, LinearLayout.LayoutParams(-1, dp(52)))

        root.addView(space(18))
        root.addView(text("HUGGING FACE TOKEN", 12f, 0xFFB9AEFF.toInt(), true))
        root.addView(space(9))
        hfTokenInput = EditText(this).apply {
            hint = "Токен Hugging Face (hf_...)"
            setHintTextColor(themed(0xFF777E95.toInt()))
            setTextColor(themed(white))
            textSize = 14f
            setSingleLine(true)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            setPadding(dp(16), dp(14), dp(16), dp(14))
            background = panel(0xFF171A28.toInt(), 16f, 0xFF30344B.toInt())
            setText(securePrefs.getString("hf_token", "").orEmpty())
        }
        root.addView(hfTokenInput, LinearLayout.LayoutParams(-1, dp(54)))
        val tokenHelp = text("Получить бесплатный токен Read  ↗", 12f, 0xFFB9AEFF.toInt()).apply {
            setPadding(0, dp(9), 0, 0)
            setOnClickListener {
                startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://huggingface.co/settings/tokens")))
            }
        }
        root.addView(tokenHelp)

        quotaButton = Button(this).apply {
            text = "Проверить остаток GPU-квоты"
            isAllCaps = false
            textSize = 14f
            setTextColor(themed(white))
            background = panel(0xFF24283A.toInt(), 14f)
            setOnClickListener { checkZeroGpuQuota() }
        }
        root.addView(quotaButton, LinearLayout.LayoutParams(-1, dp(48)).apply { topMargin = dp(12) })

        root.addView(space(18))
        generate = Button(this).apply {
            text = "✦   Создать видео"
            isAllCaps = false
            textSize = 17f
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            setTextColor(0xFF111020.toInt())
            background = android.graphics.drawable.GradientDrawable(
                android.graphics.drawable.GradientDrawable.Orientation.LEFT_RIGHT,
                when (themeIndex) {
                    1 -> intArrayOf(0xFFB8A8FF.toInt(), 0xFF8F80F5.toInt())
                    2 -> intArrayOf(0xFF62B6FF.toInt(), 0xFF347DD1.toInt())
                    3 -> intArrayOf(0xFF55D6A0.toInt(), 0xFF239B72.toInt())
                    4 -> intArrayOf(0xFFFF83B5.toInt(), 0xFFD84F8B.toInt())
                    else -> intArrayOf(0xFFB9A7FF.toInt(), 0xFF8F80F5.toInt())
                }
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
        setContentView(ScrollView(this).apply {
            isFillViewport = true
            clipToPadding = false
            setBackgroundColor(pageBackground)
            addView(root)
        })
        root.alpha = 0f
        root.translationY = dp(12).toFloat()
        root.animate().alpha(1f).translationY(0f).setDuration(320).start()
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

    private fun checkZeroGpuQuota() {
        val token = hfTokenInput.text.toString().trim()
        if (!token.startsWith("hf_")) {
            status.text = "Сначала добавь токен Hugging Face."
            return
        }
        securePrefs.edit().putString("hf_token", token).apply()
        quotaButton.isEnabled = false
        status.text = "Проверяю остаток бесплатного GPU-времени…"
        worker.execute {
            try {
                val request = Request.Builder()
                    .url("https://huggingface.co/api/spaces/zero-gpu/quota")
                    .header("Authorization", "Bearer $token")
                    .header("User-Agent", "KadrAI-Android/1.14")
                    .get()
                    .build()
                httpClient.newCall(request).execute().use { response ->
                    val body = response.body?.string().orEmpty()
                    if (!response.isSuccessful) {
                        val reason = when (response.code) {
                            401 -> "Токен не принят (ошибка 401). Проверь его."
                            403 -> "Нет доступа к данным квоты (ошибка 403). Для токена нужно разрешение на чтение данных биллинга."
                            else -> "Hugging Face вернул ошибку ${response.code}: ${body.take(500)}"
                        }
                        throw Exception(reason)
                    }
                    val json = JSONObject(body)
                    val remainingSeconds = json.optDouble("current", Double.NaN)
                    val baseSeconds = json.optDouble("base", Double.NaN)
                    if (remainingSeconds.isNaN() || baseSeconds.isNaN()) {
                        throw Exception("Получен неизвестный формат ответа квоты: ${body.take(500)}")
                    }
                    val usedSeconds = (baseSeconds - remainingSeconds).coerceAtLeast(0.0)
                    val resetsAt = json.optString("resetsAt").takeIf { it.isNotBlank() && it != "null" }
                    val overquotaUsed = json.optDouble("overquotaUsed", 0.0)
                    val runs = json.optJSONObject("runs")
                    val ru = java.util.Locale("ru", "RU")
                    fun number(value: Double, digits: Int): String =
                        String.format(ru, "%.${digits}f", value)
                    fun localTime(value: String, pattern: String): String = try {
                        java.time.Instant.parse(value)
                            .atZone(java.time.ZoneId.systemDefault())
                            .format(java.time.format.DateTimeFormatter.ofPattern(pattern, ru))
                    } catch (_: Exception) { value }

                    val message = buildString {
                        append("ОСТАТОК GPU-ВРЕМЕНИ\n")
                        append(number(remainingSeconds, 1)).append(" сек. (")
                            .append(number(remainingSeconds / 60.0, 2)).append(" мин.) из ")
                            .append(number(baseSeconds, 0)).append(" сек. (")
                            .append(number(baseSeconds / 60.0, 1)).append(" мин.)")
                        append("\nИспользовано: ").append(number(usedSeconds, 1)).append(" сек.")
                        if (resetsAt != null) {
                            append("\nОбновление квоты: ").append(localTime(resetsAt, "dd.MM.yyyy, HH:mm"))
                        } else append("\nВремя обновления квоты пока неизвестно.")
                        if (runs != null) {
                            append("\n\nЗАПУСКИ ВИДЕО\n")
                            append("Использовано: ").append(runs.optInt("used", 0))
                                .append(" из ").append(runs.optInt("limit", 0))
                            append("\nОсталось запусков: ").append(runs.optInt("remaining", 0))
                            val runsReset = runs.optString("resetsAt").takeIf { it.isNotBlank() && it != "null" }
                            if (runsReset != null) {
                                append("\nОбновление лимита запусков: ").append(localTime(runsReset, "HH:mm"))
                            }
                        }
                        if (overquotaUsed > 0.0) {
                            append("\nИспользовано сверх лимита: ").append(number(overquotaUsed, 1)).append(" сек.")
                        }
                        append("\n\nДанные получены напрямую от Hugging Face.")
                    }
                    runOnUiThread { status.text = message }
                }
            } catch (e: Exception) {
                runOnUiThread { status.text = "Не удалось проверить квоту: " + (e.message ?: e.toString()) }
            } finally {
                runOnUiThread { quotaButton.isEnabled = true }
            }
        }
    }

    private fun generateVideo() {
        val image = photo ?: run { status.text = "Сначала выбери фотографию."; return }
        val text = prompt.text.toString().trim()
        if (text.isEmpty()) { status.text = "Напиши сценарий видео."; return }
        val token = hfTokenInput.text.toString().trim()
        if (!token.startsWith("hf_")) {
            status.text = "Вставь бесплатный Hugging Face Read-токен. Это не платный API-ключ."
            return
        }
        securePrefs.edit().putString("hf_token", token).apply()
        generate.isEnabled = false
        status.text = "Подготавливаю фотографию…"
        val durationSeconds = doubleArrayOf(2.5, 3.5, 5.0)[durationSpinner.selectedItemPosition.coerceIn(0, 2)]
        worker.execute {
            try {
                // Match the 512px input ceiling used by the passing live Wan 2.2 Fast test.
                // Smaller inputs reduce free-GPU memory pressure and avoid failures on ordinary photos.
                val imageBytes = imageAsJpegBytes(image, 512)
                // Use the official Wan 2.2 Fast Space: the latest end-to-end
                // CI generation test passed there. The former backup Space failed live tests.
                val videoFile = runGenerationSession(
                    HF_FAST_SPACE_BASE, true, imageBytes, text, token, durationSeconds
                )
                runOnUiThread {
                    generate.isEnabled = true
                    status.text = "Видео готово! Можно посмотреть или сохранить MP4."
                    showVideo(videoFile)
                }
            } catch (e: Exception) {
                runOnUiThread {
                    val message = e.message ?: e.toString()
                    status.text = if (message.contains("HTTP 401") || message.contains("HTTP 403")) {
                        "Hugging Face не принял токен. Создай Read-токен и вставь его заново."
                    } else "Не получилось: $message"
                    generate.isEnabled = true
                }
            }
        }
    }

    private fun runGenerationSession(
        baseUrl: String,
        officialFast: Boolean,
        imageBytes: ByteArray,
        promptText: String,
        token: String,
        durationSeconds: Double
    ): File {
        var lastReplicaError: Exception? = null
        for (attempt in 0..1) {
            try {
                pinnedReplica = null
                httpClient.connectionPool.evictAll()
                runOnUiThread {
                    status.text = when {
                        officialFast -> "Загружаю фото на официальный сервер Wan 2.2 Fast…"
                        attempt == 0 -> "Загружаю фотографию в Hugging Face…"
                        else -> "GPU-копия сменилась. Переподключаюсь и повторяю…"
                    }
                }
                val imagePath = uploadImage(imageBytes, token, baseUrl)
                runOnUiThread { status.text = "Фото загружено. Отправляю задачу Wan 2.2…" }
                val eventId = submitGeneration(imagePath, promptText, imageBytes.size, token, durationSeconds, baseUrl, officialFast)
                runOnUiThread { status.text = "Задача принята. Ожидаю свободный GPU…" }
                val videoUrl = waitForVideo(eventId, token, baseUrl)
                runOnUiThread { status.text = "Загружаю готовый MP4…" }
                return downloadVideoToCache(videoUrl, token)
            } catch (e: ReplicaChangedException) {
                lastReplicaError = e
                if (attempt == 1) throw e
            }
        }
        throw lastReplicaError ?: Exception("Не удалось восстановить соединение с GPU.")
    }

    private fun buildStableMotionPrompt(userPrompt: String): String {
        val stability = "Preserve the exact identity and continuity of every person and every object from the input image for the entire video. Any object visible in the first frame must remain the same object with the same shape, color, material, size and details in every frame; never replace, transform, duplicate, remove or reinterpret it. Keep held objects firmly consistent in the same hands and preserve their contact and position unless the prompt explicitly asks to move them. Preserve faces, hands, clothing, body proportions and background. Animate only the requested action with subtle physically plausible motion. Keep the camera stable unless camera movement is explicitly requested. No morphing, melting, warping, wobbling, flicker or unintended changes."
        return "$userPrompt. $stability"
    }

    private fun imageAsJpegBytes(uri: Uri, maxSideLimit: Int): ByteArray {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        contentResolver.openInputStream(uri).use { BitmapFactory.decodeStream(it, null, bounds) }
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
            throw Exception("Не удалось прочитать фотографию.")
        }
        var sample = 1
        while (bounds.outWidth / sample > maxSideLimit * 2 || bounds.outHeight / sample > maxSideLimit * 2) sample *= 2
        val options = BitmapFactory.Options().apply { inSampleSize = sample }
        var bitmap = contentResolver.openInputStream(uri).use {
            BitmapFactory.decodeStream(it, null, options)
        } ?: throw Exception("Не удалось открыть фотографию.")
        val maxSide = maxOf(bitmap.width, bitmap.height)
        if (maxSide > maxSideLimit) {
            val scale = maxSideLimit.toFloat() / maxSide
            val resized = Bitmap.createScaledBitmap(
                bitmap,
                (bitmap.width * scale).toInt().coerceAtLeast(1),
                (bitmap.height * scale).toInt().coerceAtLeast(1),
                true
            )
            bitmap.recycle()
            bitmap = resized
        }
        // Wan's video VAE expects dimensions aligned to 16 pixels.
        val alignedWidth = (bitmap.width / 16 * 16).coerceAtLeast(16)
        val alignedHeight = (bitmap.height / 16 * 16).coerceAtLeast(16)
        if (alignedWidth != bitmap.width || alignedHeight != bitmap.height) {
            val aligned = Bitmap.createScaledBitmap(bitmap, alignedWidth, alignedHeight, true)
            bitmap.recycle()
            bitmap = aligned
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

    // All four stages use the same OkHttpClient and persistent HTTP/2 connection.
    // HF Spaces can route separate TCP connections to different replicas; that breaks Gradio sessions.
    private fun uploadImage(imageBytes: ByteArray, token: String, baseUrl: String): String {
        val body = MultipartBody.Builder()
            .setType(MultipartBody.FORM)
            .addFormDataPart("files", "kadrai.jpg",
                imageBytes.toRequestBody("image/jpeg".toMediaType()))
            .build()
        val request = Request.Builder()
            .url("$baseUrl/gradio_api/upload")
            .header("User-Agent", "KadrAI-Android/1.14")
            .header("Authorization", "Bearer $token")
            .post(body)
            .build()
        httpClient.newCall(request).execute().use { response ->
            verifyReplica(response)
            val text = response.body?.string().orEmpty()
            if (!response.isSuccessful) throw Exception("Ошибка загрузки фото (HTTP ${response.code}): $text")
            val paths = JSONArray(text)
            val path = paths.optString(0)
            if (path.isBlank() || path == "null") throw Exception("Сервер не вернул путь загруженного фото.")
            return path
        }
    }

    private fun submitGeneration(
        imagePath: String,
        promptText: String,
        imageSize: Int,
        token: String,
        durationSeconds: Double,
        baseUrl: String,
        officialFast: Boolean
    ): String {
        val file = JSONObject()
            .put("path", imagePath)
            .put("url", "$baseUrl/gradio_api/file=$imagePath")
            .put("orig_name", "kadrai.jpg")
            .put("size", imageSize)
            .put("mime_type", "image/jpeg")
            .put("meta", JSONObject().put("_type", "gradio.FileData"))

        val data = if (officialFast) {
            // Official Wan 2.2 Fast Space: 9 inputs, validated by live end-to-end test.
            JSONArray()
                .put(file)
                .put(buildStableMotionPrompt(promptText))
                .put(6)
                .put(DEFAULT_NEGATIVE_PROMPT)
                .put(3.5)
                .put(1.0)
                .put(1.0)
                .put(42)
                .put(true)
        } else {
            // Backup Space API: 24 inputs.
            JSONArray()
                .put(file)
                .put(JSONObject.NULL)
                .put("Single Image")
                .put(buildStableMotionPrompt(promptText))
                .put("Cinematic")
                .put("Slow Push In")
                .put("Medium")
                .put(true)
                .put(true)
                .put("Auto (keep source ratio)")
                .put(durationSeconds)
                .put(16)
                .put("Balanced")
                .put(6)
                .put("")
                .put(7)
                .put(42)
                .put(true)
                .put(1.0)
                .put(1.0)
                .put("UniPCMultistep")
                .put(3.0)
                .put(true)
                .put(true)
        }

        val request = Request.Builder()
            .url("$baseUrl/gradio_api/call/generate_video")
            .header("User-Agent", "KadrAI-Android/1.14")
            .header("Authorization", "Bearer $token")
            .post(JSONObject().put("data", data).toString()
                .toRequestBody("application/json; charset=utf-8".toMediaType()))
            .build()
        httpClient.newCall(request).execute().use { response ->
            verifyReplica(response)
            val responseText = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                throw Exception("Не удалось отправить задачу (HTTP ${response.code}): $responseText")
            }
            val eventId = JSONObject(responseText).optString("event_id")
            if (eventId.isBlank() || eventId == "null") {
                throw Exception("Сервер не вернул номер задачи: $responseText")
            }
            return eventId
        }
    }

    private fun waitForVideo(eventId: String, token: String, baseUrl: String): String {
        val request = Request.Builder()
            .url("$baseUrl/gradio_api/call/generate_video/$eventId")
            .header("User-Agent", "KadrAI-Android/1.14")
            .header("Authorization", "Bearer $token")
            .header("Accept", "text/event-stream")
            .get()
            .build()
        httpClient.newCall(request).execute().use { response ->
            if (!response.isSuccessful) {
                throw Exception("Не удалось получить результат (HTTP ${response.code}): " +
                    response.body?.string().orEmpty())
            }
            verifyReplica(response)
            val replica = response.header("x-proxied-replica") ?: "не указан"
            runOnUiThread { status.text = "Соединение с GPU-копией $replica. Ожидаю видео…" }
            var eventName = "message"
            val dataLines = mutableListOf<String>()
            val eventTrace = mutableListOf<String>()
            val reader = response.body?.charStream()?.buffered()
                ?: throw Exception("Сервер открыл пустой SSE-поток.")
            reader.use {
                while (true) {
                    val line = it.readLine() ?: break
                    if (line.isEmpty()) {
                        val raw = dataLines.joinToString("\n")
                        eventTrace.add("event=" + eventName + " data=" + raw.take(1200))
                        if (eventTrace.size > 12) eventTrace.removeAt(0)
                        when (eventName) {
                            "complete" -> {
                                val payload = JSONArray(raw)
                                val url = extractVideoUrl(payload.opt(0), baseUrl) ?: extractVideoUrl(payload.opt(1), baseUrl)
                                return url ?: throw Exception("Генерация завершилась без ссылки на MP4. Ответ: $raw")
                            }
                            "error" -> {
                                val parsed = try { JSONTokener(raw).nextValue() } catch (_: Exception) { raw }
                                val message = when (parsed) {
                                    null, JSONObject.NULL -> "Сервер завершил генерацию без описания причины. Это НЕ подтверждает исчерпание квоты: проверь остаток кнопкой «Проверить остаток GPU-квоты». Возможны сбой модели, перегрузка GPU или ошибка Space."
                                    is JSONObject -> parsed.optString("message").takeIf { v -> v.isNotBlank() && v != "null" }
                                        ?: parsed.optString("error").takeIf { v -> v.isNotBlank() && v != "null" }
                                        ?: "Wan 2.2 отклонил задачу без подробностей."
                                    is String -> parsed.takeIf { v -> v.isNotBlank() && v != "null" } ?: "Пустая ошибка Wan 2.2."
                                    else -> parsed.toString()
                                }
                                throw Exception(message + "\nДиагностика SSE: replica=$replica; " + eventTrace.joinToString(" | "))
                            }
                            "generating" -> runOnUiThread { status.text = "Wan 2.2 генерирует видео…" }
                            "estimation" -> runOnUiThread { status.text = "Ожидаю GPU в бесплатной очереди…" }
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
            throw Exception("SSE-соединение закрылось до получения видео. GPU-копия: $replica")
        }
    }

    private fun downloadVideoToCache(videoUrl: String, token: String): File {
        val request = Request.Builder()
            .url(videoUrl)
            .header("User-Agent", "KadrAI-Android/1.14")
            .header("Authorization", "Bearer $token")
            .get()
            .build()
        httpClient.newCall(request).execute().use { response ->
            verifyReplica(response)
            if (!response.isSuccessful) throw Exception("Не удалось скачать MP4 с GPU-копии (HTTP ${response.code}).")
            val body = response.body ?: throw Exception("Сервер вернул пустой MP4.")
            if (body.contentLength() in 1L..9_999L) throw Exception("Сервер вернул слишком маленький MP4.")
            val file = File(cacheDir, "kadrai_video_${System.currentTimeMillis()}.mp4")
            body.byteStream().use { input -> FileOutputStream(file).use { output -> input.copyTo(output) } }
            if (file.length() < 10_000) {
                file.delete()
                throw Exception("Скачанный MP4 повреждён или пуст.")
            }
            return file
        }
    }

    private fun verifyReplica(response: okhttp3.Response) {
        val replica = response.header("x-proxied-replica") ?: return
        val previous = pinnedReplica
        if (previous != null && previous != replica) {
            throw ReplicaChangedException("Hugging Face снова переключил GPU-копию ($previous → $replica). Не удалось восстановить сессию после повторного подключения.")
        }
        pinnedReplica = replica
    }

    private fun extractVideoUrl(value: Any?, baseUrl: String): String? {
        if (value is JSONArray) {
            for (index in 0 until value.length()) {
                val found = extractVideoUrl(value.opt(index), baseUrl)
                if (found != null) return found
            }
        }
        if (value is JSONObject) {
            // Gradio 6 VideoData: { video: { path, url, ... }, subtitles: null }
            for (key in listOf("video", "path", "url", "value")) {
                val nested = value.opt(key)
                if (nested != null && nested !== JSONObject.NULL) {
                    val found = extractVideoUrl(nested, baseUrl)
                    if (found != null) return found
                }
            }
        }
        if (value is String) {
            if (value.startsWith("https://") || value.startsWith("http://")) return value
            if (value.startsWith("/")) return "$baseUrl/gradio_api/file=$value"
        }
        return null
    }

    private fun showVideo(videoFile: File) {
        val density = resources.displayMetrics.density
        val video = VideoView(this).apply {
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                (230 * density).toInt()
            )
            setVideoURI(Uri.fromFile(videoFile))
            setMediaController(MediaController(this@MainActivity).also { it.setAnchorView(this) })
            setOnPreparedListener { it.isLooping = true; start() }
        }
        android.app.AlertDialog.Builder(this)
            .setTitle("Ваше видео")
            .setView(video)
            .setNeutralButton("Сохранить MP4") { _, _ -> saveVideoToDownloads(videoFile) }
            .setPositiveButton("Закрыть", null)
            .show()
    }

    private fun saveVideoToDownloads(source: File) {
        try {
            if (android.os.Build.VERSION.SDK_INT >= 29) {
                val values = ContentValues().apply {
                    put(MediaStore.Downloads.DISPLAY_NAME, "KadrAI_" + System.currentTimeMillis() + ".mp4")
                    put(MediaStore.Downloads.MIME_TYPE, "video/mp4")
                    put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
                    put(MediaStore.Downloads.IS_PENDING, 1)
                }
                val uri = contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                    ?: throw Exception("Не удалось создать файл в Загрузках.")
                contentResolver.openOutputStream(uri)?.use { output ->
                    FileInputStream(source).use { input -> input.copyTo(output) }
                } ?: throw Exception("Не удалось записать MP4.")
                values.clear()
                values.put(MediaStore.Downloads.IS_PENDING, 0)
                contentResolver.update(uri, values, null, null)
            } else {
                val dir = getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS)
                    ?: throw Exception("Папка загрузок недоступна.")
                val target = File(dir, "KadrAI_" + System.currentTimeMillis() + ".mp4")
                FileInputStream(source).use { input -> FileOutputStream(target).use { input.copyTo(it) } }
            }
            Toast.makeText(this, "MP4 сохранён в Загрузки.", Toast.LENGTH_LONG).show()
        } catch (e: Exception) {
            Toast.makeText(this, "Не удалось сохранить MP4: " + (e.message ?: ""), Toast.LENGTH_LONG).show()
        }
    }

    override fun onDestroy() {
        worker.shutdownNow()
        super.onDestroy()
    }

    companion object {
        private const val HF_FAST_SPACE_BASE = "https://zerogpu-aoti-wan2-2-fp8da-aoti-faster.hf.space"
        private const val DEFAULT_NEGATIVE_PROMPT =
            "色调艳丽, 过曝, 静态, 细节模糊不清, 字幕, 风格, 作品, 画作, 画面, 静止, 整体发灰, " +
            "最差质量, 低质量, JPEG压缩残留, 丑陋的, 残缺的, 多余的手指, 画得不好的手部, " +
            "画得不好的脸部, 畸形的, 毁容的, 形态畸形的肢体, 手指融合, 静止不动的画面, " +
            "杂乱的背景, 三条腿, 背景人很多, 倒着走, " +
            "形变, 融化, 扭曲, 波动, 闪烁, 物体变形, 面部变化, " +
            "morphing, melting, warping, wobbling, flicker, temporal inconsistency, " +
            "changing identity, distorted face, distorted hands, unstable background, " +
            "duplicated objects, unnatural deformation, frame-to-frame shape changes"
    }
}
