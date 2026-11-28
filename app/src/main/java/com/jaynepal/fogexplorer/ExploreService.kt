package com.jaynepal.fogexplorer

import android.Manifest
import android.annotation.SuppressLint
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Build
import android.os.Bundle
import android.os.HandlerThread
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat

/** Keeps GPS running while you explore, even with the screen off. */
class ExploreService : Service(), LocationListener {

    companion object {
        const val ACTION_STOP = "com.jaynepal.fogexplorer.STOP"
        private const val CHANNEL_ID = "exploring"
        private const val NOTIFICATION_ID = 1
        private const val INTERVAL_MS = 3_000L
    }

    private var gpsThread: HandlerThread? = null
    private var locationManager: LocationManager? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }
        Tracker.init(this)
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION)
            != PackageManager.PERMISSION_GRANTED
        ) {
            stopSelf()
            return START_NOT_STICKY
        }
        createChannel()
        try {
            ServiceCompat.startForeground(
                this,
                NOTIFICATION_ID,
                buildNotification(),
                if (Build.VERSION.SDK_INT >= 29) ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION else 0
            )
        } catch (e: Exception) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (gpsThread == null) startUpdates()
        Tracker.tracking.value = true
        return START_NOT_STICKY
    }

    @SuppressLint("MissingPermission")
    private fun startUpdates() {
        Tracker.startSession()
        val thread = HandlerThread("gps").also { it.start() }
        gpsThread = thread
        val lm = getSystemService(LOCATION_SERVICE) as LocationManager
        locationManager = lm
        Tracker.gpsOff.value = !lm.isProviderEnabled(LocationManager.GPS_PROVIDER)
        lm.requestLocationUpdates(LocationManager.GPS_PROVIDER, INTERVAL_MS, 0f, this, thread.looper)
    }

    override fun onLocationChanged(location: Location) {
        Tracker.onFix(
            location.latitude,
            location.longitude,
            if (location.hasAccuracy()) location.accuracy else 99f,
            location.time
        )
    }

    override fun onProviderEnabled(provider: String) {
        Tracker.gpsOff.value = false
    }

    override fun onProviderDisabled(provider: String) {
        Tracker.gpsOff.value = true
    }

    @Deprecated("Needed on Android 9 and older")
    override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) {}

    override fun onDestroy() {
        locationManager?.removeUpdates(this)
        gpsThread?.quitSafely()
        gpsThread = null
        Tracker.tracking.value = false
        Tracker.gpsOff.value = false
        super.onDestroy()
    }

    private fun createChannel() {
        val nm = getSystemService(NotificationManager::class.java)
        if (nm.getNotificationChannel(CHANNEL_ID) == null) {
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, getString(R.string.channel_name), NotificationManager.IMPORTANCE_LOW)
            )
        }
    }

    private fun buildNotification() = NotificationCompat.Builder(this, CHANNEL_ID)
        .setSmallIcon(R.drawable.ic_stat_fog)
        .setContentTitle(getString(R.string.notification_title))
        .setContentText(getString(R.string.notification_text))
        .setOngoing(true)
        .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
        .setContentIntent(
            PendingIntent.getActivity(
                this, 0,
                Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )
        )
        .addAction(
            R.drawable.ic_stop, getString(R.string.stop),
            PendingIntent.getService(
                this, 1,
                Intent(this, ExploreService::class.java).setAction(ACTION_STOP),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )
        )
        .build()
}
