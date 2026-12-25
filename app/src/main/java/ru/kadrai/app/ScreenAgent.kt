package ru.kadrai.app

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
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

    private fun normalize(value: String): String = value.lowercase(Locale.ROOT)
        .replace('ё', 'е')
        .replace(Regex("[^\\p{L}\\p{N}]+"), " ")
        .trim()
        .replace(Regex("\\s+"), " ")

    private fun aliases(query: String): Set<String> {
        val q = normalize(query)
        val result = linkedSetOf(q)
        when {
            q.contains("телефон") || q.contains("устройств") || q.contains("андроид") ||
                q.contains("верси") || q.contains("сведени") || q.contains("информац") -> {
                result += listOf("о телефоне", "об устройстве", "информация о телефоне",
                    "сведения о телефоне", "информация об устройстве", "версия android",
                    "версия андроид", "состояние телефона", "about phone").map(::normalize)
            }
            q.contains("экран") || q.contains("диспле") -> result += listOf("дисплей", "экран").map(::normalize)
            q.contains("приложен") -> result += listOf("приложения", "список приложений").map(::normalize)
            q.contains("батар") || q.contains("аккумулятор") -> result += listOf("батарея", "аккумулятор").map(::normalize)
            q.contains("памят") || q.contains("хранилищ") -> result += listOf("память", "хранилище").map(::normalize)
        }
        return result.filter { it.isNotBlank() }.toSet()
    }

    fun clickLabel(label: String): String {
        val root = rootInActiveWindow ?: return "Не удалось прочитать экран."
        val all = mutableListOf<AccessibilityNodeInfo>()
        nodes(root, all)
        val query = normalize(label)
        if (query.isBlank()) return "Уточни, какой пункт нажать."
        val targets = aliases(query)
        val candidates = all.filter { n ->
            n.isVisibleToUser && listOfNotNull(n.text?.toString(), n.contentDescription?.toString())
                .map(::normalize).any { text ->
                    text in targets || targets.any { alias -> alias.length >= 5 && (text.contains(alias) || alias.contains(text) && text.length >= 5) }
                }
        }
        val unique = candidates.distinctBy { n ->
            normalize(n.text?.toString().orEmpty().ifBlank { n.contentDescription?.toString().orEmpty() })
        }
        if (unique.size != 1) return if (unique.isEmpty()) "Не нашёл пункт «$label» на экране. Скажи «что на экране», чтобы я увидел названия." else "Нашёл несколько похожих пунктов. Уточни название."
        var node: AccessibilityNodeInfo? = unique.first()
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
        val labels = all.asSequence().filter { it.isVisibleToUser }
            .mapNotNull { it.text?.toString()?.trim()?.takeIf { s -> s.isNotEmpty() }
                ?: it.contentDescription?.toString()?.trim()?.takeIf { s -> s.isNotEmpty() } }
            .distinct().take(16).toList()
        return if (labels.isEmpty()) "На экране нет доступных подписей." else "На экране: " + labels.joinToString(", ")
    }

    fun clickOrdinal(index: Int): String {
        if (index !in 0..11) return "Назови номер от одного до двенадцати."
        val root = rootInActiveWindow ?: return "Не удалось прочитать экран."
        val all = mutableListOf<AccessibilityNodeInfo>()
        nodes(root, all)
        val candidates = all.filter { n -> n.isVisibleToUser && (n.isClickable || n.parent?.isClickable == true) && (!n.text.isNullOrBlank() || !n.contentDescription.isNullOrBlank()) }
        val labels = candidates.distinctBy { normalize(it.text?.toString().orEmpty().ifBlank { it.contentDescription?.toString().orEmpty() }) }
        val target = labels.getOrNull(index) ?: return "На экране нет пункта с таким номером."
        val targetLabel = normalize(target.text?.toString().orEmpty().ifBlank { target.contentDescription?.toString().orEmpty() })
        if (candidates.count { normalize(it.text?.toString().orEmpty().ifBlank { it.contentDescription?.toString().orEmpty() }) == targetLabel } != 1)
            return "Этот пункт повторяется. Назови его точнее."
        var node: AccessibilityNodeInfo? = target
        while (node != null) {
            if (node.isClickable && node.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return "Готово."
            node = node.parent
        }
        return "Этот пункт нельзя нажать."
    }

    fun scroll(down: Boolean): String {
        val root = rootInActiveWindow
        if (root != null) {
            val all = mutableListOf<AccessibilityNodeInfo>()
            nodes(root, all)
            val action = if (down) AccessibilityNodeInfo.ACTION_SCROLL_FORWARD else AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
            val scrollable = all.filter { it.isVisibleToUser && it.isScrollable }
                .sortedByDescending { node ->
                    val rect = android.graphics.Rect()
                    node.getBoundsInScreen(rect)
                    rect.width() * rect.height()
                }
            for (node in scrollable) {
                if (node.performAction(action)) return "Готово."
            }
        }
        val metrics = resources.displayMetrics
        val x = metrics.widthPixels * 0.5f
        val startY = if (down) metrics.heightPixels * 0.78f else metrics.heightPixels * 0.28f
        val endY = if (down) metrics.heightPixels * 0.28f else metrics.heightPixels * 0.78f
        val path = Path().apply { moveTo(x, startY); lineTo(x, endY) }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, 350))
            .build()
        return if (dispatchGesture(gesture, null, null)) "Готово." else "Не удалось прокрутить этот экран."
    }

    fun back(): String = if (performGlobalAction(GLOBAL_ACTION_BACK)) "Готово." else "Не удалось вернуться назад."
}
