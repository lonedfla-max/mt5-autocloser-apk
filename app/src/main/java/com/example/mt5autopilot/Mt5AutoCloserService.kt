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
        private const val TARGET_PROFIT = 5.00 // Total USD profit target
    }

    private enum class Stage {
        SCANNING,
        WAITING_BULK_MENU,
        WAITING_CONFIRM
    }

    private var stage = Stage.SCANNING
    private var lastActionMs = 0L
    private val mainHandler = Handler(Looper.getMainLooper())

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        val now = System.currentTimeMillis()

        // Reset if stuck for more than 3.5 seconds
        if (stage != Stage.SCANNING && now - lastActionMs > 3500L) {
            stage = Stage.SCANNING
        }

        val roots = collectVisibleRoots()
        if (roots.isEmpty()) return

        when (stage) {
            Stage.SCANNING -> {
                if (now - lastActionMs < 1500L) return

                val totalProfit = calculateTotalFloatingProfit(roots)
                if (totalProfit >= TARGET_PROFIT) {
                    val threeDotsNode = findThreeDotsButton(roots)
                    if (threeDotsNode != null) {
                        Log.d(TAG, "Total profit $totalProfit >= $TARGET_PROFIT. Tapping three dots (⋮)")
                        lastActionMs = now
                        stage = Stage.WAITING_BULK_MENU
                        activateNode(threeDotsNode)
                    }
                }
            }

            Stage.WAITING_BULK_MENU -> {
                // MT5 bulk menu options: "Close all positions" or "Bulk Operations"
                val closeAllNode = findNodeContaining(
                    roots,
                    listOf("Close all positions", "Bulk Operations", "Close profitable positions")
                )
                if (closeAllNode != null) {
                    val text = closeAllNode.text?.toString() ?: ""
                    Log.d(TAG, "Tapping menu item: $text")
                    lastActionMs = now
                    // Stay in WAITING_BULK_MENU if MT5 opened "Bulk Operations" submenu first
                    if (text.contains("Bulk Operations", ignoreCase = true)) {
                        stage = Stage.WAITING_BULK_MENU
                    } else {
                        stage = Stage.WAITING_CONFIRM
                    }
                    activateNode(closeAllNode)
                }
            }

            Stage.WAITING_CONFIRM -> {
                // MT5 confirmation dialog button ("Close all", "Accept", "OK", or "Close")
                val confirmNode = findConfirmDialogButton(roots)
                if (confirmNode != null) {
                    Log.d(TAG, "Tapping confirmation button: ${confirmNode.text}")
                    lastActionMs = now
                    stage = Stage.SCANNING
                    activateNode(confirmNode)
                }
            }
        }
    }

    private fun collectVisibleRoots(): List<AccessibilityNodeInfo> {
        val list = mutableListOf<AccessibilityNodeInfo>()
        windows?.forEach { win -> win.root?.let { list.add(it) } }
        if (list.isEmpty()) {
            rootInActiveWindow?.let { list.add(it) }
        }
        return list
    }

    /**
     * Sums all floating position P/L values on the Trade screen while ignoring
     * Balance, Equity, Margin, Free margin, and 5-digit price quotes.
     */
    private fun calculateTotalFloatingProfit(roots: List<AccessibilityNodeInfo>): Double {
        val blockedWords = listOf("balance", "equity", "margin", "level", "orders")
        val nodes = mutableListOf<AccessibilityNodeInfo>()
        roots.forEach { walkNodes(it, nodes) }

        var sum = 0.0
        var foundPositionProfit = false

        for (node in nodes) {
            val raw = node.text?.toString()?.trim() ?: continue
            if (raw.isEmpty() || raw.contains("->") || raw.contains("→") || raw.contains("%")) continue

            val parentSummary = node.parent?.let { combinedText(it) }?.lowercase() ?: ""
            if (blockedWords.any { parentSummary.contains(it) }) continue

            // Ignore the "Positions" header total row so we don't double-count
            if (parentSummary.contains("positions")) continue

            val normalized = raw.replace(" ", "").replace(",", "")
            if (Regex("^[+-]?\\d+\\.\\d{2}$").matches(normalized)) {
                val value = normalized.toDoubleOrNull() ?: continue
                sum += value
                foundPositionProfit = true
            }
        }
        return if (foundPositionProfit) sum else 0.0
    }

    /**
     * Finds the three-dots (⋮) button on the Trade toolbar / Positions header.
     */
    private fun findThreeDotsButton(roots: List<AccessibilityNodeInfo>): AccessibilityNodeInfo? {
        val nodes = mutableListOf<AccessibilityNodeInfo>()
        roots.forEach { walkNodes(it, nodes) }

        val screenWidth = resources.displayMetrics.widthPixels
        var bestFallback: AccessibilityNodeInfo? = null

        for (node in nodes) {
            val desc = node.contentDescription?.toString()?.lowercase() ?: ""
            val viewId = node.viewIdResourceName?.lowercase() ?: ""

            if (desc.contains("more options") || desc.contains("bulk") || viewId.contains("more") || viewId.contains("bulk")) {
                val b = Rect()
                node.getBoundsInScreen(b)
                if (!b.isEmpty) return node
            }

            // Fallback: small clickable icon button on the far right side of the upper screen
            if (node.isClickable && node.childCount == 0) {
                val b = Rect()
                node.getBoundsInScreen(b)
                if (!b.isEmpty && b.right >= (screenWidth * 0.85) && b.top in 50..500 && b.width() in 30..180) {
                    bestFallback = node
                }
            }
        }
        return bestFallback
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

    private fun findConfirmDialogButton(roots: List<AccessibilityNodeInfo>): AccessibilityNodeInfo? {
        val nodes = mutableListOf<AccessibilityNodeInfo>()
        roots.forEach { walkNodes(it, nodes) }

        for (node in nodes) {
            val text = node.text?.toString()?.trim() ?: continue
            if (text.equals("Close all", ignoreCase = true) ||
                text.equals("Accept", ignoreCase = true) ||
                text.equals("OK", ignoreCase = true) ||
                text.startsWith("Close ", ignoreCase = true)
            ) {
                // Avoid re-tapping the menu item itself if it's still visible
                if (!text.equals("Close all positions", ignoreCase = true)) {
                    return node
                }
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
            }, 90L)
        }
    }

    private fun tap(x: Float, y: Float) {
        val path = Path().apply { moveTo(x, y) }
        val stroke = GestureDescription.StrokeDescription(path, 0L, 60L)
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
