package com.example.mt5autopilot

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import android.text.InputType
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast

class MainActivity : Activity() {

    companion object {
        const val PREFS_NAME = "mt5_autocloser_prefs"
        const val KEY_TARGET_PERCENT = "target_profit_percent"
        const val KEY_MAX_LOSS_PERCENT = "max_loss_percent"
        const val KEY_TRADE_COUNT = "trade_count_per_signal"
        const val DEFAULT_TARGET_PERCENT = 1.0
        const val DEFAULT_MAX_LOSS_PERCENT = 2.0
        const val DEFAULT_TRADE_COUNT = 2
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val prefs = getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val savedProfitPercent = prefs.getFloat(KEY_TARGET_PERCENT, DEFAULT_TARGET_PERCENT.toFloat())
        val savedLossPercent = prefs.getFloat(KEY_MAX_LOSS_PERCENT, DEFAULT_MAX_LOSS_PERCENT.toFloat())
        val savedTradeCount = prefs.getInt(KEY_TRADE_COUNT, DEFAULT_TRADE_COUNT)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 80, 48, 48)
        }

        val title = TextView(this).apply {
            text = "MT5 AutoCloser (% Balance Guard)"
            textSize = 20f
        }

        val profitLabel = TextView(this).apply {
            text = "\nTarget Account Profit Percentage (%):"
            textSize = 15f
        }

        val profitInput = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
            setText(savedProfitPercent.toString())
            hint = "e.g. 1.5"
            textSize = 18f
        }

        val lossLabel = TextView(this).apply {
            text = "\nMax Account Loss Percentage (%):"
            textSize = 15f
        }

        val lossInput = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
            setText(savedLossPercent.toString())
            hint = "e.g. 2.0 (closes at -2.0%)"
            textSize = 18f
        }

        val tradeCountLabel = TextView(this).apply {
            text = "\nNumber of Trades per Signal:"
            textSize = 15f
        }

        val tradeCountInput = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_NUMBER
            setText(savedTradeCount.toString())
            hint = "e.g. 2"
            textSize = 18f
        }

        val saveBtn = Button(this).apply {
            text = "Save Profit, Loss & Trade Count"
            setOnClickListener {
                val parsedProfit = profitInput.text.toString().trim().toDoubleOrNull()
                val parsedLoss = lossInput.text.toString().trim().toDoubleOrNull()
                val parsedTradeCount = tradeCountInput.text.toString().trim().toIntOrNull()

                if (parsedProfit == null || parsedProfit <= 0.0) {
                    Toast.makeText(this@MainActivity, "Enter a valid Profit % greater than 0", Toast.LENGTH_SHORT).show()
                    return@setOnClickListener
                }
                if (parsedLoss == null || parsedLoss < 0.0) {
                    Toast.makeText(this@MainActivity, "Enter a valid Loss % (0 or greater)", Toast.LENGTH_SHORT).show()
                    return@setOnClickListener
                }
                if (parsedTradeCount == null || parsedTradeCount < 1) {
                    Toast.makeText(this@MainActivity, "Enter a valid trade count (1 or greater)", Toast.LENGTH_SHORT).show()
                    return@setOnClickListener
                }

                prefs.edit()
                    .putFloat(KEY_TARGET_PERCENT, parsedProfit.toFloat())
                    .putFloat(KEY_MAX_LOSS_PERCENT, parsedLoss.toFloat())
                    .putInt(KEY_TRADE_COUNT, parsedTradeCount)
                    .apply()

                val lossMsg = if (parsedLoss > 0.0) "-$parsedLoss%" else "Disabled"
                Toast.makeText(
                    this@MainActivity,
                    "Saved! TP: +$parsedProfit% | SL: $lossMsg | Trades: $parsedTradeCount",
                    Toast.LENGTH_SHORT
                ).show()
            }
        }

        val instructions = TextView(this).apply {
            text = "\nHow it works:\n" +
                "• Reads Account Balance & Top-Left Overall P&L on MT5 Trade tab.\n" +
                "• Closes all positions if P&L >= +Profit % OR <= -Loss %.\n" +
                "• Opens your configured trade count on signal, then switches to Trades tab."
            textSize = 14f
        }

        val openSettingsBtn = Button(this).apply {
            text = "Open Accessibility Settings"
            setOnClickListener {
                startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
            }
        }

        root.addView(title)
        root.addView(profitLabel)
        root.addView(profitInput)
        root.addView(lossLabel)
        root.addView(lossInput)
        root.addView(tradeCountLabel)
        root.addView(tradeCountInput)
        root.addView(saveBtn)
        root.addView(instructions)
        root.addView(openSettingsBtn)
        setContentView(root)
    }
}
