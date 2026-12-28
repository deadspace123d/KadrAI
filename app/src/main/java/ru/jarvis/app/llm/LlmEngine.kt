package ru.jarvis.app.llm

class LlmEngine : AutoCloseable {
    private val native = NativeLlama()
    private var handle: Long = 0L
    private var contextHandle: Long = 0L

    @Synchronized
    fun load(path: String) {
        check(handle == 0L) { "A model is already loaded" }
        val loaded = native.nativeLoad(path)
        check(loaded != 0L) { "Native model loading returned an empty handle" }
        handle = loaded
    }

    @get:Synchronized
    val isLoaded: Boolean
        get() = handle != 0L

    @Synchronized
    fun loadContext(nCtx: Int, nThreads: Int) {
        check(handle != 0L) { "Model is not loaded" }
        check(contextHandle == 0L) { "Context already loaded" }
        val ctx = native.nativeCreateContext(handle, nCtx, nThreads)
        check(ctx != 0L) { "Native context is null" }
        contextHandle = ctx
    }

    @get:Synchronized
    val isReady: Boolean get() = handle != 0L && contextHandle != 0L

    @Synchronized
    fun generate(prompt: String, maxTokens: Int = 512): String {
        check(handle != 0L && contextHandle != 0L) { "Модель или контекст не загружены" }
        require(maxTokens > 0)
        return native.nativeGenerate(handle, contextHandle, prompt.toByteArray(Charsets.UTF_8), maxTokens).toString(Charsets.UTF_8)
    }

    fun getLastLog(): String = native.nativeGetLastLog().toString(Charsets.UTF_8)

    @Synchronized
    fun closeContext() {
        val old = contextHandle
        contextHandle = 0L
        if (old != 0L) native.nativeFreeContext(old)
    }

    @Synchronized
    override fun close() {
        closeContext()
        val oldHandle = handle
        if (oldHandle == 0L) return
        handle = 0L
        native.nativeFree(oldHandle)
    }
}
