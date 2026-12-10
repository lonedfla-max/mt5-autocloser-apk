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
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONObject
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

class Mt5AutoCloserService : AccessibilityService() {

    companion object {
        private const val TAG = "Mt5AutoCloser"
        private const val KLINE_WS_URL = "wss://stream.binance.com:9443/ws/btcusdt@kline_1m"
    }

    private data class Candle(
        val openTime: Long,
        val open: Double,
        val high: Double,
        val low: Double,
        val close: Double
    ) {
        val body: Double get() = abs(close - open)
        val upperWick: Double get() = high - max(open, close)
        val lowerWick: Double get() = min(open, close) - low
        val range: Double get() = high - low
        val isBullish: Boolean get() = close > open
        val isBearish: Boolean get() = close < open
    }

    private enum class Stage {
        SCANNING,
        WAITING_BULK_SHEET,
        COOLDOWN
    }

    private var stage = Stage.SCANNING
    private var lastActionMs = 0L
    private var gestureInFlight = false
    private var entryInFlight = false
    private val mainHandler = Handler(Looper.getMainLooper())

    private var candle1: Candle? = null
    private var lastTriggeredCandleOpenTime = 0L
    private var webSocket: WebSocket? = null
    private val httpClient = OkHttpClient.Builder()
        .pingInterval(20, TimeUnit.SECONDS)
        .build()

    override fun onServiceConnected() {
        super.onServiceConnected()
        Log.d(TAG, "AccessibilityService connected. Starting 1m candle stream...")
        startKlineStream()
    }

