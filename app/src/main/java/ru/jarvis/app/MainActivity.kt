package ru.jarvis.app

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

enum class EngineMode { LOCAL, ONLINE }

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { JarvisScreen() }
    }
}

@Composable fun JarvisScreen() {
    var mode by remember { mutableStateOf(EngineMode.LOCAL) }
    var dark by remember { mutableStateOf(true) }
    var message by remember { mutableStateOf("") }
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
                LazyColumn(Modifier.weight(1f)) { }
                OutlinedTextField(message, { message = it }, Modifier.fillMaxWidth(), placeholder = { Text("Сообщение JARVIS") }, enabled = false)
            }
        }
    }
}
