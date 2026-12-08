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
        const val DEFAULT_TARGET_PERCENT = 1.0 // 1.0% of account balance
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val prefs = getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val savedPercent = prefs.getFloat(KEY_TARGET_PERCENT, DEFAULT_TARGET_PERCENT.toFloat())

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 80, 48, 48)
        }

        val title = TextView(this).apply {
            text = "MT5 AutoCloser (% Balance Target)"
            textSize = 20f
        }

        val label = TextView(this).apply {
            text = "\nTarget Account Profit Percentage (%):"
            textSize = 15f
        }

        val percentInput = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
            setText(savedPercent.toString())
            hint = "e.g. 1.5"
            textSize = 18f
        }

        val saveBtn = Button(this).apply {
            text = "Save Profit % Target"
            setOnClickListener {
                val parsed = percentInput.text.toString().trim().toDoubleOrNull()
                if (parsed == null || parsed <= 0.0) {
                    Toast.makeText(this@MainActivity, "Enter a valid % greater than 0", Toast.LENGTH_SHORT).show()
                } else {
                    prefs.edit().putFloat(KEY_TARGET_PERCENT, parsed.toFloat()).apply()
                    Toast.makeText(this@MainActivity, "Saved! Target set to $parsed% of Balance", Toast.LENGTH_SHORT).show()
                }
            }
        }

        val instructions = TextView(this).apply {
            text = "\nHow it works:\n" +
                "• Reads Account Balance & Top-Left Overall P&L on MT5 Trade tab.\n" +
                "• When (Overall P&L / Balance) × 100 >= Target %, taps ⋮ then 'Close all positions'.\n" +
                "• Test on a Demo Account first."
            textSize = 14f
        }

        val openSettingsBtn = Button(this).apply {
            text = "Open Accessibility Settings"
            setOnClickListener {
                startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
            }
        }

        root.addView(title)
        root.addView(label)
        root.addView(percentInput)
        root.addView(saveBtn)
        root.addView(instructions)
        root.addView(openSettingsBtn)
        setContentView(root)
    }
}