    private fun startKlineStream() {
        webSocket?.cancel()
        val request = Request.Builder().url(KLINE_WS_URL).build()
        webSocket = httpClient.newWebSocket(request, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                Log.d(TAG, "Connected to 1m BTCUSDT candle stream")
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                try {
                    val root = JSONObject(text)
                    val k = root.optJSONObject("k") ?: return
                    val isClosed = k.optBoolean("x", false)
                    if (!isClosed) return

                    val closedCandle = Candle(
                        openTime = k.getLong("t"),
                        open = k.getString("o").toDouble(),
                        high = k.getString("h").toDouble(),
                        low = k.getString("l").toDouble(),
                        close = k.getString("c").toDouble()
                    )

                    onClosedOneMinuteCandle(closedCandle)
                } catch (e: Exception) {
                    Log.e(TAG, "Kline parse error: ${e.message}")
                }
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                Log.w(TAG, "Kline stream disconnected (${t.message}), reconnecting in 3s...")
                mainHandler.postDelayed({ startKlineStream() }, 3000L)
            }
        })
    }

    private fun onClosedOneMinuteCandle(candle2: Candle) {
        val c1 = candle1
        candle1 = candle2
        if (c1 == null) return

        if (candle2.openTime == lastTriggeredCandleOpenTime) return

        val signal = evaluateThreeCandleRatio(c1, candle2) ?: return
        lastTriggeredCandleOpenTime = candle2.openTime

        Log.d(TAG, "3-Candle Ratio Signal at Candle 3 Open: ${if (signal) "BUY" else "SELL"}")
        mainHandler.post {
            triggerEntrySequence(isBuy = signal)
        }
    }

    private fun evaluateThreeCandleRatio(c1: Candle, c2: Candle): Boolean? {
        if (c1.range <= 0.0 || c2.range <= 0.0 || c1.body <= 0.0) return null
        val eps = 0.01

        val sellC1Valid = c1.isBullish &&
            (c1.body / c1.range) <= 0.40 &&
            (c1.upperWick / max(c1.lowerWick, eps)) >= 1.50

        val sellC2Valid = c2.isBearish &&
            c2.high <= c1.high &&
            (c2.body / c1.body) >= 1.50 &&
            (c2.upperWick / max(c1.lowerWick, eps)) >= 1.25 &&
            c2.upperWick > c2.lowerWick

        if (sellC1Valid && sellC2Valid) return false

        val buyC1Valid = c1.isBearish &&
            (c1.body / c1.range) <= 0.40 &&
            (c1.lowerWick / max(c1.upperWick, eps)) >= 1.50

        val buyC2Valid = c2.isBullish &&
            c2.low >= c1.low &&
            (c2.body / c1.body) >= 1.50 &&
            (c2.lowerWick / max(c1.upperWick, eps)) >= 1.25 &&
            c2.lowerWick > c2.upperWick

        if (buyC1Valid && buyC2Valid) return true

        return null
    }


    private fun ratioBuySellFallback(isBuy: Boolean): Rect {
        val w = resources.displayMetrics.widthPixels
        val h = resources.displayMetrics.heightPixels
        if (w <= 0 || h <= 0) return Rect()

        val top = (h * 0.11f).toInt()
        val bottom = (h * 0.19f).toInt()
        return if (isBuy) {
            Rect((w * 0.54f).toInt(), top, (w * 0.96f).toInt(), bottom)
        } else {
            Rect((w * 0.04f).toInt(), top, (w * 0.46f).toInt(), bottom)
        }
    }

    private fun triggerEntrySequence(isBuy: Boolean) {
        if (entryInFlight || stage != Stage.SCANNING) return
        val roots = collectVisibleRoots()
        if (roots.isEmpty()) return

        val buttonLabel = if (isBuy) "BUY" else "SELL"
        val existingActionNode = findExactOrLeadingNode(roots, buttonLabel)
        val fallbackRect = ratioBuySellFallback(isBuy)

        if (existingActionNode != null || !fallbackRect.isEmpty) {
            Log.d(TAG, "Proceeding with $buttonLabel (nodeFound=${existingActionNode != null}, fallback=$fallbackRect)")
            executeSignalAndSwitchToTrades(roots, isBuy)
        } else {
            val chartsTab = findExactOrLeadingNode(roots, "Charts") ?: return
            val chartsBounds = getBestTappableBounds(chartsTab)
            if (chartsBounds.isEmpty) return

            entryInFlight = true
            gestureTap(chartsBounds.centerX().toFloat(), chartsBounds.centerY().toFloat(), 0L)
            mainHandler.postDelayed({
                val refreshedRoots = collectVisibleRoots()
                executeSignalAndSwitchToTrades(refreshedRoots, isBuy)
            }, 350L)
        }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        val now = System.currentTimeMillis()
        if (entryInFlight) return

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

    fun executeSignalAndSwitchToTrades(roots: List<AccessibilityNodeInfo>, isBuy: Boolean) {
        val tradeCount = getSavedTradeCount().coerceAtLeast(1)
        val buttonLabel = if (isBuy) "BUY" else "SELL"
        val actionNode = findExactOrLeadingNode(roots, buttonLabel)
        val nodeBounds = actionNode?.let { getBestTappableBounds(it) } ?: Rect()
        val actionBounds = if (!nodeBounds.isEmpty) nodeBounds else ratioBuySellFallback(isBuy)
        if (actionBounds.isEmpty) {
            entryInFlight = false
            return
        }
        Log.d(TAG, "$buttonLabel bounds=${actionBounds} (fromNode=${!nodeBounds.isEmpty})")

        val tradesTabNode = findExactOrLeadingNode(roots, "Trades")
        val tabNodeBounds = tradesTabNode?.let { getBestTappableBounds(it) } ?: Rect()
        val tradesTabBounds = if (!tabNodeBounds.isEmpty) tabNodeBounds else ratioTradesTabFallback()

        entryInFlight = true
        val tapSpacingMs = 90L
        for (i in 0 until tradeCount) {
            gestureTap(actionBounds.centerX().toFloat(), actionBounds.centerY().toFloat(), i * tapSpacingMs)
        }

        val switchDelayMs = (tradeCount * tapSpacingMs) + 120L
        if (!tradesTabBounds.isEmpty) {
            Log.d(TAG, "Trades tab bounds=${tradesTabBounds} after ${switchDelayMs}ms")
            gestureTap(tradesTabBounds.centerX().toFloat(), tradesTabBounds.centerY().toFloat(), switchDelayMs)
        }

        mainHandler.postDelayed({
            entryInFlight = false
        }, switchDelayMs + 250L)
    }

    private fun getSavedTargetPercent(): Double {
        val prefs = getSharedPreferences(MainActivity.PREFS_NAME, Context.MODE_PRIVATE)
        return prefs.getFloat(MainActivity.KEY_TARGET_PERCENT, MainActivity.DEFAULT_TARGET_PERCENT.toFloat()).toDouble()
    }

    private fun getSavedMaxLossPercent(): Double {
        val prefs = getSharedPreferences(MainActivity.PREFS_NAME, Context.MODE_PRIVATE)
        return prefs.getFloat(MainActivity.KEY_MAX_LOSS_PERCENT, MainActivity.DEFAULT_MAX_LOSS_PERCENT.toFloat()).toDouble()
    }

    private fun getSavedTradeCount(): Int {
        val prefs = getSharedPreferences(MainActivity.PREFS_NAME, Context.MODE_PRIVATE)
        return prefs.getInt(MainActivity.KEY_TRADE_COUNT, MainActivity.DEFAULT_TRADE_COUNT)
    }

    private fun collectVisibleRoots(): List<AccessibilityNodeInfo> {
        val list = mutableListOf<AccessibilityNodeInfo>()
        windows?.forEach { win -> win.root?.let { list.add(it) } }
        if (list.isEmpty()) rootInActiveWindow?.let { list.add(it) }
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
        val cleaned = raw.replace(Regex("[A-Za-z$]"), "").replace(" ", "").replace(",", "").trim()
        return if (Regex("^[+-]?\\d+\\.\\d{2}$").matches(cleaned)) cleaned.toDoubleOrNull() else null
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
            if (text.equals(phrase, ignoreCase = true) || text.startsWith(phrase, ignoreCase = true)) return node
        }
        return null
    }

    private fun findConfirmDialogButton(roots: List<AccessibilityNodeInfo>): AccessibilityNodeInfo? {
        val nodes = mutableListOf<AccessibilityNodeInfo>()
        roots.forEach { walkNodes(it, nodes) }
        for (node in nodes) {
            val text = node.text?.toString()?.trim() ?: continue
            if (text.equals("Close all", ignoreCase = true) || text.equals("Accept", ignoreCase = true) || text.equals("OK", ignoreCase = true)) {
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
        mainHandler.postDelayed({
            val path = Path().apply { moveTo(x, y) }
            val stroke = GestureDescription.StrokeDescription(path, 0L, 35L)
            val gesture = GestureDescription.Builder().addStroke(stroke).build()
            val dispatched = dispatchGesture(gesture, object : GestureResultCallback() {
                override fun onCompleted(gestureDescription: GestureDescription?) {
                    Log.d(TAG, "Tap completed at ($x, $y)")
                }
                override fun onCancelled(gestureDescription: GestureDescription?) {
                    Log.w(TAG, "Tap cancelled at ($x, $y)")
                }
            }, null)
            Log.d(TAG, "dispatchGesture($x, $y, delay=$delayMs) -> $dispatched")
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
        entryInFlight = false
    }

    override fun onDestroy() {
        webSocket?.cancel()
        super.onDestroy()
    }
}
