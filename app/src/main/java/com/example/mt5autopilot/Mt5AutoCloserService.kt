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
        private const val TARGET_PROFIT = 5.00 // Set your USD target here
    }

    private enum class CloseStage {
        IDLE,
        WAITING_MENU,
        WAITING_CONFIRM
    }

    private var stage = CloseStage.IDLE
    private var lastActionTime = 0L
    private val handler = Handler(Looper.getMainLooper())

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        val now = System.currentTimeMillis()

        // Reset stuck states if a popup was dismissed manually
        if (stage != CloseStage.IDLE && now - lastActionTime > 4000L) {
            stage = CloseStage.IDLE
        }

        // Gather all visible windows (crucial for MT5 popup menus & dialogs)
        val roots = mutableListOf<AccessibilityNodeInfo>()
        windows?.forEach { window ->
            window.root?.let { roots.add(it) }
        }
        if (roots.isEmpty()) {
            rootInActiveWindow?.let { roots.add(it) }
        }
        if (roots.isEmpty()) return

        when (stage) {
            CloseStage.IDLE -> {
                if (now - lastActionTime < 1200L) return
                val profitableNode = findProfitablePositionNode(roots)
                if (profitableNode != null) {
                    val bounds = Rect()
                    profitableNode.getBoundsInScreen(bounds)
                    if (!bounds.isEmpty) {
                        Log.d(TAG, "Target reached! Long-pressing row at ${bounds.centerX()}, ${bounds.centerY()}")
                        lastActionTime = now
                        stage = CloseStage.WAITING_MENU
                        performLongPress(bounds.centerX().toFloat(), bounds.centerY().toFloat())
                    }
                }
            }

            CloseStage.WAITING_MENU -> {
                val closeMenuNode = findNodeByText(roots, listOf("Close position", "Close order"))
                if (closeMenuNode != null) {
                    Log.d(TAG, "Tapping 'Close position' menu item")
                    lastActionTime = now
                    stage = CloseStage.WAITING_CONFIRM
                    clickOrTapNode(closeMenuNode)
                }
            }

            CloseStage.WAITING_CONFIRM -> {
                val confirmNode = findNodeByText(roots, listOf("Close with profit", "Close with loss", "Close #"))
                if (confirmNode != null) {
                    Log.d(TAG, "Tapping final Close confirmation button")
                    lastActionTime = now
                    stage = CloseStage.IDLE
                    clickOrTapNode(confirmNode)
                }
            }
        }
    }

    /**
     * Finds a position profit node >= TARGET_PROFIT while ignoring Balance, Equity,
     * Margin, Free margin, and entry/current price strings (e.g. "1.08450 -> 1.08520").
     */
    private fun findProfitablePositionNode(roots: List<AccessibilityNodeInfo>): AccessibilityNodeInfo? {
        val excludedLabels = listOf("balance", "equity", "margin", "level", "positions", "orders")
        val allNodes = mutableListOf<AccessibilityNodeInfo>()
        roots.forEach { collectNodes(it, allNodes) }

        for (node in allNodes) {
            val rawText = node.text?.toString()?.trim() ?: continue
            if (rawText.isEmpty() || rawText.contains("->") || rawText.contains("→") || rawText.contains("%")) {
                continue
            }

            // Skip header summary rows by checking sibling/parent text
            val parentText = node.parent?.let { getCombinedText(it) }?.lowercase() ?: ""
            if (excludedLabels.any { parentText.contains(it) }) continue

            // Match signed or unsigned decimal currency values like "5.40", "+12.85", "105.00"
            // Exclude 5-decimal FX quotes like "1.08452"
            val clean = rawText.replace(" ", "").replace(",", "")
            if (Regex("^[+]?\\d+\\.\\d{2}$").matches(clean)) {
                val profit = clean.toDoubleOrNull() ?: continue
                if (profit >= TARGET_PROFIT) {
                    return node
                }
            }
        }
        return null
    }

    private fun findNodeByText(roots: List<AccessibilityNodeInfo>, queries: List<String>): AccessibilityNodeInfo? {
        val allNodes = mutableListOf<AccessibilityNodeInfo>()
        roots.forEach { collectNodes(it, allNodes) }

        for (node in allNodes) {
            val text = node.text?.toString() ?: continue
            if (queries.any { q -> text.contains(q, ignoreCase = true) }) {
                return node
            }
        }
        return null
    }

    private fun clickOrTapNode(node: AccessibilityNodeInfo) {
        // 1. Try walking up to a clickable parent first
        var current: AccessibilityNodeInfo? = node
        while (current != null) {
            if (current.isClickable) {
                current.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                break
            }
            current = current.parent
        }

        // 2. Always dispatch a real coordinate tap on the node's center bounds as reliable fallback
        val bounds = Rect()
        node.getBoundsInScreen(bounds)
        if (!bounds.isEmpty) {
            handler.postDelayed({
                performTap(bounds.centerX().toFloat(), bounds.centerY().toFloat())
            }, 80L)
        }
    }

    private fun performTap(x: Float, y: Float) {
        val path = Path().apply { moveTo(x, y) }
        val stroke = GestureDescription.StrokeDescription(path, 0L, 60L)
        val gesture = GestureDescription.Builder().addStroke(stroke).build()
        dispatchGesture(gesture, null, null)
    }

    private fun performLongPress(x: Float, y: Float) {
        val path = Path().apply { moveTo(x, y) }
        val stroke = GestureDescription.StrokeDescription(path, 0L, 650L)
        val gesture = GestureDescription.Builder().addStroke(stroke).build()
        dispatchGesture(gesture, null, null)
    }

    private fun collectNodes(root: AccessibilityNodeInfo, out: MutableList<AccessibilityNodeInfo>) {
        out.add(root)
        for (i in 0 until root.childCount) {
            root.getChild(i)?.let { collectNodes(it, out) }
        }
    }

    private fun getCombinedText(node: AccessibilityNodeInfo): String {
        val sb = StringBuilder()
        node.text?.let { sb.append(it).append(" ") }
        for (i in 0 until node.childCount) {
            node.getChild(i)?.text?.let { sb.append(it).append(" ") }
        }
        return sb.toString()
    }

    override fun onInterrupt() {
        stage = CloseStage.IDLE
    }
}
