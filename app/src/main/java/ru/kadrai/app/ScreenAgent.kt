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
        if (out.size >= 300) return
        for (i in 0 until node.childCount) {
            if (out.size >= 300) break
            node.getChild(i)?.let { nodes(it, out) }
        }
    }
    fun clickLabel(label: String): String {
        val root = rootInActiveWindow ?: return "Не удалось прочитать экран."
        val all = mutableListOf<AccessibilityNodeInfo>()
        nodes(root, all)
        val query = label.lowercase(Locale.ROOT).trim(' ', '«', '»', '"')
        if (query.isBlank()) return "Уточни, какой пункт нажать."
        val matches = all.filter { n -> n.isVisibleToUser && listOfNotNull(n.text?.toString(), n.contentDescription?.toString()).any { it.trim().equals(query, true) } }
        if (matches.size != 1) return if (matches.isEmpty()) "Не нашёл пункт $query на экране." else "Нашёл несколько пунктов $query. Уточни, какой выбрать."
        var node: AccessibilityNodeInfo? = matches.first()
        while (node != null) {
            if (node.isClickable && node.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return "Готово."
            node = node.parent
        }
        return "Этот пункт нельзя нажать."
    }
    fun describeScreen(): String {
        val root = rootInActiveWindow ?: return "Не удалось прочитать экран."
        val all = mutableListOf<AccessibilityNodeInfo>()
        nodes(root, all)
        val labels = all.asSequence()
            .filter { it.isVisibleToUser }
            .mapNotNull { it.text?.toString()?.trim()?.takeIf { text -> text.isNotEmpty() } ?: it.contentDescription?.toString()?.trim()?.takeIf { text -> text.isNotEmpty() } }
            .distinct().take(12).toList()
        return if (labels.isEmpty()) "На экране нет доступных подписей." else "На экране: " + labels.joinToString(", ")
    }
    fun clickOrdinal(index: Int): String {
        if (index !in 0..11) return "Назови номер от одного до двенадцати."
        val root = rootInActiveWindow ?: return "Не удалось прочитать экран."
        val all = mutableListOf<AccessibilityNodeInfo>()
        nodes(root, all)
        val candidates = all.filter { n -> n.isVisibleToUser && (n.isClickable || n.parent?.isClickable == true) && (!n.text.isNullOrBlank() || !n.contentDescription.isNullOrBlank()) }
        val labels = candidates.distinctBy { it.text?.toString()?.trim()?.lowercase(Locale.ROOT) ?: it.contentDescription?.toString()?.trim()?.lowercase(Locale.ROOT) }
        val target = labels.getOrNull(index) ?: return "На экране нет пункта с таким номером."\n        val targetLabel = target.text?.toString()?.trim()?.lowercase(Locale.ROOT) ?: target.contentDescription?.toString()?.trim()?.lowercase(Locale.ROOT)\n        if (candidates.count { (it.text?.toString()?.trim()?.lowercase(Locale.ROOT) ?: it.contentDescription?.toString()?.trim()?.lowercase(Locale.ROOT)) == targetLabel } != 1) return "Этот пункт повторяется. Назови его точнее."
        var node: AccessibilityNodeInfo? = target
        while (node != null) {
            if (node.isClickable && node.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return "Готово."
            node = node.parent
        }
        return "Этот пункт нельзя нажать."
    }
    fun back(): String = if (performGlobalAction(GLOBAL_ACTION_BACK)) "Готово." else "Не удалось вернуться назад."
}
