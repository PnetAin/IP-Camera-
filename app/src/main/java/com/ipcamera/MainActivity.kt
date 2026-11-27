package com.ipcamera

import android.Manifest
import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PersistableBundle
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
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
    private lateinit var copyBtn: Button
    private lateinit var hideBtn: Button
    private val ui = Handler(Looper.getMainLooper())

    private val perms = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { r ->
        if (r[Manifest.permission.CAMERA] == true) startStreaming()
        else status.text = "Camera permission is required."
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        creds = CredentialStore(this)
        if (!creds.hasCredentials()) pendingPassword = creds.resetPassword()

        status = TextView(this).apply { textSize = 18f }
        secrets = TextView(this).apply { textSize = 14f; setPadding(0, 24, 0, 24) }
        toggle = Button(this).apply { setOnClickListener { onToggle() } }
        copyBtn = Button(this).apply { text = "Copy password"; setOnClickListener { copyPassword() } }
        hideBtn = Button(this).apply {
            text = "I've saved it — hide password"
            setOnClickListener { pendingPassword = null; refresh() }
        }
        val front = CheckBox(this).apply {
            text = "Use front camera (applies on next start)"
            isChecked = creds.getBoolean(CameraService.PREF_FRONT, false)
            setOnCheckedChangeListener { _, c -> creds.putBoolean(CameraService.PREF_FRONT, c) }
        }
        val reset = Button(this).apply {
            text = "Generate new password"
            setOnClickListener {
                pendingPassword = creds.resetPassword()
                if (CameraService.running) stopService(Intent(this@MainActivity, CameraService::class.java))
                refresh()
            }
        }
        setContentView(ScrollView(this).apply {
            addView(LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(48, 48, 48, 48)
                addView(status); addView(secrets); addView(copyBtn); addView(hideBtn)
                addView(toggle); addView(front); addView(reset)
            })
        })
    }

    override fun onResume() { super.onResume(); tick() }
    override fun onPause() { super.onPause(); ui.removeCallbacksAndMessages(null) }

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

    /** Copies to clipboard flagged sensitive (hidden from clipboard previews) and clears it after 60 s. */
    private fun copyPassword() {
        val pw = pendingPassword ?: return
        val cm = getSystemService(ClipboardManager::class.java)
        val clip = ClipData.newPlainText("IP Camera password", pw)
        if (Build.VERSION.SDK_INT >= 33) {
            clip.description.extras = PersistableBundle().apply { putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true) }
        }
        cm.setPrimaryClip(clip)
        if (Build.VERSION.SDK_INT < 33) Toast.makeText(this, "Password copied (clears in 60 s)", Toast.LENGTH_SHORT).show()
        ui.postDelayed({
            if (Build.VERSION.SDK_INT >= 28 &&
                cm.primaryClipDescription?.label == "IP Camera password") cm.clearPrimaryClip()
        }, 60_000)
    }

    private fun refresh() {
        val running = CameraService.running
        val pw = pendingPassword
        // Block screenshots / recents thumbnails while the plaintext password is on screen.
        if (pw != null) window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        else window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
        copyBtn.visibility = if (pw != null) View.VISIBLE else View.GONE
        hideBtn.visibility = if (pw != null) View.VISIBLE else View.GONE

        toggle.text = if (running) "Stop streaming" else "Start streaming"
        status.text = if (running) "● Streaming — ${FrameHub.viewers.get()} viewer(s)" else "○ Stopped"
        secrets.text = buildString {
            if (running) {
                CertManager.localIpv4Addresses().forEach { appendLine("https://$it:${CameraService.PORT}/") }
                appendLine()
            }
            appendLine("Username: ${CredentialStore.USERNAME}")
            appendLine(pw?.let { "Password: $it\n(save it in a password manager, then tap hide)" }
                ?: "Password: (hidden — generate a new one if lost)")
            if (running) {
                appendLine()
                appendLine("Certificate SHA-256 (verify on first browser warning):")
                append(runCatching { CertManager(filesDir, creds).fingerprint() }.getOrDefault("unavailable"))
            }
        }
    }

    companion object {
        /** New plaintext password, held in memory only (survives activity recreation, not app restart). */
        @Volatile private var pendingPassword: String? = null
    }
}
