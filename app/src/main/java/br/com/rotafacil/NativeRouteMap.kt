package br.com.rotafacil

import android.content.Context
import android.graphics.Color
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.widget.Toast
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.FrameLayout
import org.json.JSONObject
import org.maplibre.android.MapLibre
import org.maplibre.android.annotations.Marker
import org.maplibre.android.annotations.MarkerOptions
import org.maplibre.android.annotations.IconFactory
import org.maplibre.android.annotations.Polyline
import org.maplibre.android.annotations.PolylineOptions
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.MapView
import java.net.HttpURLConnection
import java.net.URL
import kotlin.concurrent.thread

data class MapStopMarker(
    val key: String,
    val title: String,
    val latitude: Double,
    val longitude: Double
)

/**
 * Mapa nativo do Rota Fácil. O MapView é mantido entre renderizações da Activity,
 * para não reinicializar o motor gráfico a cada atualização dos cartões.
 */
class NativeRouteMap(
    context: Context,
    savedInstanceState: Bundle?,
    private val onMapTap: (Double, Double) -> Unit,
    private val onRequestLocation: () -> Unit
) {
    companion object {
        private const val STYLE_URL = "https://tiles.openfreemap.org/styles/liberty"
    }

    val container = FrameLayout(context)
    private val mapView: MapView
    private val mainHandler = Handler(Looper.getMainLooper())
    private var map: MapLibreMap? = null
    private var vehicleMarker: Marker? = null
    private val vehicleIcon by lazy { createVehicleLocationIcon() }
    private lateinit var streetNameView: android.widget.TextView
    private var lastStreetLookup: LatLng? = null
    private var streetLookupAt = 0L
    @Volatile private var streetLookupRunning = false
    private var destinationMarker: Marker? = null
    private var baseMarker: Marker? = null
    private var basePosition: LatLng? = null
    private var baseTitle: String = "Base"
    private var stopMarkers = mutableMapOf<String, Marker>()
    private var pendingStops: List<MapStopMarker> = emptyList()
    private var routeLine: Polyline? = null
    private val journeyTrackLines = mutableListOf<Polyline>()
    private var pendingJourneyTrack: List<List<LatLng>> = emptyList()
    private var vehiclePosition: LatLng? = null
    private var destinationPosition: LatLng? = null
    private var destinationTitle: String = ""
    private var lastRouteStart: LatLng? = null
    private var captureMode = false
    private var followMode = true
    private var fitNextRoute = false
    @Volatile private var routeRequestSequence = 0

    @Volatile var isReady: Boolean = false
        private set

    init {
        MapLibre.getInstance(context.applicationContext)
        mapView = MapView(context)
        mapView.onCreate(savedInstanceState)
        // O contorno arredondado pertence ao painel dividido inteiro.
        // O mapa ocupa sua coluna sem criar um segundo retângulo interno.
        container.setBackgroundColor(Color.rgb(232, 238, 242))
        container.clipToOutline = false
        container.addView(mapView, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.MATCH_PARENT
        ))
        // Botão manual para recentralizar o mapa na posição GPS do veículo.
        val recenterButton = android.widget.TextView(context).apply {
            text = "◎"
            textSize = 28f
            gravity = Gravity.CENTER
            setTextColor(Color.rgb(25, 118, 255))
            background = android.graphics.drawable.GradientDrawable().apply {
                shape = android.graphics.drawable.GradientDrawable.OVAL
                setColor(Color.WHITE)
                setStroke((1.5f * context.resources.displayMetrics.density).toInt(), Color.rgb(210, 220, 232))
            }
            elevation = 0f
            translationZ = 0f
            contentDescription = "Centralizar minha posição"
            isClickable = true
            isFocusable = true
            setOnClickListener { centerOnVehicle() }
        }
        val recenterSize = (48 * context.resources.displayMetrics.density).toInt()
        container.addView(recenterButton, FrameLayout.LayoutParams(
            recenterSize, recenterSize, Gravity.END or Gravity.BOTTOM
        ).apply {
            rightMargin = (14 * context.resources.displayMetrics.density).toInt()
            bottomMargin = (58 * context.resources.displayMetrics.density).toInt()
        })
        streetNameView = android.widget.TextView(context).apply {
            text = "Aguardando localização"
            textSize = 12f
            maxLines = 1
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            setPadding(12, 7, 12, 7)
            background = android.graphics.drawable.GradientDrawable().apply {
                setColor(Color.argb(220, 20, 31, 46))
                cornerRadius = 24f
            }
        }
        container.addView(streetNameView, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT,
            Gravity.BOTTOM
        ).apply { leftMargin = 10; rightMargin = 10; bottomMargin = 7 })

        mapView.getMapAsync { readyMap ->
            map = readyMap
            readyMap.setStyle(STYLE_URL) {
                readyMap.cameraPosition = org.maplibre.android.camera.CameraPosition.Builder()
                    .target(LatLng(-22.281, -42.531))
                    .zoom(13.0)
                    .build()
                readyMap.addOnMapClickListener { point ->
                    if (captureMode) {
                        captureMode = false
                        onMapTap(point.latitude, point.longitude)
                        true
                    } else false
                }
                readyMap.addOnCameraMoveStartedListener { reason ->
                    if (reason == MapLibreMap.OnCameraMoveStartedListener.REASON_API_GESTURE) {
                        followMode = false
                    }
                }
                isReady = true
                renderStops()
                renderJourneyTrack()
                vehiclePosition?.let { updateVehicle(it.latitude, it.longitude, 0f) }
                renderBaseLocation()
                destinationPosition?.let { showDestination(it.latitude, it.longitude, destinationTitle) }
            }
        }
    }

    fun updateVehicle(latitude: Double, longitude: Double, accuracy: Float, bearing: Float? = null, speed: Float? = null) {
        if (!latitude.isFinite() || !longitude.isFinite() ||
            latitude !in -90.0..90.0 || longitude !in -180.0..180.0) return
        val point = LatLng(latitude, longitude)
        vehiclePosition = point
        if (!isReady) return
        val currentMap = map ?: return
        if (vehicleMarker == null) {
            vehicleMarker = currentMap.addMarker(
                MarkerOptions().position(point).title("Sua posição GPS").icon(vehicleIcon)
            )
        } else {
            vehicleMarker?.position = point
        }
        // O MapLibre não expõe rotação mutável no Marker legado; a câmera acompanha o rumo.
        updateStreetName(point)
        if (followMode && !captureMode) {
            // Modo navegação permanente: veículo centralizado, zoom próximo e
            // mapa orientado pelo rumo real somente quando há movimento confiável.
            val currentBearing = currentMap.cameraPosition.bearing
            val heading = if (speed != null && speed.isFinite() && speed >= 1.5f &&
                bearing != null && bearing.isFinite()) bearing.toDouble() else currentBearing
            val camera = org.maplibre.android.camera.CameraPosition.Builder()
                .target(point)
                .zoom(16.5)
                .bearing(heading)
                .tilt(45.0)
                .build()
            currentMap.animateCamera(CameraUpdateFactory.newCameraPosition(camera))
        }
        val previousStart = lastRouteStart
        if (destinationPosition != null &&
            (previousStart == null || distanceMeters(previousStart, point) >= 100.0)) {
            requestRoute(point, destinationPosition!!)
        }
    }

    private fun createVehicleLocationIcon(): org.maplibre.android.annotations.Icon {
        // Marcador circular azul de localização, com aro branco e sombra suave.
        val size = 96
        val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val center = size / 2f
        val radius = 25f

        val shadow = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.BLACK
            alpha = 90
            setShadowLayer(10f, 0f, 4f, Color.argb(150, 0, 0, 0))
        }
        canvas.drawCircle(center, center + 2f, radius + 5f, shadow)

        val outerRing = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            style = Paint.Style.FILL
        }
        canvas.drawCircle(center, center, radius + 5f, outerRing)

        val blueFill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = android.graphics.RadialGradient(
                center - 7f, center - 8f, radius * 1.8f,
                intArrayOf(Color.rgb(91, 174, 255), Color.rgb(25, 118, 255), Color.rgb(8, 83, 198)),
                floatArrayOf(0f, 0.58f, 1f),
                android.graphics.Shader.TileMode.CLAMP
            )
        }
        canvas.drawCircle(center, center, radius, blueFill)

        val highlight = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(75, 255, 255, 255)
            style = Paint.Style.FILL
        }
        canvas.drawCircle(center - 8f, center - 9f, 7f, highlight)

        return IconFactory.getInstance(container.context).fromBitmap(bitmap)
    }

    fun centerOnVehicle() {
        followMode = true
        if (!isReady) {
            onRequestLocation()
            return
        }
        val point = vehiclePosition
        if (point != null) {
            map?.animateCamera(CameraUpdateFactory.newLatLngZoom(point, 16.0))
        } else {
            onRequestLocation()
        }
    }

    fun setCaptureMode(enabled: Boolean) {
        captureMode = enabled
    }

    fun showDestination(latitude: Double, longitude: Double, title: String) {
        if (!latitude.isFinite() || !longitude.isFinite() ||
            latitude !in -90.0..90.0 || longitude !in -180.0..180.0) return
        val point = LatLng(latitude, longitude)
        destinationPosition = point
        destinationTitle = title
        if (!isReady) return
        val currentMap = map ?: return
        fitNextRoute = true
        followMode = true
        destinationMarker?.let { currentMap.removeMarker(it) }
        destinationMarker = currentMap.addMarker(MarkerOptions().position(point).title(title))
        val start = vehiclePosition
        if (start != null) requestRoute(start, point)
        else currentMap.animateCamera(CameraUpdateFactory.newLatLngZoom(point, 16.0))
    }

    /** Marca a base sem alterar o enquadramento nem a rota em navegação. */
    fun showBaseLocation(latitude: Double, longitude: Double, title: String = "Base") {
        if (!latitude.isFinite() || !longitude.isFinite() ||
            latitude !in -90.0..90.0 || longitude !in -180.0..180.0) return
        basePosition = LatLng(latitude, longitude)
        baseTitle = title.ifBlank { "Base" }
        renderBaseLocation()
    }

    private fun renderBaseLocation() {
        val currentMap = map ?: return
        if (!isReady) return
        val point = basePosition ?: return
        baseMarker?.let { currentMap.removeMarker(it) }
        baseMarker = currentMap.addMarker(
            MarkerOptions().position(point).title(baseTitle).snippet("Ponto de partida e retorno")
        )
    }

    fun setStops(stops: List<MapStopMarker>) {
        pendingStops = stops
        renderStops()
    }

    /**
     * Desenha o caminho efetivamente registrado pelo GPS. Segmentos separados
     * permanecem separados quando houve uma lacuna longa na localização.
     */
    fun setJourneyTrack(segments: List<List<Pair<Double, Double>>>) {
        pendingJourneyTrack = segments.mapNotNull { segment ->
            val points = segment.mapNotNull { (latitude, longitude) ->
                if (latitude.isFinite() && longitude.isFinite() &&
                    latitude in -90.0..90.0 && longitude in -180.0..180.0) {
                    LatLng(latitude, longitude)
                } else null
            }
            points.takeIf { it.size >= 2 }
        }
        renderJourneyTrack()
    }

    private fun renderJourneyTrack() {
        val currentMap = map ?: return
        if (!isReady) return
        journeyTrackLines.forEach { currentMap.removePolyline(it) }
        journeyTrackLines.clear()
        pendingJourneyTrack.forEach { points ->
            journeyTrackLines.add(
                currentMap.addPolyline(
                    PolylineOptions().addAll(points).color(Color.rgb(255, 165, 0)).width(5f)
                )
            )
        }
    }

    private fun renderStops() {
        val currentMap = map ?: return
        if (!isReady) return
        stopMarkers.values.forEach { currentMap.removeMarker(it) }
        stopMarkers.clear()
        pendingStops.forEach { stop ->
            if (stop.latitude.isFinite() && stop.longitude.isFinite() &&
                stop.latitude in -90.0..90.0 && stop.longitude in -180.0..180.0) {
                stopMarkers[stop.key] = currentMap.addMarker(
                    MarkerOptions()
                        .position(LatLng(stop.latitude, stop.longitude))
                        .title(stop.title)
                )
            }
        }
    }

    private fun requestRoute(start: LatLng, end: LatLng) {
        val sequence = ++routeRequestSequence
        val shouldFitCamera = fitNextRoute
        fitNextRoute = false
        lastRouteStart = start
        thread(name = "rota-facil-map-route") {
            val result = runCatching {
                val url = URL(
                    "https://router.project-osrm.org/route/v1/driving/" +
                        "${start.longitude},${start.latitude};${end.longitude},${end.latitude}" +
                        "?overview=full&geometries=geojson&steps=false"
                )
                val connection = (url.openConnection() as HttpURLConnection).apply {
                    connectTimeout = 15000
                    readTimeout = 20000
                    requestMethod = "GET"
                    setRequestProperty("Accept", "application/json")
                    setRequestProperty("User-Agent", "RotaFacilAndroid/1.0 (route planning)")
                }
                try {
                    val status = connection.responseCode
                    val stream = if (status in 200..299) connection.inputStream else connection.errorStream
                    val body = stream?.bufferedReader()?.use { it.readText() }.orEmpty()
                    if (status !in 200..299) {
                        throw IllegalStateException("Servidor de rotas respondeu HTTP $status" +
                            if (body.isNotBlank()) ": ${body.take(180)}" else "")
                    }
                    val json = JSONObject(body)
                    val serviceCode = json.optString("code")
                    if (serviceCode != "Ok") {
                        throw IllegalStateException(
                            json.optString("message").ifBlank { "Serviço de rotas: $serviceCode" }
                        )
                    }
                    val route = json.optJSONArray("routes")?.optJSONObject(0)
                        ?: throw IllegalStateException("O serviço não encontrou um trajeto viário entre esses pontos.")
                    val coordinates = route.optJSONObject("geometry")?.optJSONArray("coordinates")
                        ?: throw IllegalStateException("O serviço retornou um trajeto sem geometria.")
                    val points = buildList {
                        for (index in 0 until coordinates.length()) {
                            val pair = coordinates.optJSONArray(index) ?: continue
                            if (pair.length() >= 2) {
                                val lon = pair.optDouble(0, Double.NaN)
                                val lat = pair.optDouble(1, Double.NaN)
                                if (lat.isFinite() && lon.isFinite() &&
                                    lat in -90.0..90.0 && lon in -180.0..180.0) {
                                    add(LatLng(lat, lon))
                                }
                            }
                        }
                    }
                    if (points.size < 2) throw IllegalStateException("O trajeto retornado está incompleto.")
                    Pair(points, null as String?)
                } finally {
                    connection.disconnect()
                }
            }.getOrElse { Pair(emptyList(), it.message ?: "Falha desconhecida ao consultar o trajeto.") }

            mainHandler.post {
                if (sequence != routeRequestSequence || map == null) return@post
                val currentMap = map ?: return@post
                val points = result.first
                if (points.size >= 2) {
                    val boundsBuilder = org.maplibre.android.geometry.LatLngBounds.Builder()
                    points.forEach { boundsBuilder.include(it) }
                    val bounds = boundsBuilder.build()
                    val newLine = currentMap.addPolyline(
                        PolylineOptions().addAll(points).color(Color.rgb(23, 105, 210)).width(6f)
                    )
                    routeLine?.let { currentMap.removePolyline(it) }
                    routeLine = newLine
                    if (shouldFitCamera) {
                        mapView.post {
                            if (sequence == routeRequestSequence) {
                                currentMap.animateCamera(CameraUpdateFactory.newLatLngBounds(bounds, 56))
                            }
                        }
                    }
                } else if (shouldFitCamera) {
                    Toast.makeText(
                        container.context,
                        "Não foi possível traçar o trajeto: ${result.second}",
                        Toast.LENGTH_LONG
                    ).show()
                }
            }
        }
    }

    private fun updateStreetName(point: LatLng) {
        val previous = lastStreetLookup
        val now = System.currentTimeMillis()
        if (streetLookupRunning || (previous != null && distanceMeters(previous, point) < 45.0 && now - streetLookupAt < 45000L)) return
        streetLookupRunning = true
        lastStreetLookup = point
        streetLookupAt = now
        thread(name = "rota-facil-reverse-geocode") {
            val name = runCatching {
                val url = URL("https://nominatim.openstreetmap.org/reverse?format=jsonv2&lat=" + point.latitude + "&lon=" + point.longitude + "&zoom=18&addressdetails=1")
                val connection = (url.openConnection() as HttpURLConnection).apply { connectTimeout = 5000; readTimeout = 5000; setRequestProperty("User-Agent", "RotaFacilAndroid/1.0") }
                try {
                    val address = JSONObject(connection.inputStream.bufferedReader().use { it.readText() }).optJSONObject("address") ?: JSONObject()
                    address.optString("road").ifBlank { address.optString("pedestrian").ifBlank { address.optString("residential") } }
                } finally { connection.disconnect() }
            }.getOrDefault("")
            mainHandler.post { streetLookupRunning = false; if (name.isNotBlank() && ::streetNameView.isInitialized) streetNameView.text = name }
        }
    }

    private fun distanceMeters(a: LatLng, b: LatLng): Double {
        val result = FloatArray(1)
        android.location.Location.distanceBetween(
            a.latitude, a.longitude, b.latitude, b.longitude, result
        )
        return result[0].toDouble()
    }

    fun onStart() = mapView.onStart()
    fun onResume() = mapView.onResume()
    fun onPause() = mapView.onPause()
    fun onStop() = mapView.onStop()
    fun onLowMemory() = mapView.onLowMemory()
    fun onSaveInstanceState(outState: Bundle) = mapView.onSaveInstanceState(outState)
    fun onDestroy() {
        isReady = false
        mainHandler.removeCallbacksAndMessages(null)
        mapView.onDestroy()
    }
}
