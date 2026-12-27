package ru.jarvis.app.llm

class LlmEngine : AutoCloseable {
    private val native = NativeLlama()
    private var handle: Long = 0L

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
    override fun close() {
        val oldHandle = handle
        if (oldHandle == 0L) return
        handle = 0L
        native.nativeFree(oldHandle)
    }
}
