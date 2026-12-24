package ru.kadrai.app

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import org.nehuatl.llamacpp.LlamaHelper

class LocalAiEngine(context: Context) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val events = MutableSharedFlow<LlamaHelper.LLMEvent>(
        extraBufferCapacity = 64,
        onBufferOverflow = BufferOverflow.DROP_OLDEST
    )
    private val helper = LlamaHelper(context.applicationContext.contentResolver, scope, events)
    @Volatile var isReady = false
        private set
    @Volatile var isLoading = false
        private set
    private var completion: ((String) -> Unit)? = null
    private var failure: ((String) -> Unit)? = null

    init {
        scope.launch {
            events.collect { event ->
                when (event) {
                    is LlamaHelper.LLMEvent.Done -> {
                        isReady = true
                        completion?.invoke(event.fullText)
                        completion = null
                        failure = null
                    }
                    is LlamaHelper.LLMEvent.Error -> {
                        isLoading = false
                        isReady = false
                        failure?.invoke(event.message)
                        failure = null
                        completion = null
                    }
                    else -> Unit
                }
            }
        }
    }

    fun load(uri: String, onReady: () -> Unit, onError: (String) -> Unit) {
        if (isLoading) return
        isLoading = true
        helper.load(
            path = uri,
            contextLength = 2048,
            loaded = {
                isLoading = false
                isReady = true
                onReady()
            },
            failed = { reason ->
                isLoading = false
                isReady = false
                onError(reason)
            }
        )
    }

    fun generate(prompt: String, onComplete: (String) -> Unit, onError: (String) -> Unit) {
        if (!isReady) {
            onError("Локальная модель ещё не загружена.")
            return
        }
        completion = onComplete
        failure = onError
        try {
            helper.predict(prompt)
        } catch (e: Exception) {
            completion = null
            failure = null
            onError(e.message ?: "Ошибка локальной модели.")
        }
    }

    fun release() {
        helper.abort()
        helper.release()
        scope.coroutineContext[ kotlinx.coroutines.Job ]?.cancel()
        isReady = false
        isLoading = false
    }
}
