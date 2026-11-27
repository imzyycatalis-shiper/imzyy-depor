package com.imzz.galaxyassistant.accessibility

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Context
import android.graphics.Path
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.DisplayMetrics
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import com.imzz.galaxyassistant.autopilot.AutopilotEngine
import com.imzz.galaxyassistant.overlay.FloatingAssistant
import java.util.Locale

class GalaxyAccessibilityService : AccessibilityService() {
    private val mainHandler = Handler(Looper.getMainLooper())
    @Volatile private var lastOwnActionAt = 0L

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        val prefs = getSharedPreferences("galaxy_prefs", Context.MODE_PRIVATE)
        if (prefs.getBoolean("overlay_enabled", false)) {
            runCatching { FloatingAssistant.show(this) }
        }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event?.eventType == AccessibilityEvent.TYPE_TOUCH_INTERACTION_START) {
            // Sentuhan manual = pengguna ambil alih. Sentuhan dari gesture kita sendiri diabaikan.
            if (System.currentTimeMillis() - lastOwnActionAt > 2500L) {
                AutopilotEngine.pause("Manual touch detected")
            }
        }
        if (event?.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
            val foreground = event.packageName?.toString().orEmpty()
            if (foreground.isNotBlank() && foreground != packageName && !foreground.startsWith("com.android.systemui") && !foreground.contains("inputmethod")) {
                currentPackageName = foreground
                sendBroadcast(
                    android.content.Intent(ACTION_FOREGROUND_APP)
                        .setPackage(packageName)
                        .putExtra("packageName", foreground)
                )
            }
        }
    }

    override fun onInterrupt() {
        AutopilotEngine.stop("Accessibility interrupted")
    }

    override fun onDestroy() {
        if (instance === this) instance = null
        currentPackageName = ""
        runCatching { FloatingAssistant.hide() }
        super.onDestroy()
    }

    // ------------------------------------------------------------------ gesture

    fun tap(x: Float, y: Float, durationMs: Long = 75L): Boolean {
        val path = Path().apply { moveTo(x, y) }
        return dispatch(path, durationMs.coerceIn(40L, 1500L))
    }

    fun doubleTap(x: Float, y: Float): Boolean {
        val first = tap(x, y, 60L)
        mainHandler.postDelayed({ tap(x, y, 60L) }, 140L)
        return first
    }

    fun swipe(x1: Float, y1: Float, x2: Float, y2: Float, durationMs: Long = 350L): Boolean {
        val path = Path().apply {
            moveTo(x1, y1)
            lineTo(x2, y2)
        }
        return dispatch(path, durationMs.coerceIn(80L, 1800L))
    }

    private fun dispatch(path: Path, durationMs: Long): Boolean {
        lastOwnActionAt = System.currentTimeMillis()
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0L, durationMs))
            .build()
        return dispatchGesture(gesture, null, null)
    }

    /** back, home, recents, notifications, quick_settings, screenshot. */
    fun globalAction(name: String): Boolean {
        lastOwnActionAt = System.currentTimeMillis()
        return when (name) {
            "back" -> performGlobalAction(GLOBAL_ACTION_BACK)
            "home" -> performGlobalAction(GLOBAL_ACTION_HOME)
            "recents" -> performGlobalAction(GLOBAL_ACTION_RECENTS)
            "notifications" -> performGlobalAction(GLOBAL_ACTION_NOTIFICATIONS)
            "quick_settings" -> performGlobalAction(GLOBAL_ACTION_QUICK_SETTINGS)
            "screenshot" -> if (Build.VERSION.SDK_INT >= 28) performGlobalAction(GLOBAL_ACTION_TAKE_SCREENSHOT) else false
            else -> false
        }
    }

    // ------------------------------------------------------------------ membaca layar

    /** Jendela aplikasi tujuan (bukan app Galaxy sendiri dan bukan bubble). Pemanggil wajib recycle. */
    private fun targetRoot(): AccessibilityNodeInfo? {
        val active = rootInActiveWindow
        if (active != null && active.packageName?.toString() != packageName) return active
        active?.recycleCompat()
        val list = try { windows } catch (_: Exception) { null } ?: return null
        for (window in list) {
            if (window.type != AccessibilityWindowInfo.TYPE_APPLICATION) continue
            val root = window.root ?: continue
            if (root.packageName?.toString() == packageName) {
                root.recycleCompat()
                continue
            }
            return root
        }
        return null
    }

    fun targetPackage(): String {
        val root = targetRoot() ?: return currentPackageName
        return try { root.packageName?.toString().orEmpty().ifBlank { currentPackageName } } finally { root.recycleCompat() }
    }

    fun isOwnAppForeground(): Boolean {
        val root = rootInActiveWindow ?: return false
        return try { root.packageName?.toString() == packageName } finally { root.recycleCompat() }
    }

    private fun screenSize(): Pair<Float, Float> {
        val manager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        val metrics = DisplayMetrics()
        @Suppress("DEPRECATION")
        manager.defaultDisplay.getRealMetrics(metrics)
        return metrics.widthPixels.toFloat().coerceAtLeast(1f) to metrics.heightPixels.toFloat().coerceAtLeast(1f)
    }

    private data class ScreenNode(
        val label: String,
        val cx: Float,
        val cy: Float,
        val clickable: Boolean,
        val scrollable: Boolean,
        val editable: Boolean
    )

    private fun walk(node: AccessibilityNodeInfo?, depth: Int, out: MutableList<ScreenNode>, w: Float, h: Float) {
        if (node == null || depth > 28 || out.size >= 140) return
        try {
            if (node.isVisibleToUser) {
                val rect = Rect()
                node.getBoundsInScreen(rect)
                val raw = when {
                    node.isPassword -> "[kolom password]"
                    !node.text.isNullOrBlank() -> node.text.toString()
                    !node.contentDescription.isNullOrBlank() -> node.contentDescription.toString()
                    else -> ""
                }
                val label = raw.replace('\n', ' ').trim().take(48)
                val interactive = node.isClickable || node.isLongClickable || node.isScrollable || node.isEditable
                if ((label.isNotBlank() || interactive) && rect.width() > 0 && rect.height() > 0) {
                    val fallback = node.viewIdResourceName?.substringAfter('/')
                        ?: node.className?.toString()?.substringAfterLast('.')
                        ?: "elemen"
                    out += ScreenNode(
                        label = label.ifBlank { fallback },
                        cx = (rect.centerX() / w).coerceIn(0f, 1f),
                        cy = (rect.centerY() / h).coerceIn(0f, 1f),
                        clickable = node.isClickable || node.isLongClickable,
                        scrollable = node.isScrollable,
                        editable = node.isEditable
                    )
                }
            }
            for (i in 0 until node.childCount) {
                walk(node.getChild(i), depth + 1, out, w, h)
            }
        } finally {
            node.recycleCompat()
        }
    }

    /**
     * Daftar elemen layar aplikasi tujuan, satu baris per elemen: "x,y label [klik|scroll|input]".
     * x,y = titik tengah ternormalisasi 0..1. Teks kolom password tidak pernah dibaca.
     */
    fun dumpScreen(maxChars: Int = 2400): String {
        val root = targetRoot() ?: return ""
        val (w, h) = screenSize()
        val nodes = mutableListOf<ScreenNode>()
        walk(root, 0, nodes, w, h)
        val seen = HashSet<String>()
        val builder = StringBuilder()
        for (node in nodes) {
            val tag = when {
                node.editable -> " [input]"
                node.scrollable -> " [scroll]"
                node.clickable -> " [klik]"
                else -> ""
            }
            val line = String.format(Locale.US, "%.2f,%.2f %s%s", node.cx, node.cy, node.label, tag)
            if (!seen.add(line)) continue
            if (builder.length + line.length + 1 > maxChars) break
            builder.append(line).append('\n')
        }
        return builder.toString().trim()
    }

    // ------------------------------------------------------------------ aksi berdasarkan teks

    private fun firstClickableAncestor(node: AccessibilityNodeInfo, longPress: Boolean): AccessibilityNodeInfo? {
        var current: AccessibilityNodeInfo? = node
        var guard = 0
        while (current != null && guard < 8) {
            if (if (longPress) current.isLongClickable else current.isClickable) return current
            current = current.parent
            guard++
        }
        return null
    }

    /** Ketuk (atau tahan) elemen yang labelnya mengandung [query]. Mengembalikan true kalau aksi terkirim. */
    fun clickByText(query: String, longPress: Boolean = false): Boolean {
        val root = targetRoot() ?: return false
        try {
            val matches = root.findAccessibilityNodeInfosByText(query)
            val node = matches.firstOrNull { it.isVisibleToUser } ?: return false
            lastOwnActionAt = System.currentTimeMillis()
            val clickable = firstClickableAncestor(node, longPress)
            if (clickable != null) {
                val action = if (longPress) AccessibilityNodeInfo.ACTION_LONG_CLICK else AccessibilityNodeInfo.ACTION_CLICK
                if (clickable.performAction(action)) return true
            }
            val rect = Rect()
            node.getBoundsInScreen(rect)
            if (rect.width() <= 0 || rect.height() <= 0) return false
            return tap(rect.exactCenterX(), rect.exactCenterY(), if (longPress) 800L else 75L)
        } finally {
            root.recycleCompat()
        }
    }

    private fun firstEditable(node: AccessibilityNodeInfo?, depth: Int): AccessibilityNodeInfo? {
        if (node == null || depth > 25) return null
        if (node.isVisibleToUser && node.isEditable && !node.isPassword) return node
        for (i in 0 until node.childCount) {
            firstEditable(node.getChild(i), depth + 1)?.let { return it }
        }
        return null
    }

    private fun focusedEditable(root: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        val focused = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
        if (focused != null && focused.isEditable) return focused
        return firstEditable(root, 0)
    }

    /** Isi kolom ketik yang sedang fokus (atau kolom ketik pertama yang terlihat). Password tidak pernah diisi. */
    fun setFocusedText(value: String): Boolean {
        if (value.length > 200) return false
        val root = targetRoot() ?: return false
        return try {
            val target = focusedEditable(root) ?: return false
            if (target.isPassword) return false
            lastOwnActionAt = System.currentTimeMillis()
            target.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
            val args = Bundle().apply {
                putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, value)
            }
            target.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
        } finally {
            root.recycleCompat()
        }
    }

    /** Tekan Enter/Cari di keyboard untuk kolom ketik yang fokus (Android 11+). */
    fun pressImeEnter(): Boolean {
        if (Build.VERSION.SDK_INT < 30) return false
        val root = targetRoot() ?: return false
        return try {
            val target = focusedEditable(root) ?: return false
            lastOwnActionAt = System.currentTimeMillis()
            target.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)
        } finally {
            root.recycleCompat()
        }
    }

    companion object {
        const val ACTION_FOREGROUND_APP = "com.imzz.galaxyassistant.FOREGROUND_APP"
        @Volatile var instance: GalaxyAccessibilityService? = null
            private set
        @Volatile var currentPackageName: String = ""
            private set

        fun isAvailable(): Boolean = instance != null
    }
}

private fun AccessibilityNodeInfo.recycleCompat() {
    if (Build.VERSION.SDK_INT < 33) {
        @Suppress("DEPRECATION")
        recycle()
    }
}
