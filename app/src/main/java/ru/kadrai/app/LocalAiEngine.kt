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
    @Volatile private var completion: ((String) -> Unit)? = null
    @Volatile private var failure: ((String) -> Unit)? = null

    init {
        scope.launch {
            events.collect { event ->
                when (event) {
                    is LlamaHelper.LLMEvent.Done -> {
                        val callback = synchronized(this@LocalAiEngine) {
                            val current = completion
                            completion = null
                            failure = null
                            current
                        }
                        callback?.invoke(event.fullText)
                    }
                    is LlamaHelper.LLMEvent.Error -> {
                        val callback = synchronized(this@LocalAiEngine) {
                            val current = failure
                            if (current != null) isReady = false
                            failure = null
                            completion = null
                            current
                        }
                        callback?.invoke(event.message)
                    }
                    else -> Unit
                }
            }
        }
    }

    fun load(uri: String, onReady: () -> Unit, onError: (String) -> Unit) {
        synchronized(this) {
            if (isLoading) return
            isLoading = true
            isReady = false
        }
        try {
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
        } catch (e: Exception) {
            synchronized(this) {
                isLoading = false
                isReady = false
            }
            onError(e.message ?: "Не удалось загрузить локальную модель.")
        }
    }

    fun generate(prompt: String, onComplete: (String) -> Unit, onError: (String) -> Unit) {
        if (!isReady) {
            onError("Локальная модель ещё не загружена.")
            return
        }
        synchronized(this) {
            if (completion != null || failure != null) {
                onError("Локальная модель уже обрабатывает запрос.")
                return
            }
            completion = onComplete
            failure = onError
        }
        try {
            helper.predict(prompt)
        } catch (e: Exception) {
            val shouldReport = synchronized(this) {
                if (completion !== onComplete) false
                else {
                    completion = null
                    failure = null
                    true
                }
            }
            if (shouldReport) onError(e.message ?: "Ошибка локальной модели.")
        }
    }

    fun release() {
        helper.abort()
        helper.release()
        scope.coroutineContext[ kotlinx.coroutines.Job ]?.cancel()
        isReady = false
        isLoading = false
        completion = null
        failure = null
    }
}
