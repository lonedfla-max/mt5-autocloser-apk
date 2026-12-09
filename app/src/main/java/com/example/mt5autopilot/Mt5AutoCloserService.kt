package com.example.mt5autopilot

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Context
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
    }

    private enum class Stage {
        SCANNING,
        WAITING_BULK_SHEET,
        COOLDOWN
    }

    private var stage = Stage.SCANNING
    private var lastActionMs = 0L
    private var gestureInFlight = false
    private val mainHandler = Handler(Looper.getMainLooper())

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        val now = System.currentTimeMillis()
        if (gestureInFlight) return

        if (stage != Stage.SCANNING && now - lastActionMs > 3500L) {
            stage = Stage.SCANNING
        }

        val roots = collectVisibleRoots()
        if (roots.isEmpty()) return

        when (stage) {
            Stage.SCANNING -> {
                if (now - lastActionMs < 1500L) return

                val targetProfitPercent = getSavedTargetPercent()
                val maxLossPercent = getSavedMaxLossPercent()
                val balance = findAccountBalance(roots) ?: return
                if (balance <= 0.0) return

                val overallPnl = findTopLeftOverallPnl(roots) ?: return
                val currentPercent = (overallPnl / balance) * 100.0

                val hitTakeProfit = currentPercent >= targetProfitPercent
                val hitStopLoss = maxLossPercent > 0.0 && currentPercent <= -maxLossPercent

                if (hitTakeProfit || hitStopLoss) {
                    val threeDots = findThreeDotsButton(roots) ?: return
                    val bounds = Rect()
                    threeDots.getBoundsInScreen(bounds)
                    if (!bounds.isEmpty) {
                        val reason = if (hitTakeProfit) {
                            "PROFIT TARGET (+${String.format("%.2f", currentPercent)}% >= +$targetProfitPercent%)"
                        } else {
                            "MAX LOSS LIMIT (${String.format("%.2f", currentPercent)}% <= -$maxLossPercent%)"
                        }
                        Log.d(TAG, "$reason hit! P&L=$overallPnl, Balance=$balance. Tapping ⋮")
                        lastActionMs = now
                        stage = Stage.WAITING_BULK_SHEET
                        gestureTap(bounds.centerX().toFloat(), bounds.centerY().toFloat(), 0L)
                    }
                }
            }

            Stage.WAITING_BULK_SHEET -> {
                if (now - lastActionMs < 220L) return

                val closeAllNode = findExactOrLeadingNode(roots, "Close all positions")
                if (closeAllNode != null) {
                    val bounds = getBestTappableBounds(closeAllNode)
                    if (!bounds.isEmpty) {
                        Log.d(TAG, "Tapping 'Close all positions' at (${bounds.centerX()}, ${bounds.centerY()})")
                        lastActionMs = now
                        stage = Stage.COOLDOWN
                        gestureTap(bounds.centerX().toFloat(), bounds.centerY().toFloat(), 80L)
                    }
                }
            }

            Stage.COOLDOWN -> {
                val confirmNode = findConfirmDialogButton(roots)
                if (confirmNode != null && now - lastActionMs > 300L) {
                    val bounds = getBestTappableBounds(confirmNode)
                    if (!bounds.isEmpty) {
                        Log.d(TAG, "Tapping confirmation button: ${confirmNode.text}")
                        lastActionMs = now
                        gestureTap(bounds.centerX().toFloat(), bounds.centerY().toFloat(), 50L)
                    }
                }
                if (now - lastActionMs > 4000L) {
                    stage = Stage.SCANNING
                }
            }
        }
    }

    /**
     * Executes a signal by tapping BUY or SELL [tradeCount] times on the Charts tab,
     * then switching to the Trades tab so existing Profit % / Loss % guards monitor exits.
     */
    fun executeSignalAndSwitchToTrades(roots: List<AccessibilityNodeInfo>, isBuy: Boolean) {
        val tradeCount = getSavedTradeCount().coerceAtLeast(1)
        val buttonLabel = if (isBuy) "BUY" else "SELL"
        val actionNode = findExactOrLeadingNode(roots, buttonLabel) ?: return
        val actionBounds = getBestTappableBounds(actionNode)
        if (actionBounds.isEmpty) return

        val tradesTabNode = findExactOrLeadingNode(roots, "Trades")
        val tradesTabBounds = tradesTabNode?.let { getBestTappableBounds(it) }

        val tapSpacingMs = 160L
        for (i in 0 until tradeCount) {
            gestureTap(actionBounds.centerX().toFloat(), actionBounds.centerY().toFloat(), i * tapSpacingMs)
        }

        if (tradesTabBounds != null && !tradesTabBounds.isEmpty) {
            val switchDelayMs = (tradeCount * tapSpacingMs) + 180L
            gestureTap(tradesTabBounds.centerX().toFloat(), tradesTabBounds.centerY().toFloat(), switchDelayMs)
        }
    }

    private fun getSavedTargetPercent(): Double {
        val prefs = getSharedPreferences(MainActivity.PREFS_NAME, Context.MODE_PRIVATE)
        return prefs.getFloat(
            MainActivity.KEY_TARGET_PERCENT,
            MainActivity.DEFAULT_TARGET_PERCENT.toFloat()
        ).toDouble()
    }

    private fun getSavedMaxLossPercent(): Double {
        val prefs = getSharedPreferences(MainActivity.PREFS_NAME, Context.MODE_PRIVATE)
        return prefs.getFloat(
            MainActivity.KEY_MAX_LOSS_PERCENT,
            MainActivity.DEFAULT_MAX_LOSS_PERCENT.toFloat()
        ).toDouble()
    }

    private fun getSavedTradeCount(): Int {
        val prefs = getSharedPreferences(MainActivity.PREFS_NAME, Context.MODE_PRIVATE)
        return prefs.getInt(MainActivity.KEY_TRADE_COUNT, MainActivity.DEFAULT_TRADE_COUNT)
    }

    private fun collectVisibleRoots(): List<AccessibilityNodeInfo> {
        val list = mutableListOf<AccessibilityNodeInfo>()
        windows?.forEach { win -> win.root?.let { list.add(it) } }
        if (list.isEmpty()) {
            rootInActiveWindow?.let { list.add(it) }
        }
        return list
    }

    private fun findAccountBalance(roots: List<AccessibilityNodeInfo>): Double? {
        val nodes = mutableListOf<AccessibilityNodeInfo>()
        roots.forEach { walkNodes(it, nodes) }

        for (i in nodes.indices) {
            val text = nodes[i].text?.toString()?.trim() ?: continue
            if (text.equals("Balance:", ignoreCase = true) || text.equals("Balance", ignoreCase = true)) {
                val parent = nodes[i].parent
                if (parent != null) {
                    for (c in 0 until parent.childCount) {
                        val siblingText = parent.getChild(c)?.text?.toString() ?: continue
                        val parsed = parseCurrencyNumber(siblingText)
                        if (parsed != null && parsed > 0.0) return parsed
                    }
                }
                for (j in (i + 1)..minOf(i + 3, nodes.lastIndex)) {
                    val nextText = nodes[j].text?.toString() ?: continue
                    val parsed = parseCurrencyNumber(nextText)
                    if (parsed != null && parsed > 0.0) return parsed
                }
            }
        }
        return null
    }

    private fun findTopLeftOverallPnl(roots: List<AccessibilityNodeInfo>): Double? {
        val nodes = mutableListOf<AccessibilityNodeInfo>()
        roots.forEach { walkNodes(it, nodes) }

        val screenWidth = resources.displayMetrics.widthPixels
        val screenHeight = resources.displayMetrics.heightPixels

        var bestTopLeftValue: Double? = null
        var smallestTop = Int.MAX_VALUE

        for (node in nodes) {
            val raw = node.text?.toString()?.trim() ?: continue
            if (raw.isEmpty() || raw.contains("->") || raw.contains("→") || raw.contains("%")) continue

            val b = Rect()
            node.getBoundsInScreen(b)
            if (b.isEmpty) continue

            if (b.left < screenWidth * 0.55 && b.top in 30..(screenHeight * 0.28).toInt()) {
                val parsed = parseCurrencyNumber(raw)
                if (parsed != null && b.top < smallestTop) {
                    smallestTop = b.top
                    bestTopLeftValue = parsed
                }
            }
        }
        return bestTopLeftValue
    }

    private fun parseCurrencyNumber(raw: String): Double? {
        val cleaned = raw
            .replace(Regex("[A-Za-z$]"), "")
            .replace(" ", "")
            .replace(",", "")
            .trim()
        return if (Regex("^[+-]?\\d+\\.\\d{2}$").matches(cleaned)) {
            cleaned.toDoubleOrNull()
        } else {
            null
        }
    }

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

            if (node.isClickable && node.childCount == 0) {
                val b = Rect()
                node.getBoundsInScreen(b)
                if (!b.isEmpty && b.right >= (screenWidth * 0.85) && b.top in 40..450 && b.width() in 30..180) {
                    bestFallback = node
                }
            }
        }
        return bestFallback
    }

    private fun findExactOrLeadingNode(roots: List<AccessibilityNodeInfo>, phrase: String): AccessibilityNodeInfo? {
        val nodes = mutableListOf<AccessibilityNodeInfo>()
        roots.forEach { walkNodes(it, nodes) }

        for (node in nodes) {
            val text = node.text?.toString()?.trim() ?: continue
            if (text.equals(phrase, ignoreCase = true) || text.startsWith(phrase, ignoreCase = true)) {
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
                text.equals("OK", ignoreCase = true)
            ) {
                return node
            }
        }
        return null
    }

    private fun getBestTappableBounds(node: AccessibilityNodeInfo): Rect {
        var current: AccessibilityNodeInfo? = node
        while (current != null) {
            if (current.isClickable) {
                val b = Rect()
                current.getBoundsInScreen(b)
                if (!b.isEmpty) return b
            }
            current = current.parent
        }
        val fallback = Rect()
        node.getBoundsInScreen(fallback)
        return fallback
    }

    private fun gestureTap(x: Float, y: Float, delayMs: Long) {
        gestureInFlight = true
        mainHandler.postDelayed({
            val path = Path().apply { moveTo(x, y) }
            val stroke = GestureDescription.StrokeDescription(path, 0L, 65L)
            val gesture = GestureDescription.Builder().addStroke(stroke).build()
            val dispatched = dispatchGesture(gesture, object : GestureResultCallback() {
                override fun onCompleted(gestureDescription: GestureDescription?) {
                    gestureInFlight = false
                }

                override fun onCancelled(gestureDescription: GestureDescription?) {
                    gestureInFlight = false
                }
            }, null)
            if (!dispatched) {
                gestureInFlight = false
            }
        }, delayMs)
    }

    private fun walkNodes(root: AccessibilityNodeInfo, out: MutableList<AccessibilityNodeInfo>) {
        out.add(root)
        for (i in 0 until root.childCount) {
            root.getChild(i)?.let { walkNodes(it, out) }
        }
    }

    override fun onInterrupt() {
        stage = Stage.SCANNING
        gestureInFlight = false
    }
}
