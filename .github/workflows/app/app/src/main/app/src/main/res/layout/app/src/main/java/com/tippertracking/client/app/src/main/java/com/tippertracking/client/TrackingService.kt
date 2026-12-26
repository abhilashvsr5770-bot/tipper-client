package com.tippertracking.client

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.location.Location
import android.os.BatteryManager
import android.os.Build
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import com.google.android.gms.location.*
import org.json.JSONArray
import org.json.JSONObject
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors

class TrackingService : Service() {

    companion object {
        @Volatile
        var isRunning = false
        private const val CHANNEL_ID = "tipper_tracking_channel"
        private const val NOTIF_ID = 1001
    }

    private lateinit var fusedClient: FusedLocationProviderClient
    private lateinit var locationCallback: LocationCallback
    private var wakeLock: PowerManager.WakeLock? = null
    private val executor = Executors.newSingleThreadExecutor()
    private val prefs by lazy { getSharedPreferences("tipper_client", Context.MODE_PRIVATE) }

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
        fusedClient = LocationServices.getFusedLocationProviderClient(this)
        acquireWakeLock()

        locationCallback = object : LocationCallback() {
            override fun onLocationResult(result: LocationResult) {
                for (loc in result.locations) {
                    handleLocation(loc)
                }
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startForeground(NOTIF_ID, buildNotification("Sharing live location..."))
        isRunning = true
        requestLocationUpdates()
        return START_STICKY
    }

    @SuppressLint("MissingPermission")
    private fun requestLocationUpdates() {
        val req = LocationRequest.Builder(Priority.PRIORITY_HIGH_ACCURACY, 5000L)
            .setMinUpdateIntervalMillis(3000L)
            .setMinUpdateDistanceMeters(5f)
            .setWaitForAccurateLocation(false)
            .build()

        fusedClient.requestLocationUpdates(req, locationCallback, Looper.getMainLooper())
    }

    private fun acquireWakeLock() {
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "TipperTracking::WakeLock").apply {
            setReferenceCounted(false)
            acquire(24 * 60 * 60 * 1000L)
        }
    }

    private fun getBatteryPercent(): Int? {
        return try {
            val bm = registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
            val level = bm?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
            val scale = bm?.getIntExtra(BatteryManager.EXTRA_SCALE, -1) ?: -1
            if (level >= 0 && scale > 0) (level * 100) / scale else null
        } catch (_: Exception) {
            null
        }
    }

    private fun handleLocation(loc: Location) {
        val serverUrl = prefs.getString("serverUrl", "")?.trim()?.trimEnd('/') ?: ""
        val name = prefs.getString("name", "") ?: ""
        val identifier = prefs.getString("identifier", "") ?: ""
        if (serverUrl.isEmpty() || identifier.isEmpty()) return

        val pt = JSONObject().apply {
            put("identifier", identifier)
            put("name", name.ifEmpty { identifier })
            put("lat", loc.latitude)
            put("lon", loc.longitude)
            put("speedKmh", if (loc.hasSpeed()) (loc.speed * 3.6) else 0.0)
            put("accuracy", if (loc.hasAccuracy()) loc.accuracy.toDouble() else JSONObject.NULL)
            put("bearing", if (loc.hasBearing()) loc.bearing.toDouble() else JSONObject.NULL)
            put("battery", getBatteryPercent() ?: JSONObject.NULL)
            put("ts", loc.time)
        }

        executor.execute {
            val ok = postJson("$serverUrl/api/location", pt.toString())
            if (ok) {
                flushQueue(serverUrl)
            } else {
                enqueueOffline(pt)
            }
        }
    }

    private fun postJson(urlStr: String, body: String): Boolean {
        return try {
            val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 8000
                readTimeout = 8000
                doOutput = true
                setRequestProperty("Content-Type", "application/json")
            }
            OutputStreamWriter(conn.outputStream).use { it.write(body) }
            val code = conn.responseCode
            conn.disconnect()
            code in 200..299
        } catch (_: Exception) {
            false
        }
    }

    private fun enqueueOffline(pt: JSONObject) {
        val raw = prefs.getString("offlineQueue", "[]") ?: "[]"
        val arr = try { JSONArray(raw) } catch (_: Exception) { JSONArray() }
        arr.put(pt)
        val trimmed = if (arr.length() > 1000) {
            val n = JSONArray()
            for (i in arr.length() - 1000 until arr.length()) n.put(arr.get(i))
            n
        } else arr
        prefs.edit().putString("offlineQueue", trimmed.toString()).apply()
    }

    private fun flushQueue(serverUrl: String) {
        val raw = prefs.getString("offlineQueue", "[]") ?: "[]"
        val arr = try { JSONArray(raw) } catch (_: Exception) { return }
        if (arr.length() == 0) return
        val batch = JSONArray()
        val take = minOf(50, arr.length())
        for (i in 0 until take) batch.put(arr.get(i))
        val payload = JSONObject().put("points", batch).toString()
        if (postJson("$serverUrl/api/locations/batch", payload)) {
            val rest = JSONArray()
            for (i in take until arr.length()) rest.put(arr.get(i))
            prefs.edit().putString("offlineQueue", rest.toString()).apply()
        }
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val ch = NotificationChannel(
                CHANNEL_ID,
                "Tipper Live Tracking",
                NotificationManager.IMPORTANCE_LOW
            )
            val nm = getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(ch)
        }
    }

    private fun buildNotification(text: String): Notification {
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("Tipper Tracking Active")
            .setContentText(text)
            .setSmallIcon(android.R.drawable.ic_menu_mylocation)
            .setOngoing(true)
            .build()
    }

    override fun onDestroy() {
        isRunning = false
        try { fusedClient.removeLocationUpdates(locationCallback) } catch (_: Exception) {}
        try { if (wakeLock?.isHeld == true) wakeLock?.release() } catch (_: Exception) {}
        executor.shutdown()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
