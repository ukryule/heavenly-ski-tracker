package com.heavenly.skitracker.service

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.heavenly.skitracker.MainActivity
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class LiveGpsReading(
    val lat: Double,
    val lon: Double,
    val altitudeFeet: Int,
    val speedMph: Float,
    val bearingDeg: Float,
    val accuracyMeters: Float,
    val timestampMs: Long
)

object SkiLocationBus {
    private val _location = MutableStateFlow<LiveGpsReading?>(null)
    val location: StateFlow<LiveGpsReading?> = _location.asStateFlow()

    private val _compassDeg = MutableStateFlow(0f)
    val compassDeg: StateFlow<Float> = _compassDeg.asStateFlow()

    private val _isServiceRunning = MutableStateFlow(false)
    val isServiceRunning: StateFlow<Boolean> = _isServiceRunning.asStateFlow()

    internal fun emitLocation(reading: LiveGpsReading) {
        _location.value = reading
    }

    internal fun emitCompass(deg: Float) {
        _compassDeg.value = deg
    }

    internal fun setRunning(running: Boolean) {
        _isServiceRunning.value = running
    }
}

class SkiTrackingService : Service(), LocationListener, SensorEventListener {

    companion object {
        private const val CHANNEL_ID = "heavenly_ski_tracking"
        private const val NOTIFICATION_ID = 10040
        const val ACTION_START = "com.heavenly.skitracker.START"
        const val ACTION_STOP = "com.heavenly.skitracker.STOP"

        fun start(context: Context) {
            val intent = Intent(context, SkiTrackingService::class.java).apply {
                action = ACTION_START
            }
            ContextCompat.startForegroundService(context, intent)
        }

        fun stop(context: Context) {
            val intent = Intent(context, SkiTrackingService::class.java).apply {
                action = ACTION_STOP
            }
            context.startService(intent)
        }
    }

    private var locationManager: LocationManager? = null
    private var sensorManager: SensorManager? = null
    private var notificationManager: NotificationManager? = null
    private val rotationMatrix = FloatArray(9)
    private val orientationAngles = FloatArray(3)
    private var lastNotificationUpdateMs = 0L
    private var lastNotificationText = ""

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        locationManager = getSystemService(Context.LOCATION_SERVICE) as LocationManager
        sensorManager = getSystemService(Context.SENSOR_SERVICE) as SensorManager
        notificationManager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        SkiSessionManager.ensureInitialized(applicationContext)
        createNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopTracking()
            stopSelf()
            return START_NOT_STICKY
        }

        val notification = buildNotification("Tracking GPS & runs at Heavenly")
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
        startTracking()
        return START_STICKY
    }

    private fun startTracking() {
        val hasFine = ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.ACCESS_FINE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED
        val hasCoarse = ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.ACCESS_COARSE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED

        if (!hasFine && !hasCoarse) {
            stopSelf()
            return
        }

        SkiLocationBus.setRunning(true)
        val lm = locationManager ?: return

        try {
            if (lm.isProviderEnabled(LocationManager.GPS_PROVIDER)) {
                lm.requestLocationUpdates(LocationManager.GPS_PROVIDER, 1500L, 2f, this)
                lm.getLastKnownLocation(LocationManager.GPS_PROVIDER)?.let { onLocationChanged(it) }
            }
            if (lm.isProviderEnabled(LocationManager.NETWORK_PROVIDER)) {
                lm.requestLocationUpdates(LocationManager.NETWORK_PROVIDER, 4000L, 8f, this)
                if (SkiLocationBus.location.value == null) {
                    lm.getLastKnownLocation(LocationManager.NETWORK_PROVIDER)?.let { onLocationChanged(it) }
                }
            }
        } catch (_: SecurityException) {
        }

        val rotSensor = sensorManager?.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)
        if (rotSensor != null) {
            sensorManager?.registerListener(this, rotSensor, SensorManager.SENSOR_DELAY_UI)
        }
    }

    private fun stopTracking() {
        try {
            locationManager?.removeUpdates(this)
        } catch (_: Exception) {
        }
        sensorManager?.unregisterListener(this)
        SkiSessionManager.persistTrackToDisk()
        SkiLocationBus.setRunning(false)
    }

    override fun onDestroy() {
        stopTracking()
        super.onDestroy()
    }

    override fun onLocationChanged(location: Location) {
        val altFeet = (location.altitude * 3.28084).toInt()
        val speedMph = location.speed * 2.23694f
        val bearing = if (location.hasBearing() && speedMph > 2.0f) {
            location.bearing
        } else {
            SkiLocationBus.compassDeg.value
        }
        val reading = LiveGpsReading(
            lat = location.latitude,
            lon = location.longitude,
            altitudeFeet = altFeet,
            speedMph = speedMph,
            bearingDeg = bearing,
            accuracyMeters = location.accuracy,
            timestampMs = location.time
        )
        SkiLocationBus.emitLocation(reading)

        // Process track recording + run voice announcements directly inside the Foreground Service
        val statusText = SkiSessionManager.onRealGpsReading(reading)
        val now = System.currentTimeMillis()
        if (statusText != lastNotificationText && (now - lastNotificationUpdateMs >= 4000L)) {
            lastNotificationUpdateMs = now
            lastNotificationText = statusText
            notificationManager?.notify(NOTIFICATION_ID, buildNotification(statusText))
        }
    }

    override fun onSensorChanged(event: SensorEvent) {
        if (event.sensor.type == Sensor.TYPE_ROTATION_VECTOR) {
            SensorManager.getRotationMatrixFromVector(rotationMatrix, event.values)
            SensorManager.getOrientation(rotationMatrix, orientationAngles)
            val deg = ((Math.toDegrees(orientationAngles[0].toDouble()) + 360.0) % 360.0).toFloat()
            SkiLocationBus.emitCompass(deg)
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Heavenly Ski GPS Tracking",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Active background GPS tracking and run voice announcements at Heavenly"
            }
            notificationManager?.createNotificationChannel(channel)
        }
    }

    private fun buildNotification(text: String): Notification {
        val pendingIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP
            },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("Heavenly Ski Tracker")
            .setContentText(text)
            .setSmallIcon(android.R.drawable.ic_menu_mylocation)
            .setOngoing(true)
            .setSilent(true)
            .setContentIntent(pendingIntent)
            .build()
    }
}
