package ru.jarvis.app

import android.os.Bundle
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
    var mode by remember { mutableStateOf(EngineMode.LOCAL) }
    var dark by remember { mutableStateOf(true) }
    var message by remember { mutableStateOf("") }
    var testing by remember { mutableStateOf(false) }
    var testResult by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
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
                LazyColumn(Modifier.weight(1f)) { }
                OutlinedTextField(message, { message = it }, Modifier.fillMaxWidth(), placeholder = { Text("Сообщение JARVIS") }, enabled = false)
            }
        }
    }
}
