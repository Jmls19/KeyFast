package br.com.rotafacil

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import org.json.JSONArray
import org.json.JSONObject

class GpsLearningService : Service(), LocationListener {
    private var manager: LocationManager? = null
    private var routeId: String = ""

    override fun onCreate() {
        super.onCreate()
        val channelId = "rota_facil_gps_learning"
        if (Build.VERSION.SDK_INT >= 26) {
            val channel = NotificationChannel(channelId, "Aprendizado GPS do Rota Fácil", NotificationManager.IMPORTANCE_LOW)
            getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        }
        val notification = if (Build.VERSION.SDK_INT >= 26) {
            Notification.Builder(this, channelId).setContentTitle("Rota Fácil • aprendizado GPS")
                .setContentText("Registrando deslocamentos para aprender seus trajetos habituais.")
                .setSmallIcon(android.R.drawable.ic_menu_mylocation).setOngoing(true).build()
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(this).setContentTitle("Rota Fácil • aprendizado GPS")
                .setContentText("Registrando deslocamentos durante a distribuição.")
                .setSmallIcon(android.R.drawable.ic_menu_mylocation).setOngoing(true).build()
        }
        startForeground(731, notification)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val settings = getSharedPreferences("rota_facil_data", MODE_PRIVATE)
        routeId = intent?.getStringExtra("route_id")?.takeIf { it.isNotBlank() }
            ?: settings.getString("gps_learning_route_id", "").orEmpty()
        if (routeId.isNotBlank()) settings.edit().putString("gps_learning_route_id", routeId).apply()
        if (checkSelfPermission(android.Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED &&
            checkSelfPermission(android.Manifest.permission.ACCESS_COARSE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
            stopSelf()
            return START_NOT_STICKY
        }
        manager = getSystemService(Context.LOCATION_SERVICE) as LocationManager
        try {
            // Durante a rota ativa, atualiza a posição com frequência suficiente para
            // acompanhar aproximações viárias sem esperar vários minutos.
            manager?.requestLocationUpdates(LocationManager.GPS_PROVIDER, 10000L, 5f, this)
            runCatching { manager?.requestLocationUpdates(LocationManager.NETWORK_PROVIDER, 20000L, 15f, this) }
            manager?.getProviders(true)?.mapNotNull { provider ->
                runCatching { manager?.getLastKnownLocation(provider) }.getOrNull()
            }?.maxByOrNull { it.time }?.let { onLocationChanged(it) }
        } catch (_: SecurityException) {
            stopSelf()
        }
        return START_STICKY
    }

    override fun onLocationChanged(location: Location) {
        if (routeId.isBlank() || location.accuracy > 100f) return
        val prefs = getSharedPreferences("rota_facil_data", MODE_PRIVATE)
        val samples = JSONArray(prefs.getString("gps_observations", "[]"))
        val last = if (samples.length() > 0) samples.optJSONObject(samples.length() - 1) else null
        val shouldStore = last == null || last.optString("routeId") != routeId ||
            System.currentTimeMillis() - last.optLong("time") >= 30000L
        if (shouldStore) {
            samples.put(JSONObject().put("routeId", routeId).put("lat", location.latitude)
                .put("lon", location.longitude).put("accuracy", location.accuracy)
                .put("speed", location.speed).put("bearing", location.bearing)
                .put("time", location.time))
            while (samples.length() > 10000) samples.remove(0)
            prefs.edit().putString("gps_observations", samples.toString()).apply()
        }
        // O broadcast é frequente para aproximação; o histórico continua limitado a 30 s.
        sendBroadcast(Intent("br.com.rotafacil.GPS_LOCATION_UPDATED").setPackage(packageName))
    }

    override fun onProviderEnabled(provider: String) {}
    override fun onProviderDisabled(provider: String) {}
    @Deprecated("Deprecated by Android")
    override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) {}

    override fun onDestroy() {
        manager?.removeUpdates(this)
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
