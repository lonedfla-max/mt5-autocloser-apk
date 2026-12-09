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
        const val DEFAULT_TARGET_PERCENT = 1.0 // +1.0% of account balance
        const val DEFAULT_MAX_LOSS_PERCENT = 2.0 // -2.0% of account balance
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val prefs = getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val savedProfitPercent = prefs.getFloat(KEY_TARGET_PERCENT, DEFAULT_TARGET_PERCENT.toFloat())
        val savedLossPercent = prefs.getFloat(KEY_MAX_LOSS_PERCENT, DEFAULT_MAX_LOSS_PERCENT.toFloat())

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

        val saveBtn = Button(this).apply {
            text = "Save Profit & Loss % Targets"
            setOnClickListener {
                val parsedProfit = profitInput.text.toString().trim().toDoubleOrNull()
                val parsedLoss = lossInput.text.toString().trim().toDoubleOrNull()

                if (parsedProfit == null || parsedProfit <= 0.0) {
                    Toast.makeText(this@MainActivity, "Enter a valid Profit % greater than 0", Toast.LENGTH_SHORT).show()
                    return@setOnClickListener
                }
                if (parsedLoss == null || parsedLoss < 0.0) {
                    Toast.makeText(this@MainActivity, "Enter a valid Loss % (0 or greater)", Toast.LENGTH_SHORT).show()
                    return@setOnClickListener
                }

                prefs.edit()
                    .putFloat(KEY_TARGET_PERCENT, parsedProfit.toFloat())
                    .putFloat(KEY_MAX_LOSS_PERCENT, parsedLoss.toFloat())
                    .apply()

                val lossMsg = if (parsedLoss > 0.0) "-$parsedLoss%" else "Disabled"
                Toast.makeText(
                    this@MainActivity,
                    "Saved! Take-Profit: +$parsedProfit% | Stop-Loss: $lossMsg",
                    Toast.LENGTH_SHORT
                ).show()
            }
        }

        val instructions = TextView(this).apply {
            text = "\nHow it works:\n" +
                "• Reads Account Balance & Top-Left Overall P&L on MT5 Trade tab.\n" +
                "• Closes all positions if P&L >= +Profit % OR <= -Loss %.\n" +
                "• Set Max Loss % to 0 to disable drawdown closing."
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
        root.addView(saveBtn)
        root.addView(instructions)
        root.addView(openSettingsBtn)
        setContentView(root)
    }
}
