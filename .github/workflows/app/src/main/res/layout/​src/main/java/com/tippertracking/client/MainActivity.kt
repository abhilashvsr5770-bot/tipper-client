package com.tippertracking.client

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.widget.Button
import android.widget.EditText
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat

class MainActivity : AppCompatActivity() {

    private lateinit var etServerUrl: EditText
    private lateinit var etName: EditText
    private lateinit var etIdentifier: EditText
    private lateinit var btnToggle: Button
    private lateinit var btnBattery: Button
    private lateinit var tvStatus: TextView

    private val prefs by lazy { getSharedPreferences("tipper_client", Context.MODE_PRIVATE) }

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) {
        if (hasLocationPermission()) {
            requestBackgroundLocationIfNeeded()
        } else {
            Toast.makeText(this, "Location permission is required.", Toast.LENGTH_LONG).show()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        etServerUrl = findViewById(R.id.etServerUrl)
        etName = findViewById(R.id.etName)
        etIdentifier = findViewById(R.id.etIdentifier)
        btnToggle = findViewById(R.id.btnToggle)
        btnBattery = findViewById(R.id.btnBattery)
        tvStatus = findViewById(R.id.tvStatus)

        etServerUrl.setText(prefs.getString("serverUrl", ""))
        etName.setText(prefs.getString("name", ""))
        etIdentifier.setText(prefs.getString("identifier", ""))

        updateUi(TrackingService.isRunning)

        btnBattery.setOnClickListener {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
                if (!pm.isIgnoringBatteryOptimizations(packageName)) {
                    val intent = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
                        data = Uri.parse("package:$packageName")
                    }
                    startActivity(intent)
                } else {
                    Toast.makeText(this, "Battery optimization already unrestricted.", Toast.LENGTH_SHORT).show()
                }
            }
        }

        btnToggle.setOnClickListener {
            if (TrackingService.isRunning) {
                stopService(Intent(this, TrackingService::class.java))
                updateUi(false)
            } else {
                val url = etServerUrl.text.toString().trim().trimEnd('/')
                val name = etName.text.toString().trim()
                val id = etIdentifier.text.toString().trim()
                if (url.isEmpty() || id.isEmpty()) {
                    Toast.makeText(this, "Enter Server URL and Identifier.", Toast.LENGTH_SHORT).show()
                    return@setOnClickListener
                }
                prefs.edit()
                    .putString("serverUrl", url)
                    .putString("name", name.ifEmpty { id })
                    .putString("identifier", id)
                    .apply()

                if (!hasLocationPermission()) {
                    val perms = mutableListOf(
                        Manifest.permission.ACCESS_FINE_LOCATION,
                        Manifest.permission.ACCESS_COARSE_LOCATION
                    )
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        perms.add(Manifest.permission.POST_NOTIFICATIONS)
                    }
                    permissionLauncher.launch(perms.toTypedArray())
                    return@setOnClickListener
                }

                startTrackingService()
            }
        }
    }

    override fun onResume() {
        super.onResume()
        updateUi(TrackingService.isRunning)
    }

    private fun hasLocationPermission(): Boolean {
        return ContextCompat.checkSelfPermission(
            this, Manifest.permission.ACCESS_FINE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED
    }

    private fun requestBackgroundLocationIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val bgGranted = ContextCompat.checkSelfPermission(
                this, Manifest.permission.ACCESS_BACKGROUND_LOCATION
            ) == PackageManager.PERMISSION_GRANTED
            if (!bgGranted) {
                Toast.makeText(this, "Please select 'Allow all the time' for locked-screen tracking.", Toast.LENGTH_LONG).show()
                permissionLauncher.launch(arrayOf(Manifest.permission.ACCESS_BACKGROUND_LOCATION))
                return
            }
        }
        startTrackingService()
    }

    private fun startTrackingService() {
        val intent = Intent(this, TrackingService::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            startForegroundService(intent)
        } else {
            startService(intent)
        }
        updateUi(true)
    }

    private fun updateUi(running: Boolean) {
        if (running) {
            tvStatus.text = "Status: LIVE (Running in background)"
            tvStatus.setTextColor(0xFF10B981.toInt())
            btnToggle.text = "STOP TRACKING"
            btnToggle.setBackgroundColor(0xFFEF4444.toInt())
            btnToggle.setTextColor(0xFFFFFFFF.toInt())
        } else {
            tvStatus.text = "Status: Stopped"
            tvStatus.setTextColor(0xFF94A3B8.toInt())
            btnToggle.text = "START BACKGROUND TRACKING"
            btnToggle.setBackgroundColor(0xFF10B981.toInt())
            btnToggle.setTextColor(0xFF052E16.toInt())
        }
    }
}
