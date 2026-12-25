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
    private var generation = 0L
    private var releasePending = false
    private var released = false
    private enum class Operation { IDLE, LOADING, GENERATING }
    private var operation = Operation.IDLE
    val isBusy: Boolean get() = synchronized(this) { operation != Operation.IDLE }
    private fun finishNativeOperation(expected: Operation) {
        val releaseNow = synchronized(this) {
            if (operation != expected) false else {
                operation = Operation.IDLE
                releasePending
            }
        }
        if (releaseNow) releaseNative()
    }
    private fun releaseNative() {
        val shouldRelease = synchronized(this) {
            if (released) false else { released = true; true }
        }
        if (!shouldRelease) return
        try { helper.release() } catch (_: Exception) {} finally {
            scope.coroutineContext[kotlinx.coroutines.Job]?.cancel()
        }
    }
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
                        finishNativeOperation(Operation.GENERATING)
                        callback?.invoke(event.fullText)
                    }
                    is LlamaHelper.LLMEvent.Error -> {
                        val callback = synchronized(this@LocalAiEngine) {
                            val current = failure
                            failure = null
                            completion = null
                            current
                        }
                        finishNativeOperation(Operation.GENERATING)
                        callback?.invoke(event.message)
                    }
                    else -> Unit
                }
            }
        }
    }

    fun load(uri: String, onReady: () -> Unit, onError: (String) -> Unit) {
        val token = synchronized(this) {
            if (operation != Operation.IDLE || releasePending) return
            operation = Operation.LOADING
            isLoading = true
            isReady = false
            ++generation
        }
        fun finish(error: String?) {
            val accepted = synchronized(this) {
                if (generation != token || !isLoading) false
                else {
                    isLoading = false
                    isReady = error == null
                    true
                }
            }
            finishNativeOperation(Operation.LOADING)
            if (accepted) {
                if (error == null) onReady() else onError(error)
            }
        }
        try {
            helper.load(
                path = uri,
                contextLength = 2048,
                loaded = { finish(null) },
                failed = { finish(it) }
            )
        } catch (e: Exception) {
            finish(e.message ?: "Не удалось загрузить локальную модель.")
        }
    }

    fun generate(prompt: String, onComplete: (String) -> Unit, onError: (String) -> Unit) {
        val error = synchronized(this) {
            when {
                !isReady || releasePending || released -> "Локальная модель ещё не загружена."
                completion != null || failure != null -> "Локальная модель уже обрабатывает запрос."
                else -> {
                    operation = Operation.GENERATING
                    completion = onComplete
                    failure = onError
                    null
                }
            }
        }
        if (error != null) {
            onError(error)
            return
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
            if (shouldReport) {
                finishNativeOperation(Operation.GENERATING)
                onError(e.message ?: "Ошибка локальной модели.")
            }
        }
    }

    fun release() {
        val defer = synchronized(this) {
            generation++
            isReady = false
            isLoading = false
            completion = null
            failure = null
            releasePending = true
            operation != Operation.IDLE
        }
        // Never free native memory while the library is loading or predicting.
        // Its callback/event completes the deferred release.
        if (!defer) releaseNative()
    }
}
