package com.vibecode.mouse

import android.Manifest
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.widget.Button
import android.widget.RadioGroup
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.topjohnwu.superuser.Shell
import rikka.shizuku.Shizuku
import java.util.Locale

class MainActivity : AppCompatActivity() {

    private lateinit var modeGroup: RadioGroup
    private lateinit var radioShizuku: android.widget.RadioButton
    private lateinit var radioRoot: android.widget.RadioButton
    private lateinit var btnOverlay: Button
    private lateinit var btnAuth: Button
    private lateinit var btnStart: Button
    private lateinit var btnStop: Button
    private lateinit var btnDiag: Button
    private lateinit var seekSensitivity: SeekBar
    private lateinit var textSensitivity: TextView
    private lateinit var textStatus: TextView

    private var sensitivity = 1.5f

    private val shizukuPermissionListener = Shizuku.OnRequestPermissionResultListener { requestCode, grantResult ->
        if (requestCode == REQ_SHIZUKU_PERMISSION) {
            val granted = grantResult == PackageManager.PERMISSION_GRANTED
            toast(getString(if (granted) R.string.shizuku_granted else R.string.shizuku_denied))
            updateStatus()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        modeGroup = findViewById(R.id.modeGroup)
        radioShizuku = findViewById(R.id.radioShizuku)
        radioRoot = findViewById(R.id.radioRoot)
        btnOverlay = findViewById(R.id.btnOverlay)
        btnAuth = findViewById(R.id.btnAuth)
        btnStart = findViewById(R.id.btnStart)
        btnStop = findViewById(R.id.btnStop)
        btnDiag = findViewById(R.id.btnDiag)
        seekSensitivity = findViewById(R.id.seekSensitivity)
        textSensitivity = findViewById(R.id.textSensitivity)
        textStatus = findViewById(R.id.textStatus)

        Shizuku.addRequestPermissionResultListener(shizukuPermissionListener)

        sensitivity = (seekSensitivity.progress / 10f).coerceIn(0.1f, 5.0f)
        textSensitivity.text = getString(R.string.sensitivity_value, formatSensitivity())

        modeGroup.setOnCheckedChangeListener { _, _ ->
            updateAuthButton()
            updateStatus()
        }

        btnOverlay.setOnClickListener {
            if (!Settings.canDrawOverlays(this)) {
                startActivity(
                    Intent(
                        Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                        Uri.parse("package:$packageName")
                    )
                )
            } else {
                toast(getString(R.string.overlay_already_granted))
                updateStatus()
            }
        }

        btnAuth.setOnClickListener {
            if (selectedMode() == MODE_SHIZUKU) requestShizuku() else requestRoot()
        }

        seekSensitivity.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                sensitivity = (progress / 10f).coerceIn(0.1f, 5.0f)
                textSensitivity.text = getString(R.string.sensitivity_value, formatSensitivity())
                updateStatus()
            }

            override fun onStartTrackingTouch(seekBar: SeekBar?) {}
            override fun onStopTrackingTouch(seekBar: SeekBar?) {}
        })

        btnDiag.setOnClickListener {
            AlertDialog.Builder(this)
                .setTitle("Diagnóstico do mouse")
                .setMessage(Diag.read())
                .setPositiveButton("Fechar", null)
                .show()
        }

        btnStart.setOnClickListener { startOverlay() }
        btnStop.setOnClickListener {
            stopService(Intent(this, OverlayService::class.java))
            toast(getString(R.string.service_stopped))
            updateStatus()
        }

        updateAuthButton()
        updateStatus()
    }

    override fun onDestroy() {
        Shizuku.removeRequestPermissionResultListener(shizukuPermissionListener)
        super.onDestroy()
    }

    override fun onResume() {
        super.onResume()
        updateStatus()
    }

    private fun selectedMode(): Int = if (radioRoot.isChecked) MODE_ROOT else MODE_SHIZUKU

    private fun requestShizuku() {
        try {
            if (!Shizuku.pingBinder()) {
                toast(getString(R.string.shizuku_not_found))
                return
            }
            if (Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED) {
                toast(getString(R.string.shizuku_already_granted))
            } else {
                Shizuku.requestPermission(REQ_SHIZUKU_PERMISSION)
            }
        } catch (t: Throwable) {
            toast("Shizuku: ${t.message}")
        }
    }

    private fun requestRoot() {
        toast(getString(R.string.checking_root))
        Thread({
            val granted = try {
                Shell.getShell().isRoot
            } catch (_: Throwable) {
                false
            }
            runOnUiThread {
                toast(getString(if (granted) R.string.root_granted else R.string.root_denied))
                updateStatus()
            }
        }, "vb-check-root").start()
    }

    private fun startOverlay() {
        Diag.clear()

        val powerManager = getSystemService(POWER_SERVICE) as PowerManager
        if (!powerManager.isIgnoringBatteryOptimizations(packageName)) {
            try {
                startActivity(
                    Intent(
                        Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                        Uri.parse("package:$packageName")
                    )
                )
            } catch (_: Throwable) {
            }
        }

        if (!Settings.canDrawOverlays(this)) {
            toast(getString(R.string.overlay_permission_required))
            startActivity(
                Intent(
                    Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.parse("package:$packageName")
                )
            )
            return
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(
                arrayOf(Manifest.permission.POST_NOTIFICATIONS),
                REQ_NOTIFICATION_PERMISSION
            )
        }

        val serviceIntent = Intent(this, OverlayService::class.java).apply {
            putExtra(EXTRA_MODE, selectedMode())
            putExtra(EXTRA_SENSITIVITY, sensitivity)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            startForegroundService(serviceIntent)
        } else {
            startService(serviceIntent)
        }
        toast(getString(R.string.service_started))
        updateStatus()
    }

    private fun updateAuthButton() {
        btnAuth.text = getString(
            if (selectedMode() == MODE_SHIZUKU) R.string.auth_shizuku else R.string.auth_root
        )
    }

    private fun updateStatus() {
        val modeName = getString(
            if (selectedMode() == MODE_SHIZUKU) R.string.mode_shizuku else R.string.mode_root
        )
        val overlay = if (Settings.canDrawOverlays(this)) {
            getString(R.string.status_granted)
        } else {
            getString(R.string.status_denied)
        }
        textStatus.text = getString(
            R.string.status_template,
            modeName,
            formatSensitivity(),
            overlay
        )
    }

    private fun formatSensitivity(): String =
        String.format(Locale.getDefault(), "%.1fx", sensitivity)

    private fun toast(message: String) {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
    }
}
