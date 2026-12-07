package com.example.mt5autopilot

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo

class Mt5AutoCloserService : AccessibilityService() {

    companion object {
        const val MT5_PACKAGE = "net.metaquotes.metatrader5"
        var TARGET_PROFIT = 5.00
        var isClosingInProgress = false
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        val packageName = event?.packageName?.toString() ?: return
        if (packageName != MT5_PACKAGE || isClosingInProgress) return

        val rootNode = rootInActiveWindow ?: return

        val closeConfirmNode = findNodeByText(rootNode, "Close with profit")
            ?: findNodeByText(rootNode, "Close position")

        if (closeConfirmNode != null) {
            clickNodeOrParent(closeConfirmNode)
            resetCooldown()
            return
        }

        scanAndTriggerClose(rootNode)
    }

    private fun scanAndTriggerClose(node: AccessibilityNodeInfo) {
        val text = node.text?.toString()?.trim()
        if (!text.isNullOrEmpty()) {
            val cleaned = text.replace("+", "").replace(" ", "")
            val profitValue = cleaned.toDoubleOrNull()

            if (profitValue != null && profitValue >= TARGET_PROFIT && profitValue < 10000.0) {
                isClosingInProgress = true
                performLongPressOnNode(node)
                return
            }
        }

        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            scanAndTriggerClose(child)
        }
    }

    private fun performLongPressOnNode(node: AccessibilityNodeInfo) {
        val bounds = Rect()
        node.getBoundsInScreen(bounds)
        val centerX = bounds.centerX().toFloat()
        val centerY = bounds.centerY().toFloat()

        val path = Path().apply { moveTo(centerX, centerY) }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, 650))
            .build()

        dispatchGesture(gesture, object : GestureResultCallback() {
            override fun onCompleted(gestureDescription: GestureDescription?) {
                Handler(Looper.getMainLooper()).postDelayed({
                    val root = rootInActiveWindow ?: return@postDelayed
                    val menuCloseBtn = findNodeByText(root, "Close position")
                    if (menuCloseBtn != null) {
                        clickNodeOrParent(menuCloseBtn)
                    }
                    resetCooldown()
                }, 400)
            }
        }, null)
    }

    private fun findNodeByText(root: AccessibilityNodeInfo, targetText: String): AccessibilityNodeInfo? {
        val nodes = root.findAccessibilityNodeInfosByText(targetText)
        return nodes?.firstOrNull()
    }

    private fun clickNodeOrParent(node: AccessibilityNodeInfo) {
        var current: AccessibilityNodeInfo? = node
        while (current != null) {
            if (current.isClickable) {
                current.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                return
            }
            current = current.parent
        }
    }

    private fun resetCooldown() {
        Handler(Looper.getMainLooper()).postDelayed({
            isClosingInProgress = false
        }, 2500)
    }

    override fun onInterrupt() {
        isClosingInProgress = false
    }
}
