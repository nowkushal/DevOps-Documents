package com.kushal.speechtranslator

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView

class MainActivity : Activity() {

    private lateinit var status: TextView
    private lateinit var log: TextView
    private lateinit var scroll: ScrollView
    private val reqCode = 7

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val prefs = getSharedPreferences("prefs", MODE_PRIVATE)
        val pad = (16 * resources.displayMetrics.density).toInt()

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
            fitsSystemWindows = true
        }

        val title = TextView(this).apply {
            text = "Speech Translator"
            textSize = 22f
            typeface = Typeface.DEFAULT_BOLD
        }
        val note = TextView(this).apply {
            text = "Listens to nearby speech. Non-English speech is translated to English. " +
                "Use only where everyone present has agreed to be recorded."
            textSize = 13f
        }
        val swText = Switch(this).apply {
            text = "English text on screen"
            isChecked = prefs.getBoolean("text", true)
            setOnCheckedChangeListener { _, checked ->
                prefs.edit().putBoolean("text", checked).apply()
            }
        }
        val swVoice = Switch(this).apply {
            text = "English voice (male or female to match the speaker)"
            isChecked = prefs.getBoolean("voice", true)
            setOnCheckedChangeListener { _, checked ->
                prefs.edit().putBoolean("voice", checked).apply()
            }
        }
        val modeBtn = Button(this).apply {
            fun label(): String =
                if (prefs.getString("lang_mode", "auto") == "tamil") "Language: Tamil only (tap to change)"
                else "Language: Automatic (tap to change)"
            text = label()
            setOnClickListener {
                val next = if (prefs.getString("lang_mode", "auto") == "tamil") "auto" else "tamil"
                prefs.edit().putString("lang_mode", next).apply()
                text = label()
                Bus.post("Language mode changed. Press Stop and then Start listening to apply it.")
            }
        }
        val start = Button(this).apply {
            text = "Start listening"
            setOnClickListener { startListening() }
        }
        val stop = Button(this).apply {
            text = "Stop"
            setOnClickListener {
                stopService(Intent(this@MainActivity, ListenService::class.java))
            }
        }
        val battery = Button(this).apply {
            text = "Allow background use (battery)"
            setOnClickListener {
                try {
                    startActivity(
                        Intent(
                            Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                            Uri.parse("package:$packageName")
                        )
                    )
                } catch (e: Throwable) {
                    startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
                }
            }
        }
        status = TextView(this).apply { textSize = 14f }
        log = TextView(this).apply { textSize = 15f }
        scroll = ScrollView(this)
        scroll.addView(log)

        val wrap = ViewGroup.LayoutParams.WRAP_CONTENT
        val match = ViewGroup.LayoutParams.MATCH_PARENT
        root.addView(title, LinearLayout.LayoutParams(match, wrap))
        root.addView(note, LinearLayout.LayoutParams(match, wrap))
        root.addView(swText, LinearLayout.LayoutParams(match, wrap))
        root.addView(swVoice, LinearLayout.LayoutParams(match, wrap))
        root.addView(modeBtn, LinearLayout.LayoutParams(match, wrap))
        root.addView(start, LinearLayout.LayoutParams(match, wrap))
        root.addView(stop, LinearLayout.LayoutParams(match, wrap))
        root.addView(battery, LinearLayout.LayoutParams(match, wrap))
        root.addView(status, LinearLayout.LayoutParams(match, wrap))
        root.addView(scroll, LinearLayout.LayoutParams(match, 0, 1f))
        setContentView(root)
    }

    override fun onResume() {
        super.onResume()
        log.text = Bus.history.joinToString("\n\n")
        showStatus(Bus.running)
        Bus.listener = { line ->
            runOnUiThread {
                log.append("\n\n" + line)
                scroll.post { scroll.fullScroll(ScrollView.FOCUS_DOWN) }
            }
        }
        Bus.statusListener = { running -> runOnUiThread { showStatus(running) } }
    }

    override fun onPause() {
        Bus.listener = null
        Bus.statusListener = null
        super.onPause()
    }

    private fun showStatus(running: Boolean) {
        status.text = if (running) "Status: listening in the background service" else "Status: stopped"
    }

    private fun startListening() {
        val need = ArrayList<String>()
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            need.add(Manifest.permission.RECORD_AUDIO)
        }
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            need.add(Manifest.permission.POST_NOTIFICATIONS)
        }
        if (need.isNotEmpty()) {
            requestPermissions(need.toTypedArray(), reqCode)
            return
        }
        startForegroundService(Intent(this, ListenService::class.java))
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == reqCode &&
            checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        ) {
            startForegroundService(Intent(this, ListenService::class.java))
        }
    }
}
