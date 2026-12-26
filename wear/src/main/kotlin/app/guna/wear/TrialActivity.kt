package app.guna.wear

import android.Manifest.permission.BODY_SENSORS
import android.Manifest.permission.POST_NOTIFICATIONS
import android.app.Activity
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager.PERMISSION_GRANTED
import android.os.Build
import android.os.Bundle
import android.view.Gravity
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

class TrialActivity : Activity() {
    private lateinit var message: TextView
    private lateinit var button: Button
    private val prefs by lazy { getSharedPreferences("trial", MODE_PRIVATE) }
    private val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> render() }

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        val pad = (resources.displayMetrics.widthPixels * 0.14).toInt()
        message = TextView(this).apply {
            gravity = Gravity.CENTER
            textSize = 16f
        }
        button = Button(this).apply {
            setOnClickListener {
                if (TrialService.running) {
                    startService(Intent(context, TrialService::class.java).setAction(TrialService.STOP))
                } else {
                    val permissions = mutableListOf(BODY_SENSORS)
                    if (Build.VERSION.SDK_INT >= 33) permissions.add(POST_NOTIFICATIONS)
                    val needed = permissions.filter { checkSelfPermission(it) != PERMISSION_GRANTED }
                    if (needed.isEmpty()) begin() else requestPermissions(needed.toTypedArray(), 1)
                }
            }
        }
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(pad, pad, pad, pad)
            addView(message)
            addView(button)
        }
        setContentView(ScrollView(this).apply {
            isFillViewport = true
            addView(panel)
        })
    }

    override fun onStart() {
        super.onStart()
        prefs.registerOnSharedPreferenceChangeListener(listener)
        render()
    }

    override fun onStop() {
        prefs.unregisterOnSharedPreferenceChangeListener(listener)
        super.onStop()
    }

    private fun render() {
        val active = TrialService.running
        button.text = if (active) "Stop" else "Start"
        message.text = if (!active && prefs.getBoolean("active", false)) {
            "Trial interrupted. Start again."
        } else prefs.getString("message", "Overnight trial\nOnly counts stay on this watch.")
    }

    override fun onRequestPermissionsResult(code: Int, names: Array<out String>, results: IntArray) {
        super.onRequestPermissionsResult(code, names, results)
        if (code == 1) begin()
    }

    private fun begin() {
        if (checkSelfPermission(BODY_SENSORS) != PERMISSION_GRANTED) {
            message.setText(R.string.sensor_permission)
            return
        }
        startForegroundService(Intent(this, TrialService::class.java))
    }
}
