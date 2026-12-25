package ru.kadrai.app

import android.accessibilityservice.AccessibilityService
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import java.util.Locale

class ScreenAgent : AccessibilityService() {
    companion object { @Volatile var instance: ScreenAgent? = null }
    override fun onServiceConnected() { instance = this }
    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}
    override fun onInterrupt() {}
    override fun onDestroy() { if (instance === this) instance = null; super.onDestroy() }

    private fun nodes(node: AccessibilityNodeInfo, out: MutableList<AccessibilityNodeInfo>) {
        out.add(node)
        for (i in 0 until node.childCount) node.getChild(i)?.let { nodes(it, out) }
    }
    fun clickLabel(label: String): String {
        val root = rootInActiveWindow ?: return "Не удалось прочитать экран."
        val all = mutableListOf<AccessibilityNodeInfo>()
        nodes(root, all)
        val query = label.lowercase(Locale.ROOT).trim(' ', '«', '»', '"')
        if (query.isBlank()) return "Уточни, какой пункт нажать."
        val matches = all.filter { n -> listOfNotNull(n.text?.toString(), n.contentDescription?.toString()).any { it.equals(query, true) } }
        if (matches.size != 1) return if (matches.isEmpty()) "Не нашёл пункт $query на экране." else "Нашёл несколько пунктов $query. Уточни, какой выбрать."
        var node: AccessibilityNodeInfo? = matches.first()
        while (node != null) {
            if (node.isClickable && node.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return "Готово."
            node = node.parent
        }
        return "Этот пункт нельзя нажать."
    }
    fun back(): String = if (performGlobalAction(GLOBAL_ACTION_BACK)) "Готово." else "Не удалось вернуться назад."
}
