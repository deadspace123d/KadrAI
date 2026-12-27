package ru.jarvis.app

import android.os.Bundle
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import java.io.File
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import ru.jarvis.app.llm.LlmEngine
import java.io.IOException

enum class EngineMode { LOCAL, ONLINE }

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { JarvisScreen() }
    }
}

private fun checkJni(): String {
    val result = try {
        LlmEngine().use { engine ->
            engine.load("/nonexistent/model.gguf")
            "Неожиданно: модель загружена"
        }
    } catch (e: IOException) {
        if (e.message == "Unable to load GGUF model") {
            "JNI работает: получена ожидаемая ошибка отсутствующей модели"
        } else {
            "Ошибка загрузки: ${e.message}"
        }
    } catch (e: UnsatisfiedLinkError) {
        "JNI не найден: ${e.message}"
    } catch (e: RuntimeException) {
        if (e.message == "Native model loading returned an empty handle") {
            "JNI вернул 0 без исключения: поведение нужно проверить"
        } else {
            "Ошибка выполнения: ${e.message}"
        }
    } catch (e: LinkageError) {
        "Ошибка связывания библиотеки: ${e.message}"
    }
    Log.d("JARVIS", result)
    return result
}

@Composable
fun JarvisScreen() {
    val context = androidx.compose.ui.platform.LocalContext.current
    var mode by remember { mutableStateOf(EngineMode.LOCAL) }
    var dark by remember { mutableStateOf(true) }
    var message by remember { mutableStateOf("") }
    val messages = remember { mutableStateListOf<Pair<String, String>>() }
    var ready by remember { mutableStateOf(false) }
    var path by remember { mutableStateOf(context.getSharedPreferences("model", 0).getString("path", null)) }
    var status by remember { mutableStateOf("Модель не выбрана") }
    val engine = remember { LlmEngine() }
    val scope = rememberCoroutineScope()
    var testing by remember { mutableStateOf(false) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri != null) {
            testing = true
            scope.launch {
                try {
                    val saved = withContext(Dispatchers.IO) {
                        val resolver = context.contentResolver
                        val name = resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null } ?: throw IOException("Нет имени файла")
                        require(name.endsWith(".gguf", true))
                        val dir = File(context.filesDir, "models").apply { mkdirs() }
                        val target = File(dir, name.substringAfterLast('/').substringAfterLast('\\'))
                        val temp = File.createTempFile("model", ".tmp", dir)
                        try {
                            val size = resolver.openFileDescriptor(uri, "r")?.use { it.statSize } ?: -1L
                            resolver.openInputStream(uri)!!.use { input ->
                                temp.outputStream().use { out ->
                                    val buf = ByteArray(1048576)
                                    var copied = 0L
                                    while (true) {
                                        val n = input.read(buf)
                                        if (n < 0) break
                                        out.write(buf, 0, n)
                                        copied += n
                                        status = if (size > 0) "Копирование: " + copied * 100 / size + "%" else "Копирование: " + copied / 1048576 + " МБ"
                                    }
                                    out.fd.sync()
                                }
                            }
                            check(temp.renameTo(target))
                            target.absolutePath
                        } finally { temp.delete() }
                    }
                    withContext(Dispatchers.IO) { check(context.getSharedPreferences("model", 0).edit().putString("path", saved).commit()) }
                    path = saved
                    status = "Модель скопирована"
                } catch (e: Exception) { status = "Ошибка: " + e.message; Log.e("JARVIS", status, e) }
                finally { testing = false }
            }
        }
    }
    var testResult by remember { mutableStateOf<String?>(null) }
    MaterialTheme(colorScheme = if (dark) darkColorScheme() else lightColorScheme()) {
        Surface(modifier = Modifier.fillMaxSize()) {
            Column(Modifier.fillMaxSize().navigationBarsPadding().imePadding().padding(16.dp)) {
                Row {
                    FilterChip(mode == EngineMode.LOCAL, { mode = EngineMode.LOCAL }, { Text("Локальный") })
                    Spacer(Modifier.width(8.dp))
                    FilterChip(mode == EngineMode.ONLINE, { mode = EngineMode.ONLINE }, { Text("Онлайн") })
                    Spacer(Modifier.weight(1f))
                    TextButton(onClick = { dark = !dark }) { Text("Тема") }
                }
                Text(if (mode == EngineMode.LOCAL) "Локальная модель не подключена" else "Онлайн API не настроен")
                Button(enabled = !testing, onClick = { picker.launch(arrayOf("*/*")) }) { Text("Выбрать модель") }
                Button(enabled = !testing && path != null, onClick = {
                    testing = true
                    scope.launch {
                        try {
                            ready = false
                            withContext(Dispatchers.IO) {
                                engine.close()
                                engine.load(path!!)
                                status = "Модель загружена. Создание контекста..."
                                Log.d("JARVIS", status)
                                engine.loadContext(2048, 4)
                            }
                            ready = true
                            status = "Модель загружена. Контекст создан"
                            Log.d("JARVIS", status)
                        } catch (e: Exception) { engine.close(); status = "Ошибка: " + e.message; Log.e("JARVIS", status, e) }
                        catch (e: LinkageError) { status = "Ошибка JNI: " + e.message; Log.e("JARVIS", status, e) }
                        finally { testing = false }
                    }
                }) { Text("Загрузить модель") }
                Text(status)
                Button(
                    enabled = !testing,
                    onClick = {
                        testing = true
                        testResult = null
                        scope.launch {
                            try {
                                testResult = withContext(Dispatchers.IO) { checkJni() }
                            } finally {
                                testing = false
                            }
                        }
                    }
                ) { Text(if (testing) "Проверка..." else "Проверить JNI") }
                testResult?.let { Text(it) }
                LazyColumn(Modifier.weight(1f)) {
                    items(messages.size) { i ->
                        val (role, text) = messages[i]
                        Text(if (role == "user") "Вы: $text" else "JARVIS: $text")
                    }
                }
                OutlinedTextField(message, { message = it }, Modifier.fillMaxWidth(), placeholder = { Text("Сообщение JARVIS") }, enabled = ready && !testing && mode == EngineMode.LOCAL)
                Button(enabled = ready && !testing && message.isNotBlank() && mode == EngineMode.LOCAL, onClick = {
                    val user = message
                    message = ""
                    messages.add("user" to user)
                    val history = messages.toList()
                    testing = true
                    scope.launch {
                        try {
                            val prompt = buildString {
                                append("<|im_start|>system\nТы JARVIS, полезный ИИ-ассистент. Отвечай на русском языке.\n<|im_end|>\n")
                                history.forEach { (role, text) ->
                                    val safe = text.replace("<|im_start|>", "").replace("<|im_end|>", "")
                                    append("<|im_start|>").append(role).append('\n').append(safe).append("\n<|im_end|>\n")
                                }
                                append("<|im_start|>assistant\n")
                            }
                            val answer = withContext(Dispatchers.IO) { engine.generate(prompt, 512) }
                            messages.add("assistant" to answer)
                        } catch (e: Exception) {
                            messages.add("assistant" to ("Ошибка: " + e.message))
                        } catch (e: LinkageError) {
                            messages.add("assistant" to ("Ошибка JNI: " + e.message))
                        } finally { testing = false }
                    }
                }) { Text("Отправить") }
            }
        }
    }
}
