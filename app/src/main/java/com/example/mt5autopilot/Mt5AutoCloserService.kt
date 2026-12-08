package com.example.mt5autopilot

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo

class Mt5AutoCloserService : AccessibilityService() {

    companion object {
        private const val TAG = "Mt5AutoCloser"
        private const val TARGET_PROFIT = 5.00
    }

    private enum class Stage {
        SCANNING,
        WAITING_MENU,
        WAITING_CONFIRM
    }

    private var stage = Stage.SCANNING
    private var lastActionMs = 0L
    private val mainHandler = Handler(Looper.getMainLooper())

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        val now = System.currentTimeMillis()

        if (stage != Stage.SCANNING && now - lastActionMs > 4000L) {
            stage = Stage.SCANNING
        }

        val roots = collectVisibleRoots()
        if (roots.isEmpty()) return

        when (stage) {
            Stage.SCANNING -> {
                if (now - lastActionMs < 1200L) return
                val profitNode = findProfitNode(roots) ?: return
                val bounds = Rect()
                profitNode.getBoundsInScreen(bounds)
                if (!bounds.isEmpty) {
                    Log.d(TAG, "Profit >= $TARGET_PROFIT detected; long-pressing row")
                    lastActionMs = now
                    stage = Stage.WAITING_MENU
                    longPress(bounds.centerX().toFloat(), bounds.centerY().toFloat())
                }
            }

            Stage.WAITING_MENU -> {
                val closeOption = findNodeContaining(roots, listOf("Close position", "Close order")) ?: return
                Log.d(TAG, "Selecting close option from menu")
                lastActionMs = now
                stage = Stage.WAITING_CONFIRM
                activateNode(closeOption)
            }

            Stage.WAITING_CONFIRM -> {
                val confirmBtn = findNodeContaining(roots, listOf("Close with profit", "Close with loss", "Close #")) ?: return
                Log.d(TAG, "Confirming position close")
                lastActionMs = now
                stage = Stage.SCANNING
                activateNode(confirmBtn)
            }
        }
    }

    private fun collectVisibleRoots(): List<AccessibilityNodeInfo> {
        val list = mutableListOf<AccessibilityNodeInfo>()
        windows?.forEach { win ->
            win.root?.let { list.add(it) }
        }
        if (list.isEmpty()) {
            rootInActiveWindow?.let { list.add(it) }
        }
        return list
    }

    private fun findProfitNode(roots: List<AccessibilityNodeInfo>): AccessibilityNodeInfo? {
        val blockedWords = listOf("balance", "equity", "margin", "level", "positions", "orders")
        val nodes = mutableListOf<AccessibilityNodeInfo>()
        roots.forEach { walkNodes(it, nodes) }

        for (node in nodes) {
            val raw = node.text?.toString()?.trim() ?: continue
            if (raw.isEmpty() || raw.contains("->") || raw.contains("→") || raw.contains("%")) continue

            val parentSummary = node.parent?.let { combinedText(it) }?.lowercase() ?: ""
            if (blockedWords.any { parentSummary.contains(it) }) continue

            val normalized = raw.replace(" ", "").replace(",", "")
            if (Regex("^[+]?\\d+\\.\\d{2}$").matches(normalized)) {
                val amount = normalized.toDoubleOrNull() ?: continue
                if (amount >= TARGET_PROFIT) {
                    return node
                }
            }
        }
        return null
    }

    private fun findNodeContaining(roots: List<AccessibilityNodeInfo>, phrases: List<String>): AccessibilityNodeInfo? {
        val nodes = mutableListOf<AccessibilityNodeInfo>()
        roots.forEach { walkNodes(it, nodes) }

        for (node in nodes) {
            val text = node.text?.toString() ?: continue
            if (phrases.any { phrase -> text.contains(phrase, ignoreCase = true) }) {
                return node
            }
        }
        return null
    }

    private fun activateNode(node: AccessibilityNodeInfo) {
        var current: AccessibilityNodeInfo? = node
        while (current != null) {
            if (current.isClickable) {
                current.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                break
            }
            current = current.parent
        }

        val bounds = Rect()
        node.getBoundsInScreen(bounds)
        if (!bounds.isEmpty) {
            mainHandler.postDelayed({
                tap(bounds.centerX().toFloat(), bounds.centerY().toFloat())
            }, 80L)
        }
    }

    private fun tap(x: Float, y: Float) {
        val path = Path().apply { moveTo(x, y) }
        val stroke = GestureDescription.StrokeDescription(path, 0L, 60L)
        dispatchGesture(GestureDescription.Builder().addStroke(stroke).build(), null, null)
    }

    private fun longPress(x: Float, y: Float) {
        val path = Path().apply { moveTo(x, y) }
        val stroke = GestureDescription.StrokeDescription(path, 0L, 650L)
        dispatchGesture(GestureDescription.Builder().addStroke(stroke).build(), null, null)
    }

    private fun walkNodes(root: AccessibilityNodeInfo, out: MutableList<AccessibilityNodeInfo>) {
        out.add(root)
        for (i in 0 until root.childCount) {
            root.getChild(i)?.let { walkNodes(it, out) }
        }
    }

    private fun combinedText(node: AccessibilityNodeInfo): String {
        val sb = StringBuilder()
        node.text?.let { sb.append(it).append(" ") }
        for (i in 0 until node.childCount) {
            node.getChild(i)?.text?.let { sb.append(it).append(" ") }
        }
        return sb.toString()
    }

    override fun onInterrupt() {
        stage = Stage.SCANNING
    }
}
