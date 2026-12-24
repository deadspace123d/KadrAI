package ru.kadrai.app

import android.content.Context
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * OpenAI-compatible online model client.
 * It never sends a request unless the user has explicitly enabled online mode.
 */
object OnlineAiClient {
    data class Message(val role: String, val content: String)

    interface Listener {
        fun onResponse(text: String)
        fun onError(message: String)
    }

    private val http = OkHttpClient.Builder()
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(45, TimeUnit.SECONDS)
        .writeTimeout(15, TimeUnit.SECONDS)
        .callTimeout(60, TimeUnit.SECONDS)
        .build()

    private val jsonType = "application/json; charset=utf-8".toMediaType()

    fun send(context: Context, messages: List<Message>, listener: Listener): Call? {
        if (!AiConfigStore.isOnlineEnabled(context)) {
            listener.onError("Онлайн-режим выключен")
            return null
        }
        if (!AiConfigStore.isProviderConfigured(context)) {
            listener.onError("Сначала настрой онлайн-провайдера")
            return null
        }
        if (messages.isEmpty()) {
            listener.onError("Пустой запрос")
            return null
        }

        val baseUrl = AiConfigStore.baseUrl(context).trimEnd('/')
        val endpoint = "$baseUrl/chat/completions"
        if (!endpoint.startsWith("https://")) {
            listener.onError("Разрешены только защищённые HTTPS-соединения")
            return null
        }

        val messageArray = JSONArray()
        val systemMessage = messages.firstOrNull { it.role == "system" }
        val recentMessages = messages.filter { it.role != "system" }.takeLast(15)
        (listOfNotNull(systemMessage) + recentMessages).forEach { message ->
            if (message.role !in setOf("system", "user", "assistant")) return@forEach
            messageArray.put(
                JSONObject()
                    .put("role", message.role)
                    .put("content", message.content.take(8000))
            )
        }
        val payload = JSONObject()
            .put("model", AiConfigStore.model(context))
            .put("messages", messageArray)
            .put("temperature", 0.65)
            .put("max_tokens", 600)
            .put("stream", false)

        val request = runCatching {
            val requestBuilder = Request.Builder()
                .url(endpoint)
                .post(payload.toString().toRequestBody(jsonType))
                .header("Accept", "application/json")
            AiConfigStore.apiKey(context).takeIf { it.isNotBlank() }?.let {
                requestBuilder.header("Authorization", "Bearer $it")
            }
            requestBuilder.build()
        }.getOrElse {
            listener.onError("Некорректный адрес API. Проверь настройки подключения.")
            return null
        }

        val call = http.newCall(request)
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                listener.onError(if (call.isCanceled()) "Запрос отменён" else "Нет ответа от онлайн-модели: проверь интернет и настройки подключения")
            }

            override fun onResponse(call: Call, response: Response) {
                response.use {
                    if (!it.isSuccessful) {
                        listener.onError("Онлайн-провайдер вернул ошибку: HTTP ${it.code}")
                        return
                    }
                    val body = it.body?.string().orEmpty()
                    val answer = runCatching {
                        JSONObject(body).getJSONArray("choices")
                            .getJSONObject(0).getJSONObject("message")
                            .getString("content").trim()
                    }.getOrNull()
                    if (answer.isNullOrBlank()) {
                        listener.onError("Модель вернула пустой или неподдерживаемый ответ")
                    } else {
                        listener.onResponse(answer)
                    }
                }
            }
        })
        return call
    }
}
