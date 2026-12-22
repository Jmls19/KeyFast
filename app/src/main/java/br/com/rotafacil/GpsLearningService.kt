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
        val prefs = getSharedPreferences("rota_facil_data", MODE_PRIVATE)
        routeId = intent?.getStringExtra("route_id")?.takeIf { it.isNotBlank() }
            ?: prefs.getString("gps_active_route_id", "").orEmpty()
        if (routeId.isBlank()) {
            stopSelf()
            return START_NOT_STICKY
        }
        prefs.edit().putString("gps_active_route_id", routeId).apply()
        if (checkSelfPermission(android.Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED &&
            checkSelfPermission(android.Manifest.permission.ACCESS_COARSE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
            stopSelf()
            return START_NOT_STICKY
        }
        manager = getSystemService(Context.LOCATION_SERVICE) as LocationManager
        try {
            // Mantém a posição do usuário atualizada durante toda a distribuição.
            // O intervalo é curto e não depende de deslocamento mínimo.
            manager?.requestLocationUpdates(LocationManager.GPS_PROVIDER, 2500L, 0f, this)
            runCatching { manager?.requestLocationUpdates(LocationManager.NETWORK_PROVIDER, 2500L, 0f, this) }
            // Só reaproveita a última posição conhecida se ela ainda for realmente recente.
            manager?.getProviders(true)?.mapNotNull { provider ->
                runCatching { manager?.getLastKnownLocation(provider) }.getOrNull()
            }?.filter { System.currentTimeMillis() - it.time in 0..15000L }
                ?.maxByOrNull { it.time }?.let { onLocationChanged(it) }
        } catch (_: SecurityException) {
            stopSelf()
        }
        return START_STICKY
    }

    override fun onLocationChanged(location: Location) {
        if (routeId.isBlank() ||
            !location.latitude.isFinite() || !location.longitude.isFinite() ||
            location.latitude !in -90.0..90.0 || location.longitude !in -180.0..180.0 ||
            !location.hasAccuracy() || !location.accuracy.isFinite() || location.accuracy <= 0f ||
            System.currentTimeMillis() - location.time !in 0..15000L) return
        val prefs = getSharedPreferences("rota_facil_data", MODE_PRIVATE)
        // A tolerância começa em 50 m e cresce em degraus de 50 m quando o
        // aparelho só consegue entregar uma posição menos precisa. Nunca
        // falsificamos a precisão: o valor real continua salvo na observação.
        var acceptanceRadius = 50f
        while (location.accuracy > acceptanceRadius) acceptanceRadius += 50f
        val samples = JSONArray(prefs.getString("gps_observations", "[]"))
        val lastIndex = samples.length() - 1
        val last = if (lastIndex >= 0) samples.optJSONObject(lastIndex) else null
        if (last != null && last.optString("routeId") == routeId) {
            val elapsed = location.time - last.optLong("time")
            if (elapsed <= 0L) return
            if (elapsed < 2500L) {
                val previousAccuracy = last.optDouble("accuracy", Double.POSITIVE_INFINITY)
                if (previousAccuracy <= location.accuracy.toDouble()) return
                samples.remove(lastIndex)
            }
        }
        samples.put(JSONObject().put("routeId", routeId).put("lat", location.latitude)
            .put("lon", location.longitude).put("accuracy", location.accuracy)
            .put("acceptanceRadius", acceptanceRadius)
            .put("speed", location.speed).put("bearing", location.bearing)
            .put("provider", location.provider ?: "")
            .put("time", location.time))
        while (samples.length() > 10000) samples.remove(0)
        prefs.edit().putString("gps_observations", samples.toString()).apply()
        sendBroadcast(Intent("br.com.rotafacil.GPS_LOCATION_UPDATED").setPackage(packageName).putExtra("route_id", routeId))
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
