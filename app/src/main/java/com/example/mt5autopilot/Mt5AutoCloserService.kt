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

        // Reset stuck states after 3.5 seconds
        if (stage != Stage.SCANNING && now - lastActionMs > 3500L) {
            stage = Stage.SCANNING
        }

        val roots = collectVisibleRoots()
        if (roots.isEmpty()) return

        when (stage) {
            Stage.SCANNING -> {
                if (now - lastActionMs < 1500L) return

                val targetPercent = getSavedTargetPercent()
                val balance = findAccountBalance(roots) ?: return
                if (balance <= 0.0) return

                val overallPnl = findTopLeftOverallPnl(roots) ?: return
                val currentPercent = (overallPnl / balance) * 100.0

                if (currentPercent >= targetPercent) {
                    val threeDots = findThreeDotsButton(roots) ?: return
                    val bounds = Rect()
                    threeDots.getBoundsInScreen(bounds)
                    if (!bounds.isEmpty) {
                        Log.d(
                            TAG,
                            String.format(
                                "Target hit! P&L=%.2f, Balance=%.2f (%.2f%% >= %.2f%%). Tapping ⋮",
                                overallPnl, balance, currentPercent, targetPercent
                            )
                        )
                        lastActionMs = now
                        stage = Stage.WAITING_BULK_SHEET
                        gestureTap(bounds.centerX().toFloat(), bounds.centerY().toFloat(), 0L)
                    }
                }
            }

            Stage.WAITING_BULK_SHEET -> {
                // Give the bottom Bulk Operations sheet at least 220ms to finish sliding up
                if (now - lastActionMs < 220L) return

                // Look specifically for the "Close all positions" row in the bottom sheet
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
                // Handle any confirmation popup if broker/MT5 shows one ("Close all" / "Accept")
                val confirmNode = findConfirmDialogButton(roots)
                if (confirmNode != null && now - lastActionMs > 300L) {
                    val bounds = getBestTappableBounds(confirmNode)
                    if (!bounds.isEmpty) {
                        Log.d(TAG, "Tapping confirmation button: ${confirmNode.text}")
                        lastActionMs = now
                        gestureTap(bounds.centerX().toFloat(), bounds.centerY().toFloat(), 50L)
                    }
                }
                // Wait 4 seconds after closing before scanning again so closed orders don't re-trigger
                if (now - lastActionMs > 4000L) {
                    stage = Stage.SCANNING
                }
            }
        }
    }

    private fun getSavedTargetPercent(): Double {
        val prefs = getSharedPreferences(MainActivity.PREFS_NAME, Context.MODE_PRIVATE)
        return prefs.getFloat(
            MainActivity.KEY_TARGET_PERCENT,
            MainActivity.DEFAULT_TARGET_PERCENT.toFloat()
        ).toDouble()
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
     * Reads Account Balance from the "Balance:" summary row on MT5's Trade screen.
     */
    private fun findAccountBalance(roots: List<AccessibilityNodeInfo>): Double? {
        val nodes = mutableListOf<AccessibilityNodeInfo>()
        roots.forEach { walkNodes(it, nodes) }

        for (i in nodes.indices) {
            val text = nodes[i].text?.toString()?.trim() ?: continue
            if (text.equals("Balance:", ignoreCase = true) || text.equals("Balance", ignoreCase = true)) {
                // Check sibling nodes in the same row first
                val parent = nodes[i].parent
                if (parent != null) {
                    for (c in 0 until parent.childCount) {
                        val siblingText = parent.getChild(c)?.text?.toString() ?: continue
                        val parsed = parseCurrencyNumber(siblingText)
                        if (parsed != null && parsed > 0.0) return parsed
                    }
                }
                // Fallback: check the next couple of text nodes
                for (j in (i + 1)..minOf(i + 3, nodes.lastIndex)) {
                    val nextText = nodes[j].text?.toString() ?: continue
                    val parsed = parseCurrencyNumber(nextText)
                    if (parsed != null && parsed > 0.0) return parsed
                }
            }
        }
        return null
    }

    /**
     * Reads the top-left Overall Floating P&L displayed directly under the "Trade" header
     * (e.g. "12.50 USD" or "-4.20 USD" in the upper-left quadrant of the screen).
     */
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

            // Top-left header region: left half of screen, top 28% of screen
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
        // Strip currency suffix like "USD", spaces, and thousand commas (e.g. "1 250.40 USD" -> "1250.40")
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

    /**
     * Walks up to the clickable row container in the bottom sheet so we tap the full row bounds cleanly.
     */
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
