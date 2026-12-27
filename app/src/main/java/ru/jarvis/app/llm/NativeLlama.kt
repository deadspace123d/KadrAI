package ru.jarvis.app.llm

internal class NativeLlama {
    companion object {
        init {
            System.loadLibrary("jarvis_llm")
        }
    }

    external fun nativeLoad(path: String): Long
    external fun nativeFree(handle: Long)
    external fun nativeCreateContext(modelHandle: Long, nCtx: Int, nThreads: Int): Long
    external fun nativeFreeContext(contextHandle: Long)
}
