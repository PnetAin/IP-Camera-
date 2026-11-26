package com.ipcamera

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.view.WindowManager
import android.widget.Button
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import com.ipcamera.security.CertManager
import com.ipcamera.security.CredentialStore
import com.ipcamera.server.FrameHub

class MainActivity : ComponentActivity() {

    private lateinit var creds: CredentialStore
    private lateinit var status: TextView
    private lateinit var secrets: TextView
    private lateinit var toggle: Button
    private val ui = Handler(Looper.getMainLooper())
    private var freshPassword: String? = null // shown only until the activity is destroyed

    private val perms = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { r ->
        if (r[Manifest.permission.CAMERA] == true) startStreaming()
        else status.text = "Camera permission is required."
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        creds = CredentialStore(this)
        if (!creds.hasCredentials()) freshPassword = creds.resetPassword()

        status = TextView(this).apply { textSize = 18f }
        secrets = TextView(this).apply { textSize = 14f; setTextIsSelectable(true); setPadding(0, 24, 0, 24) }
        toggle = Button(this).apply { setOnClickListener { onToggle() } }
        val front = CheckBox(this).apply {
            text = "Use front camera (applies on next start)"
            isChecked = creds.getBoolean(CameraService.PREF_FRONT, false)
            setOnCheckedChangeListener { _, c -> creds.putBoolean(CameraService.PREF_FRONT, c) }
        }
        val reset = Button(this).apply {
            text = "Generate new password"
            setOnClickListener {
                freshPassword = creds.resetPassword()
                if (CameraService.running) stopService(Intent(this@MainActivity, CameraService::class.java))
                refresh()
            }
        }
        setContentView(ScrollView(this).apply {
            addView(LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(48, 48, 48, 48)
                addView(status); addView(secrets); addView(toggle); addView(front); addView(reset)
            })
        })
    }

    override fun onResume() { super.onResume(); tick() }
    override fun onPause() { super.onPause(); ui.removeCallbacksAndMessages(null) }
    override fun onDestroy() { freshPassword = null; super.onDestroy() }

    private fun tick() { refresh(); ui.postDelayed(::tick, 1000) }

    private fun onToggle() {
        if (CameraService.running) {
            stopService(Intent(this, CameraService::class.java))
        } else {
            val need = buildList {
                add(Manifest.permission.CAMERA)
                if (Build.VERSION.SDK_INT >= 33) add(Manifest.permission.POST_NOTIFICATIONS)
            }.filter { ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED }
            if (need.isEmpty()) startStreaming() else perms.launch(need.toTypedArray())
        }
        refresh()
    }

    private fun startStreaming() {
        ContextCompat.startForegroundService(this, Intent(this, CameraService::class.java))
        ui.postDelayed(::refresh, 500)
    }

    private fun refresh() {
        val running = CameraService.running
        toggle.text = if (running) "Stop streaming" else "Start streaming"
        status.text = if (running) "● Streaming — ${FrameHub.viewers.get()} viewer(s)" else "○ Stopped"
        val ips = CertManager.localIpv4Addresses()
        secrets.text = buildString {
            if (running) {
                ips.forEach { appendLine("https://$it:${CameraService.PORT}/") }
                appendLine()
                appendLine("Username: ${CredentialStore.USERNAME}")
                appendLine(freshPassword?.let { "Password: $it\n(shown only now — store it safely)" }
                    ?: "Password: (hidden — generate a new one if lost)")
                appendLine()
                appendLine("Certificate SHA-256 (verify on first browser warning):")
                append(runCatching { CertManager(filesDir, creds).fingerprint() }.getOrDefault("unavailable"))
            } else {
                freshPassword?.let { append("New password (shown only now):\n$it\n\nUsername: ${CredentialStore.USERNAME}") }
            }
        }
    }
}
