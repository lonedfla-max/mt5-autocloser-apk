package com.example.mt5autopilot

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView

class MainActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 96, 48, 48)
        }

        val statusText = TextView(this).apply {
            text = "MT5 AutoCloser (Demo First)\n\n" +
                "1. Tap below to open Accessibility Settings.\n" +
                "2. Enable MT5 AutoCloser (allow restricted settings on Android 13+ if prompted).\n" +
                "3. Keep MetaTrader 5 open on the Trade tab."
            textSize = 16f
        }

        val openSettingsBtn = Button(this).apply {
            text = "Open Accessibility Settings"
            setOnClickListener {
                startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
            }
        }

        root.addView(statusText)
        root.addView(openSettingsBtn)
        setContentView(root)
    }
}
