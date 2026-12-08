package br.com.rotafacil

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.view.Gravity
import android.view.View
import android.webkit.WebView
import android.webkit.WebViewClient
import android.webkit.WebChromeClient
import android.webkit.JavascriptInterface
import android.widget.*
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.text.PDFTextStripper
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale
import java.net.HttpURLConnection
import java.net.URL
import java.util.UUID
import java.util.regex.Pattern

data class PdfReadResult(val text: String, val pages: Int, val source: String, val nativeText: String, val ocrText: String, val ocrError: String)

data class Delivery(
    val id: String,
    val code: String,
    val address: String,
    val number: String,
    val cep: String,
    val completed: Boolean = false
)
data class RouteSegment(
    val id: String,
    val route: String,
    val cep: String,
    val street: String,
    val first: Int,
    val last: Int,
    val direction: String,
    val parity: String
)
data class RoutePlan(val id: String, val name: String, val startStreet: String, val startCep: String, val startNumber: String, val endStreet: String, val endCep: String, val endNumber: String)
data class FixedStop(val id: String, val routeId: String, val name: String, val address: String, val number: String, val cep: String, val startTime: String, val endTime: String)
data class VoiceStop(val key: String, val address: String, val deliveries: List<Delivery> = emptyList(), val fixed: FixedStop? = null) {
    val objectCount: Int get() = deliveries.size
}

class MainActivity : Activity() {
    private val navy: Int get() = if (darkTheme) Color.rgb(35, 61, 96) else Color.rgb(8, 43, 75)
    private val blue = Color.rgb(0, 103, 190)
    private val cyan = Color.rgb(255, 184, 0)
    private val ink: Int get() = if (darkTheme) Color.rgb(242, 246, 252) else Color.rgb(32, 43, 56)
    private val muted: Int get() = if (darkTheme) Color.rgb(166, 181, 202) else Color.rgb(104, 119, 135)
    private val darkTheme: Boolean get() = prefs.getBoolean("dark_theme", false)
    private val screenColor: Int get() = if (darkTheme) Color.rgb(8, 12, 22) else Color.rgb(248, 250, 252)
    private val cardColor: Int get() = if (darkTheme) Color.rgb(19, 28, 45) else Color.WHITE
    private val primaryTextColor: Int get() = if (darkTheme) Color.rgb(245, 247, 252) else ink
    private val secondaryTextColor: Int get() = if (darkTheme) Color.rgb(169, 183, 205) else muted
    private fun dialogContext(): android.content.Context = android.view.ContextThemeWrapper(this, if (darkTheme) android.R.style.Theme_Material else android.R.style.Theme_Material_Light)
    private lateinit var root: LinearLayout
    private lateinit var content: LinearLayout
    private var mapWebView: WebView? = null
    private var mapLocationListener: android.location.LocationListener? = null
    private var pendingCoordinateCallback: ((Double, Double) -> Unit)? = null
    private var coordinatePickerDialog: AlertDialog? = null
    private var page = "INÍCIO"
    private val deliveries = mutableListOf<Delivery>()
    private val segments = mutableListOf<RouteSegment>()
    private val routes = mutableListOf<RoutePlan>()
    private val fixedStops = mutableListOf<FixedStop>()
    private val fixedStopConfirmations = mutableListOf<JSONObject>()
    private var selectedRouteId: String? = null
    private var importRouteId: String? = null
    private var importRouteTargetId: String? = null
    private var coordinateImportRouteId: String? = null
    private var appendNextLoad: Boolean = false
    private var startRouteId: String? = null
    private var activeRoute: RoutePlan? = null
    private val prefs by lazy { getSharedPreferences("rota_facil_data", MODE_PRIVATE) }
    private val stopCoordinates = mutableMapOf<String, Pair<Double, Double>>()
    private val stopDistances = mutableMapOf<String, Float>()
    // Distância exibida nos cartões: sempre da posição GPS atual até cada parada.
    private val userStopDistances = mutableMapOf<String, Float>()
    private val stopOrder = mutableMapOf<String, Int>()
    @Volatile private var distanceLookupRunning = false
    private var lastAutoRecalcAt = 0L
    private var lastAutoRecalcLocation: android.location.Location? = null
    private var lastApproachLookupAt = 0L
    private var lastApproachLookupLocation: android.location.Location? = null
    @Volatile private var approachLookupRunning = false
    // Impede que uma falha de cálculo reinicie automaticamente o mesmo cálculo a cada render().
    private var autoRecalcAttemptKey: String? = null
    private val gpsUpdateAction = "br.com.rotafacil.GPS_LOCATION_UPDATED"
    private var gpsReceiverRegistered = false
    private var voiceReceiverRegistered = false
    private var voicePendingConfirmation: List<String>? = null
    private var voicePendingDisambiguation: List<VoiceStop>? = null
    private var voiceTts: android.speech.tts.TextToSpeech? = null
    private val voiceCommandAction = "br.com.rotafacil.VOICE_COMMAND"
    private val voiceCommandReceiver = object : android.content.BroadcastReceiver() {
        override fun onReceive(context: android.content.Context?, intent: Intent?) {
            val requestId = intent?.getStringExtra("request_id").orEmpty()
            val command = intent?.getStringExtra("command").orEmpty()
            val response = handleVoiceCommand(command)
            val normalized = voiceNormalize(command)
            val priority = if (normalized == "chegamos" || normalized.startsWith("navegar") ||
                normalized == "atualizar" || normalized == "atualizar rota" ||
                normalized.startsWith("confirmar ") || normalized == "pular" ||
                normalized == "pular essa" || normalized == "cancelar navegacao" ||
                normalized == "voltar" || normalized == "voltar uma") 1 else 2
            sendBroadcast(Intent(VoiceWakeService.ACTION_RESPONSE).setPackage(packageName)
                .putExtra("request_id", requestId).putExtra("response", response)
                .putExtra("priority", priority).putExtra("ttl_ms", 60000L))
        }
    }
    private val gpsUpdateReceiver = object : android.content.BroadcastReceiver() {
        override fun onReceive(context: android.content.Context?, intent: Intent?) {
            val route = activeRoute ?: return
            val location = currentDeviceLocation() ?: return
            if (prefs.getBoolean("rute_enabled", false)) content.post { refreshApproachDistances() }
            val previous = lastAutoRecalcLocation
            val moved = previous != null && previous.distanceTo(location) >= 150f
            if (moved && System.currentTimeMillis() - lastAutoRecalcAt >= 120000L && !distanceLookupRunning) {
                lastAutoRecalcAt = System.currentTimeMillis()
                lastAutoRecalcLocation = android.location.Location(location)
                content.post { refreshStopDistances() }
            } else if (previous == null) {
                lastAutoRecalcLocation = android.location.Location(location)
                if (userStopDistances.isEmpty() && !distanceLookupRunning) {
                    content.post { refreshStopDistances() }
                }
            }
        }
    }

    override fun onStart() {
        super.onStart()
    }

    override fun onStop() {
        super.onStop()
    }

    override fun onResume() {
        super.onResume()
        val route = activeRoute ?: routes.firstOrNull { it.id == selectedRouteId }
        val location = if (hasLocationPermission()) currentDeviceLocation() else null
        val previous = lastAutoRecalcLocation
        val moved = location != null && previous != null && previous.distanceTo(location) >= 150f
        val retryPending = route != null && prefs.getBoolean("route_recalc_pending_" + route.id, false)
        if (route != null && location != null && (moved || retryPending || userStopDistances.isEmpty()) &&
            System.currentTimeMillis() - lastAutoRecalcAt >= 120000L &&
            !distanceLookupRunning && (stopOrder.isNotEmpty() || retryPending)) {
            lastAutoRecalcAt = System.currentTimeMillis()
            lastAutoRecalcLocation = android.location.Location(location)
            content.post { refreshStopDistances() }
        } else if (location != null && previous == null) {
            lastAutoRecalcLocation = android.location.Location(location)
        }
    }

    private fun saveRoutePlanCache(routeId: String, etaMinutes: Double) {
        val orderJson = JSONObject()
        stopOrder.forEach { (key, value) -> orderJson.put(key, value) }
        val distanceJson = JSONObject()
        stopDistances.forEach { (key, value) -> distanceJson.put(key, value.toDouble()) }
        val savedAt = System.currentTimeMillis()
        val cache = JSONObject().put("order", orderJson).put("distances", distanceJson)
            .put("etaMinutes", etaMinutes).put("savedAt", savedAt)
            .put("etaFinishAt", savedAt + etaMinutes.coerceAtLeast(0.0).toLong() * 60000L)
            .put("etaFormulaVersion", 1)
            .put("distanceMode", 2)
        prefs.edit().putString("route_plan_cache_" + routeId, cache.toString()).apply()
    }

    private fun restoreRoutePlanCache(routeId: String): Boolean {
        val cache = runCatching {
            JSONObject(prefs.getString("route_plan_cache_" + routeId, "{}") ?: "{}")
        }.getOrNull() ?: return false
        val savedAt = cache.optLong("savedAt", 0L)
        if (savedAt <= 0L || System.currentTimeMillis() - savedAt > 7L * 24L * 60L * 60L * 1000L) return false
        stopOrder.clear()
        stopDistances.clear()
        userStopDistances.clear()
        val order = cache.optJSONObject("order") ?: JSONObject()
        val orderKeys = order.keys()
        while (orderKeys.hasNext()) {
            val key = orderKeys.next()
            stopOrder[key] = order.optInt(key)
        }
        if (cache.optInt("distanceMode", 0) == 2) {
            val distances = cache.optJSONObject("distances") ?: JSONObject()
            val distanceKeys = distances.keys()
            while (distanceKeys.hasNext()) {
                val key = distanceKeys.next()
                stopDistances[key] = distances.optDouble(key).toFloat()
            }
        }
        val hasCurrentEtaFormula = cache.optInt("etaFormulaVersion", 0) == 1
        prefs.edit()
            .putInt("route_eta_minutes_" + routeId, if (hasCurrentEtaFormula) cache.optDouble("etaMinutes", 0.0).toInt() else 0)
            .putLong("route_eta_updated_" + routeId, if (hasCurrentEtaFormula) savedAt else 0L)
            .putLong("route_eta_finish_at_" + routeId, if (hasCurrentEtaFormula) cache.optLong("etaFinishAt", savedAt + cache.optDouble("etaMinutes", 0.0).toLong() * 60000L) else 0L)
            .apply()
        return stopOrder.isNotEmpty()
    }

    private fun serviceStatsKey(routeId: String, stopKey: String) = routeId + "::" + stopKey

    private fun startStopService(route: RoutePlan, stopKey: String) {
        prefs.edit().putLong("service_started_" + serviceStatsKey(route.id, stopKey), System.currentTimeMillis()).apply()
        Toast.makeText(this, "Atendimento iniciado. Confirme ao concluir.", Toast.LENGTH_SHORT).show()
    }

    private fun learnedServiceMinutes(routeId: String, stopKey: String, fallback: Double): Double {
        val stats = runCatching { JSONObject(prefs.getString("stop_service_stats", "{}") ?: "{}") }.getOrDefault(JSONObject())
        val record = stats.optJSONObject(serviceStatsKey(routeId, stopKey)) ?: return fallback
        return record.optDouble("averageMinutes", fallback).takeIf { it.isFinite() }?.coerceIn(1.0, 60.0) ?: fallback
    }

    private fun finishStopService(route: RoutePlan, stopKey: String) {
        val key = serviceStatsKey(route.id, stopKey)
        val started = prefs.getLong("service_started_" + key, 0L)
        if (started <= 0L) return
        val seconds = (System.currentTimeMillis() - started) / 1000.0
        prefs.edit().remove("service_started_" + key).apply()
        if (seconds !in 20.0..5400.0) return
        val stats = runCatching { JSONObject(prefs.getString("stop_service_stats", "{}") ?: "{}") }.getOrDefault(JSONObject())
        val old = stats.optJSONObject(key)
        val count = old?.optInt("samples", 0) ?: 0
        val average = old?.optDouble("averageMinutes", seconds / 60.0) ?: (seconds / 60.0)
        val nextAverage = if (count == 0) seconds / 60.0 else ((average * count) + seconds / 60.0) / (count + 1)
        stats.put(key, JSONObject().put("samples", count + 1).put("averageMinutes", nextAverage).put("updatedAt", System.currentTimeMillis()))
        val history = JSONArray(prefs.getString("stop_service_history", "[]"))
        history.put(JSONObject().put("routeId", route.id).put("stopKey", stopKey).put("seconds", seconds).put("time", System.currentTimeMillis()))
        while (history.length() > 3000) history.remove(0)
        prefs.edit().putString("stop_service_stats", stats.toString()).putString("stop_service_history", history.toString()).apply()
    }

    private fun gpsFreshnessLabel(routeId: String?): String {
        if (!hasLocationPermission()) return "GPS sem permissão"
        val samples = JSONArray(prefs.getString("gps_observations", "[]"))
        val latest = (0 until samples.length()).mapNotNull { samples.optJSONObject(it) }
            .filter { routeId.isNullOrBlank() || it.optString("routeId") == routeId }
            .maxByOrNull { it.optLong("time") }
        val location = currentDeviceLocation()
        val timestamp = maxOf(latest?.optLong("time") ?: 0L, location?.time ?: 0L)
        if (timestamp <= 0L) return "Aguardando sinal GPS"
        val ageMinutes = ((System.currentTimeMillis() - timestamp).coerceAtLeast(0L) / 60000L)
        val accuracy = location?.accuracy ?: latest?.optDouble("accuracy", Double.NaN)?.toFloat()
        val accuracyText = if (accuracy != null && accuracy.isFinite()) " • ±${accuracy.toInt()} m" else ""
        val ageText = when {
            ageMinutes < 1 -> "GPS atualizado agora"
            ageMinutes < 60 -> "GPS atualizado há ${ageMinutes} min"
            else -> "GPS desatualizado há ${ageMinutes / 60} h"
        }
        return ageText + accuracyText + if (ageMinutes >= 10) " • sinal antigo" else ""
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (!voiceReceiverRegistered) {
            val voiceFilter = android.content.IntentFilter(voiceCommandAction)
            if (android.os.Build.VERSION.SDK_INT >= 33) {
                registerReceiver(voiceCommandReceiver, voiceFilter, android.content.Context.RECEIVER_NOT_EXPORTED)
            } else {
                @Suppress("DEPRECATION")
                registerReceiver(voiceCommandReceiver, voiceFilter)
            }
            voiceReceiverRegistered = true
        }
        PDFBoxResourceLoader.init(applicationContext)
        loadData()
        handleSharedGoogleMapsIntent(intent)
        render()
        if (!gpsReceiverRegistered) {
            val gpsFilter = android.content.IntentFilter(gpsUpdateAction)
            if (android.os.Build.VERSION.SDK_INT >= 33) {
                registerReceiver(gpsUpdateReceiver, gpsFilter, android.content.Context.RECEIVER_NOT_EXPORTED)
            } else {
                @Suppress("DEPRECATION")
                registerReceiver(gpsUpdateReceiver, gpsFilter)
            }
            gpsReceiverRegistered = true
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleSharedGoogleMapsIntent(intent)
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density + 0.5f).toInt()
    private fun label(value: String, size: Float = 14f, color: Int = primaryTextColor, bold: Boolean = false): TextView =
        TextView(this).apply {
            text = value
            textSize = size
            includeFontPadding = false
            setTextColor(color)
            if (bold) setTypeface(typeface, android.graphics.Typeface.BOLD)
            setPadding(0, dp(4), 0, dp(4))
        }

    private fun button(value: String, action: () -> Unit, primary: Boolean = false): Button =
        Button(this).apply {
            text = value
            isAllCaps = false
            setTextColor(Color.WHITE)
            setBackgroundColor(if (primary) blue else navy)
            setOnClickListener { action() }
        }

    private fun render() {
        window.statusBarColor = if (darkTheme) Color.rgb(8,12,22) else navy
        window.navigationBarColor = if (darkTheme) Color.rgb(8,12,22) else navy
        window.decorView.systemUiVisibility = 0
        root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            // Mantém a área do app entre a barra de status e a navegação do Android.
            // A cor navy preenche também a área segura superior/inferior.
            setBackgroundColor(navy)
            setOnApplyWindowInsetsListener { view, insets ->
                view.setPadding(
                    0,
                    insets.systemWindowInsetTop,
                    0,
                    insets.systemWindowInsetBottom
                )
                insets
            }
        }
        content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), 0, dp(16), dp(14))
        }
        val scroll = ScrollView(this).apply {
            isFillViewport = true
            clipToPadding = true
            setBackgroundColor(screenColor)
            addView(content)
        }
        root.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        setContentView(root)
        homePage()
    }

    private fun currentDeviceLocation(): android.location.Location? {
        if (android.os.Build.VERSION.SDK_INT >= 23 &&
            checkSelfPermission(android.Manifest.permission.ACCESS_FINE_LOCATION) != android.content.pm.PackageManager.PERMISSION_GRANTED &&
            checkSelfPermission(android.Manifest.permission.ACCESS_COARSE_LOCATION) != android.content.pm.PackageManager.PERMISSION_GRANTED) return null
        val manager = getSystemService(LOCATION_SERVICE) as android.location.LocationManager
        return runCatching {
            manager.getProviders(true).mapNotNull { provider ->
                runCatching { manager.getLastKnownLocation(provider) }.getOrNull()
            }.maxByOrNull { it.time }
        }.getOrNull()
    }

    private fun hasLocationPermission(): Boolean {
        if (android.os.Build.VERSION.SDK_INT < 23) return true
        return checkSelfPermission(android.Manifest.permission.ACCESS_FINE_LOCATION) == android.content.pm.PackageManager.PERMISSION_GRANTED ||
            checkSelfPermission(android.Manifest.permission.ACCESS_COARSE_LOCATION) == android.content.pm.PackageManager.PERMISSION_GRANTED
    }

    private fun requestMapLocationPermission() {
        if (!hasLocationPermission()) {
            requestPermissions(arrayOf(android.Manifest.permission.ACCESS_FINE_LOCATION, android.Manifest.permission.ACCESS_COARSE_LOCATION), 732)
            return
        }
        val manager = getSystemService(LOCATION_SERVICE) as android.location.LocationManager
        val enabled = runCatching {
            manager.isProviderEnabled(android.location.LocationManager.GPS_PROVIDER) ||
                manager.isProviderEnabled(android.location.LocationManager.NETWORK_PROVIDER)
        }.getOrDefault(false)
        if (!enabled) {
            AlertDialog.Builder(dialogContext())
                .setTitle("Ativar localização")
                .setMessage("Ative a localização do aparelho para mostrar sua posição no mapa e atualizar as distâncias.")
                .setNegativeButton("Agora não", null)
                .setPositiveButton("Ativar") { _, _ ->
                    runCatching { startActivity(Intent(android.provider.Settings.ACTION_LOCATION_SOURCE_SETTINGS)) }
                }.show()
            return
        }
        centerMapOnCurrentLocation()
    }

    private fun navigateToStop(items: List<Delivery>) {
        val first = items.firstOrNull() ?: return
        navigateToDestination(
            first.address, first.number, first.cep, stopKey(items),
            "Esta parada está sem endereço e ainda não possui coordenadas salvas. Corrija o cadastro antes de navegar."
        )
    }

    private fun navigateToFixedStop(stop: FixedStop) {
        navigateToDestination(
            stop.address, stop.number, stop.cep, "fixed:" + stop.id,
            "Esta parada fixa está sem endereço e ainda não possui coordenadas salvas."
        )
    }

    // As coordenadas aprendidas/confirmadas no banco local sempre prevalecem.
    // O endereço só é usado quando ainda não existe uma posição conhecida.
    private fun navigateToDestination(
        address: String,
        number: String,
        cep: String,
        coordinateKey: String,
        missingMessage: String
    ) {
        val sharedKey = sharedCoordinateKey(address, number, cep)
        val savedPoint = (stopCoordinates[coordinateKey] ?: stopCoordinates[sharedKey])?.takeIf { (lat, lon) ->
            lat.isFinite() && lon.isFinite() && lat in -90.0..90.0 && lon in -180.0..180.0
        }
        if (savedPoint == null && address.isBlank()) {
            Toast.makeText(this, missingMessage, Toast.LENGTH_LONG).show()
            return
        }

        val destination = if (savedPoint != null) {
            "${savedPoint.first},${savedPoint.second}"
        } else {
            listOf(address, number, cep, "Brasil")
                .filter { it.isNotBlank() }.joinToString(", ")
        }
        val navigationUri = Uri.parse("google.navigation:q=" + Uri.encode(destination) + "&mode=d")
        val navigationIntent = Intent(Intent.ACTION_VIEW, navigationUri).apply {
            setPackage("com.google.android.apps.maps")
        }
        try {
            if (navigationIntent.resolveActivity(packageManager) != null) {
                startActivity(navigationIntent)
            } else {
                val mapsUrl = Uri.parse(
                    "https://www.google.com/maps/dir/?api=1&destination=" +
                        Uri.encode(destination) + "&travelmode=driving"
                )
                startActivity(Intent(Intent.ACTION_VIEW, mapsUrl))
            }
            val previousTarget = prefs.getString("active_navigation_stop_key", "").orEmpty()
            prefs.edit().putString("last_navigation_stop_key", previousTarget)
                .putString("active_navigation_stop_key", coordinateKey).apply()
        } catch (_: Exception) {
            Toast.makeText(this, "Não foi possível abrir o Google Maps.", Toast.LENGTH_LONG).show()
        }
    }

    private fun navigateToNextStop() {
        val nextGroup = deliveries.filter { !it.completed }.groupBy {
            deliveryAddressKey(it.address,it.number,it.cep)
        }.values.sortedBy { group -> stopOrder[stopKey(group)] ?: Int.MAX_VALUE }.firstOrNull()

        if (nextGroup == null) {
            Toast.makeText(this, "Não há paradas pendentes para navegar.", Toast.LENGTH_SHORT).show()
            return
        }
        val first = nextGroup.first()
        navigateToDestination(
            first.address, first.number, first.cep, stopKey(nextGroup),
            "Esta parada está sem endereço e ainda não possui coordenadas salvas. Corrija o cadastro antes de navegar."
        )
    }


    private fun loadSavedStopCoordinates() {
        runCatching {
            val saved = JSONObject(prefs.getString("stop_coordinates", "{}") ?: "{}")
            val keys = saved.keys()
            while (keys.hasNext()) {
                val key = keys.next()
                val point = saved.optJSONObject(key) ?: continue
                if (point.has("lat") && point.has("lon")) stopCoordinates[key] = point.optDouble("lat") to point.optDouble("lon")
            }
        }
    }

    private fun persistStopCoordinates() {
        val json = JSONObject()
        stopCoordinates.forEach { (key, point) ->
            if (point.first.isFinite() && point.second.isFinite() && point.first in -90.0..90.0 && point.second in -180.0..180.0)
                json.put(key, JSONObject().put("lat", point.first).put("lon", point.second))
        }
        prefs.edit().putString("stop_coordinates", json.toString()).apply()
    }

    private fun launchGoogleMapsPicker(title: String, initial: Pair<Double, Double>?, coordinateKey: String) {
        val center = initial ?: currentDeviceLocation()?.let { it.latitude to it.longitude } ?: (-22.25 to -42.53)
        prefs.edit().putString("pending_google_coordinate_key", coordinateKey).apply()
        val uri = Uri.parse("geo:${center.first},${center.second}?q=${center.first},${center.second}(${Uri.encode(title)})")
        val intent = Intent(Intent.ACTION_VIEW, uri).setPackage("com.google.android.apps.maps")
        try {
            startActivity(intent)
            Toast.makeText(this, "No Google Maps, mantenha o dedo no local desejado e toque em Compartilhar. Depois escolha Rota Fácil.", Toast.LENGTH_LONG).show()
        } catch (_: Exception) {
            val fallback = Intent(Intent.ACTION_VIEW, uri)
            if (fallback.resolveActivity(packageManager) != null) startActivity(fallback)
            else Toast.makeText(this, "Google Maps não encontrado. Instale ou atualize o aplicativo.", Toast.LENGTH_LONG).show()
        }
    }

    private fun extractCoordinatesFromMapText(raw: String): Pair<Double, Double>? {
        val patterns = listOf(
            Regex("@(-?\\d+(?:\\.\\d+)?),\\s*(-?\\d+(?:\\.\\d+)?)"),
            Regex("!3d(-?\\d+(?:\\.\\d+)?)!4d(-?\\d+(?:\\.\\d+)?)"),
            Regex("(?:q|query|ll|center)=(-?\\d+(?:\\.\\d+)?)[,%20]+(-?\\d+(?:\\.\\d+)?)", RegexOption.IGNORE_CASE),
            Regex("geo:([-?\\d.]+),([-?\\d.]+)", RegexOption.IGNORE_CASE)
        )
        for (pattern in patterns) {
            val match = pattern.find(raw) ?: continue
            val lat = match.groupValues[1].toDoubleOrNull()
            val lon = match.groupValues[2].toDoubleOrNull()
            if (lat != null && lon != null && lat in -90.0..90.0 && lon in -180.0..180.0) return lat to lon
        }
        return null
    }

    private fun handleSharedGoogleMapsIntent(intent: Intent?) {
        if (intent?.action != Intent.ACTION_SEND) return
        val shared = intent.getStringExtra(Intent.EXTRA_TEXT)?.trim().orEmpty()
        if (shared.isBlank()) {
            Toast.makeText(this, "O Google Maps não enviou um link de localização.", Toast.LENGTH_LONG).show()
            return
        }
        val key = prefs.getString("pending_google_coordinate_key", null)
        if (key.isNullOrBlank()) {
            Toast.makeText(this, "Não há ponto aguardando coordenadas. Abra Marcar no mapa primeiro.", Toast.LENGTH_LONG).show()
            return
        }
        val direct = extractCoordinatesFromMapText(shared)
        if (direct != null) {
            saveSharedCoordinates(key, direct.first, direct.second)
            return
        }
        val link = Regex("https?://[^\\s]+").find(shared)?.value?.trimEnd('.', ',', ')', ']')
        if (link == null) {
            Toast.makeText(this, "Não encontrei coordenadas nesse compartilhamento. No Maps, compartilhe o pino selecionado.", Toast.LENGTH_LONG).show()
            return
        }
        Thread {
            val resolved = runCatching {
                val connection = (URL(link).openConnection() as HttpURLConnection).apply {
                    instanceFollowRedirects = true
                    connectTimeout = 10000
                    readTimeout = 10000
                    requestMethod = "GET"
                    setRequestProperty("User-Agent", "Mozilla/5.0 RotaFacil Android")
                }
                try {
                    connection.responseCode
                    extractCoordinatesFromMapText(connection.url.toString())
                } finally { connection.disconnect() }
            }.getOrNull()
            runOnUiThread {
                if (resolved != null) saveSharedCoordinates(key, resolved.first, resolved.second)
                else Toast.makeText(this, "Não consegui extrair as coordenadas desse link. Tente compartilhar novamente o pino do Google Maps.", Toast.LENGTH_LONG).show()
            }
        }.start()
    }

    private fun saveSharedCoordinates(key: String, lat: Double, lon: Double) {
        if (!lat.isFinite() || !lon.isFinite() || lat !in -90.0..90.0 || lon !in -180.0..180.0) {
            Toast.makeText(this, "Coordenadas inválidas.", Toast.LENGTH_LONG).show()
            return
        }
        loadSavedStopCoordinates()
        stopCoordinates[key] = lat to lon
        persistStopCoordinates()
        prefs.edit().remove("pending_google_coordinate_key").apply()
        Toast.makeText(this, "Coordenadas gravadas no ponto selecionado.", Toast.LENGTH_LONG).show()
        render()
    }

    private fun importRouteCoordinates() {
        val intent = Intent(Intent.ACTION_GET_CONTENT).apply {
            type = "*/*"
            putExtra(Intent.EXTRA_MIME_TYPES, arrayOf("text/*", "application/gpx+xml", "application/json", "application/geo+json", "application/vnd.google-earth.kml+xml"))
            addCategory(Intent.CATEGORY_OPENABLE)
        }
        startActivityForResult(Intent.createChooser(intent, "Importar coordenadas (CSV, GPX ou KML)"), 741)
    }

    private fun coordinateKeyForLabel(value: String, route: RoutePlan): String? {
        val normalized = java.text.Normalizer.normalize(value.trim().lowercase(Locale.ROOT), java.text.Normalizer.Form.NFD)
            .replace(Regex("\\p{Mn}+"), "").replace(Regex("[^a-z0-9]+"), " ").trim()
        if (normalized in listOf("inicio", "referencia inicial", "start")) return "route-start:" + route.id
        if (normalized in listOf("final", "referencia final", "destino final", "end")) return "route-end:" + route.id
        if (value.trim() == "route-start:" + route.id || value.trim() == "route-end:" + route.id) return value.trim()
        fixedStops.firstOrNull { it.routeId == route.id &&
            java.text.Normalizer.normalize(it.name.trim().lowercase(Locale.ROOT), java.text.Normalizer.Form.NFD)
                .replace(Regex("\\p{Mn}+"), "").replace(Regex("[^a-z0-9]+"), " ").trim() == normalized
        }?.let { return "fixed:" + it.id }
        return null
    }

    private fun parseCoordinateImport(raw: String, route: RoutePlan): Int {
        val imported = mutableMapOf<String, Pair<Double, Double>>()
        raw.lineSequence().forEach { line ->
            val cells = line.trim().split(';', '\t').takeIf { it.size >= 3 }
                ?: line.trim().split(',').takeIf { it.size >= 3 } ?: return@forEach
            val lat = cells[cells.size - 2].trim().replace(',', '.').toDoubleOrNull()
            val lon = cells.last().trim().replace(',', '.').toDoubleOrNull()
            val key = coordinateKeyForLabel(cells.first().trim().trim('"'), route)
            if (key != null && lat != null && lon != null && lat in -90.0..90.0 && lon in -180.0..180.0) imported[key] = lat to lon
        }
        Regex("(?is)<wpt\\b([^>]*)>(.*?)</wpt>").findAll(raw).forEach { m ->
            val attrs = m.groupValues[1]; val body = m.groupValues[2]
            val lat = Regex("lat=[\\\"']([^\\\"']+)").find(attrs)?.groupValues?.get(1)?.toDoubleOrNull()
            val lon = Regex("lon=[\\\"']([^\\\"']+)").find(attrs)?.groupValues?.get(1)?.toDoubleOrNull()
            val name = Regex("(?is)<name[^>]*>(.*?)</name>").find(body)?.groupValues?.get(1)?.replace(Regex("<[^>]+>"), "")?.trim()
            val key = name?.let { coordinateKeyForLabel(it, route) }
            if (key != null && lat != null && lon != null && lat in -90.0..90.0 && lon in -180.0..180.0) imported[key] = lat to lon
        }
        Regex("(?is)<Placemark[^>]*>(.*?)</Placemark>").findAll(raw).forEach { m ->
            val body = m.groupValues[1]
            val name = Regex("(?is)<name[^>]*>(.*?)</name>").find(body)?.groupValues?.get(1)?.replace(Regex("<[^>]+>"), "")?.trim()
            val pair = Regex("<coordinates>\\s*(-?[0-9.]+),(-?[0-9.]+)").find(body)
            val key = name?.let { coordinateKeyForLabel(it, route) }
            val lon = pair?.groupValues?.get(1)?.toDoubleOrNull()
            val lat = pair?.groupValues?.get(2)?.toDoubleOrNull()
            if (key != null && lat != null && lon != null && lat in -90.0..90.0 && lon in -180.0..180.0) imported[key] = lat to lon
        }
        stopCoordinates.putAll(imported)
        persistStopCoordinates()
        return imported.size
    }

    private fun handleCoordinateImport(uri: Uri?) {
        if (uri == null) return
        val route = routes.firstOrNull { it.id == (coordinateImportRouteId ?: selectedRouteId) } ?: return
        coordinateImportRouteId = null
        val raw = runCatching { contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() } }.getOrNull()
        if (raw.isNullOrBlank()) {
            Toast.makeText(this, "Não consegui ler o arquivo.", Toast.LENGTH_LONG).show()
            return
        }
        val count = parseCoordinateImport(raw, route)
        Toast.makeText(this, if (count > 0) "$count coordenada(s) importada(s)." else
            "Nenhuma coordenada associada. Use Nome;Latitude;Longitude e nomes iguais aos pontos cadastrados.", Toast.LENGTH_LONG).show()
        if (count > 0) refreshStopDistances()
    }

    private fun loadMapEmbed(latitude: Double, longitude: Double, zoom: Int) {
        val mapUrl = "https://www.google.com/maps?q=${latitude},${longitude}&z=${zoom}&output=embed"
        val html = """
            <!doctype html>
            <html>
            <head>
              <meta name="viewport" content="width=device-width, initial-scale=1.0, maximum-scale=1.0">
              <style>html,body{margin:0;padding:0;width:100%;height:100%;overflow:hidden}iframe{display:block;width:100%;height:100%;border:0}</style>
            </head>
            <body>
              <iframe title="Mapa do Rota Fácil" src="$mapUrl" allowfullscreen loading="lazy"></iframe>
            </body>
            </html>
        """.trimIndent()
        mapWebView?.post {
            mapWebView?.loadDataWithBaseURL("https://www.google.com/", html, "text/html", "UTF-8", null)
        }
    }

    private fun loadMapAt(location: android.location.Location) {
        loadMapEmbed(location.latitude, location.longitude, 16)
        Toast.makeText(this, "Mapa centralizado na sua posição.", Toast.LENGTH_SHORT).show()
    }

    private fun centerMapOnCurrentLocation() {
        if (!hasLocationPermission()) {
            requestMapLocationPermission()
            return
        }
        val manager = getSystemService(LOCATION_SERVICE) as android.location.LocationManager
        val loc = currentDeviceLocation()
        if (loc != null) {
            loadMapAt(loc)
            return
        }
        val provider = runCatching {
            when {
                manager.isProviderEnabled(android.location.LocationManager.GPS_PROVIDER) -> android.location.LocationManager.GPS_PROVIDER
                manager.isProviderEnabled(android.location.LocationManager.NETWORK_PROVIDER) -> android.location.LocationManager.NETWORK_PROVIDER
                else -> null
            }
        }.getOrNull()
        if (provider == null) {
            requestMapLocationPermission()
            return
        }
        Toast.makeText(this, "Obtendo sua posição GPS…", Toast.LENGTH_LONG).show()
        runCatching {
            manager.requestSingleUpdate(provider, { fresh -> loadMapAt(fresh) }, mainLooper)
        }.onFailure {
            Toast.makeText(this, "Não foi possível obter a posição. Confira as permissões e o GPS do aparelho.", Toast.LENGTH_LONG).show()
        }
    }

    private fun bottomNavigation(): LinearLayout {
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setBackgroundColor(navy)
            setPadding(dp(5), dp(5), dp(5), dp(4))
        }
        val items = listOf("⊕" to "Mapa", "⌘" to "Rotas", "▤" to "Histórico", "▥" to "Relatórios", "⚙" to "Configurações")
        items.forEachIndexed { index, pair ->
            val active = index == 0
            val cell = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                isClickable = true
                setOnClickListener {
                    when (index) {
                        0 -> { selectedRouteId = selectedRouteId; render() }
                        1 -> routesPageDialog()
                        2 -> showAllStopsDialog(routes.firstOrNull { it.id == selectedRouteId })
                        3 -> showReportsDialog()
                        4 -> showSettingsDialog()
                    }
                }
            }
            cell.addView(label(pair.first, 21f, if (active) cyan else Color.WHITE, true).apply { gravity = Gravity.CENTER })
            cell.addView(label(pair.second, 9f, if (active) cyan else Color.WHITE, true).apply { gravity = Gravity.CENTER })
            bar.addView(cell, LinearLayout.LayoutParams(0, -1, 1f))
            if (index < items.lastIndex) bar.addView(View(this).apply { setBackgroundColor(Color.rgb(93, 125, 151)) },
                LinearLayout.LayoutParams(dp(1), dp(42)).apply { gravity = Gravity.CENTER_VERTICAL })
        }
        return bar
    }

    private fun routesPageDialog() {
        val dialog=android.app.Dialog(dialogContext())
        val outer=LinearLayout(this).apply { orientation=LinearLayout.VERTICAL;setPadding(dp(16),dp(14),dp(16),dp(14));background=rounded(screenColor,18) }
        outer.addView(label("Rotas cadastradas",20f,primaryTextColor,true))
        outer.addView(modernButton("＋  Novo +",{dialog.dismiss();addRoute()},true),LinearLayout.LayoutParams(-1,dp(48)).apply{topMargin=dp(10);bottomMargin=dp(8)})
        val ordered=routes.sortedWith(compareBy<RoutePlan>{it.name.trim().toIntOrNull()?:Int.MAX_VALUE}.thenBy{it.name.trim().lowercase(Locale.ROOT)})
        val list=LinearLayout(this).apply{orientation=LinearLayout.VERTICAL}
        ordered.forEach { route -> list.addView(modernButton("Rota "+route.name+"   ›",{dialog.dismiss();selectedRoutePage(route)}),LinearLayout.LayoutParams(-1,dp(48)).apply{bottomMargin=dp(7)}) }
        if(ordered.isEmpty()) list.addView(label("Nenhuma rota cadastrada.",14f,secondaryTextColor))
        outer.addView(ScrollView(this).apply{isFillViewport=true;addView(list)},LinearLayout.LayoutParams(-1,0,1f))
        outer.addView(modernButton("⇩  Importar roteiro",{dialog.dismiss();importRouteDialog()}),LinearLayout.LayoutParams(-1,dp(44)).apply{topMargin=dp(8)})
        outer.addView(modernButton("Fechar",{dialog.dismiss()}),LinearLayout.LayoutParams(-1,dp(40)).apply{topMargin=dp(6)})
        dialog.setContentView(outer);dialog.show();dialog.window?.setBackgroundDrawableResource(android.R.color.transparent)
        dialog.window?.setLayout((resources.displayMetrics.widthPixels*.90f).toInt(),(resources.displayMetrics.heightPixels*.82f).toInt())
    }

    private fun showReportsDialog() {
        val done = deliveries.count { it.completed }
        val pending = deliveries.size - done
        val routeId = selectedRouteId.orEmpty()
        val confirmations = JSONArray(prefs.getString("delivery_confirmations", "[]"))
        val byDay = (0 until confirmations.length()).mapNotNull { confirmations.optJSONObject(it) }
            .filter { it.optString("routeId") == routeId }
            .groupBy { it.optString("dayKey", "") }
        val historyText = byDay.entries.sortedByDescending { it.key }.take(7).joinToString("\n") { entry ->
            val day = entry.key
            val records = entry.value
            val times = records.map { it.optLong("confirmedAt", 0L) }.filter { it > 0L }
            val elapsed = if (times.size >= 2) (times.max() - times.min()) / 60000L else 0L
            val date = if (day.length == 8) day.substring(6, 8) + "/" + day.substring(4, 6) + "/" + day.substring(0, 4) else day
            date + " • " + records.size + " confirmações" +
                if (elapsed > 0) " • " + (elapsed / 60) + "h " + (elapsed % 60) + "min entre a primeira e a última" else ""
        }
        val stats = runCatching { JSONObject(prefs.getString("stop_service_stats", "{}") ?: "{}") }.getOrDefault(JSONObject())
        val slowStops = mutableListOf<Pair<String, Double>>()
        val keys = stats.keys()
        while (keys.hasNext()) {
            val key = keys.next()
            if (key.startsWith(routeId + "::")) {
                val average = stats.optJSONObject(key)?.optDouble("averageMinutes", 0.0) ?: 0.0
                slowStops.add(key.removePrefix(routeId + "::").replace('|', ' ') to average)
            }
        }
        val slowText = slowStops.sortedByDescending { it.second }.take(3).joinToString("\n") {
            "• " + it.first + ": " + String.format(Locale("pt", "BR"), "%.1f min", it.second)
        }
        val message = "Objetos importados: ${deliveries.size}\nEntregues: $done\nPendentes: $pending" +
            "\n\nÚltimos dias:\n" + historyText.ifBlank { "Sem histórico suficiente." } +
            "\n\nAtendimentos mais demorados (paradas cronometradas):\n" + slowText.ifBlank { "Ainda sem medições." }
        AlertDialog.Builder(dialogContext()).setTitle("Relatório do roteiro")
            .setMessage(message).setPositiveButton("Fechar", null).show()
    }

    private fun showStyledMenu(title: String, options: List<String>, footer: String? = null, onFooter: (() -> Unit)? = null, onSelect: (Int) -> Unit) {
        val dialog = android.app.Dialog(dialogContext())
        val outer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(14), dp(16), dp(14))
            background = rounded(screenColor, 20)
        }
        outer.addView(label(title, 19f, Color.WHITE, true).apply {
            setPadding(dp(16), dp(14), dp(16), dp(14))
            background = rounded(if (darkTheme) Color.rgb(23,35,55) else navy, 14)
        }, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(10) })
        options.forEachIndexed { index, option ->
            val item = modernButton(option + "   ›", {
                dialog.dismiss()
                onSelect(index)
            }, false).apply {
                textSize = 14f
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(16), dp(12), dp(12), dp(12))
                background = rounded(cardColor, 13)
                elevation = dp(1).toFloat()
            }
            outer.addView(item, LinearLayout.LayoutParams(-1, dp(48)).apply { bottomMargin = dp(7) })
        }
        if (footer != null && onFooter != null) {
            outer.addView(modernButton(footer, {
                dialog.dismiss()
                onFooter()
            }, true), LinearLayout.LayoutParams(-1, dp(46)).apply { topMargin = dp(4) })
        }
        outer.addView(modernButton("Fechar", { dialog.dismiss() }, false), LinearLayout.LayoutParams(-1, dp(42)).apply { topMargin = dp(6) })
        dialog.setContentView(outer)
        dialog.window?.setBackgroundDrawableResource(android.R.color.transparent)
        dialog.show()
        dialog.window?.setBackgroundDrawableResource(android.R.color.transparent)
        dialog.window?.setLayout((resources.displayMetrics.widthPixels * 0.90f).toInt(), -2)
    }

    private fun showSettingsDialog() {
        val locationEnabled = prefs.getBoolean("location_enabled", true)
        val ruteEnabled = prefs.getBoolean("rute_enabled", false)
        showStyledMenu("Configurações", listOf(
            "Localização: " + if (locationEnabled) "Ligada" else "Desligada",
            "Rute: " + if (ruteEnabled) "Ativada" else "Desativada",
            "Tema: " + if (darkTheme) "Escuro" else "Claro"
        )) { which ->
            when (which) {
                0 -> if (locationEnabled && !hasLocationPermission()) requestLocationPermissionForSetting() else toggleLocationMode()
                1 -> toggleRute()
                2 -> { prefs.edit().putBoolean("dark_theme", !darkTheme).apply(); render(); showSettingsDialog() }
            }
        }
    }

    private fun toggleRute() {
        val enabled = prefs.getBoolean("rute_enabled", false)
        if (enabled) {
            prefs.edit().putBoolean("rute_enabled", false).remove("voice_route_id").apply()
            stopService(Intent(this, VoiceWakeService::class.java))
            Toast.makeText(this, "Rute desativada.", Toast.LENGTH_SHORT).show()
            showSettingsDialog()
            return
        }
        prefs.edit().putBoolean("rute_enabled", true).apply()
        val routeId = activeRoute?.id ?: selectedRouteId
        if (android.os.Build.VERSION.SDK_INT >= 23 &&
            checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            if (routeId != null) startRouteId = routeId
            requestPermissions(arrayOf(android.Manifest.permission.RECORD_AUDIO), 737)
        } else if (!routeId.isNullOrBlank()) {
            startVoiceWakeService(routeId)
        } else {
            Toast.makeText(this, "Rute ativada. Ela começará a ouvir quando você iniciar uma rota.", Toast.LENGTH_LONG).show()
        }
        showSettingsDialog()
    }

    private fun toggleLocationMode() {
        if(!prefs.getBoolean("location_enabled",true)) { requestLocationPermissionForSetting(); return }
        prefs.edit().putBoolean("location_enabled",false).apply()
        stopGpsLearning()
        Toast.makeText(this,"Localização desligada. Serão usados os dados armazenados.",Toast.LENGTH_LONG).show()
        showSettingsDialog()
    }

    private fun requestLocationPermissionForSetting() {
        if(!hasLocationPermission()) requestPermissions(arrayOf(android.Manifest.permission.ACCESS_FINE_LOCATION,android.Manifest.permission.ACCESS_COARSE_LOCATION),735)
        else { prefs.edit().putBoolean("location_enabled",true).apply(); showSettingsDialog() }
    }

    private fun chooseNewLoad() {
        showStyledMenu("Nova carga", listOf("Carregar PDF", "Colar lista")) { which ->
            if (which == 0) beginPdfImport(append = false) else beginPasteImport(append = false)
        }
    }

    private fun finishCurrentRoute() {
        AlertDialog.Builder(dialogContext()).setTitle("Finalizar rota")
            .setMessage("Apagar a lista atual e liberar uma nova importação? O histórico de entregas e os pontos GPS aprendidos não serão apagados.")
            .setNegativeButton("Cancelar", null).setPositiveButton("Finalizar e limpar") { _, _ ->
                stopService(Intent(this, VoiceWakeService::class.java))
                stopGpsLearning()
                prefs.edit().remove("voice_route_id").apply()
                deliveries.clear(); stopDistances.clear(); userStopDistances.clear(); stopOrder.clear()
                startNewDailyLoad()
                prefs.edit().remove("loaded_route_id").apply()
                saveData(); render()
                Toast.makeText(this, "Rota finalizada. Carregue uma nova lista.", Toast.LENGTH_LONG).show()
            }.show()
    }

    private fun manageFixedStops(routeId: String? = selectedRouteId) {
        showStyledMenu("Pontos Diários", listOf("Adicionar", "Editar", "Excluir")) { action ->
            if (action == 0) {
                editFixedStop(null, routeId)
            } else {
                val current = fixedStops.filter { it.routeId == routeId }.sortedBy { it.startTime }
                if (current.isEmpty()) {
                    Toast.makeText(this, "Não há pontos diários cadastrados.", Toast.LENGTH_SHORT).show()
                    return@showStyledMenu
                }
                val entries = current.map { "${it.startTime}–${it.endTime} • ${it.name}" }.toTypedArray()
                AlertDialog.Builder(dialogContext())
                    .setTitle(if (action == 1) "Editar ponto diário" else "Excluir ponto diário")
                    .setItems(entries) { _, which ->
                        val item = current[which]
                        if (action == 1) {
                            editFixedStop(item)
                        } else {
                            AlertDialog.Builder(dialogContext())
                                .setMessage("Excluir o ponto diário \"${item.name}\"?")
                                .setNegativeButton("Cancelar", null)
                                .setPositiveButton("Excluir") { _, _ ->
                                    fixedStops.removeAll { it.id == item.id }
                                    saveData()
                                    render()
                                }.show()
                        }
                    }
                    .setNegativeButton("Cancelar", null)
                    .show()
            }
        }
    }

    private fun fixedStopDayKey(): String = java.text.SimpleDateFormat("yyyyMMdd", Locale.ROOT).format(java.util.Date())

    // Cada carga diária possui seu próprio ciclo. A confirmação oculta o ponto
    // apenas nesta carga; o cadastro permanente da rota nunca é removido.
    private fun currentDailyLoadId(): String {
        prefs.getString("daily_load_id", null)?.takeIf { it.isNotBlank() }?.let { return it }
        val newId = UUID.randomUUID().toString()
        val history = JSONArray(prefs.getString("fixed_stop_confirmations", "[]"))
        val today = fixedStopDayKey()
        var changed = false
        for (i in 0 until history.length()) {
            val entry = history.optJSONObject(i) ?: continue
            if (entry.optString("dayKey") == today && !entry.has("loadId")) {
                entry.put("loadId", newId)
                changed = true
            }
        }
        prefs.edit()
            .putString("daily_load_id", newId)
            .putString("fixed_stop_confirmations", history.toString())
            .apply()
        return newId
    }

    private fun startNewDailyLoad() {
        currentDailyLoadId()
        prefs.edit().putString("daily_load_id", UUID.randomUUID().toString()).apply()
    }

    private fun isFixedStopConfirmed(stop: FixedStop): Boolean {
        val raw = JSONArray(prefs.getString("fixed_stop_confirmations", "[]"))
        val loadId = currentDailyLoadId()
        return (0 until raw.length()).any { i ->
            val entry = raw.optJSONObject(i)
            entry?.optString("fixedStopId") == stop.id &&
                entry.optString("routeId") == stop.routeId &&
                entry.optString("loadId") == loadId
        }
    }

    private fun confirmFixedStop(stop: FixedStop, route: RoutePlan) {
        val manager = getSystemService(LOCATION_SERVICE) as android.location.LocationManager
        val location = runCatching {
            manager.getProviders(true).mapNotNull { provider ->
                runCatching { manager.getLastKnownLocation(provider) }.getOrNull()
            }.filter { it.accuracy <= 100f }.maxByOrNull { it.time }
        }.getOrNull()
        if (location == null) {
            Toast.makeText(this, "Não foi possível obter uma posição GPS confiável. Aguarde o GPS e tente novamente.", Toast.LENGTH_LONG).show()
            return
        }
        val history = JSONArray(prefs.getString("fixed_stop_confirmations", "[]"))
        val loadId = currentDailyLoadId()
        if (isFixedStopConfirmed(stop)) {
            Toast.makeText(this, "Este ponto diário já foi confirmado hoje.", Toast.LENGTH_SHORT).show()
            return
        }
        history.put(JSONObject()
            .put("fixedStopId", stop.id)
            .put("routeId", route.id)
            .put("routeName", route.name)
            .put("dayKey", fixedStopDayKey())
            .put("loadId", loadId)
            .put("name", stop.name)
            .put("address", stop.address)
            .put("number", stop.number)
            .put("cep", stop.cep)
            .put("latitude", location.latitude)
            .put("longitude", location.longitude)
            .put("accuracy", location.accuracy)
            .put("confirmedAt", System.currentTimeMillis()))
        val key = "fixed:" + stop.id
        finishStopService(route, key)
        stopCoordinates[key] = location.latitude to location.longitude
        val coordinates = JSONObject()
        stopCoordinates.forEach { (k, point) -> coordinates.put(k, JSONObject().put("lat", point.first).put("lon", point.second)) }
        prefs.edit()
            .putString("fixed_stop_confirmations", history.toString())
            .putString("stop_coordinates", coordinates.toString())
            .apply()
        // Toda confirmação atualiza também a posição de referência da rota.
        activeRoute = route
        saveGpsSample(route.id, location)
        showDistribution(route, location)
        content.post { if (!distanceLookupRunning) refreshStopDistances() }
        Toast.makeText(this, "Ponto diário confirmado. GPS atualizado e rota recalculada; ele volta amanhã.", Toast.LENGTH_LONG).show()
    }

    private var pendingNewDailyPointId: String = ""

    private fun editFixedStop(existing: FixedStop?, routeId: String? = selectedRouteId) {
        loadSavedStopCoordinates()
        if (existing == null) pendingNewDailyPointId = UUID.randomUUID().toString()
        val name = EditText(this).apply { hint = "Nome do ponto"; setText(existing?.name ?: "") }
        val address = EditText(this).apply { hint = "Logradouro"; setText(existing?.address ?: "") }
        val number = EditText(this).apply { hint = "Número"; setText(existing?.number ?: "") }
        val cep = EditText(this).apply { hint = "CEP"; setText(existing?.cep ?: ""); inputType = 2 }
        val startTime = EditText(this).apply { hint = "Início da janela (HH:MM)"; setText(existing?.startTime ?: "08:00"); inputType = android.text.InputType.TYPE_CLASS_DATETIME or android.text.InputType.TYPE_DATETIME_VARIATION_TIME }
        val endTime = EditText(this).apply { hint = "Fim da janela (HH:MM)"; setText(existing?.endTime ?: "09:00"); inputType = android.text.InputType.TYPE_CLASS_DATETIME or android.text.InputType.TYPE_DATETIME_VARIATION_TIME }
        val mapButton = modernButton("⌖  Escolher no Google Maps", { launchGoogleMapsPicker("Ponto diário", existing?.let { stopCoordinates["fixed:" + it.id] }, "fixed:" + (existing?.id ?: pendingNewDailyPointId)) }, true)
        val form = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(18), dp(6), dp(18), 0); addView(name); addView(address); addView(number); addView(cep); addView(mapButton); addView(label("JANELA DE CHEGADA", 11f, blue, true)); addView(startTime); addView(endTime) }
        AlertDialog.Builder(dialogContext()).setTitle(if (existing == null) "Novo ponto diário" else "Editar ponto diário").setView(form)
            .setNegativeButton("Cancelar", null).setPositiveButton("Salvar") { _, _ ->
                val start = startTime.text.toString().trim()
                val end = endTime.text.toString().trim()
                if (routeId.isNullOrBlank()) { Toast.makeText(this, "Selecione uma rota para cadastrar o ponto diário.", Toast.LENGTH_LONG).show(); return@setPositiveButton }
                if (name.text.isBlank() || address.text.isBlank() || number.text.isBlank() || (!Regex("^(?:[01][0-9]|2[0-3]):[0-5][0-9]$").matches(start) || !Regex("^(?:[01][0-9]|2[0-3]):[0-5][0-9]$").matches(end) || start >= end)) {
                    Toast.makeText(this, "Informe nome, endereço, número e uma janela válida (início antes do fim).", Toast.LENGTH_LONG).show(); return@setPositiveButton
                }
                val item = FixedStop(existing?.id ?: pendingNewDailyPointId, routeId.orEmpty(), name.text.toString().trim(), address.text.toString().trim(), number.text.toString().trim(), cep.text.toString().trim(), start, end)
                fixedStops.removeAll { it.id == item.id }; fixedStops.add(item); saveData(); render()
            }.show()
    }

    private fun rounded(color: Int, radius: Int = 18): android.graphics.drawable.GradientDrawable =
        android.graphics.drawable.GradientDrawable().apply {
            setColor(color)
            cornerRadius = dp(radius).toFloat()
        }

    private fun sectionTitle(value: String, trailing: String? = null): LinearLayout {
        val line = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        line.addView(label(value, 16f, primaryTextColor, true), LinearLayout.LayoutParams(0, -2, 1f))
        if (trailing != null) line.addView(label(trailing, 11f, muted))
        return line
    }

    private fun modernButton(value: String, action: () -> Unit, primary: Boolean = false): TextView =
        TextView(this).apply {
            text = value
            textSize = 13f
            includeFontPadding = false
            gravity = Gravity.CENTER
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            setTextColor(if (primary) Color.WHITE else if (darkTheme) primaryTextColor else navy)
            setPadding(dp(12), dp(7), dp(12), dp(7))
            background = rounded(if (primary) blue else if (darkTheme) Color.rgb(31, 43, 64) else Color.rgb(232, 239, 246), 14)
            isClickable = true
            isFocusable = true
            setOnClickListener { action() }
        }

    private fun surface(): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(14), dp(14), dp(14), dp(14))
        background = rounded(cardColor, 20)
        elevation = dp(2).toFloat()
    }

    private fun panel(title: String, subtitle: String? = null) {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(12), dp(14), dp(12))
            setBackgroundColor(cardColor)
        }
        box.addView(label(title, 17f, primaryTextColor, true))
        if (subtitle != null) box.addView(label(subtitle, 13f, secondaryTextColor))
        content.addView(box, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(12) })
    }

    private fun normalizedGeoPart(value: String): String =
        java.text.Normalizer.normalize(value.trim().lowercase(Locale.ROOT), java.text.Normalizer.Form.NFD)
            .replace(Regex("\\p{Mn}+"), "")
            .replace(Regex("[^a-z0-9]+"), " ")
            .trim()

    // Chave geográfica global. O CEP é complementar: sua ausência ou variação
    // entre arquivos não pode apagar a memória de um endereço já confirmado.
    private fun sharedCoordinateKey(address: String, number: String, cep: String): String =
        "shared:" + deliveryAddressKey(address, number, cep)

    // Compatibilidade com coordenadas salvas por versões anteriores, cuja chave incluía CEP.
    private fun legacySharedCoordinateKey(address: String, number: String, cep: String): String =
        "shared:" + listOf(normalizedGeoPart(address), normalizedGeoPart(number), normalizedGeoPart(cep)).joinToString("|")

    private fun stopKey(items: List<Delivery>): String {
        val first = items.first()
        return deliveryAddressKey(first.address,first.number,first.cep)
    }

    private fun distanceLabel(meters: Float?): String {
        if (meters == null || !meters.isFinite()) return "Distância pendente"
        return if (meters < 1000f) "${Math.round(meters)} m"
        else String.format(Locale("pt", "BR"), "%.1f km", meters / 1000f)
    }

    // Abrevia o tipo de logradouro e títulos frequentes; o número do imóvel
    // é exibido em um campo separado para nunca ser cortado pelo texto da rua.
    private fun abbreviateStreet(value: String): String {
        var result = value.trim().replace(Regex("\\s+"), " ")
        val prefixes = listOf(
            "Avenida" to "Av.", "Rua" to "R.", "Travessa" to "Tv.",
            "Estrada" to "Est.", "Rodovia" to "Rod.", "Praça" to "Pç.",
            "Alameda" to "Al.", "Largo" to "Lg.", "Viela" to "Vl.",
            "Conjunto" to "Cj.", "Servidão" to "Serv."
        )
        prefixes.forEach { (full, short) ->
            result = result.replace(Regex("(?i)^" + Regex.escape(full) + "\\b"), short)
        }
        val titles = listOf(
            "Professor" to "Prof.", "Professora" to "Profa.", "Doutor" to "Dr.",
            "Doutora" to "Dra.", "Coronel" to "Cel.", "General" to "Gen.",
            "Presidente" to "Pres.", "Comendador" to "Com."
        )
        titles.forEach { (full, short) ->
            result = result.replace(Regex("(?i)\\b" + Regex.escape(full) + "\\b"), short)
        }
        return result
    }

    private fun onDeliveryListLoaded(routeId: String, found: List<Delivery>) {
        // Uma carga nova reabre os pontos diários; "+ Carga" mantém o mesmo ciclo.
        if (!appendNextLoad) {
            startNewDailyLoad()
            // Uma carga nova inicia novamente pela referência inicial cadastrada.
            prefs.edit().remove("route_gps_origin_" + routeId).apply()
        }
        val combined=if(appendNextLoad) deliveries.toList()+found else found
        val unique=linkedMapOf<String,Delivery>()
        combined.forEach { item ->
            val code=item.code.trim().uppercase(Locale.ROOT)
            if(code.isBlank()) return@forEach
            val previous=unique[code]
            if(previous==null) unique[code]=item
            else if(previous.address.isBlank()&&item.address.isNotBlank()) unique[code]=item.copy(id=previous.id,completed=previous.completed||item.completed)
        }
        deliveries.clear();deliveries.addAll(unique.values)
        appendNextLoad=false
        stopDistances.clear();userStopDistances.clear();stopOrder.clear()
        prefs.edit().putString("loaded_route_id",routeId).putString("selected_route_id",routeId).apply()
        saveData()
    }

    private fun refreshStopDistances() {
        if (distanceLookupRunning) {
            Toast.makeText(this, "Já estou recalculando a rota.", Toast.LENGTH_SHORT).show()
            return
        }
        val route = routes.firstOrNull { it.id == selectedRouteId } ?: routes.firstOrNull()
        if (route == null) {
            Toast.makeText(this, "Cadastre ou selecione um roteiro primeiro.", Toast.LENGTH_LONG).show()
            return
        }

        val pendingGroups = deliveries.filter { !it.completed }.groupBy {
            deliveryAddressKey(it.address,it.number,it.cep)
        }
        val pendingFixed = fixedStops.filter { it.routeId == route.id && !isFixedStopConfirmed(it) }
        if (pendingGroups.isEmpty() && pendingFixed.isEmpty()) {
            Toast.makeText(this, "Não há paradas pendentes para calcular.", Toast.LENGTH_SHORT).show()
            return
        }

        // No modo sem localização, não consulta GPS, geocodificador ou serviço externo.
        // Reaproveita a última sequência calculada e armazenada localmente para esta rota.
        if (!prefs.getBoolean("location_enabled", true)) {
            if (restoreRoutePlanCache(route.id)) {
                render()
                Toast.makeText(this, "Modo offline: sequência histórica carregada do banco local.", Toast.LENGTH_LONG).show()
            } else {
                Toast.makeText(this, "Ainda não há ordenamento histórico salvo para esta rota. Ative a localização e calcule uma vez para criar a referência.", Toast.LENGTH_LONG).show()
            }
            return
        }

        // O primeiro cálculo de cada carga usa a referência inicial cadastrada.
        // Depois de uma atualização manual, o GPS passa a ser a origem dos recálculos.
        // A referência final cadastrada permanece como destino do circuito.
        val useGpsAsOrigin = prefs.getBoolean("route_gps_origin_" + route.id, false)
        if (route.startStreet.isBlank() || route.endStreet.isBlank()) {
            Toast.makeText(this, "Cadastre a referência inicial e a referência final do roteiro antes de calcular.", Toast.LENGTH_LONG).show()
            return
        }

        if (pendingGroups.size + pendingFixed.size > 98) {
            Toast.makeText(this, "O serviço de rotas aceita até 98 paradas por cálculo nesta versão. Reduza a lista para continuar.", Toast.LENGTH_LONG).show()
            return
        }

        // Captura a posição atual antes do cálculo. Posição antiga não deve gerar
        // uma distância enganosa; nesse caso os cartões mostrarão "indisponível".
        val userOrigin = if (prefs.getBoolean("location_enabled", true) && hasLocationPermission()) {
            currentDeviceLocation()?.takeIf { location ->
                val age = System.currentTimeMillis() - location.time
                age in 0..(5L * 60L * 1000L) && location.latitude.isFinite() &&
                    location.longitude.isFinite() && location.latitude in -90.0..90.0 &&
                    location.longitude in -180.0..180.0
            }?.let { it.latitude to it.longitude }
        } else null
        if (useGpsAsOrigin && userOrigin == null) {
            Toast.makeText(this, "Aguardando uma posição GPS atual para atualizar a rota. Tente novamente quando o sinal estiver disponível.", Toast.LENGTH_LONG).show()
            return
        }
        userStopDistances.clear()
        distanceLookupRunning = true
        Toast.makeText(this, if (useGpsAsOrigin) "Atualizando rota a partir do GPS..." else "Calculando a rota a partir da referência inicial...", Toast.LENGTH_SHORT).show()
        Thread {
            try {
                val geocoder = android.location.Geocoder(this, Locale("pt", "BR"))
                runCatching { JSONObject(prefs.getString("stop_coordinates", "{}") ?: "{}") }.getOrNull()?.let { saved ->
                    saved.keys().forEach { key ->
                        val point = saved.optJSONObject(key) ?: return@forEach
                        if (point.has("lat") && point.has("lon")) {
                            stopCoordinates[key] = point.optDouble("lat") to point.optDouble("lon")
                        }
                    }
                }

                val confirmations = runCatching {
                    JSONArray(prefs.getString("delivery_confirmations", "[]"))
                }.getOrDefault(JSONArray())

                fun normalizeAddressPart(value: String): String =
                    java.text.Normalizer.normalize(value.trim().lowercase(Locale.ROOT), java.text.Normalizer.Form.NFD)
                        .replace(Regex("\\p{Mn}+"), "")
                        .replace(Regex("[^a-z0-9]+"), " ")
                        .trim()

                fun geocode(key: String, address: String, number: String, cep: String): Pair<Double, Double>? {
                    stopCoordinates[key]?.let { return it }
                    if (address.isBlank()) return null
                    val query = listOf(address, number, cep, "Brasil").filter { it.isNotBlank() }.joinToString(", ")
                    val result = runCatching {
                        @Suppress("DEPRECATION")
                        geocoder.getFromLocationName(query, 1)?.firstOrNull()
                    }.getOrNull() ?: return null
                    val point = result.latitude to result.longitude
                    stopCoordinates[key] = point
                    return point
                }

                // O histórico geográfico é global: aproveita confirmações de todas as rotas.
                // Sequência, horários e hábitos continuam filtrados pela rota em seus próprios módulos.
                val coordinateSamples = mutableMapOf<String, MutableList<GeoCoordinateSample>>()
                for (i in 0 until confirmations.length()) {
                    val record = confirmations.optJSONObject(i) ?: continue
                    val lat = record.optDouble("latitude", Double.NaN)
                    val lon = record.optDouble("longitude", Double.NaN)
                    val accuracy = record.optDouble("accuracy", Double.POSITIVE_INFINITY)
                    val address = record.optString("address")
                    if (address.isBlank() || !lat.isFinite() || !lon.isFinite() ||
                        lat !in -90.0..90.0 || lon !in -180.0..180.0 || accuracy > 50.0) continue
                    val sharedKey = sharedCoordinateKey(address, record.optString("number"), record.optString("cep"))
                    coordinateSamples.getOrPut(sharedKey) { mutableListOf() }
                        .add(GeoCoordinateSample(lat, lon, accuracy))
                }
                coordinateSamples.forEach { (key, samples) ->
                    estimateStoredCoordinate(samples)?.let { stopCoordinates[key] = it }
                }

                pendingGroups.forEach { (key, group) ->
                    val first = group.first()
                    val sharedKey = sharedCoordinateKey(first.address, first.number, first.cep)
                    // Compatibilidade com chaves antigas sem CEP. A chave nova
                    // inclui o CEP quando disponível para reduzir colisões entre
                    // logradouros homônimos em bairros ou municípios diferentes.
                    val oldAddressKey = deliveryAddressKey(first.address, first.number, "")
                    val oldSharedKey = "shared:" + oldAddressKey
                    if (stopCoordinates[key] == null) {
                        (stopCoordinates[oldAddressKey] ?: stopCoordinates[sharedKey] ?:
                            stopCoordinates[legacySharedCoordinateKey(first.address, first.number, first.cep)] ?:
                            stopCoordinates[oldSharedKey])
                            ?.let { stopCoordinates[key] = it }
                    }
                    if (stopCoordinates[key] == null) {
                        val historical = coordinateSamples[sharedKey]?.let { samples ->
                            estimateStoredCoordinate(samples)
                        }
                        if (historical != null) {
                            stopCoordinates[sharedKey] = historical
                            stopCoordinates[key] = historical
                        } else {
                            geocode(key, first.address, first.number, first.cep)?.let { stopCoordinates[sharedKey] = it }
                        }
                    } else {
                        stopCoordinates[sharedKey] = stopCoordinates[key]!!
                    }
                }

                pendingFixed.forEach { fixed ->
                    val key = "fixed:" + fixed.id
                    if (stopCoordinates[key] == null) {
                        val history = runCatching { JSONArray(prefs.getString("fixed_stop_confirmations", "[]")) }.getOrDefault(JSONArray())
                        for (i in history.length() - 1 downTo 0) {
                            val record = history.optJSONObject(i) ?: continue
                            if (record.optString("fixedStopId") != fixed.id || record.optString("routeId") != route.id) continue
                            val lat = record.optDouble("latitude", Double.NaN)
                            val lon = record.optDouble("longitude", Double.NaN)
                            if (lat.isFinite() && lon.isFinite() && lat in -90.0..90.0 && lon in -180.0..180.0) {
                                stopCoordinates[key] = lat to lon
                                break
                            }
                        }
                    }
                    if (stopCoordinates[key] == null) geocode(key, fixed.address, fixed.number, fixed.cep)
                }

                // Pontos diários continuam exigindo posição confiável, pois possuem janela de horário.
                // Entregas sem localização não bloqueiam a rota: serão mantidas no fim da sequência.
                val unresolvedDeliveries = pendingGroups.filter { (key, _) -> stopCoordinates[key] == null }
                val unresolvedFixed = pendingFixed.filter { stopCoordinates["fixed:" + it.id] == null }
                if (unresolvedFixed.isNotEmpty()) {
                    val examples = unresolvedFixed.take(3).map { fixed ->
                        listOf(fixed.address, fixed.number).filter { it.isNotBlank() }.joinToString(", ")
                    }.filter { it.isNotBlank() }
                    val detail = if (examples.isEmpty()) "" else " Exemplos: " + examples.joinToString("; ")
                    throw IllegalStateException(
                        "${unresolvedFixed.size} ponto(s) diário(s) sem coordenadas. " +
                            "Corrija o endereço ou marque a posição no mapa antes de calcular." + detail
                    )
                }
                persistStopCoordinates()

                val endKey = "route-end:" + route.id
                val endPoint = geocode(endKey, route.endStreet, route.endNumber, route.endCep)
                    ?: throw IllegalStateException("Não consegui localizar a referência final cadastrada. Confira o endereço e o CEP.")
                val originPoint = if (useGpsAsOrigin) {
                    userOrigin ?: throw IllegalStateException("A posição GPS atual não está disponível para iniciar este recálculo.")
                } else {
                    geocode("route-start:" + route.id, route.startStreet, route.startNumber, route.startCep)
                        ?: throw IllegalStateException("Não consegui localizar a referência inicial cadastrada. Confira o logradouro, número e CEP.")
                }

                data class RouteNode(val key: String, val point: Pair<Double, Double>, val fixed: FixedStop?)
                val nodes = mutableListOf<RouteNode>()
                pendingGroups.forEach { (key, group) ->
                    val point = stopCoordinates[key]
                    if (point != null) nodes.add(RouteNode(key, point, null))
                }
                pendingFixed.forEach { fixed ->
                    val key = "fixed:" + fixed.id
                    val point = stopCoordinates[key]
                        ?: throw IllegalStateException("Uma parada diária ficou sem coordenadas durante a montagem da rota: ${fixed.address}, ${fixed.number}.")
                    nodes.add(RouteNode(key, point, fixed))
                }
                if (nodes.size + 2 > 100) throw IllegalStateException("Há pontos demais para uma única matriz de trajetos. Divida a lista.")

                // Distância individual para exibição: GPS atual -> cada parada.
                // É uma matriz independente da matriz do otimizador (âncora -> pernas).
                val calculatedUserDistances = mutableMapOf<String, Float>()
                if (userOrigin != null && nodes.isNotEmpty()) {
                    runCatching {
                        val userPoints = mutableListOf<Pair<Double, Double>>()
                        userPoints.add(userOrigin)
                        nodes.forEach { userPoints.add(it.point) }
                        val userPath = userPoints.joinToString(";") { (lat, lon) -> lon.toString() + "," + lat.toString() }
                        val destinations = (1..nodes.size).joinToString(";")
                        val userUrl = URL(
                            "https://router.project-osrm.org/table/v1/driving/" + userPath +
                                "?sources=0&destinations=" + destinations + "&annotations=distance"
                        )
                        val userConnection = (userUrl.openConnection() as HttpURLConnection).apply {
                            requestMethod = "GET"
                            connectTimeout = 12000
                            readTimeout = 20000
                            setRequestProperty("User-Agent", "RotaFacil-Android/1.0")
                        }
                        val userResponse = try {
                            val status = userConnection.responseCode
                            if (status !in 200..299) throw IllegalStateException("Falha ao consultar distâncias desde o GPS.")
                            userConnection.inputStream.bufferedReader().use { it.readText() }
                        } finally {
                            userConnection.disconnect()
                        }
                        val userMatrix = JSONObject(userResponse)
                        if (userMatrix.optString("code") != "Ok") throw IllegalStateException("OSRM não calculou as distâncias desde o GPS.")
                        val userRows = userMatrix.optJSONArray("distances")
                            ?: throw IllegalStateException("OSRM não retornou distâncias desde o GPS.")
                        val userRow = userRows.optJSONArray(0)
                            ?: throw IllegalStateException("OSRM não retornou a origem GPS.")
                        nodes.forEachIndexed { index, node ->
                            val meters = userRow.optDouble(index, Double.NaN)
                            if (meters.isFinite() && meters >= 0.0) calculatedUserDistances[node.key] = meters.toFloat()
                        }
                    }
                }

                val allPoints = mutableListOf<Pair<Double, Double>>()
                allPoints.add(originPoint)
                nodes.forEach { allPoints.add(it.point) }
                allPoints.add(endPoint)
                val coordinatePath = allPoints.joinToString(";") { (lat, lon) -> lon.toString() + "," + lat.toString() }
                val endpoint = URL("https://router.project-osrm.org/table/v1/driving/" + coordinatePath + "?annotations=duration,distance")
                val connection = (endpoint.openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"
                    connectTimeout = 15000
                    readTimeout = 30000
                    setRequestProperty("User-Agent", "RotaFacil-Android/1.0")
                }
                val response = try {
                    val status = connection.responseCode
                    if (status !in 200..299) throw IllegalStateException("O serviço de rotas respondeu com erro (" + status + ").")
                    connection.inputStream.bufferedReader().use { it.readText() }
                } finally {
                    connection.disconnect()
                }
                val matrix = JSONObject(response)
                if (matrix.optString("code") != "Ok") throw IllegalStateException("Não foi possível calcular os trajetos pelas ruas.")
                val durations = matrix.optJSONArray("durations") ?: throw IllegalStateException("O serviço não retornou os tempos de percurso.")
                val distances = matrix.optJSONArray("distances") ?: throw IllegalStateException("O serviço não retornou as distâncias pelas ruas.")

                val now = java.util.Calendar.getInstance()
                val startMinute = now.get(java.util.Calendar.HOUR_OF_DAY) * 60.0 +
                    now.get(java.util.Calendar.MINUTE) + now.get(java.util.Calendar.SECOND) / 60.0

                fun parseClock(value: String, fallback: Int): Int {
                    val parts = value.split(":")
                    if (parts.size != 2) return fallback
                    val hour = parts[0].toIntOrNull() ?: return fallback
                    val minute = parts[1].toIntOrNull() ?: return fallback
                    if (hour !in 0..23 || minute !in 0..59) return fallback
                    return hour * 60 + minute
                }

                // Zonas locais: agrupamento geográfico inicial de 200 m.
                fun directMeters(a: Pair<Double, Double>, b: Pair<Double, Double>): Double {
                    val lat1 = Math.toRadians(a.first)
                    val lat2 = Math.toRadians(b.first)
                    val dLat = lat2 - lat1
                    val dLon = Math.toRadians(b.second - a.second)
                    val h = kotlin.math.sin(dLat / 2) * kotlin.math.sin(dLat / 2) +
                        kotlin.math.cos(lat1) * kotlin.math.cos(lat2) *
                        kotlin.math.sin(dLon / 2) * kotlin.math.sin(dLon / 2)
                    return 6371000.0 * 2.0 * kotlin.math.atan2(kotlin.math.sqrt(h), kotlin.math.sqrt(1.0 - h))
                }
                val regionParent = IntArray(nodes.size) { it }
                fun regionRoot(value: Int): Int {
                    var root = value
                    while (regionParent[root] != root) root = regionParent[root]
                    var current = value
                    while (regionParent[current] != current) {
                        val next = regionParent[current]
                        regionParent[current] = root
                        current = next
                    }
                    return root
                }
                for (i in nodes.indices) for (j in i + 1 until nodes.size) {
                    if (directMeters(nodes[i].point, nodes[j].point) <= 200.0) {
                        val a = regionRoot(i)
                        val b = regionRoot(j)
                        if (a != b) regionParent[b] = a
                    }
                }

                // Cada ponto diário também ancora uma micro-região operacional.
                // Uma entrega pertence ao ponto diário mais próximo quando o trajeto
                // viário entre eles respeita simultaneamente 1 km e 8 minutos.
                // A matriz é dirigida; testa os dois sentidos para não excluir ruas
                // de mão única que dão acesso pelo lado oposto.
                val dailyAnchorForDelivery = IntArray(nodes.size) { -1 }
                nodes.indices.filter { nodes[it].fixed != null }.forEach { anchorIndex ->
                    val anchorMatrixIndex = anchorIndex + 1
                    nodes.indices.filter { nodes[it].fixed == null }.forEach { deliveryIndex ->
                        val forwardRow = durations.optJSONArray(deliveryIndex + 1)
                        val forwardDistanceRow = distances.optJSONArray(deliveryIndex + 1)
                        val reverseRow = durations.optJSONArray(anchorMatrixIndex)
                        val reverseDistanceRow = distances.optJSONArray(anchorMatrixIndex)
                        val options = listOf(
                            (forwardRow?.optDouble(anchorMatrixIndex, Double.NaN) ?: Double.NaN) to
                                (forwardDistanceRow?.optDouble(anchorMatrixIndex, Double.NaN) ?: Double.NaN),
                            (reverseRow?.optDouble(deliveryIndex + 1, Double.NaN) ?: Double.NaN) to
                                (reverseDistanceRow?.optDouble(deliveryIndex + 1, Double.NaN) ?: Double.NaN)
                        )
                        val qualifying = options.filter { (seconds, meters) ->
                            seconds.isFinite() && meters.isFinite() &&
                                seconds <= 8.0 * 60.0 && meters <= 1000.0
                        }.minByOrNull { it.first }
                        if (qualifying != null) {
                            val previousAnchor = dailyAnchorForDelivery[deliveryIndex]
                            val previousSeconds = if (previousAnchor >= 0) {
                                val row = durations.optJSONArray(deliveryIndex + 1)
                                minOf(
                                    row?.optDouble(previousAnchor + 1, Double.POSITIVE_INFINITY) ?: Double.POSITIVE_INFINITY,
                                    durations.optJSONArray(previousAnchor + 1)?.optDouble(deliveryIndex + 1, Double.POSITIVE_INFINITY)
                                        ?: Double.POSITIVE_INFINITY
                                )
                            } else Double.POSITIVE_INFINITY
                            if (qualifying.first < previousSeconds) {
                                dailyAnchorForDelivery[deliveryIndex] = anchorIndex
                            }
                        }
                    }
                }
                dailyAnchorForDelivery.forEachIndexed { deliveryIndex, anchorIndex ->
                    if (anchorIndex >= 0) {
                        val deliveryRoot = regionRoot(deliveryIndex)
                        val anchorRoot = regionRoot(anchorIndex)
                        if (deliveryRoot != anchorRoot) regionParent[deliveryRoot] = anchorRoot
                    }
                }
                val regionOf = IntArray(nodes.size) { regionRoot(it) }
                val initialRegion = nodes.indices.minByOrNull { directMeters(originPoint, nodes[it].point) }
                    ?.let { regionOf[it] }

                data class RouteScore(
                    val cost: Double, val elapsed: Double, val travel: Double,
                    val waiting: Double, val late: Double, val lateStops: Int
                )
                fun evaluate(order: List<Int>): RouteScore {
                    var clock = startMinute
                    var elapsed = 0.0
                    var travel = 0.0
                    var waiting = 0.0
                    var late = 0.0
                    var lateStops = 0
                    var current = 0
                    order.forEach { nodeIndex ->
                        val target = nodeIndex + 1
                        val row = durations.optJSONArray(current) ?: return RouteScore(Double.POSITIVE_INFINITY, elapsed, travel, waiting, late, lateStops)
                        val seconds = row.optDouble(target, Double.NaN)
                        if (!seconds.isFinite()) return RouteScore(Double.POSITIVE_INFINITY, elapsed, travel, waiting, late, lateStops)
                        val minutes = seconds / 60.0
                        travel += minutes
                        elapsed += minutes
                        clock += minutes
                        val fixed = nodes[nodeIndex].fixed
                        if (fixed != null) {
                            val windowStart = parseClock(fixed.startTime, 0).toDouble()
                            val windowEnd = parseClock(fixed.endTime, 1439).toDouble()
                            val windowResult = evaluateArrivalWindow(clock, windowStart, windowEnd)
                            waiting += windowResult.waitingMinutes
                            elapsed += windowResult.waitingMinutes
                            clock = windowResult.effectiveArrivalMinute
                            if (windowResult.latenessMinutes > 0.0) {
                                lateStops++
                                late += windowResult.latenessMinutes
                            }
                            val serviceMinutes = learnedServiceMinutes(route.id, nodes[nodeIndex].key, 10.0)
                            elapsed += serviceMinutes
                            clock += serviceMinutes
                        } else {
                            val serviceMinutes = learnedServiceMinutes(route.id, nodes[nodeIndex].key, 5.0)
                            elapsed += serviceMinutes
                            clock += serviceMinutes
                        }
                        current = target
                    }
                    val finalRow = durations.optJSONArray(current) ?: return RouteScore(Double.POSITIVE_INFINITY, elapsed, travel, waiting, late, lateStops)
                    val finalSeconds = finalRow.optDouble(nodes.size + 1, Double.NaN)
                    if (!finalSeconds.isFinite()) return RouteScore(Double.POSITIVE_INFINITY, elapsed, travel, waiting, late, lateStops)
                    val finalMinutes = finalSeconds / 60.0
                    travel += finalMinutes
                    elapsed += finalMinutes
                    // A janela é um intervalo permitido: chegar em qualquer minuto entre
            // início e fim é pontual. Penaliza fortemente apenas ultrapassar o limite;
            // o atendimento continua somado ao tempo total da rota.
                    // Maximiza primeiro compromissos dentro da janela; depois reduz atraso.
                    val cost = routeObjectiveCost(lateStops, late, elapsed)
                    return RouteScore(cost, elapsed, travel, waiting, late, lateStops)
                }

                // Estima o custo de concluir a zona atual antes de sair dela.
                fun estimateRegion(startMatrixIndex: Int, regionNodes: List<Int>): Triple<Double, Double, Int> {
                    val left = regionNodes.toMutableSet()
                    var current = startMatrixIndex
                    var minutes = 0.0
                    var meters = 0.0
                    while (left.isNotEmpty()) {
                        val row = durations.optJSONArray(current) ?: break
                        val next = left.minByOrNull { row.optDouble(it + 1, Double.POSITIVE_INFINITY) } ?: break
                        val seconds = row.optDouble(next + 1, Double.NaN)
                        val distanceRow = distances.optJSONArray(current)
                        val distance = distanceRow?.optDouble(next + 1, Double.NaN) ?: Double.NaN
                        if (!seconds.isFinite() || !distance.isFinite()) break
                        minutes += seconds / 60.0
                        meters += distance
                        minutes += learnedServiceMinutes(route.id, nodes[next].key, if (nodes[next].fixed != null) 10.0 else 5.0)
                        current = next + 1
                        left.remove(next)
                    }
                    return Triple(minutes, meters, current)
                }

                // Incorpora a regra de conclusão regional também nas melhorias 2-opt,
                // para que a otimização global não desfaça o agrupamento inicial.
                fun evaluateWithRegions(order: List<Int>): RouteScore {
                    val base = evaluate(order)
                    if (!base.cost.isFinite()) return base
                    var penalty = 0.0
                    var currentMatrix = 0
                    val completedRegions = mutableSetOf<Int>()
                    order.forEachIndexed { position, candidate ->
                        val candidateRegion = regionOf[candidate]
                        val currentRegion = if (position == 0) initialRegion else regionOf[order[position - 1]]
                        if (currentRegion != null && candidateRegion != currentRegion) {
                            completedRegions.add(currentRegion)
                            // Evita sair de uma zona e voltar a ela mais adiante:
                            // esse padrão costuma representar cruzamento e retrabalho.
                            // Compromissos com janela continuam prevalecendo, pois a
                            // penalidade é pequena diante do custo de qualquer atraso.
                            if (candidateRegion in completedRegions) penalty += 30.0
                        }
                        if (currentRegion != null && candidateRegion != currentRegion &&
                            nodes[candidate].fixed == null) {
                            // Só calcula o custo de concluir a zona quando a sequência
                            // realmente tenta sair dela. Evita filtrar o restante da rota
                            // em todas as paradas durante as milhares de avaliações locais.
                            val remainingRegion = order.subList(position, order.size)
                                .filter { regionOf[it] == currentRegion }
                            if (remainingRegion.isNotEmpty()) {
                            val finish = estimateRegion(currentMatrix, remainingRegion)
                            val finishRow = durations.optJSONArray(finish.third)
                            val finishSeconds = finishRow?.optDouble(candidate + 1, Double.NaN) ?: Double.NaN
                            val finishDistanceRow = distances.optJSONArray(finish.third)
                            val finishMeters = finishDistanceRow?.optDouble(candidate + 1, Double.NaN) ?: Double.NaN
                            val directRow = durations.optJSONArray(currentMatrix)
                            val directSeconds = directRow?.optDouble(candidate + 1, Double.NaN) ?: Double.NaN
                            val directDistanceRow = distances.optJSONArray(currentMatrix)
                            val directMeters = directDistanceRow?.optDouble(candidate + 1, Double.NaN) ?: Double.NaN
                            val afterCandidate = estimateRegion(candidate + 1, remainingRegion)
                            if (finishSeconds.isFinite() && finishMeters.isFinite() &&
                                directSeconds.isFinite() && directMeters.isFinite()) {
                                val extraMinutes = finish.first + finishSeconds / 60.0 -
                                    (directSeconds / 60.0 + afterCandidate.first)
                                val extraMeters = finish.second + finishMeters -
                                    (directMeters + afterCandidate.second)
                                if (extraMinutes <= 20.0 && extraMeters <= 3000.0) penalty += 30.0
                            }
                            }
                        }
                        currentMatrix = candidate + 1
                    }
                    return base.copy(cost = base.cost + penalty)
                }

                data class RoadPattern(val repeated: Int, val prematureAnchorPassages: Int)

                // Detecta repetição de ruas e passagem antecipada pelo corredor final
                // de acesso a uma âncora com horário programado.
                fun analyzeRoadPattern(candidateOrder: List<Int>): RoadPattern {
                    val points = mutableListOf<Pair<Double, Double>>()
                    points.add(originPoint)
                    candidateOrder.forEach { points.add(nodes[it].point) }
                    points.add(endPoint)
                    val path = points.joinToString(";") { (lat, lon) -> lon.toString() + "," + lat.toString() }
                    val url = URL("https://router.project-osrm.org/route/v1/driving/" + path + "?overview=false&steps=true&geometries=geojson")
                    val connection = (url.openConnection() as HttpURLConnection).apply {
                        requestMethod = "GET"
                        connectTimeout = 10000
                        readTimeout = 20000
                        setRequestProperty("User-Agent", "RotaFacil-Android/1.0")
                    }
                    val response = try {
                        if (connection.responseCode !in 200..299) return RoadPattern(0, 0)
                        connection.inputStream.bufferedReader().use { it.readText() }
                    } finally { connection.disconnect() }
                    val routeArray = JSONObject(response).optJSONArray("routes") ?: return RoadPattern(0, 0)
                    val legs = routeArray.optJSONObject(0)?.optJSONArray("legs") ?: return RoadPattern(0, 0)
                    val seen = mutableSetOf<String>()
                    val legSegments = mutableListOf<List<String>>()
                    var repeated = 0
                    for (legIndex in 0 until legs.length()) {
                        val segmentsForLeg = mutableListOf<String>()
                        val steps = legs.optJSONObject(legIndex)?.optJSONArray("steps")
                        if (steps == null) {
                            legSegments.add(emptyList())
                            continue
                        }
                        for (stepIndex in 0 until steps.length()) {
                            val coordinates = steps.optJSONObject(stepIndex)?.optJSONObject("geometry")?.optJSONArray("coordinates") ?: continue
                            var previous: String? = null
                            for (pointIndex in 0 until coordinates.length()) {
                                val pair = coordinates.optJSONArray(pointIndex) ?: continue
                                if (pair.length() < 2) continue
                                val lon = pair.optDouble(0, Double.NaN)
                                val lat = pair.optDouble(1, Double.NaN)
                                if (!lat.isFinite() || !lon.isFinite()) continue
                                val current = String.format(Locale.US, "%.4f,%.4f", lon, lat)
                                if (previous != null && previous != current) {
                                    val segment = if (previous < current) previous + "|" + current else current + "|" + previous
                                    segmentsForLeg.add(segment)
                                    if (!seen.add(segment)) repeated++
                                }
                                previous = current
                            }
                        }
                        legSegments.add(segmentsForLeg)
                    }
                    var premature = 0
                    candidateOrder.forEachIndexed { position, nodeIndex ->
                        if (nodes[nodeIndex].fixed != null) {
                            val anchorSegments = legSegments.getOrNull(position)?.toSet() ?: emptySet()
                            if (anchorSegments.isNotEmpty()) {
                                for (previousLeg in 0 until position) {
                                    premature += legSegments.getOrNull(previousLeg)?.count { it in anchorSegments } ?: 0
                                }
                            }
                        }
                    }
                    return RoadPattern(repeated, premature)
                }

                // Começa pelo deslocamento viário mais vantajoso, mas penaliza chegar
                // cedo demais a um compromisso quando há entregas disponíveis no caminho.
                val remaining = nodes.indices.toMutableSet()
                val order = mutableListOf<Int>()
                var currentIndex = 0
                var clockEstimate = startMinute
                while (remaining.isNotEmpty()) {
                    val row = durations.optJSONArray(currentIndex) ?: break
                    val activeRegion = if (currentIndex == 0) initialRegion else regionOf.getOrNull(currentIndex - 1)
                    val activeRegionRemaining = if (activeRegion == null) emptyList() else remaining.filter { regionOf[it] == activeRegion }
                    val regionCompletion = if (activeRegionRemaining.isNotEmpty()) estimateRegion(currentIndex, activeRegionRemaining) else null
                    val candidateScores = remaining.mapNotNull { idx ->
                        val seconds = row.optDouble(idx + 1, Double.NaN)
                        if (!seconds.isFinite()) return@mapNotNull null
                        val travelMinutes = seconds / 60.0
                        val fixed = nodes[idx].fixed
                        var score = travelMinutes
                        if (fixed != null) {
                            val start = parseClock(fixed.startTime, 0).toDouble()
                            val end = parseClock(fixed.endTime, 1439).toDouble()
                            score += (start - (clockEstimate + travelMinutes)).coerceAtLeast(0.0) * 0.75
                            score += (clockEstimate + travelMinutes - end).coerceAtLeast(0.0) * 100000.0

                            // Se ainda há entregas da micro-região deste compromisso,
                            // atende-as antes do ponto diário quando isso não fizer
                            // ultrapassar o fim da janela de horário.
                            val nearbyDeliveries = remaining.filter { dailyAnchorForDelivery[it] == idx }
                            if (nearbyDeliveries.isNotEmpty()) {
                                val localPlan = estimateRegion(currentIndex, nearbyDeliveries)
                                val afterLocalRow = durations.optJSONArray(localPlan.third)
                                val afterLocalSeconds = afterLocalRow?.optDouble(idx + 1, Double.NaN) ?: Double.NaN
                                val estimatedAnchorArrival = clockEstimate + localPlan.first +
                                    if (afterLocalSeconds.isFinite()) afterLocalSeconds / 60.0 else Double.POSITIVE_INFINITY
                                if (estimatedAnchorArrival <= end) score += 5000.0
                            }
                        } else {
                            // Aproxima as entregas do corredor ao horário do ponto diário.
                            // A prioridade só atua quando a chegada estimada ao compromisso
                            // fica na faixa de uma hora antes até o fim da janela.
                            val anchorIndex = dailyAnchorForDelivery[idx]
                            if (anchorIndex >= 0) {
                                val toAnchorRow = durations.optJSONArray(idx + 1)
                                val toAnchorSeconds = toAnchorRow?.optDouble(anchorIndex + 1, Double.NaN) ?: Double.NaN
                                val anchor = nodes[anchorIndex].fixed
                                if (anchor != null && toAnchorSeconds.isFinite()) {
                                    val estimatedAnchorArrival = clockEstimate + travelMinutes + toAnchorSeconds / 60.0
                                    val windowStart = parseClock(anchor.startTime, 0).toDouble()
                                    val windowEnd = parseClock(anchor.endTime, 1439).toDouble()
                                    if (estimatedAnchorArrival in (windowStart - 60.0)..windowEnd) score -= 20.0
                                }
                            }
                        }

                        // Termina a zona atual se o custo adicional estimado ficar dentro
                        // dos dois limites: 20 minutos E 3 km. Âncoras urgentes prevalecem.
                        if (activeRegion != null && regionOf[idx] != activeRegion &&
                            activeRegionRemaining.isNotEmpty() && regionCompletion != null) {
                            val finishRow = durations.optJSONArray(regionCompletion.third)
                            val finishSeconds = finishRow?.optDouble(idx + 1, Double.NaN) ?: Double.NaN
                            val finishDistanceRow = distances.optJSONArray(regionCompletion.third)
                            val finishMeters = finishDistanceRow?.optDouble(idx + 1, Double.NaN) ?: Double.NaN
                            val currentDistanceRow = distances.optJSONArray(currentIndex)
                            val directMeters = currentDistanceRow?.optDouble(idx + 1, Double.NaN) ?: Double.NaN
                            val afterCandidate = estimateRegion(idx + 1, activeRegionRemaining)
                            val finishMinutes = regionCompletion.first + (if (finishSeconds.isFinite()) finishSeconds / 60.0 else Double.POSITIVE_INFINITY)
                            val leaveMinutes = travelMinutes + afterCandidate.first
                            val finishDistance = regionCompletion.second + finishMeters
                            val leaveDistance = directMeters + afterCandidate.second
                            val extraMinutes = finishMinutes - leaveMinutes
                            val extraMeters = finishDistance - leaveDistance
                            val anchorWouldBeLate = fixed != null &&
                                clockEstimate + finishMinutes > parseClock(fixed.endTime, 1439).toDouble()
                            if (!anchorWouldBeLate && finishSeconds.isFinite() && finishMeters.isFinite() &&
                                directMeters.isFinite() && extraMinutes <= 20.0 && extraMeters <= 3000.0) {
                                score += 30.0
                            }
                        }
                        idx to score
                    }
                    val next = candidateScores.minByOrNull { it.second }?.first ?: break
                    val travelMinutes = row.optDouble(next + 1, 0.0) / 60.0
                    clockEstimate += travelMinutes
                    val fixed = nodes[next].fixed
                    if (fixed != null) {
                        clockEstimate = maxOf(clockEstimate, parseClock(fixed.startTime, 0).toDouble()) + learnedServiceMinutes(route.id, nodes[next].key, 10.0)
                    } else clockEstimate += learnedServiceMinutes(route.id, nodes[next].key, 5.0)
                    order.add(next)
                    remaining.remove(next)
                    currentIndex = next + 1
                }
                remaining.forEach { order.add(it) }

                // Busca melhorias por troca de trechos (2-opt). A matriz é dirigida:
                // cada sentido é avaliado novamente, respeitando ruas de mão única.
                var bestScore = evaluateWithRegions(order)
                var improved = true
                var passes = 0
                while (improved && passes < 10 && order.size >= 3) {
                    improved = false
                    passes++
                    var bestOrder: List<Int>? = null
                    var candidateBest = bestScore
                    for (i in 0 until order.size - 1) {
                        for (j in i + 1 until order.size) {
                            val candidate = order.toMutableList()
                            candidate.subList(i, j + 1).reverse()
                            val score = evaluateWithRegions(candidate)
                            if (score.cost + 0.01 < candidateBest.cost) {
                                candidateBest = score
                                bestOrder = candidate
                            }
                        }
                    }
                    if (bestOrder != null) {
                        order.clear()
                        order.addAll(bestOrder)
                        bestScore = candidateBest
                        improved = true
                    }
                }
                // Or-opt: além de inverter trechos (2-opt), reposiciona blocos curtos
                // de 1 a 3 paradas sem inverter sua ordem interna. Isso corrige situações
                // em que uma sequência local está boa, mas o bloco inteiro está no lugar errado.
                // A matriz é dirigida e cada candidato respeita horários e conclusão regional.
                var orOptPass = 0
                var orOptImproved = true
                while (orOptImproved && orOptPass < 6 && order.size >= 3) {
                    orOptImproved = false
                    orOptPass++
                    var bestOrOptOrder: List<Int>? = null
                    var bestOrOptScore = bestScore
                    for (blockLength in 1..minOf(3, order.size - 1)) {
                        for (blockStart in 0..(order.size - blockLength)) {
                            val block = order.subList(blockStart, blockStart + blockLength).toList()
                            val remainder = order.toMutableList().apply {
                                subList(blockStart, blockStart + blockLength).clear()
                            }
                            for (insertAt in 0..remainder.size) {
                                if (insertAt == blockStart) continue
                                val candidate = remainder.toMutableList().apply { addAll(insertAt, block) }
                                val score = evaluateWithRegions(candidate)
                                if (score.cost + 0.01 < bestOrOptScore.cost) {
                                    bestOrOptScore = score
                                    bestOrOptOrder = candidate
                                }
                            }
                        }
                    }
                    if (bestOrOptOrder != null) {
                        order.clear()
                        order.addAll(bestOrOptOrder)
                        bestScore = bestOrOptScore
                        orOptImproved = true
                    }
                }

                // Regra antirretorno: se o traçado viário final reutiliza ruas já
                // percorridas, testa alternativas 2-opt e penaliza cada segmento repetido.
                var roadPattern = runCatching { analyzeRoadPattern(order) }.getOrDefault(RoadPattern(0, 0))
                if ((roadPattern.repeated > 0 || roadPattern.prematureAnchorPassages > 0) && order.size >= 3) {
                    var bestAdjustedCost = evaluateWithRegions(order).cost +
                        routeRoadReusePenalty(roadPattern.repeated, roadPattern.prematureAnchorPassages)
                    val alternatives = mutableListOf<Pair<List<Int>, Double>>()
                    for (i in 0 until order.size - 1) for (j in i + 1 until order.size) {
                        val candidate = order.toMutableList()
                        candidate.subList(i, j + 1).reverse()
                        alternatives.add(candidate to evaluateWithRegions(candidate).cost)
                    }
                    for ((candidate, matrixCost) in alternatives.sortedBy { it.second }.take(16)) {
                        val pattern = runCatching { analyzeRoadPattern(candidate) }
                            .getOrDefault(RoadPattern(Int.MAX_VALUE / 4, Int.MAX_VALUE / 4))
                        val adjustedCost = matrixCost +
                            routeRoadReusePenalty(pattern.repeated, pattern.prematureAnchorPassages)
                        if (adjustedCost + 0.01 < bestAdjustedCost) {
                            order.clear()
                            order.addAll(candidate)
                            bestAdjustedCost = adjustedCost
                            roadPattern = pattern
                        }
                    }
                }
                bestScore = evaluate(order)

                stopDistances.clear()
                userStopDistances.clear()
                userStopDistances.putAll(calculatedUserDistances)
                stopOrder.clear()
                var matrixCurrent = 0
                order.forEachIndexed { sequence, nodeIndex ->
                    val target = nodeIndex + 1
                    // Distância do próximo trecho: origem para a primeira parada e,
                    // depois, da parada anterior para a parada atual.
                    val row = distances.optJSONArray(matrixCurrent)
                    val meters = row?.optDouble(target, Double.NaN) ?: Double.NaN
                    val node = nodes[nodeIndex]
                    stopOrder[node.key] = sequence
                    if (meters.isFinite()) stopDistances[node.key] = meters.toFloat()
                    matrixCurrent = target
                }
                // Mantém todas as entregas sem posição no fim, na ordem original.
                // Não calcula distância nem tempo fictício para esses endereços.
                var nextUnlocatedSequence = order.size
                unresolvedDeliveries.forEach { (key, _) ->
                    stopOrder[key] = nextUnlocatedSequence++
                }

                val cacheJson = JSONObject()
                stopCoordinates.forEach { (key, point) ->
                    cacheJson.put(key, JSONObject().put("lat", point.first).put("lon", point.second))
                }
                // Nova estimativa simplificada: cada parada comum vale 4 min,
                // cada parada diária vale 8 min (duas comuns), mais o deslocamento OSRM.
                // O tempo de atendimento aprendido e as esperas das janelas não entram.
                val estimatedMinutes = kotlin.math.ceil(
                    pendingGroups.size * 4.0 + pendingFixed.size * 8.0 + bestScore.travel
                ).toInt()
                val calculatedAt = System.currentTimeMillis()
                prefs.edit().putString("stop_coordinates", cacheJson.toString())
                    .putInt("route_eta_minutes_" + route.id, estimatedMinutes)
                    .putLong("route_eta_updated_" + route.id, calculatedAt)
                    .putLong("route_eta_finish_at_" + route.id, calculatedAt + estimatedMinutes.toLong() * 60000L)
                    .remove("route_recalc_pending_" + route.id).apply()
                saveRoutePlanCache(route.id, estimatedMinutes.toDouble())

                val approachCandidates = nodes.map { node ->
                    val description = node.fixed?.let { fixed ->
                        listOf(fixed.address, fixed.number, fixed.cep).filter { it.isNotBlank() }.joinToString(", ")
                    } ?: pendingGroups[node.key]?.firstOrNull()?.let { delivery ->
                        listOf(delivery.address, delivery.number, delivery.cep).filter { it.isNotBlank() }.joinToString(", ")
                    }.orEmpty()
                    val objectCount = if (node.fixed == null) pendingGroups[node.key]?.size ?: 0 else 0
                    Triple(node.key, description, objectCount)
                }.filter { it.second.isNotBlank() }

                runOnUiThread {
                    distanceLookupRunning = false
                    announceRoadApproachAlerts(route, approachCandidates, calculatedUserDistances)
                    render()
                    val routeMessage = when {
                        roadPattern.repeated == 0 && roadPattern.prematureAnchorPassages == 0 ->
                            "Circuito atualizado: zonas agrupadas e compromissos encaixados."
                        roadPattern.prematureAnchorPassages > 0 ->
                            "Circuito atualizado. Há ${roadPattern.prematureAnchorPassages} passagem(ns) antecipada(s) por corredor de ponto diário."
                        else ->
                            "Circuito atualizado. Ainda há ${roadPattern.repeated} trecho(s) de rua repetido(s) sem alternativa melhor."
                    }
                    Toast.makeText(this, routeMessage, Toast.LENGTH_LONG).show()
                }
            } catch (error: Exception) {
                runOnUiThread {
                    distanceLookupRunning = false
                    val restored = restoreRoutePlanCache(route.id)
                    prefs.edit().putBoolean("route_recalc_pending_" + route.id, true).apply()
                    val message = if (restored) {
                        "Sem conexão: usando o último planejamento salvo. A sequência pode precisar de atualização."
                    } else {
                        "Não consegui recalcular a rota: " + (error.message ?: "erro de conexão") + ". Confira os endereços e a internet."
                    }
                    Toast.makeText(this, message, Toast.LENGTH_LONG).show()
                    render()
                }
            }
        }.start()
    }
    private fun refreshApproachDistances() {
        if (!prefs.getBoolean("rute_enabled", false) || approachLookupRunning) return
        val route = activeRoute ?: routes.firstOrNull { it.id == selectedRouteId } ?: return
        val origin = reliableVoiceLocation() ?: return
        val now = System.currentTimeMillis()
        val previous = lastApproachLookupLocation
        if (previous != null && now - lastApproachLookupAt < 20_000L && previous.distanceTo(origin) < 25f) return

        runCatching {
            val saved = JSONObject(prefs.getString("stop_coordinates", "{}") ?: "{}")
            saved.keys().forEach { key ->
                val point = saved.optJSONObject(key) ?: return@forEach
                val lat = point.optDouble("lat", Double.NaN)
                val lon = point.optDouble("lon", Double.NaN)
                if (lat.isFinite() && lon.isFinite() && lat in -90.0..90.0 && lon in -180.0..180.0) {
                    stopCoordinates[key] = lat to lon
                }
            }
        }
        val candidates = mutableListOf<Triple<String, String, Int>>()
        deliveries.filter { !it.completed }.groupBy { deliveryAddressKey(it.address, it.number, it.cep) }
            .forEach { (key, group) ->
                val first = group.first()
                if (stopCoordinates[key] == null) {
                    stopCoordinates[sharedCoordinateKey(first.address, first.number, first.cep)]?.let { stopCoordinates[key] = it }
                }
                val description = listOf(first.address, first.number, first.cep).filter { it.isNotBlank() }.joinToString(", ")
                if (stopCoordinates[key] != null && description.isNotBlank()) candidates.add(Triple(key, description, group.size))
            }
        fixedStops.filter { it.routeId == route.id && !isFixedStopConfirmed(it) }.forEach { fixed ->
            val key = "fixed:" + fixed.id
            val description = listOf(fixed.address, fixed.number, fixed.cep).filter { it.isNotBlank() }.joinToString(", ")
            if (stopCoordinates[key] != null && description.isNotBlank()) candidates.add(Triple(key, description, 0))
        }
        if (candidates.isEmpty()) return

        approachLookupRunning = true
        lastApproachLookupAt = now
        lastApproachLookupLocation = android.location.Location(origin)
        Thread {
            try {
                val points = mutableListOf<Pair<Double, Double>>()
                points.add(origin.latitude to origin.longitude)
                candidates.forEach { candidate -> stopCoordinates[candidate.first]?.let { points.add(it) } }
                if (points.size <= 1) throw IllegalStateException("Sem coordenadas para calcular aproximações.")
                val path = points.joinToString(";") { (lat, lon) -> lon.toString() + "," + lat.toString() }
                val destinations = (1 until points.size).joinToString(";")
                val endpoint = URL("https://router.project-osrm.org/table/v1/driving/" + path +
                    "?sources=0&destinations=" + destinations + "&annotations=distance")
                val connection = (endpoint.openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"
                    connectTimeout = 7000
                    readTimeout = 10000
                    setRequestProperty("User-Agent", "RotaFacil-Android/1.0")
                }
                val response = try {
                    val status = connection.responseCode
                    if (status !in 200..299) throw IllegalStateException("OSRM indisponível")
                    connection.inputStream.bufferedReader().use { it.readText() }
                } finally {
                    connection.disconnect()
                }
                val matrix = JSONObject(response)
                if (matrix.optString("code") != "Ok") throw IllegalStateException("OSRM não calculou aproximações")
                val row = matrix.optJSONArray("distances")?.optJSONArray(0)
                    ?: throw IllegalStateException("OSRM não retornou distâncias")
                val distances = mutableMapOf<String, Float>()
                candidates.forEachIndexed { index, candidate ->
                    val meters = row.optDouble(index, Double.NaN)
                    if (meters.isFinite() && meters >= 0.0) distances[candidate.first] = meters.toFloat()
                }
                runOnUiThread {
                    approachLookupRunning = false
                    if (selectedRouteId != route.id || reliableVoiceLocation() == null) return@runOnUiThread
                    userStopDistances.clear()
                    userStopDistances.putAll(distances)
                    announceRoadApproachAlerts(route, candidates, distances)
                }
            } catch (_: Exception) {
                runOnUiThread { approachLookupRunning = false }
            }
        }.start()
    }

    private fun announceRoadApproachAlerts(
        route: RoutePlan,
        candidates: List<Triple<String, String, Int>>,
        roadDistances: Map<String, Float>
    ) {
        if (!prefs.getBoolean("rute_enabled", false) || reliableVoiceLocation() == null) return
        val loadId = currentDailyLoadId()
        val editor = prefs.edit()
        val messages = mutableListOf<String>()
        candidates.forEach { (key, address, objectCount) ->
            val meters = roadDistances[key]?.takeIf { it.isFinite() && it >= 0f } ?: return@forEach
            val stateKey = "rute_approach_${route.id}_${loadId}_${key.hashCode()}"
            val previous = prefs.getFloat(stateKey, -1f)
            if (meters <= 300f && (previous < 0f || previous > 500f)) {
                val countText = if (objectCount > 0) " Há $objectCount objetos nesta parada." else ""
                messages.add("Atenção! Parada a aproximadamente ${meters.toInt()} metros, em $address.$countText")
            }
            editor.putFloat(stateKey, meters)
        }
        editor.apply()
        if (messages.isNotEmpty()) {
            val nearbyCount = candidates.count { (key, _, _) ->
                roadDistances[key]?.let { it.isFinite() && it in 0f..300f } == true
            }
            val extra = if (nearbyCount > messages.size) " Há mais ${nearbyCount - messages.size} paradas próximas neste percurso." else ""
            sendBroadcast(Intent(VoiceWakeService.ACTION_RESPONSE).setPackage(packageName)
                .putExtra("response", messages.joinToString(" ") + extra)
                .putExtra("priority", 1).putExtra("ttl_ms", 30000L))
        }
    }

    private fun homePage() {
        val selected = routes.firstOrNull { it.id == selectedRouteId } ?: routes.firstOrNull()
        if (selectedRouteId == null && selected != null) selectedRouteId = selected.id

        content.setPadding(dp(8), dp(2), dp(8), dp(28))
        content.addView(LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(7), dp(3), dp(7), dp(3))
            background = rounded(navy, 0)
            addView(ImageView(this@MainActivity).apply {
                setImageResource(R.drawable.rota_facil_logo)
                scaleType = ImageView.ScaleType.FIT_CENTER
                contentDescription = "Rota Fácil"
            }, LinearLayout.LayoutParams(dp(42), dp(42)))
            addView(LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_VERTICAL
                addView(label("Rota Fácil", 23f, Color.WHITE, true).apply { setTypeface(typeface, android.graphics.Typeface.BOLD_ITALIC) })
                addView(label("ENTREGAS MAIS EFICIENTES", 9f, Color.WHITE, true))
            }, LinearLayout.LayoutParams(0, -2, 1f).apply { leftMargin = dp(8) })
            addView(modernButton(selected?.let { "Rota " + it.name + "  ▾" } ?: "Selecionar rota  ▾", {
                showActiveRouteSelector()
            }), LinearLayout.LayoutParams(-2, dp(40)).apply { rightMargin = dp(5) })
            addView(TextView(this@MainActivity).apply {
                text = "⚙"
                textSize = 22f
                gravity = Gravity.CENTER
                setTextColor(Color.WHITE)
                setPadding(dp(8), dp(4), dp(6), dp(4))
                setOnClickListener { showSettingsDialog() }
            })
        }, LinearLayout.LayoutParams(-1, dp(54)).apply { bottomMargin = dp(5) })

        val locationPanel = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(10), dp(7), dp(6), dp(7))
            minimumHeight = dp(58)
            background = rounded(if (darkTheme) cardColor else Color.rgb(231, 238, 255), 17)
        }
        locationPanel.addView(label("📍", 22f, navy, true).apply { setPadding(0, 0, 0, 0) }, LinearLayout.LayoutParams(dp(42), -2))
        val locationText = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        locationText.addView(label("Minha localização", 14f, ink, true).apply { setPadding(0, 0, 0, 0) })
        val currentAddress = label(
            if (hasLocationPermission()) gpsFreshnessLabel(selectedRouteId) else "Toque em Atualizar para ativar o GPS",
            11f, navy
        ).apply {
            setPadding(0, 0, 0, 0)
            maxLines = 3
            ellipsize = android.text.TextUtils.TruncateAt.END
        }
        locationText.addView(currentAddress)
        locationPanel.addView(locationText, LinearLayout.LayoutParams(0, -2, 1f))
        locationPanel.addView(modernButton("⌖  Posição GPS", {
            if (hasLocationPermission()) {
                centerMapOnCurrentLocation()
            } else requestMapLocationPermission()
        }, true).apply { setPadding(dp(4), dp(3), dp(4), dp(3)); isSingleLine = true; minHeight = dp(40); textSize = 11f }, LinearLayout.LayoutParams(dp(104), dp(40)).apply { rightMargin = dp(5) })
        locationPanel.addView(modernButton("↻  Atualizar lista", {
            if (hasLocationPermission()) {
                selected?.let { prefs.edit().putBoolean("route_gps_origin_" + it.id, true).apply() }
                refreshStopDistances()
            } else requestMapLocationPermission()
        }, true).apply { setPadding(dp(4), dp(3), dp(4), dp(3)); isSingleLine = true; minHeight = dp(40); textSize = 11f }, LinearLayout.LayoutParams(dp(108), dp(40)))
        if (hasLocationPermission()) {
            val lastLocation = currentDeviceLocation()
            if (lastLocation != null) {
                Thread {
                    val address = runCatching {
                        @Suppress("DEPRECATION")
                        android.location.Geocoder(this, Locale("pt", "BR"))
                            .getFromLocation(lastLocation.latitude, lastLocation.longitude, 1)
                            ?.firstOrNull()?.let { result ->
                                listOfNotNull(result.thoroughfare, result.subThoroughfare)
                                    .filter { it.isNotBlank() }.joinToString(", ")
                                    .ifBlank { result.getAddressLine(0).orEmpty() }
                            }
                    }.getOrNull().orEmpty()
                    runOnUiThread {
                        currentAddress.text = address.ifBlank { "GPS ativo • endereço indisponível" } + "\n" + gpsFreshnessLabel(selectedRouteId)
                    }
                }.start()
            } else {
                currentAddress.text = "GPS ativo • toque em Atualizar\n" + gpsFreshnessLabel(selectedRouteId)
            }
        }
        content.addView(locationPanel, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(5) })

        val pending = deliveries.filter { !it.completed }
        val grouped = pending.groupBy {
            listOf(it.address.trim().lowercase(Locale.ROOT), it.number.trim().lowercase(Locale.ROOT), it.cep.trim()).joinToString("|")
        }.values.sortedBy { group -> stopOrder[stopKey(group)] ?: Int.MAX_VALUE }
        val fixedForRoute = fixedStops.filter { it.routeId == selected?.id && !isFixedStopConfirmed(it) }.sortedWith(compareBy<FixedStop> { stopOrder["fixed:" + it.id] ?: Int.MAX_VALUE }.thenBy { it.startTime })
        val autoRecalcKey = listOf(
            selected?.id.orEmpty(),
            grouped.map { stopKey(it) }.sorted().joinToString(","),
            fixedForRoute.map { it.id }.sorted().joinToString(",")
        ).joinToString("|")
        if ((grouped.isNotEmpty() || fixedForRoute.isNotEmpty()) &&
            (stopOrder.isEmpty() || (userStopDistances.isEmpty() && hasLocationPermission() && currentDeviceLocation() != null)) &&
            !distanceLookupRunning && autoRecalcAttemptKey != autoRecalcKey) {
            // Marca antes do post: renderizações intermediárias não podem enfileirar novas tentativas.
            autoRecalcAttemptKey = autoRecalcKey
            content.post {
                if (!distanceLookupRunning && selectedRouteId == selected?.id) {
                    refreshStopDistances()
                }
            }
        }

        val stopHeader = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(10), dp(5), dp(10), dp(5))
            background = rounded(navy, 14)
        }
        stopHeader.addView(label("⊕  Próximas Paradas", 16f, Color.WHITE, true).apply { setPadding(0, 0, 0, 0) }, LinearLayout.LayoutParams(0, -2, 1f))
        stopHeader.addView(label("${minOf(5, grouped.size + fixedForRoute.size)} de ${grouped.size + fixedForRoute.size}", 11f, Color.WHITE, true))
        content.addView(stopHeader, LinearLayout.LayoutParams(-1, dp(40)).apply { bottomMargin = dp(5) })

        val routeEntries = mutableListOf<Pair<Int, Any>>()
        grouped.forEach { group -> routeEntries.add((stopOrder[stopKey(group)] ?: Int.MAX_VALUE) to group) }
        fixedForRoute.forEach { stop -> routeEntries.add((stopOrder["fixed:" + stop.id] ?: Int.MAX_VALUE) to stop) }
        val visibleRouteEntries = routeEntries.sortedBy { it.first }.take(5)
        if (visibleRouteEntries.isEmpty()) {
            val empty = surface()
            empty.gravity = Gravity.CENTER
            empty.addView(label(if (deliveries.isEmpty()) "Sua rota começa aqui" else "Tudo entregue por hoje!", 16f, navy, true))
            empty.addView(label(if (deliveries.isEmpty()) "Adicione uma rota e carregue sua lista de entregas." else "Nenhuma entrega ou ponto diário pendente.", 12f, muted))
            content.addView(empty, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(8) })
        } else {
            visibleRouteEntries.forEachIndexed { index, entry ->
                when (val item = entry.second) {
                    is FixedStop -> {
                        val stop = item
                        val card = LinearLayout(this).apply {
                            orientation = LinearLayout.HORIZONTAL
                            gravity = Gravity.CENTER_VERTICAL
                            setPadding(dp(5), dp(2), dp(4), dp(2))
                            background = rounded(if (darkTheme) cardColor else Color.rgb(255, 249, 232), 12)
                        }
                        card.addView(TextView(this).apply {
                            text = (index + 1).toString()
                            textSize = 12f
                            gravity = Gravity.CENTER
                            setTypeface(typeface, android.graphics.Typeface.BOLD)
                            setTextColor(Color.WHITE)
                            background = rounded(Color.rgb(176, 117, 24), 40)
                        }, LinearLayout.LayoutParams(dp(27), dp(27)))
                        val details = LinearLayout(this).apply {
                            orientation = LinearLayout.VERTICAL
                            setPadding(dp(8), 0, dp(4), 0)
                        }
                        val fixedAddressLine = LinearLayout(this).apply {
                            orientation = LinearLayout.HORIZONTAL
                            gravity = Gravity.CENTER_VERTICAL
                        }
                        fixedAddressLine.addView(label(abbreviateStreet(stop.address), 14f, ink, true).apply {
                            setPadding(0, 0, 0, 0)
                            maxLines = 1
                            ellipsize = android.text.TextUtils.TruncateAt.END
                        }, LinearLayout.LayoutParams(0, -2, 1f))
                        if (stop.number.isNotBlank()) {
                            fixedAddressLine.addView(label(stop.number, 13f, navy, true).apply {
                                setPadding(dp(5), dp(3), dp(5), dp(3))
                                background = rounded(if (darkTheme) Color.rgb(31,43,64) else Color.rgb(231, 238, 255), 7)
                            }, LinearLayout.LayoutParams(-2, -2).apply { leftMargin = dp(4) })
                        }
                        details.addView(fixedAddressLine)
                        details.addView(label((if (stop.cep.isNotBlank()) stop.cep + " / " else "") + stop.name, 12f, navy, true).apply { maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END })
                        val fixedKey = "fixed:" + stop.id
                        val fixedDistanceText = when {
                            stopCoordinates[fixedKey] == null -> "Sem localização"
                            userStopDistances[fixedKey] != null -> "Distância: " + distanceLabel(userStopDistances[fixedKey])
                            else -> "Distância indisponível"
                        }
                        details.addView(label(stop.startTime + "–" + stop.endTime + "  •  " + fixedDistanceText, 11f, blue, true).apply { maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END })
                        card.addView(details, LinearLayout.LayoutParams(0, -2, 1f))
                        val actions = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER }
                        actions.addView(modernButton("➤", { navigateToFixedStop(stop) }, true), LinearLayout.LayoutParams(dp(50), dp(50)).apply { rightMargin = dp(3) })
                        val confirmFixed = modernButton("✓", {
                            val route = selected
                            if (route == null) Toast.makeText(this, "Selecione um roteiro.", Toast.LENGTH_SHORT).show()
                            else confirmFixedStop(stop, route)
                        }, true)
                        confirmFixed.background = rounded(Color.rgb(16, 164, 55), 12)
                        actions.addView(confirmFixed, LinearLayout.LayoutParams(dp(50), dp(50)))
                        card.addView(actions)
                        content.addView(card, LinearLayout.LayoutParams(-1, dp(72)).apply { bottomMargin = dp(7) })
                    }
                    is List<*> -> {
                        val items = item.filterIsInstance<Delivery>()
                        if (items.isNotEmpty()) {
                            val first = items.first()
                            val card = LinearLayout(this).apply {
                                orientation = LinearLayout.HORIZONTAL
                                gravity = Gravity.CENTER_VERTICAL
                                setPadding(dp(6), dp(4), dp(5), dp(4))
                                background = rounded(cardColor, 17)
                                elevation = dp(1).toFloat()
                            }
                            card.addView(TextView(this).apply {
                                text = (index + 1).toString()
                                textSize = 13f
                                gravity = Gravity.CENTER
                                setTypeface(typeface, android.graphics.Typeface.BOLD)
                                setTextColor(Color.WHITE)
                                background = rounded(navy, 50)
                            }, LinearLayout.LayoutParams(dp(27), dp(27)))
                            val details = LinearLayout(this).apply {
                                orientation = LinearLayout.VERTICAL
                                setPadding(dp(9), 0, dp(5), 0)
                            }
                            val deliveryAddressLine = LinearLayout(this).apply {
                                orientation = LinearLayout.HORIZONTAL
                                gravity = Gravity.CENTER_VERTICAL
                            }
                            deliveryAddressLine.addView(label(
                                abbreviateStreet(first.address.ifBlank { "Endereço para revisar" }),
                                15f, primaryTextColor, true
                            ).apply {
                                setPadding(0, 0, 0, 0)
                                maxLines = 1
                                ellipsize = android.text.TextUtils.TruncateAt.END
                            }, LinearLayout.LayoutParams(0, -2, 1f))
                            if (first.number.isNotBlank()) {
                                deliveryAddressLine.addView(label(first.number, 14f, navy, true).apply {
                                    setPadding(dp(6), dp(3), dp(6), dp(3))
                                    background = rounded(if (darkTheme) Color.rgb(31,43,64) else Color.rgb(231, 238, 255), 8)
                                }, LinearLayout.LayoutParams(-2, -2).apply { leftMargin = dp(4) })
                            }
                            details.addView(deliveryAddressLine)
                            val deliveryKey = stopKey(items)
                            val locationStatus = when {
                                stopCoordinates[deliveryKey] == null -> "Sem localização"
                                userStopDistances[deliveryKey] != null -> "📍  Distância: " + distanceLabel(userStopDistances[deliveryKey])
                                else -> "📍  Distância indisponível"
                            }
                            details.addView(label(locationStatus, 12f, if (stopCoordinates[deliveryKey] == null) muted else blue, true).apply { setPadding(0, 0, 0, 0) })
                            details.addView(label("▥  " + first.cep + "  •  " + items.size + " " +
                                if (items.size == 1) "objeto" else "objetos", 11f, ink).apply {
                                setPadding(0, 0, 0, 0)
                                maxLines = 1
                                ellipsize = android.text.TextUtils.TruncateAt.END
                            })
                            val examples = items.firstOrNull()?.code.orEmpty()
                            details.addView(label("▣  $examples", 10f, muted).apply {
                                setPadding(0, 0, 0, 0)
                                maxLines = 1
                                ellipsize = android.text.TextUtils.TruncateAt.END
                            })
                            card.addView(details, LinearLayout.LayoutParams(0, -2, 1f))
                            val actions = LinearLayout(this).apply {
                                orientation = LinearLayout.HORIZONTAL
                                gravity = Gravity.CENTER
                            }
                            actions.addView(modernButton("➤\nNavegar", { navigateToStop(items) }, true),
                                LinearLayout.LayoutParams(dp(52), dp(50)).apply { rightMargin = dp(3) })
                            val confirm = modernButton("✓\nConfirmar", {
                                val route = selected
                                if (route == null) Toast.makeText(this, "Selecione uma rota.", Toast.LENGTH_SHORT).show()
                                else confirmStop(items, route)
                            }, true)
                            confirm.background = rounded(Color.rgb(16, 164, 55), 14)
                            actions.addView(confirm, LinearLayout.LayoutParams(dp(52), dp(50)))
                            card.addView(View(this).apply { setBackgroundColor(if (darkTheme) Color.rgb(65, 78, 98) else Color.rgb(220, 226, 235)) },
                                LinearLayout.LayoutParams(dp(1), dp(42)).apply { rightMargin = dp(3) })
                            card.addView(actions)
                            content.addView(card, LinearLayout.LayoutParams(-1, dp(82)).apply { bottomMargin = dp(7) })
                        }
                    }
                }
            }
        }

        content.addView(modernButton("☷   Ver Lista Completa (${grouped.size + fixedForRoute.size} paradas)     ›", {
            showAllStopsDialog(selected)
        }).apply { setPadding(dp(12), dp(5), dp(12), dp(5)) }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(1); bottomMargin = dp(4) })

        val shortcuts = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }
        fun shortcut(icon: String, title: String, color: Int, action: () -> Unit) {
            val tile = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                setPadding(dp(2), dp(3), dp(2), dp(3))
                background = rounded(color, 16)
                isClickable = true
                isFocusable = true
                setOnClickListener { action() }
                addView(label(icon, 20f, Color.WHITE, true).apply { gravity = Gravity.CENTER; setPadding(0, 0, 0, 0) })
                addView(label(title, 9f, Color.WHITE, true).apply { gravity = Gravity.CENTER; setPadding(0, 0, 0, 0) })
            }
            shortcuts.addView(tile, LinearLayout.LayoutParams(0, dp(64), 1f).apply {
                leftMargin = dp(3); rightMargin = dp(3)
            })
        }
        shortcut("⌖", "Rotas", navy) {
            routesPageDialog()
        }
        shortcut("▥", "Estatísticas", navy) {
            showReportsDialog()
        }
        shortcut("▣", "Carga", navy) {
            showLoadMenu()
        }
        shortcut("⌖", "Mapa", Color.rgb(40, 170, 120)) { openOverviewMap() }
        content.addView(shortcuts, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(3) })


    }

    private fun showActiveRouteSelector(afterSelection: ((RoutePlan) -> Unit)? = null) {
        val ordered=routes.sortedWith(compareBy<RoutePlan>{it.name.trim().toIntOrNull()?:Int.MAX_VALUE}.thenBy{it.name.trim().lowercase(Locale.ROOT)})
        if(ordered.isEmpty()){Toast.makeText(this,"Cadastre ou importe uma rota primeiro.",Toast.LENGTH_SHORT).show();return}
        val dialog=android.app.Dialog(dialogContext())
        val box=LinearLayout(this).apply{orientation=LinearLayout.VERTICAL;setPadding(dp(16),dp(14),dp(16),dp(14));background=rounded(screenColor,18)}
        box.addView(label("Selecionar rota ativa",18f,primaryTextColor,true))
        val list=LinearLayout(this).apply{orientation=LinearLayout.VERTICAL}
        ordered.forEach { route ->
            list.addView(modernButton((if(route.id==selectedRouteId) "✓  " else "")+"Rota "+route.name,{
                selectedRouteId=route.id;activeRoute=route
                prefs.edit().putString("selected_route_id",route.id).apply()
                loadDeliveriesForRoute(route.id);stopDistances.clear();userStopDistances.clear();stopOrder.clear()
                dialog.dismiss();render()
                if (afterSelection != null) afterSelection(route)
                if(prefs.getBoolean("location_enabled",true)&&hasLocationPermission()&&deliveries.any{!it.completed}) content.post{refreshStopDistances()}
            },route.id==selectedRouteId),LinearLayout.LayoutParams(-1,dp(48)).apply{bottomMargin=dp(7)})
        }
        box.addView(ScrollView(this).apply{addView(list)},LinearLayout.LayoutParams(-1,0,1f))
        box.addView(modernButton("Fechar",{dialog.dismiss()}),LinearLayout.LayoutParams(-1,dp(42)))
        dialog.setContentView(box);dialog.show();dialog.window?.setBackgroundDrawableResource(android.R.color.transparent)
        dialog.window?.setLayout((resources.displayMetrics.widthPixels*.88f).toInt(),(resources.displayMetrics.heightPixels*.72f).toInt())
    }

    private fun beginPdfImport(append: Boolean) {
        appendNextLoad = append
        val routeId = selectedRouteId
        if (routeId != null) {
            choosePdf(routeId)
        } else {
            showActiveRouteSelector { route -> appendNextLoad = append; choosePdf(route.id) }
        }
    }

    private fun beginPasteImport(append: Boolean = false) {
        appendNextLoad = append
        if (selectedRouteId != null) {
            pasteDeliveriesDialog()
        } else {
            showActiveRouteSelector { _ -> appendNextLoad = append; pasteDeliveriesDialog() }
        }
    }

    private fun showLoadMenu() {
        showStyledMenu("Carga", listOf("Carregar PDF", "Colar lista", "+ Carga", "Finalizar rota")) { which ->
            when (which) {
                0 -> beginPdfImport(append = false)
                1 -> beginPasteImport(append = false)
                2 -> beginPdfImport(append = true)
                3 -> finishCurrentRoute()
            }
        }
    }

    private fun openOverviewMap() {
        val deliveryStops=deliveries.filter{!it.completed}.groupBy{deliveryAddressKey(it.address,it.number,it.cep)}.values
            .map { group -> (stopOrder[stopKey(group)]?:Int.MAX_VALUE) to listOf(group.first().address,group.first().number,group.first().cep,"Brasil").filter{it.isNotBlank()}.joinToString(", ") }
        val dailyStops=fixedStops.filter{it.routeId==selectedRouteId&&!isFixedStopConfirmed(it)}
            .map { stop -> (stopOrder["fixed:"+stop.id]?:Int.MAX_VALUE) to listOf(stop.address,stop.number,stop.cep,"Brasil").filter{it.isNotBlank()}.joinToString(", ") }
        val stops=(deliveryStops+dailyStops).sortedBy{it.first}.take(5).map{it.second}
        val origin=if(prefs.getBoolean("location_enabled",true)&&hasLocationPermission()) currentDeviceLocation()?.let{it.latitude.toString()+","+it.longitude}else null
        val url=if(stops.isEmpty()) {
            if(origin!=null) "https://www.google.com/maps/search/?api=1&query="+Uri.encode(origin) else "https://www.google.com/maps"
        } else {
            val waypoints=stops.dropLast(1).joinToString("|")
            "https://www.google.com/maps/dir/?api=1"+(origin?.let{"&origin="+Uri.encode(it)}?:"")+
                "&destination="+Uri.encode(stops.last())+(if(waypoints.isNotBlank()) "&waypoints="+Uri.encode(waypoints) else "")+"&travelmode=driving"
        }
        runCatching{startActivity(Intent(Intent.ACTION_VIEW,Uri.parse(url)))}
            .onFailure{Toast.makeText(this,"Não foi possível abrir o mapa.",Toast.LENGTH_LONG).show()}
    }

    private fun deliveryAddressKey(address:String,number:String,cep:String):String =
        buildDeliveryAddressKey(address, number, cep)

    private fun showAllStopsDialog(route: RoutePlan?) {
        val dialog = AlertDialog.Builder(dialogContext())
            .setTitle("Lista completa" + (route?.let { " · ${it.name}" } ?: ""))
            .setPositiveButton("Fechar", null)
            .create()

        fun populateList() {
            // A lista completa espelha a sequência calculada pelo roteirizador:
            // entregas e pontos diários são intercalados pelo mesmo stopOrder da tela principal.
            val all = deliveries.filter { !it.completed }.groupBy {
                deliveryAddressKey(it.address,it.number,it.cep)
            }.values
            val routeFixed = fixedStops.filter { it.routeId == route?.id && !isFixedStopConfirmed(it) }
            val orderedEntries = mutableListOf<Pair<Int, Any>>()
            all.forEach { group ->
                orderedEntries.add((stopOrder[stopKey(group)] ?: Int.MAX_VALUE) to group)
            }
            routeFixed.forEach { stop ->
                orderedEntries.add((stopOrder["fixed:" + stop.id] ?: Int.MAX_VALUE) to stop)
            }
            val sortedEntries = orderedEntries.sortedWith(compareBy<Pair<Int, Any>> { it.first }
                .thenBy { entry -> if (entry.second is FixedStop) 0 else 1 }
                .thenBy { entry -> when (val item = entry.second) {
                    is FixedStop -> item.startTime
                    is List<*> -> (item.firstOrNull() as? Delivery)?.address.orEmpty()
                    else -> ""
                } })
            val body = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(16), dp(8), dp(16), dp(8))
            }
            sortedEntries.forEachIndexed { index, entry ->
                when (val item = entry.second) {
                    is FixedStop -> {
                        val stop = item
                        val card = LinearLayout(this).apply {
                            orientation = LinearLayout.VERTICAL; setPadding(dp(9), dp(7), dp(9), dp(7))
                            background = rounded(if (darkTheme) cardColor else Color.rgb(255, 249, 232), 12)
                        }
                        card.addView(label("${index + 1}. PARADA DIÁRIA • ${stop.name}", 12f, navy, true))
                        card.addView(label("${stop.startTime}–${stop.endTime} • ${stop.address}, ${stop.number}", 10f, ink))
                        if (stop.cep.isNotBlank()) card.addView(label("CEP ${stop.cep}", 9f, muted))
                        val actions = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER }
                        actions.addView(modernButton("➤ Navegar", { navigateToFixedStop(stop) }, true),
                            LinearLayout.LayoutParams(0, -2, 1f).apply { rightMargin = dp(5) })
                        actions.addView(modernButton("✓ Confirmar", {
                            val selectedRoute = route
                            if (selectedRoute == null) Toast.makeText(this, "Selecione um roteiro.", Toast.LENGTH_SHORT).show()
                            else {
                                dialog.dismiss()
                                confirmFixedStop(stop, selectedRoute)
                                showAllStopsDialog(selectedRoute)
                            }
                        }, true).apply { background = rounded(Color.rgb(16, 164, 55), 12) },
                            LinearLayout.LayoutParams(0, -2, 1f).apply { rightMargin = dp(5) })
                        actions.addView(modernButton("Editar", { dialog.dismiss(); editFixedStop(stop) }),
                            LinearLayout.LayoutParams(0, -2, 1f))
                        card.addView(actions, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(5) })
                        body.addView(card, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(6) })
                    }
                    is List<*> -> {
                        @Suppress("UNCHECKED_CAST")
                        val group = item as List<Delivery>
                        val first = group.first()
                        val card = LinearLayout(this).apply {
                            orientation = LinearLayout.VERTICAL
                            setPadding(dp(10), dp(9), dp(10), dp(9))
                            background = rounded(cardColor, 14)
                        }
                        card.addView(label("${index + 1}. ${listOf(first.address.ifBlank { "Endereço não identificado" }, first.number).filter { it.isNotBlank() }.joinToString(", ")}", 13f, navy, true))
                        card.addView(label("${group.size} objetos  ·  CEP ${first.cep}  ·  PENDENTE", 11f, muted, true))
                        card.addView(label(group.joinToString("  ·  ") { it.code }, 10f, muted))
                        val actions = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER }
                        actions.addView(modernButton("▶ Navegar", { navigateToStop(group) }), LinearLayout.LayoutParams(0, -2, 1f).apply { rightMargin = dp(6) })
                        actions.addView(modernButton("✕ Excluir", {
                            AlertDialog.Builder(dialogContext()).setMessage("Excluir esta parada e seus objetos somente da lista atual? O histórico GPS será preservado.")
                                .setNegativeButton("Cancelar", null).setPositiveButton("Excluir") { _, _ ->
                                    val ids = group.map { it.id }.toSet(); deliveries.removeAll { it.id in ids }
                                    saveData(); dialog.dismiss(); render()
                                }.show()
                        }), LinearLayout.LayoutParams(0, -2, 1f).apply { rightMargin = dp(6) })
                        actions.addView(modernButton("✓ Confirmar", {
                            val selectedRoute = route
                            if (selectedRoute == null) {
                                Toast.makeText(this, "Selecione um distrito para registrar a confirmação.", Toast.LENGTH_SHORT).show()
                            } else {
                                dialog.dismiss()
                                confirmStop(group, selectedRoute)
                                showAllStopsDialog(selectedRoute)
                            }
                        }, true), LinearLayout.LayoutParams(0, -2, 1f))
                        card.addView(actions, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(7) })
                        body.addView(card, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(8) })
                    }
                }
            }
            if (sortedEntries.isEmpty()) {
                val message = if (deliveries.isNotEmpty() && deliveries.all { it.completed }) "Todas as entregas foram confirmadas. Lista concluída!" else "Nenhuma entrega ou ponto diário pendente nesta lista."
                body.addView(label(message, 13f, muted))
            }
            dialog.setView(ScrollView(this).apply {
                isFillViewport = true
                addView(body)
            })
        }
        populateList()
        dialog.show()
    }

    private fun confirmStop(items: List<Delivery>, route: RoutePlan) {
        items.forEach { item -> confirmDelivery(item, route) }
        render()
    }

    private fun statCard(title: String, value: String) = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER
        setBackgroundColor(Color.WHITE)
        addView(label(value, 23f, blue, true))
        addView(label(title, 9f, muted, true))
    }

    private fun importPage() {
        panel("Importar entregas", if (selectedRouteId == null) "Selecione um roteiro antes de carregar a lista." else "O PDF será associado ao roteiro selecionado.")
        if (selectedRouteId == null) content.addView(button("SELECIONAR ROTEIRO", { page = "ROTEIROS"; render() }, true)) else content.addView(button("ESCOLHER ARQUIVO PDF", { choosePdf(selectedRouteId) }, true))
        content.addView(label("A leitura inicial extrai códigos no padrão AA123456789BB e tenta localizar endereço, número e CEP no texto do documento.", 13f, muted))
        content.addView(label("Objetos reconhecidos: " + deliveries.size, 16f, navy, true))
        if (deliveries.isNotEmpty()) {
            content.addView(button("LIMPAR LISTA DO DIA", {
                AlertDialog.Builder(dialogContext()).setMessage("Remover os objetos importados desta lista diária?")
                    .setNegativeButton("Cancelar", null)
                    .setPositiveButton("Limpar") { _, _ -> deliveries.clear(); saveData(); render() }.show()
            }))
            deliveries.forEach { deliveryRow(it) }
        }
    }

    private fun routeExportText(route: RoutePlan): String {
        val fixed = fixedStops.filter { it.routeId == route.id }
        val routeSegments = segments.filter { it.route == route.id }
        val deliveryHistory = JSONArray()
        val sourceDeliveryHistory = JSONArray(prefs.getString("delivery_confirmations", "[]"))
        val coordinateKeys = mutableSetOf<String>()
        coordinateKeys.add("route-start:" + route.id)
        coordinateKeys.add("route-end:" + route.id)
        for (i in 0 until sourceDeliveryHistory.length()) {
            val item = sourceDeliveryHistory.optJSONObject(i) ?: continue
            if (item.optString("routeId") != route.id) continue
            val copy = JSONObject(item.toString()).apply { remove("deliveryId"); remove("code"); put("routeId", "ROUTE_ID") }
            deliveryHistory.put(copy)
            item.optString("stopKey").takeIf { it.isNotBlank() }?.let { coordinateKeys.add(it) }
            coordinateKeys.add(sharedCoordinateKey(item.optString("address"), item.optString("number"), item.optString("cep")) )
        }
        val fixedHistory = JSONArray()
        val sourceFixedHistory = JSONArray(prefs.getString("fixed_stop_confirmations", "[]"))
        fixed.forEach { coordinateKeys.add("fixed:" + it.id) }
        for (i in 0 until sourceFixedHistory.length()) {
            val item = sourceFixedHistory.optJSONObject(i) ?: continue
            if (item.optString("routeId") != route.id) continue
            fixedHistory.put(JSONObject(item.toString()).apply { put("routeId", "ROUTE_ID") })
        }
        val coordinates = JSONObject()
        val allCoordinates = runCatching { JSONObject(prefs.getString("stop_coordinates", "{}") ?: "{}") }.getOrDefault(JSONObject())
        coordinateKeys.forEach { key -> allCoordinates.optJSONObject(key)?.let { coordinates.put(key, JSONObject(it.toString())) } }
        val gps = JSONArray()
        val sourceGps = JSONArray(prefs.getString("gps_observations", "[]"))
        for (i in 0 until sourceGps.length()) {
            val item = sourceGps.optJSONObject(i) ?: continue
            if (item.optString("routeId") == route.id) gps.put(JSONObject(item.toString()).put("routeId", "ROUTE_ID"))
        }
        val serviceLearning = JSONArray()
        val allServiceStats = runCatching { JSONObject(prefs.getString("stop_service_stats", "{}") ?: "{}") }.getOrDefault(JSONObject())
        val serviceKeys = allServiceStats.keys()
        while (serviceKeys.hasNext()) {
            val key = serviceKeys.next()
            if (!key.startsWith(route.id + "::")) continue
            val stopKey = key.removePrefix(route.id + "::")
            serviceLearning.put(JSONObject().put("stopKey", stopKey)
                .put("samples", allServiceStats.optJSONObject(key)?.optInt("samples", 0) ?: 0)
                .put("averageMinutes", allServiceStats.optJSONObject(key)?.optDouble("averageMinutes", 5.0) ?: 5.0))
        }
        val routeJson = JSONObject()
            .put("id", "ROUTE_ID").put("name", route.name)
            .put("startStreet", route.startStreet).put("startCep", route.startCep).put("startNumber", route.startNumber)
            .put("endStreet", route.endStreet).put("endCep", route.endCep).put("endNumber", route.endNumber)
        val fixedJson = JSONArray()
        fixed.forEach { fixedJson.put(JSONObject().put("id", it.id).put("name", it.name).put("address", it.address).put("number", it.number).put("cep", it.cep).put("startTime", it.startTime).put("endTime", it.endTime)) }
        val segmentsJson = JSONArray()
        routeSegments.forEach { segmentsJson.put(JSONObject().put("id", it.id).put("cep", it.cep).put("street", it.street).put("first", it.first).put("last", it.last).put("direction", it.direction).put("parity", it.parity)) }
        return JSONObject().put("app", "ROTA_FACIL").put("version", 1).put("route", routeJson)
            .put("dailyPoints", fixedJson).put("fixedStops", fixedJson).put("segments", segmentsJson).put("coordinates", coordinates)
            .put("deliveryLearning", deliveryHistory).put("fixedLearning", fixedHistory)
            .put("gpsLearning", gps).put("serviceLearning", serviceLearning).toString()
    }

    private fun shareRoute(route: RoutePlan) {
        runCatching {
            val exportDir = java.io.File(cacheDir, "roteiros_compartilhados").apply { mkdirs() }
            val safeName = route.name.replace(Regex("[^A-Za-z0-9._-]+"), "_").trim('_').ifBlank { "roteiro" }
            val exportFile = java.io.File(exportDir, safeName + ".rotafacil.json")
            exportFile.writeText(routeExportText(route), Charsets.UTF_8)
            val contentUri = androidx.core.content.FileProvider.getUriForFile(
                this, "$packageName.fileprovider", exportFile
            )
            val send = Intent(Intent.ACTION_SEND).apply {
                type = "application/json"
                putExtra(Intent.EXTRA_STREAM, contentUri)
                putExtra(Intent.EXTRA_SUBJECT, "Roteiro Rota Fácil • " + route.name)
                clipData = android.content.ClipData.newRawUri(exportFile.name, contentUri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            val whatsappPackages = listOf("com.whatsapp", "com.whatsapp.w4b")
            val whatsapp = whatsappPackages.firstOrNull { packageName ->
                send.setPackage(packageName)
                send.resolveActivity(packageManager) != null
            }
            if (whatsapp != null) {
                send.setPackage(whatsapp)
                startActivity(send)
            } else {
                send.setPackage(null)
                startActivity(Intent.createChooser(send, "Enviar arquivo do roteiro"))
                Toast.makeText(this, "WhatsApp não encontrado. Escolha um aplicativo para enviar o arquivo.", Toast.LENGTH_LONG).show()
            }
        }.onFailure {
            Toast.makeText(this, "Não foi possível gerar o arquivo do roteiro: " + (it.message ?: "erro desconhecido"), Toast.LENGTH_LONG).show()
        }
    }

    private fun importRouteDialog() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "application/json"
        }
        startActivityForResult(intent, 742)
    }

    private fun mergeRouteDataIntoExisting(parsed: JSONObject, target: RoutePlan) {
        val fixedIdMap=mutableMapOf<String,String>()
        val incomingFixed=parsed.optJSONArray("dailyPoints")?:parsed.optJSONArray("fixedStops")?:JSONArray()
        for(i in 0 until incomingFixed.length()) {
            val item=incomingFixed.optJSONObject(i)?:continue
            val oldId=item.optString("id")
            val duplicate=fixedStops.firstOrNull { it.routeId==target.id &&
                deliveryAddressKey(it.address,it.number,it.cep)==deliveryAddressKey(item.optString("address"),item.optString("number"),item.optString("cep")) &&
                it.name.equals(item.optString("name"),true) }
            val id=duplicate?.id?:UUID.randomUUID().toString()
            fixedIdMap[oldId]=id
            if(duplicate==null) fixedStops.add(FixedStop(id,target.id,item.optString("name"),item.optString("address"),item.optString("number"),item.optString("cep"),item.optString("startTime","08:00"),item.optString("endTime","09:00")))
        }
        val incomingSegments=parsed.optJSONArray("segments")?:JSONArray()
        for(i in 0 until incomingSegments.length()) {
            val item=incomingSegments.optJSONObject(i)?:continue
            val street=item.optString("street")
            val first=item.optInt("first")
            val last=item.optInt("last")
            val direction=item.optString("direction","Crescente")
            val parity=item.optString("parity","Ambos")
            val exists=segments.any{it.route==target.id&&it.street.equals(street,true)&&it.first==first&&it.last==last&&it.direction==direction&&it.parity==parity}
            if(!exists) segments.add(RouteSegment(UUID.randomUUID().toString(),target.id,item.optString("cep"),street,first,last,direction,parity))
        }
        val coords=runCatching{JSONObject(prefs.getString("stop_coordinates","{}")?:"{}")}.getOrDefault(JSONObject())
        val incomingCoords=parsed.optJSONObject("coordinates")?:JSONObject()
        val coordKeys=incomingCoords.keys()
        while(coordKeys.hasNext()) {
            val old=coordKeys.next()
            val key=when {
                old.startsWith("route-start:")->"route-start:"+target.id
                old.startsWith("route-end:")->"route-end:"+target.id
                old.startsWith("fixed:")->"fixed:"+(fixedIdMap[old.removePrefix("fixed:")]?:old.removePrefix("fixed:"))
                else->old
            }
            if(!coords.has(key)||old.startsWith("shared:")) coords.put(key,incomingCoords.getJSONObject(old))
        }
        prefs.edit().putString("stop_coordinates",coords.toString()).apply()
        fun mergeHistory(prefKey:String,arrayKey:String,signature:(JSONObject)->String) {
            val current=JSONArray(prefs.getString(prefKey,"[]"))
            val known=(0 until current.length()).mapNotNull{current.optJSONObject(it)}.map{signature(it)}.toMutableSet()
            val incoming=parsed.optJSONArray(arrayKey)?:JSONArray()
            for(i in 0 until incoming.length()) {
                val source=incoming.optJSONObject(i)?:continue
                val item=JSONObject(source.toString()).put("routeId",target.id)
                if(item.has("fixedStopId")) item.put("fixedStopId",fixedIdMap[item.optString("fixedStopId")]?:item.optString("fixedStopId"))
                if(item.has("stopKey")&&item.optString("stopKey").startsWith("fixed:")) {
                    val old=item.optString("stopKey").removePrefix("fixed:")
                    item.put("stopKey","fixed:"+(fixedIdMap[old]?:old))
                }
                val sig=signature(item)
                if(known.add(sig)) current.put(item)
            }
            prefs.edit().putString(prefKey,current.toString()).apply()
        }
        mergeHistory("delivery_confirmations","deliveryLearning"){it.optString("routeId")+"|"+it.optString("stopKey")+"|"+it.optString("confirmedAt")+"|"+it.optString("code")}
        mergeHistory("fixed_stop_confirmations","fixedLearning"){it.optString("routeId")+"|"+it.optString("fixedStopId")+"|"+it.optString("confirmedAt")}
        mergeHistory("gps_observations","gpsLearning"){it.optString("routeId")+"|"+it.optString("time")+"|"+it.optString("latitude")+"|"+it.optString("longitude")}
        val service=runCatching{JSONObject(prefs.getString("stop_service_stats","{}")?:"{}")}.getOrDefault(JSONObject())
        val learning=parsed.optJSONArray("serviceLearning")?:JSONArray()
        for(i in 0 until learning.length()) {
            val item=learning.optJSONObject(i)?:continue
            var stopKey=item.optString("stopKey")
            if(stopKey.startsWith("fixed:")) { val old=stopKey.removePrefix("fixed:");stopKey="fixed:"+(fixedIdMap[old]?:old) }
            val key=target.id+"::"+stopKey
            val old=service.optJSONObject(key)
            val oldCount=old?.optInt("samples",0)?:0
            val newCount=item.optInt("samples",0)
            val oldAvg=old?.optDouble("averageMinutes",0.0)?:0.0
            val newAvg=item.optDouble("averageMinutes",0.0)
            val total=oldCount+newCount
            if(total>0) service.put(key,JSONObject().put("samples",total).put("averageMinutes",((oldAvg*oldCount)+(newAvg*newCount))/total).put("updatedAt",System.currentTimeMillis()))
        }
        prefs.edit().putString("stop_service_stats",service.toString()).apply()
        saveData()
        Toast.makeText(this,"Dados incorporados à rota "+target.name+" sem substituir o aprendizado existente.",Toast.LENGTH_LONG).show()
        render()
    }

    private fun importRouteJson(raw: String, targetRouteId: String? = null) {
        val jsonText = raw.trim().substringAfter("ROTAFACIL_ROUTE_V1", raw.trim()).trim()
        val parsed = runCatching { JSONObject(jsonText) }.getOrNull()
        if (parsed == null || parsed.optString("app") != "ROTA_FACIL" || parsed.optInt("version") != 1 || !parsed.has("route")) {
            Toast.makeText(this, "Arquivo inválido. Selecione um arquivo .rotafacil.json exportado pelo Rota Fácil.", Toast.LENGTH_LONG).show()
            return
        }
        if(targetRouteId!=null) {
            val target=routes.firstOrNull{it.id==targetRouteId}
            if(target==null) { Toast.makeText(this,"A rota de destino não está mais cadastrada.",Toast.LENGTH_LONG).show();return }
            runCatching { mergeRouteDataIntoExisting(parsed,target) }.onFailure { Toast.makeText(this,it.message?:"Falha ao incorporar dados.",Toast.LENGTH_LONG).show() }
            return
        }
        runCatching {
            val source = parsed.getJSONObject("route")
            val newId = UUID.randomUUID().toString()
            val importedRoute = RoutePlan(newId, source.getString("name"), source.getString("startStreet"), source.getString("startCep"), source.getString("startNumber"), source.getString("endStreet"), source.getString("endCep"), source.getString("endNumber"))
            val baseName = importedRoute.name
            var suffix = 2
            var uniqueName = baseName
            while (routes.any { it.name.equals(uniqueName, true) }) {
                uniqueName = baseName + " (" + suffix + ")"
                suffix++
            }
            val finalRoute = importedRoute.copy(name = uniqueName)
            val fixedIdMap = mutableMapOf<String, String>()
            val fixedJson = parsed.optJSONArray("dailyPoints") ?: parsed.optJSONArray("fixedStops") ?: JSONArray()
            for (i in 0 until fixedJson.length()) {
                val item = fixedJson.getJSONObject(i)
                val oldId = item.optString("id")
                val newFixedId = UUID.randomUUID().toString()
                fixedIdMap[oldId] = newFixedId
                fixedStops.add(FixedStop(newFixedId, newId, item.optString("name"), item.optString("address"), item.optString("number"), item.optString("cep"), item.optString("startTime", "08:00"), item.optString("endTime", "09:00")))
            }
            val segmentJson = parsed.optJSONArray("segments") ?: JSONArray()
            for (i in 0 until segmentJson.length()) {
                val item = segmentJson.getJSONObject(i)
                segments.add(RouteSegment(UUID.randomUUID().toString(), newId, item.optString("cep"), item.optString("street"), item.optInt("first"), item.optInt("last"), item.optString("direction", "Crescente"), item.optString("parity", "Ambos")))
            }
            routes.add(finalRoute)
            val coordinateJson = parsed.optJSONObject("coordinates") ?: JSONObject()
            val currentCoordinates = runCatching { JSONObject(prefs.getString("stop_coordinates", "{}") ?: "{}") }.getOrDefault(JSONObject())
            val keys = coordinateJson.keys()
            while (keys.hasNext()) {
                val oldKey = keys.next()
                val newKey = when {
                    oldKey.startsWith("fixed:") -> "fixed:" + (fixedIdMap[oldKey.removePrefix("fixed:")] ?: oldKey.removePrefix("fixed:"))
                    oldKey.startsWith("route-start:") -> "route-start:" + newId
                    oldKey.startsWith("route-end:") -> "route-end:" + newId
                    else -> oldKey
                }
                currentCoordinates.put(newKey, coordinateJson.getJSONObject(oldKey))
            }
            prefs.edit().putString("stop_coordinates", currentCoordinates.toString()).apply()
            fun appendLearning(prefKey: String, arrayKey: String, remapFixed: Boolean = false) {
                val target = JSONArray(prefs.getString(prefKey, "[]"))
                val incoming = parsed.optJSONArray(arrayKey) ?: JSONArray()
                for (i in 0 until incoming.length()) {
                    val item = JSONObject(incoming.getJSONObject(i).toString()).put("routeId", newId)
                    if (remapFixed && item.has("fixedStopId")) item.put("fixedStopId", fixedIdMap[item.optString("fixedStopId")] ?: item.optString("fixedStopId"))
                    target.put(item)
                }
                prefs.edit().putString(prefKey, target.toString()).apply()
            }
            appendLearning("delivery_confirmations", "deliveryLearning")
            appendLearning("fixed_stop_confirmations", "fixedLearning", true)
            appendLearning("gps_observations", "gpsLearning")
            val importedServiceStats = runCatching { JSONObject(prefs.getString("stop_service_stats", "{}") ?: "{}") }.getOrDefault(JSONObject())
            val serviceLearning = parsed.optJSONArray("serviceLearning") ?: JSONArray()
            for (i in 0 until serviceLearning.length()) {
                val item = serviceLearning.optJSONObject(i) ?: continue
                var stopKey = item.optString("stopKey")
                if (stopKey.startsWith("fixed:")) {
                    val oldFixedId = stopKey.removePrefix("fixed:")
                    stopKey = "fixed:" + (fixedIdMap[oldFixedId] ?: oldFixedId)
                }
                importedServiceStats.put(newId + "::" + stopKey, JSONObject()
                    .put("samples", item.optInt("samples", 0))
                    .put("averageMinutes", item.optDouble("averageMinutes", 5.0))
                    .put("updatedAt", System.currentTimeMillis()))
            }
            prefs.edit().putString("stop_service_stats", importedServiceStats.toString()).apply()
            saveData()
            render()
            Toast.makeText(this, "Novo roteiro importado. Selecione-o no cabeçalho quando quiser colocá-lo em operação.", Toast.LENGTH_LONG).show()
        }.onFailure {
            Toast.makeText(this, it.message ?: "Não foi possível importar o roteiro.", Toast.LENGTH_LONG).show()
        }
    }

    private fun handleRouteFileImport(uri: Uri?) {
        if (uri == null) return
        val raw = runCatching { contentResolver.openInputStream(uri)?.bufferedReader(Charsets.UTF_8)?.use { it.readText() } }.getOrNull()
        if (raw.isNullOrBlank()) {
            Toast.makeText(this, "Não foi possível ler o arquivo selecionado.", Toast.LENGTH_LONG).show()
            return
        }
        importRouteJson(raw, importRouteTargetId)
        importRouteTargetId = null
    }
    private fun deleteRoute(route: RoutePlan) {
        val removedFixedIds = fixedStops.filter { it.routeId == route.id }.map { it.id }
        routes.removeAll { it.id == route.id }
        fixedStops.removeAll { it.routeId == route.id }
        segments.removeAll { it.route == route.id }
        fun withoutRoute(key: String): String {
            val source = JSONArray(prefs.getString(key, "[]"))
            val filtered = JSONArray()
            for (i in 0 until source.length()) {
                val item = source.optJSONObject(i) ?: continue
                if (item.optString("routeId") != route.id) filtered.put(item)
            }
            return filtered.toString()
        }
        val editor = prefs.edit()
            .putString("delivery_confirmations", withoutRoute("delivery_confirmations"))
            .putString("fixed_stop_confirmations", withoutRoute("fixed_stop_confirmations"))
            .putString("gps_observations", withoutRoute("gps_observations"))
            .remove("deliveries_route_" + route.id)
        val coords = runCatching { JSONObject(prefs.getString("stop_coordinates", "{}") ?: "{}") }.getOrDefault(JSONObject())
        val history = JSONArray(prefs.getString("delivery_confirmations", "[]"))
        for (i in 0 until history.length()) history.optJSONObject(i)?.takeIf { it.optString("routeId") == route.id }?.optString("stopKey")?.let { coords.remove(it) }
        removedFixedIds.forEach { coords.remove("fixed:" + it) }
        editor.putString("stop_coordinates", coords.toString())
        if (selectedRouteId == route.id) {
            selectedRouteId = routes.firstOrNull()?.id
            loadDeliveriesForRoute(selectedRouteId)
            editor.putString("selected_route_id", selectedRouteId ?: "")
        }
        editor.apply()
        saveData()
        render()
    }

    private fun selectedRoutePage(route: RoutePlan) {
        showStyledMenu("Rota "+route.name,listOf("Pontos Diários","Editar","Excluir","Compartilhar","Importar dados","Receber coordenadas")) { which ->
            when(which) {
                0 -> manageFixedStops(route.id)
                1 -> addRoute(route)
                2 -> AlertDialog.Builder(dialogContext()).setMessage("Excluir a rota "+route.name+"?").setNegativeButton("Cancelar",null).setPositiveButton("Excluir") { _,_ -> deleteRoute(route) }.show()
                3 -> shareRoute(route)
                4 -> { importRouteTargetId=route.id; importRouteDialog() }
                5 -> { coordinateImportRouteId=route.id; importRouteCoordinates() }
            }
        }
    }

    private fun addRoute(existing: RoutePlan? = null) {
        if(existing!=null) { configureRoute(existing); return }
        val name=EditText(this).apply{hint="Nome da rota (ex.: 303)";textSize=16f;setSingleLine(true)}
        val form=LinearLayout(this).apply{orientation=LinearLayout.VERTICAL;setPadding(dp(18),dp(8),dp(18),0);addView(name)}
        AlertDialog.Builder(dialogContext()).setTitle("Nova rota").setView(form).setNegativeButton("Cancelar",null)
            .setPositiveButton("Criar") { _,_ ->
                val value=name.text.toString().trim()
                if(value.isBlank()){Toast.makeText(this,"Informe o nome da rota.",Toast.LENGTH_LONG).show();return@setPositiveButton}
                if(routes.any{it.name.equals(value,true)}){Toast.makeText(this,"Já existe uma rota com esse nome.",Toast.LENGTH_LONG).show();return@setPositiveButton}
                val route=RoutePlan(UUID.randomUUID().toString(),value,"","","","","","")
                routes.add(route);saveData();configureRoute(route)
            }.show()
    }

    private fun configureRoute(route: RoutePlan) {
        val ss=EditText(this).apply{hint="Logradouro inicial";setText(route.startStreet)}
        val sc=EditText(this).apply{hint="CEP inicial";setText(route.startCep);inputType=2}
        val sn=EditText(this).apply{hint="Número inicial";setText(route.startNumber)}
        val es=EditText(this).apply{hint="Logradouro final";setText(route.endStreet)}
        val ec=EditText(this).apply{hint="CEP final";setText(route.endCep);inputType=2}
        val en=EditText(this).apply{hint="Número final";setText(route.endNumber)}
        val startMap=modernButton("⌖  Marcar referência inicial",{launchGoogleMapsPicker("Referência inicial",stopCoordinates["route-start:"+route.id],"route-start:"+route.id)})
        val endMap=modernButton("⌖  Marcar referência final",{launchGoogleMapsPicker("Referência final",stopCoordinates["route-end:"+route.id],"route-end:"+route.id)})
        val form=LinearLayout(this).apply{orientation=LinearLayout.VERTICAL;setPadding(dp(16),dp(6),dp(16),0)
            addView(label("REFERÊNCIA INICIAL",12f,secondaryTextColor,true));addView(ss);addView(sc);addView(sn);addView(startMap)
            addView(label("REFERÊNCIA FINAL",12f,secondaryTextColor,true));addView(es);addView(ec);addView(en);addView(endMap)}
        AlertDialog.Builder(dialogContext()).setTitle("Configurar rota "+route.name).setView(ScrollView(this).apply{addView(form)})
            .setNegativeButton("Fechar",null).setNeutralButton("Trechos") { _,_ -> manageRouteSegments(route) }
            .setPositiveButton("Salvar") { _,_ ->
                val updated=route.copy(startStreet=ss.text.toString().trim(),startCep=sc.text.toString().trim(),startNumber=sn.text.toString().trim(),endStreet=es.text.toString().trim(),endCep=ec.text.toString().trim(),endNumber=en.text.toString().trim())
                routes.removeAll{it.id==route.id};routes.add(updated);saveData()
                Toast.makeText(this,"Referências salvas.",Toast.LENGTH_SHORT).show()
            }.show()
    }

    private fun manageRouteSegments(route: RoutePlan) {
        val dialog=android.app.Dialog(dialogContext())
        val outer=LinearLayout(this).apply{orientation=LinearLayout.VERTICAL;setPadding(dp(16),dp(14),dp(16),dp(14));background=rounded(screenColor,18)}
        outer.addView(label("Trechos • Rota "+route.name,18f,primaryTextColor,true))
        val list=LinearLayout(this).apply{orientation=LinearLayout.VERTICAL}
        fun refresh() {
            list.removeAllViews()
            val items=segments.filter{it.route==route.id}
            items.forEach { segment ->
                list.addView(modernButton(segment.street+" • "+segment.first+"–"+segment.last+" • "+segment.direction+" • "+segment.parity,{
                    showStyledMenu(segment.street,listOf("Editar","Excluir")) { action ->
                        if(action==0) addSegment(segment,route.id)
                        else AlertDialog.Builder(dialogContext()).setMessage("Excluir este trecho?").setNegativeButton("Cancelar",null).setPositiveButton("Excluir"){_,_->segments.removeAll{it.id==segment.id};saveData();refresh()}.show()
                    }
                }),LinearLayout.LayoutParams(-1,dp(48)).apply{bottomMargin=dp(6)})
            }
            if(items.isEmpty()) list.addView(label("Nenhum trecho cadastrado.",13f,secondaryTextColor))
        }
        refresh()
        outer.addView(ScrollView(this).apply{addView(list)},LinearLayout.LayoutParams(-1,0,1f))
        outer.addView(modernButton("+ Adicionar trecho",{dialog.dismiss();addSegment(null,route.id)},true),LinearLayout.LayoutParams(-1,dp(46)).apply{topMargin=dp(8)})
        outer.addView(modernButton("Fechar",{dialog.dismiss()}),LinearLayout.LayoutParams(-1,dp(40)).apply{topMargin=dp(6)})
        dialog.setContentView(outer);dialog.show();dialog.window?.setBackgroundDrawableResource(android.R.color.transparent)
        dialog.window?.setLayout((resources.displayMetrics.widthPixels*.90f).toInt(),(resources.displayMetrics.heightPixels*.78f).toInt())
    }

    private fun startDistribution(route: RoutePlan) {
        if (deliveries.isEmpty() || prefs.getString("loaded_route_id", null) != route.id) {
            AlertDialog.Builder(dialogContext()).setMessage("Carregue o PDF deste roteiro antes de iniciar a distribuição.")
                .setNegativeButton("Cancelar", null).setPositiveButton("Carregar PDF") { _, _ -> choosePdf(route.id) }.show()
            return
        }
        startRouteId = route.id
        if (android.os.Build.VERSION.SDK_INT >= 23 && checkSelfPermission(android.Manifest.permission.ACCESS_FINE_LOCATION) != android.content.pm.PackageManager.PERMISSION_GRANTED && checkSelfPermission(android.Manifest.permission.ACCESS_COARSE_LOCATION) != android.content.pm.PackageManager.PERMISSION_GRANTED) { requestPermissions(arrayOf(android.Manifest.permission.ACCESS_FINE_LOCATION, android.Manifest.permission.ACCESS_COARSE_LOCATION), 731); return }
        locateAndOpenMaps(route)
    }

    private fun locateAndOpenMaps(route: RoutePlan) {
        val manager = getSystemService(LOCATION_SERVICE) as android.location.LocationManager
        val loc = runCatching { manager.getProviders(true).mapNotNull { p -> runCatching { manager.getLastKnownLocation(p) }.getOrNull() }.maxByOrNull { it.time } }.getOrNull()
        if (loc == null) { Toast.makeText(this, "GPS sem posição recente. Ative a localização e tente novamente.", Toast.LENGTH_LONG).show(); return }
        activeRoute = route
        saveGpsSample(route.id, loc)
        if (prefs.getBoolean("rute_enabled", false)) {
            if (android.os.Build.VERSION.SDK_INT >= 23 &&
                checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
                requestPermissions(arrayOf(android.Manifest.permission.RECORD_AUDIO), 736)
            } else {
                startVoiceWakeService(route.id)
            }
        } else {
            stopService(Intent(this, VoiceWakeService::class.java))
        }
        val serviceIntent = Intent(this, GpsLearningService::class.java).putExtra("route_id", route.id)
        if (android.os.Build.VERSION.SDK_INT >= 26) startForegroundService(serviceIntent) else startService(serviceIntent)
        showDistribution(route, loc)
    }

    private fun startVoiceWakeService(routeId: String) {
        if (!prefs.getBoolean("rute_enabled", false)) return
        prefs.edit().putString("voice_route_id", routeId).apply()
        val intent = Intent(this, VoiceWakeService::class.java).putExtra("route_id", routeId)
        runCatching {
            if (android.os.Build.VERSION.SDK_INT >= 26) startForegroundService(intent) else startService(intent)
        }.onFailure {
            Toast.makeText(this, "Não foi possível iniciar o assistente de voz: " + (it.message ?: "erro do Android"), Toast.LENGTH_LONG).show()
        }
    }

    private fun voiceNormalize(value: String): String =
        java.text.Normalizer.normalize(value.lowercase(Locale.ROOT), java.text.Normalizer.Form.NFD)
            .replace(Regex("\\p{Mn}+"), "").replace(Regex("[^a-z0-9 ]"), " ")
            .replace(Regex("\\s+"), " ").trim()

    private fun voicePendingGroups(): List<List<Delivery>> =
        deliveries.filter { !it.completed }
            .groupBy { deliveryAddressKey(it.address, it.number, it.cep) }
            .values.sortedBy { group -> stopOrder[stopKey(group)] ?: Int.MAX_VALUE }

    private fun voicePendingStops(route: RoutePlan): List<VoiceStop> {
        val result = mutableListOf<VoiceStop>()
        voicePendingGroups().forEach { group ->
            result.add(VoiceStop(stopKey(group), voiceAddress(group), group, null))
        }
        fixedStops.filter { it.routeId == route.id && !isFixedStopConfirmed(it) }.forEach { fixed ->
            result.add(VoiceStop(
                "fixed:" + fixed.id,
                listOf(fixed.address, fixed.number, fixed.cep).filter { it.isNotBlank() }.joinToString(", ")
                    .ifBlank { fixed.name },
                emptyList(),
                fixed
            ))
        }
        return result.sortedBy { stopOrder[it.key] ?: Int.MAX_VALUE }
    }

    private fun navigateVoiceStop(stop: VoiceStop) {
        if (stop.fixed != null) navigateToFixedStop(stop.fixed)
        else navigateToStop(stop.deliveries)
    }

    private fun confirmVoiceStop(stop: VoiceStop, route: RoutePlan): Boolean {
        if (stop.fixed != null) {
            confirmFixedStop(stop.fixed, route)
            return isFixedStopConfirmed(stop.fixed)
        }
        if (stop.deliveries.isEmpty()) return false
        confirmStop(stop.deliveries, route)
        return stop.deliveries.all { item -> deliveries.firstOrNull { it.id == item.id }?.completed == true }
    }

    private fun persistVoiceStopOrder(stops: List<VoiceStop>) {
        val order = JSONObject()
        stopOrder.clear()
        stops.forEachIndexed { index, stop ->
            order.put(stop.key, index)
            stopOrder[stop.key] = index
            stop.deliveries.forEach { item ->
                order.put(item.id, index)
                stopOrder[item.id] = index
            }
        }
        val routeId = activeRoute?.id ?: selectedRouteId
        if (!routeId.isNullOrBlank()) {
            val cache = runCatching { JSONObject(prefs.getString("route_plan_cache_" + routeId, "{}") ?: "{}") }
                .getOrDefault(JSONObject())
            cache.put("order", order).put("savedAt", System.currentTimeMillis())
            prefs.edit().putString("route_plan_cache_" + routeId, cache.toString()).apply()
        }
    }

    private fun reliableVoiceLocation(): android.location.Location? {
        val location = currentDeviceLocation() ?: return null
        val age = System.currentTimeMillis() - location.time
        if (age !in 0..120_000L || !location.accuracy.isFinite() || location.accuracy > 50f) return null
        return location
    }

    private fun voiceAddress(group: List<Delivery>): String {
        val first = group.firstOrNull() ?: return "endereço indisponível"
        return listOf(first.address, first.number, first.cep).filter { it.isNotBlank() }.joinToString(", ")
            .ifBlank { "endereço não informado" }
    }

    private fun persistVoiceOrder(groups: List<List<Delivery>>) {
        val order = JSONObject()
        groups.forEachIndexed { index, group -> group.forEach { order.put(it.id, index) } }
        stopOrder.clear()
        groups.forEachIndexed { index, group -> group.forEach { stopOrder[it.id] = index } }
        val routeId = activeRoute?.id ?: selectedRouteId
        if (!routeId.isNullOrBlank()) {
            val cache = runCatching { JSONObject(prefs.getString("route_plan_cache_" + routeId, "{}") ?: "{}") }
                .getOrDefault(JSONObject())
            cache.put("order", order).put("savedAt", System.currentTimeMillis())
            prefs.edit().putString("route_plan_cache_" + routeId, cache.toString()).apply()
        }
    }

    private fun updateRouteForVoice(route: RoutePlan) {
        val before = prefs.getLong("route_eta_updated_" + route.id, 0L)
        prefs.edit().putBoolean("route_gps_origin_" + route.id, true).apply()
        centerMapOnCurrentLocation()
        refreshStopDistances()
        val startedAt = System.currentTimeMillis()
        val handler = android.os.Handler(android.os.Looper.getMainLooper())
        val poll = object : Runnable {
            override fun run() {
                if (!distanceLookupRunning) {
                    val updatedAt = prefs.getLong("route_eta_updated_" + route.id, 0L)
                    val pending = voicePendingStops(route)
                    val response = when {
                        updatedAt > before && pending.isEmpty() ->
                            "Rota atualizada! Todas as entregas e pontos diários foram concluídos."
                        updatedAt > before -> {
                            val next = pending.first()
                            val distance = userStopDistances[next.key]?.let { distanceLabel(it) } ?: "distância indisponível"
                            val objects = if (next.objectCount > 0) " Há " + next.objectCount + " objetos nessa parada." else ""
                            "Rota atualizada! A próxima parada é " + next.address + ". Fica a " + distance + "." + objects
                        }
                        else -> "Não foi possível atualizar sua rota neste momento. Sua sequência atual foi mantida. Podemos tentar novamente daqui a pouco."
                    }
                    sendBroadcast(Intent(VoiceWakeService.ACTION_RESPONSE).setPackage(packageName)
                        .putExtra("response", response).putExtra("priority", 1).putExtra("ttl_ms", 60000L))
                } else if (System.currentTimeMillis() - startedAt >= 45000L) {
                    sendBroadcast(Intent(VoiceWakeService.ACTION_RESPONSE).setPackage(packageName)
                        .putExtra("response", "A atualização está demorando mais que o esperado. Mantive sua rota atual e você pode tentar novamente daqui a pouco.")
                        .putExtra("priority", 1).putExtra("ttl_ms", 60000L))
                } else {
                    handler.postDelayed(this, 400L)
                }
            }
        }
        handler.postDelayed(poll, 400L)
    }

    private fun handleVoiceCommand(rawCommand: String): String {
        val command = voiceNormalize(rawCommand)
        val route = activeRoute ?: routes.firstOrNull { it.id == selectedRouteId }
            ?: return "Não há uma rota ativa no momento."
        val stops = voicePendingStops(route)

        val awaitingDisambiguation = voicePendingDisambiguation
        if (awaitingDisambiguation != null) {
            val choice = when (command) {
                "primeira", "a primeira", "um", "uma", "1" -> 0
                "segunda", "a segunda", "dois", "duas", "2" -> 1
                "terceira", "a terceira", "tres", "3" -> 2
                "quarta", "a quarta", "quatro", "4" -> 3
                "quinta", "a quinta", "cinco", "5" -> 4
                else -> -1
            }
            if (choice !in awaitingDisambiguation.indices) {
                if (command == "cancelar" || command == "cancela" || command == "nao") {
                    voicePendingDisambiguation = null
                    return "Tudo bem. Não iniciei nenhuma navegação."
                }
                return "Não identifiquei a opção. Diga primeira, segunda ou a posição desejada."
            }
            val target = awaitingDisambiguation[choice]
            voicePendingDisambiguation = null
            navigateVoiceStop(target)
            return "Encontrei. Navegando para " + target.address + "."
        }

        val awaiting = voicePendingConfirmation
        if (awaiting != null) {
            if (command == "sim" || command == "confirmo" || command == "pode confirmar") {
                voicePendingConfirmation = null
                val fixedToken = awaiting.firstOrNull { it.startsWith("fixed:") }
                if (fixedToken != null) {
                    val fixed = fixedStops.firstOrNull { "fixed:" + it.id == fixedToken && it.routeId == route.id && !isFixedStopConfirmed(it) }
                        ?: return "Não encontrei mais esse ponto diário pendente. Nenhuma baixa foi realizada."
                    confirmFixedStop(fixed, route)
                    return if (isFixedStopConfirmed(fixed)) "Ponto diário confirmado com sucesso!"
                        else "Não consegui confirmar o ponto diário. Verifique o sinal do GPS e tente novamente."
                }
                val selected = awaiting.mapNotNull { id -> deliveries.firstOrNull { it.id == id && !it.completed } }
                if (selected.isEmpty()) return "Não encontrei mais essa parada pendente. Nenhuma entrega foi confirmada."
                confirmStop(selected, route)
                return if (selected.all { item -> deliveries.firstOrNull { it.id == item.id }?.completed == true })
                    "Parada confirmada com sucesso!"
                else "Não consegui confirmar a entrega. Verifique o sinal do GPS e tente novamente."
            }
            if (command == "nao" || command == "cancela" || command == "cancelar") {
                voicePendingConfirmation = null
                return "Tudo bem. A parada continua pendente."
            }
            return "Preciso que você diga sim para confirmar ou não para cancelar."
        }

        if (command in setOf("atualizar", "atualizar rota", "recalcular", "recalcular rota", "atualiza a rota")) {
            if (!prefs.getBoolean("location_enabled", true)) {
                return "A localização está desativada no Rota Fácil. Ative-a nas configurações para atualizar a rota pelo GPS."
            }
            val rawLocation = currentDeviceLocation()
                ?: return "Não consegui atualizar sua rota porque estou sem sinal de GPS. Verifique se a localização do celular está ativada e tente novamente."
            reliableVoiceLocation()
                ?: return if (rawLocation.accuracy > 50f) "O sinal do GPS está fraco e não consigo determinar sua localização com segurança. Aguarde um pouco e tente novamente."
                    else "A localização do GPS está desatualizada. Aguarde uma posição recente e tente novamente."
            if (stops.isEmpty()) return "Sua rota já está concluída! Não há paradas pendentes."
            updateRouteForVoice(route)
            return "Atualizando sua rota a partir da sua localização atual."
        }

        if (command in setOf("proxima", "proxima parada", "repetir", "repetir proxima", "qual a proxima", "qual e a proxima", "qual o proximo endereco") ||
            command.contains("qual o proximo endereco") || command.contains("proxima parada") ||
            command.contains("qual e o proximo") || command.contains("me fala a proxima")) {
            val next = stops.firstOrNull() ?: return "Parabéns! Todas as entregas e pontos diários da rota foram concluídos."
            val distance = userStopDistances[next.key]?.let { distanceLabel(it) } ?: "distância indisponível"
            if (command.contains("qual o proximo endereco") || command.contains("qual e o proximo") || command.contains("qual a proxima") || command.contains("me fala a proxima")) return "A próxima parada é " + next.address + "."
            val objectText = if (next.objectCount > 0) " Há " + next.objectCount + " objetos nesse endereço." else ""
            return "A próxima parada é " + next.address + ". Fica a " + distance + "." + objectText
        }

        val navigationPrefixes = listOf("navegar para ", "navega para ", "ir para ", "vamos para ", "me leva para ", "me leve para ", "seguir para ")
        val navigationPrefix = navigationPrefixes.firstOrNull { command.startsWith(it) }
        if (command == "navegar" || command == "navega" || command == "ir" || navigationPrefix != null) {
            if (stops.isEmpty()) return "Não há paradas pendentes para navegar."
            val phrase = navigationPrefix?.let { command.removePrefix(it).trim() }.orEmpty()
            val target = if (phrase.isBlank()) stops.first()
                else phrase.toIntOrNull()?.takeIf { it in 1..5 }?.let { stops.getOrNull(it - 1) }
                    ?: stops.firstOrNull { voiceNormalize(it.address).contains(phrase) }
            if (target == null) {
                val matches = stops.filter { voiceNormalize(it.address).contains(phrase) }
                if (matches.size > 1) {
                    voicePendingDisambiguation = matches.take(5)
                    return "Encontrei " + matches.size + " paradas com esse endereço. Diga primeira, segunda, terceira ou a posição desejada."
                }
                return if (phrase.toIntOrNull() != null) "Não encontrei essa posição entre as cinco primeiras paradas."
                    else "Não encontrei esse endereço entre as paradas pendentes. Confira o endereço e tente novamente."
            }
            navigateVoiceStop(target)
            val position = stops.indexOfFirst { it.key == target.key } + 1
            return "Vamos lá! Navegando para a parada " + position + ": " + target.address + "."
        }

        if (command in setOf("chegamos", "cheguei", "estou aqui", "chegamos aqui", "cheguei no endereco", "cheguei ao destino")) {
            val key = prefs.getString("active_navigation_stop_key", "").orEmpty()
            if (key.isBlank()) return "Não há um destino de navegação ativo. Diga navegar para uma parada primeiro."
            val target = stops.firstOrNull { it.key == key }
                ?: return "O destino ativo não está mais pendente. Não confirmei nenhuma entrega."
            if (confirmVoiceStop(target, route)) {
                prefs.edit().remove("active_navigation_stop_key").apply()
                return if (target.fixed != null) "Ponto diário confirmado! Podemos seguir para a próxima."
                    else "Entrega confirmada! Podemos seguir para a próxima."
            }
            return "Não consegui confirmar a parada. Verifique se o GPS está confiável. Ela continua pendente."
        }

        val confirmMatch = Regex("^confirmar ([1-5])$").find(command)
        if (confirmMatch != null) {
            val index = confirmMatch.groupValues[1].toInt() - 1
            val target = stops.getOrNull(index) ?: return "Não há uma parada nessa posição."
            voicePendingConfirmation = if (target.fixed != null) listOf("fixed:" + target.fixed.id)
                else target.deliveries.map { it.id }
            return "Você deseja confirmar a parada " + (index + 1) + ", " + target.address +
                "? Diga sim para confirmar ou não para cancelar."
        }

        if (command in setOf("pular essa", "pular", "deixa essa", "deixar essa para depois", "passar essa", "proxima entrega")) {
            if (stops.isEmpty()) return "Não há paradas pendentes para pular."
            persistVoiceStopOrder(stops.drop(1) + listOf(stops.first()))
            render()
            return "Tudo bem! Vou deixar essa entrega para depois e seguir para a próxima."
        }

        if (command == "voltar uma" || command == "voltar") {
            val previousKey = prefs.getString("last_navigation_stop_key", "").orEmpty()
            val previous = stops.firstOrNull { it.key == previousKey }
                ?: return "Não há uma parada anterior registrada nesta navegação."
            return "A parada anterior foi " + previous.address +
                ". A sequência e a navegação atual foram mantidas."
        }

        if (command == "cancelar navegacao") {
            prefs.edit().remove("active_navigation_stop_key").apply()
            return "Destino ativo da Rute cancelado. Se o Google Maps estiver aberto, encerre a navegação nele. A entrega continua pendente na sua rota."
        }

        if (command == "quanto falta" || command.contains("quantos objetos faltam") || command.contains("quantos objetos") || command.contains("quantas entregas faltam") || command == "o que falta") {
            val objects = stops.sumOf { it.objectCount }
            return if (stops.isEmpty()) "Parabéns! Todas as entregas e pontos diários da rota foram concluídos."
                else "Você ainda tem " + objects + " objetos para entregar, distribuídos em " + stops.size + " paradas."
        }

        if (command == "resumo da rota" || command == "resumo" || command == "como esta a rota" || command == "situacao da rota") {
            if (stops.isEmpty()) return "Sua rota foi concluída! Não há mais paradas pendentes."
            return "Você tem " + stops.size + " paradas e " + stops.sumOf { it.objectCount } +
                " objetos restantes. A próxima parada é " + stops.first().address + "."
        }

        if (command in setOf("tem algo perto", "tem alguma coisa perto", "tem entrega perto", "tem parada perto", "o que tem por perto")) {
            if (reliableVoiceLocation() == null) {
                return "Estou sem sinal de GPS confiável. Não vou informar distâncias de proximidade até a localização ser atualizada."
            }
            val near = stops.mapNotNull { stop ->
                userStopDistances[stop.key]?.takeIf { it.isFinite() && it >= 0f && it <= 1000f }
                    ?.let { stop to it }
            }.sortedBy { it.second }.take(3)
            if (near.isEmpty()) {
                val next = stops.firstOrNull() ?: return "Não há paradas pendentes."
                val distance = userStopDistances[next.key]?.let { distanceLabel(it) } ?: "distância indisponível"
                return "Não encontrei outras paradas próximas. A próxima da sua lista fica na " +
                    next.address + ", a " + distance + "."
            }
            return "Encontrei " + near.size + " paradas próximas: " + near.joinToString(". ") {
                it.first.address + ", a " + distanceLabel(it.second)
            } + "."
        }

        if (command in setOf("onde estamos", "onde eu estou", "qual minha localizacao", "onde estou")) {
            val location = reliableVoiceLocation()
                ?: return "Estou sem sinal de GPS confiável e não consigo determinar sua localização com segurança."
            return runCatching {
                @Suppress("DEPRECATION")
                val result = android.location.Geocoder(this, Locale("pt", "BR"))
                    .getFromLocation(location.latitude, location.longitude, 1)?.firstOrNull()
                if (result == null) "Estamos na posição atual do GPS, mas o nome da rua não está disponível."
                else "Estamos próximos à " + listOfNotNull(result.thoroughfare, result.subThoroughfare)
                    .filter { it.isNotBlank() }.joinToString(", ").ifBlank { result.getAddressLine(0).orEmpty() } +
                    (result.subLocality?.let { ", no bairro " + it } ?: "") + "."
            }.getOrDefault("Não consegui identificar a rua neste momento.")
        }

        return "Não entendi esse comando. Pode repetir, por favor?"
    }

    private fun saveGpsSample(routeId: String, loc: android.location.Location) {
        if (loc.accuracy > 100f) return
        val samples = JSONArray(prefs.getString("gps_observations", "[]"))
        val last = if (samples.length() > 0) samples.optJSONObject(samples.length() - 1) else null
        if (last != null && last.optString("routeId") == routeId && System.currentTimeMillis() - last.optLong("time") < 30000L) return
        samples.put(JSONObject().put("routeId", routeId).put("lat", loc.latitude).put("lon", loc.longitude).put("accuracy", loc.accuracy).put("time", loc.time))
        while (samples.length() > 5000) samples.remove(0)
        prefs.edit().putString("gps_observations", samples.toString()).apply()
    }

    private fun showDistribution(route: RoutePlan, loc: android.location.Location) {
        // A distribuição permanece no dashboard; mapa e paradas são exibidos
        // na página principal, sem abrir uma tela paralela.
        activeRoute = route
        selectedRouteId = route.id
        saveGpsSample(route.id, loc)
        lastAutoRecalcLocation = android.location.Location(loc)
        lastAutoRecalcAt = System.currentTimeMillis()
        render()
        content.post { refreshApproachDistances() }
    }

    private fun confirmDelivery(item: Delivery, route: RoutePlan) {
        val manager = getSystemService(LOCATION_SERVICE) as android.location.LocationManager
        val location = runCatching {
            manager.getProviders(true).mapNotNull { provider ->
                runCatching { manager.getLastKnownLocation(provider) }.getOrNull()
            }.filter { it.accuracy <= 100f }.maxByOrNull { it.time }
        }.getOrNull()
        if (location == null) {
            Toast.makeText(this, "Não foi possível obter uma posição GPS confiável. Aguarde o GPS e tente novamente.", Toast.LENGTH_LONG).show()
            return
        }
        val confirmations = JSONArray(prefs.getString("delivery_confirmations", "[]"))
        val key = listOf(item.address.trim().lowercase(Locale.ROOT), item.number.trim().lowercase(Locale.ROOT), item.cep.trim()).joinToString("|")
        val today = java.text.SimpleDateFormat("yyyyMMdd", Locale.ROOT).format(java.util.Date())
        val todayStops = (0 until confirmations.length()).mapNotNull { i -> confirmations.optJSONObject(i) }
            .filter { it.optString("routeId") == route.id && it.optString("dayKey") == today }
            .map { it.optString("stopKey") }.filter { it.isNotBlank() }.distinct()
        val learnedSequence = todayStops.size
        confirmations.put(JSONObject()
            .put("deliveryId", item.id)
            .put("routeId", route.id)
            .put("routeName", route.name)
            .put("stopKey", key)
            .put("dayKey", today)
            .put("sequenceIndex", todayStops.indexOf(key).takeIf { it >= 0 } ?: learnedSequence)
            .put("code", item.code)
            .put("address", item.address)
            .put("number", item.number)
            .put("cep", item.cep)
            .put("latitude", location.latitude)
            .put("longitude", location.longitude)
            .put("accuracy", location.accuracy)
            .put("confirmedAt", System.currentTimeMillis())
            .put("referenceStart", route.startStreet + ", " + route.startNumber + ", " + route.startCep)
            .put("referenceEnd", route.endStreet + ", " + route.endNumber + ", " + route.endCep))
        finishStopService(route, key)
        // A confirmação GPS alimenta o cadastro geográfico comum a todos os roteiros.
        stopCoordinates[sharedCoordinateKey(item.address, item.number, item.cep)] =
            location.latitude to location.longitude
        persistStopCoordinates()
        val index = deliveries.indexOfFirst { it.id == item.id }
        if (index >= 0) deliveries[index] = deliveries[index].copy(completed = true)
        prefs.edit().putString("delivery_confirmations", confirmations.toString()).apply()
        saveData()
        showDistribution(route, location)
        content.post { if (!distanceLookupRunning) refreshStopDistances() }
        Toast.makeText(this, "Entrega confirmada. GPS atualizado e próxima decisão recalculada.", Toast.LENGTH_LONG).show()
    }

    private fun openGoogleRoute(route: RoutePlan, loc: android.location.Location) {
        val pending = deliveries.filter { !it.completed }
        val destination = route.endStreet + ", " + route.endNumber + ", " + route.endCep + ", Brasil"
        val stops = pending.map { listOf(it.address, it.number, it.cep, "Brasil").filter { part -> part.isNotBlank() }.joinToString(", ") }.filter { it.isNotBlank() }
        val waypoints = stops.take(9).joinToString("|")
        val url = "https://www.google.com/maps/dir/?api=1&origin=" + Uri.encode(loc.latitude.toString() + "," + loc.longitude) + "&destination=" + Uri.encode(destination) + (if (waypoints.isNotBlank()) "&waypoints=" + Uri.encode("optimize:true|" + waypoints) else "") + "&travelmode=driving"
        runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }.onFailure { Toast.makeText(this, "Não foi possível abrir o Google Maps.", Toast.LENGTH_LONG).show() }
        if (stops.size > 9) Toast.makeText(this, "O Google Maps recebeu os primeiros 9 pontos. Os demais continuam na lista do Rota Fácil.", Toast.LENGTH_LONG).show()
    }

    private fun stopGpsLearning() {
        prefs.edit().remove("gps_learning_route_id").apply()
        stopService(Intent(this, GpsLearningService::class.java))
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == 735) { if(grantResults.any { it == android.content.pm.PackageManager.PERMISSION_GRANTED }) { prefs.edit().putBoolean("location_enabled",true).apply(); showSettingsDialog() } else Toast.makeText(this,"Permissão de localização não concedida.",Toast.LENGTH_LONG).show()
        } else if (requestCode == 731) {
            val ok = grantResults.any { it == android.content.pm.PackageManager.PERMISSION_GRANTED }
            val route = routes.firstOrNull { it.id == startRouteId }
            if (ok && route != null) locateAndOpenMaps(route) else Toast.makeText(this, "Permissão de localização necessária.", Toast.LENGTH_LONG).show()
        } else if (requestCode == 736) {
            if (grantResults.any { it == android.content.pm.PackageManager.PERMISSION_GRANTED } &&
                prefs.getBoolean("rute_enabled", false)) {
                startRouteId?.let { startVoiceWakeService(it) }
            } else {
                Toast.makeText(this, "Microfone não autorizado. A rota continuará sem a Rute.", Toast.LENGTH_LONG).show()
            }
        } else if (requestCode == 737) {
            if (grantResults.any { it == android.content.pm.PackageManager.PERMISSION_GRANTED }) {
                (activeRoute?.id ?: startRouteId ?: selectedRouteId)?.let { startVoiceWakeService(it) }
                Toast.makeText(this, "Rute ativada.", Toast.LENGTH_SHORT).show()
            } else {
                prefs.edit().putBoolean("rute_enabled", false).apply()
                Toast.makeText(this, "Permissão do microfone negada. Rute permanece desativada.", Toast.LENGTH_LONG).show()
            }
            showSettingsDialog()
        } else if (requestCode == 732) {
            if (grantResults.any { it == android.content.pm.PackageManager.PERMISSION_GRANTED }) centerMapOnCurrentLocation()
            else Toast.makeText(this, "Permita o acesso à localização para mostrar onde você está no mapa.", Toast.LENGTH_LONG).show()
        } else if (requestCode == 734) {
            if (grantResults.any { it == android.content.pm.PackageManager.PERMISSION_GRANTED }) refreshStopDistances()
            else Toast.makeText(this, "Permita o acesso à localização para calcular a proximidade.", Toast.LENGTH_LONG).show()
        }
    }
    private fun deliveryRow(item: Delivery) {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(9), dp(12), dp(9))
            setBackgroundColor(Color.WHITE)
        }
        row.addView(label(item.code, 14f, blue, true))
        row.addView(label(item.address.ifBlank { "Endereço não identificado automaticamente" }, 13f, ink))
        val detail = listOf(item.number.takeIf { it.isNotBlank() }, item.cep.takeIf { it.isNotBlank() }).filterNotNull().joinToString(" • ")
        if (detail.isNotBlank()) row.addView(label(detail, 11f, muted))
        content.addView(row, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(7) })
    }

    private fun pasteDeliveriesDialog() {
        val routeId = selectedRouteId ?: return
        val input = EditText(this).apply {
            hint = "Cole aqui a lista copiada…\n\nAceita códigos de rastreio e linhas Endereço: com logradouro, número e CEP."
            minLines = 8
            maxLines = 16
            gravity = Gravity.TOP or Gravity.START
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 14f)
            setPadding(dp(12), dp(10), dp(12), dp(10))
            setTextIsSelectable(true)
        }
        val wrap = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(4), dp(16), 0)
            addView(label("Cole o conteúdo da lista. O texto será processado no distrito selecionado.", 13f, muted))
            addView(ScrollView(this@MainActivity).apply { addView(input) },
                LinearLayout.LayoutParams(-1, dp(230)))
        }
        AlertDialog.Builder(dialogContext())
            .setTitle("Colar lista de entregas")
            .setView(wrap)
            .setNegativeButton("Cancelar", null)
            .setNeutralButton("Limpar", null)
            .setPositiveButton("Processar lista", null)
            .create().also { dialog ->
                dialog.setOnShowListener {
                    dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                        val raw = input.text.toString().trim()
                        if (raw.isBlank()) {
                            input.error = "Cole o conteúdo da lista."
                            return@setOnClickListener
                        }
                        val found = parseDeliveries(raw)
                        if (found.isEmpty()) {
                            AlertDialog.Builder(dialogContext())
                                .setTitle("Não encontrei códigos de rastreio")
                                .setMessage("Confira se o texto copiado contém códigos no padrão de duas letras, nove dígitos e duas letras (ex.: LZ123455789CN ou YD123456789BR).")
                                .setPositiveButton("Voltar", null)
                                .show()
                            return@setOnClickListener
                        }
                        if (selectedRouteId != routeId) {
                            Toast.makeText(this, "O distrito selecionado mudou. Selecione novamente e cole a lista.", Toast.LENGTH_LONG).show()
                            dialog.dismiss()
                            return@setOnClickListener
                        }
                        onDeliveryListLoaded(routeId, found)
                        dialog.dismiss()
                        render()
                        Toast.makeText(this, "Lista carregada com sucesso", Toast.LENGTH_LONG).show()
                    }
                    dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener { input.text?.clear() }
                }
                dialog.show()
            }
    }

    private fun choosePdf(routeId: String? = selectedRouteId) {
        if (routeId == null) { Toast.makeText(this, "Selecione um roteiro antes de carregar o PDF.", Toast.LENGTH_LONG).show(); return }
        importRouteId = routeId
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "application/pdf"
        }
        startActivityForResult(intent, 410)
    }

    @Deprecated("Activity result compatibility")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == 410 && resultCode == RESULT_OK) {
            val uri = data?.data ?: run { appendNextLoad = false; return }
            readPdf(uri)
        } else if (requestCode == 410) {
            appendNextLoad = false
            importRouteId = null
        } else if (requestCode == 741 && resultCode == RESULT_OK) {
            handleCoordinateImport(data?.data)
        } else if (requestCode == 742 && resultCode == RESULT_OK) {
            handleRouteFileImport(data?.data)
        }
    }

    private fun readPdf(uri: Uri) {
        Toast.makeText(this, "Lendo PDF…", Toast.LENGTH_SHORT).show()
        Thread {
            val result = runCatching {
                val native = readPdfText(uri)
                val nativeText = native.first
                val pageCount = native.second
                val codePattern = Regex("(?i)\\b[A-Z]{2}\\d{9}[A-Z]{2}\\b")
                val nativeCodes = codePattern.findAll(nativeText).map {
                    it.value.replace(Regex("\\s+"), "").uppercase(Locale.ROOT)
                }.distinct().count()
                val nativeFound = parseDeliveries(nativeText)
                var selectedText = nativeText
                var source = "texto do PDF"
                var ocrText = ""
                var ocrError = ""

                // Aciona OCR quando o PDF não oferece códigos ou endereços utilizáveis.
                if (nativeCodes == 0 || nativeFound.none { it.address.isNotBlank() }) {
                    val ocrResult = runCatching { readPdfWithOcr(uri) }
                    ocrResult.onSuccess { ocr ->
                        ocrText = ocr.first
                        val ocrFound = parseDeliveries(ocrText)
                        val nativeScore = nativeFound.count { it.address.isNotBlank() } * 10 + nativeFound.size
                        val ocrScore = ocrFound.count { it.address.isNotBlank() } * 10 + ocrFound.size
                        if (ocrScore > nativeScore || nativeText.isBlank()) {
                            selectedText = ocrText
                            source = "OCR (leitura das páginas)"
                        }
                    }.onFailure {
                        ocrError = it.message ?: "Não foi possível executar o OCR."
                    }
                }

                PdfReadResult(selectedText, pageCount, source, nativeText, ocrText, ocrError)
            }
            runOnUiThread {
                result.onSuccess { read ->
                    val text = read.text
                    val codePattern = Regex("(?i)\\b[A-Z]{2}\\s*\\d{9}\\s*[A-Z]{2}\\b")
                    val extractedCodes = codePattern.findAll(text).map {
                        it.value.replace(Regex("\\s+"), "").uppercase(Locale.ROOT)
                    }.distinct().toList()
                    val found = parseDeliveries(text)
                    if (found.isEmpty()) {
                        appendNextLoad = false
                        val nativeCodes = codePattern.findAll(read.nativeText).count()
                        val ocrCodes = codePattern.findAll(read.ocrText).count()
                        val sample = text.take(900).ifBlank { "(nenhum texto foi reconhecido)" }
                        AlertDialog.Builder(dialogContext())
                            .setTitle("Ainda não foi possível reconhecer os objetos")
                            .setMessage(
                                "Páginas: " + read.pages +
                                "\nTexto nativo: " + read.nativeText.length + " caracteres / " + nativeCodes + " códigos" +
                                "\nOCR: " + read.ocrText.length + " caracteres / " + ocrCodes + " códigos" +
                                (if (read.ocrError.isNotBlank()) "\nFalha no OCR: " + read.ocrError else "") +
                                "\n\nAmostra da leitura escolhida:\n" + sample
                            )
                            .setPositiveButton("OK", null)
                            .show()
                        return@runOnUiThread
                    }
                    // A lista carregada fica associada ao distrito escolhido.
                    // O fluxo retorna ao dashboard sem abrir telas intermediárias.
                    val routeId = importRouteId ?: selectedRouteId
                    if (routeId.isNullOrBlank()) {
                        Toast.makeText(this, "Selecione um roteiro antes de carregar a lista.", Toast.LENGTH_LONG).show()
                        return@runOnUiThread
                    }
                    onDeliveryListLoaded(routeId, found)
                    render()
                    Toast.makeText(this, "Lista carregada com sucesso", Toast.LENGTH_LONG).show()
                }.onFailure {
                    Toast.makeText(this, "Falha ao ler PDF/OCR: " + (it.message ?: "arquivo inválido"), Toast.LENGTH_LONG).show()
                }
            }
        }.start()
    }

    private fun readPdfText(uri: Uri): Pair<String, Int> {
        contentResolver.openInputStream(uri).use { input ->
            requireNotNull(input) { "Não foi possível abrir o arquivo." }
            PDDocument.load(input).use { document ->
                return PDFTextStripper().getText(document) to document.numberOfPages
            }
        }
    }

    private fun readPdfWithOcr(uri: Uri): Pair<String, Int> {
        val descriptor = contentResolver.openFileDescriptor(uri, "r")
            ?: throw IllegalStateException("Não foi possível abrir o PDF para OCR.")
        descriptor.use { pfd: ParcelFileDescriptor ->
            PdfRenderer(pfd).use { renderer ->
                val recognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
                try {
                    val output = StringBuilder()
                    for (pageIndex in 0 until renderer.pageCount) {
                        renderer.openPage(pageIndex).use { page ->
                            // Renderiza em resolução suficiente para ler códigos e endereços.
                            val scale = minOf(2.5f, 2200f / page.width.toFloat())
                            val width = (page.width * scale).toInt().coerceAtLeast(1)
                            val height = (page.height * scale).toInt().coerceAtLeast(1)
                            val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
                            try {
                                page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                                val visionText = Tasks.await(
                                    recognizer.process(InputImage.fromBitmap(bitmap, 0))
                                )
                                output.append(visionText.text).append('\n')
                            } finally {
                                bitmap.recycle()
                            }
                        }
                    }
                    return output.toString() to renderer.pageCount
                } finally {
                    recognizer.close()
                }
            }
        }
    }

    private fun parseDeliveries(raw: String): List<Delivery> {
        // Nos relatórios ECT, um ou mais códigos podem anteceder uma única
        // linha Endereço:. O endereço pode vir quebrado em linhas no PDF.
        // O texto copiado do PDF ECT frequentemente quebra o código em linhas:
        // "AP 819 054 532" + "BR". Junta apenas o padrão postal de 9 dígitos.
        // Normaliza códigos com qualquer sufixo de duas letras (BR, CN etc.)
        // mesmo quando o PDF/OCR separa os blocos por espaços, pontos ou hífens.
        val normalizedRaw = raw.replace('\u0000', ' ')
            .replace(
                Regex("(?i)(?<![A-Z0-9])([A-Z]{2})[\\s.-]*(\\d{3})[\\s.-]*(\\d{3})[\\s.-]*(\\d{3})[\\s.-]*([A-Z]{2})(?![A-Z0-9])"),
                "$1$2$3$4$5"
            )
        val lines = normalizedRaw.lines()
            .map { it.replace(Regex("\\s+"), " ").trim() }
            .filter { it.isNotBlank() }

        val codePattern = Regex("(?i)\\b[A-Z]{2}\\s*\\d{9}\\s*[A-Z]{2}\\b")
        val cepPattern = Regex("\\b\\d{5}[-.]?\\d{3}\\b")
        val markerPattern = Regex("(?i)\\bendereço\\s*:")
        val pendingCodes = linkedSetOf<String>()
        val found = linkedMapOf<String, Delivery>()

        // Formato copiado diretamente da tabela do SRO Web:
        // |Objeto|Ordem|Endereço|CEP|AR|OD|MP|...
        // Ignora o resumo de distritos/carteiros que aparece antes da tabela.
        for (line in lines) {
            if (!line.contains("|")) continue
            val cells = line.trim().trim('|').split("|").map { it.trim() }
            val code = cells.getOrNull(0)?.let { codePattern.find(it)?.value }
                ?.replace(Regex("\\s+"), "")?.uppercase(Locale.ROOT)
                ?: continue
            val addressCell = cells.getOrNull(2).orEmpty()
            if (addressCell.isBlank() || addressCell.equals("Endereço", true)) continue
            val cep = cells.getOrNull(3)?.let { cepPattern.find(it)?.value }
                ?.replace(".", "-").orEmpty()
            val address = addressCell.replace(cepPattern, " ").trim()
            val numberMatch = Regex(
                "(?i)(?:[,;]\\s*|\\s+)(\\d{1,5}[A-Z]?|S\\s*/?\\s*N|N\\s*/?\\s*A)\\s*$"
            ).find(address)
            val number = numberMatch?.groupValues?.get(1)
                ?.replace(Regex("\\s+"), "")?.uppercase(Locale.ROOT).orEmpty()
            val street = if (numberMatch != null) {
                address.substring(0, numberMatch.range.first).trim().trim(',', ';', '-', ' ')
            } else address.trim()
            found[code] = Delivery(UUID.randomUUID().toString(), code, street, number, cep)
        }
        // Quando há linhas da tabela, elas são a fonte dos objetos. Não tente
        // interpretar os IDs numéricos do cabeçalho como códigos de entrega.
        if (found.isNotEmpty()) return found.values.toList()

        fun storeAddress(addressParts: List<String>) {
            val addressLine = addressParts.joinToString(" ")
                .replace(Regex("\\s+"), " ")
                .trim()
            val cep = cepPattern.find(addressLine)?.value
                ?.replace(".", "-")
                .orEmpty()
            var addressWithoutCep = addressLine
                .replace(cepPattern, " ")
                .replace(Regex("(?i)\\bCEP\\s*:?"), " ")
                .replace(Regex("\\s+"), " ")
                .trim()
                .trim(',', ';', '-', ' ')

            val numberMatch = Regex(
                "(?i)(?:[,;]\\s*|\\s+)(\\d{1,5}[A-Z]?|S\\s*/?\\s*N|N\\s*/?\\s*A)\\s*$"
            ).find(addressWithoutCep)
            val number = numberMatch?.groupValues?.get(1)
                ?.replace(Regex("\\s+"), "")
                ?.uppercase(Locale.ROOT)
                .orEmpty()

            if (numberMatch != null) {
                addressWithoutCep = addressWithoutCep.substring(0, numberMatch.range.first)
                    .trim().trim(',', ';', '-', ' ')
            }

            val street = addressWithoutCep.replace(Regex("\\s+"), " ").trim()
            pendingCodes.forEach { code ->
                found[code] = Delivery(UUID.randomUUID().toString(), code, street, number, cep)
            }
            pendingCodes.clear()
        }

        var index = 0
        while (index < lines.size) {
            val line = lines[index]
            val marker = markerPattern.find(line)
            codePattern.findAll(line).forEach {
                pendingCodes.add(it.value.replace(Regex("\\s+"), "").uppercase(Locale.ROOT))
            }

            if (marker != null && pendingCodes.isNotEmpty()) {
                val parts = mutableListOf(line.substring(marker.range.last + 1).trim())
                var lookAhead = index + 1
                // Captura CEP/número que o PDFTextStripper eventualmente
                // posiciona na linha seguinte, sem atravessar o próximo bloco.
                while (lookAhead < lines.size && lookAhead <= index + 2 && cepPattern.find(parts.joinToString(" ")) == null) {
                    val next = lines[lookAhead]
                    if (markerPattern.containsMatchIn(next) || codePattern.containsMatchIn(next)) break
                    if (Regex("(?i)^(total|página|pagina|lista de objetos|objetos entregues)\\b").containsMatchIn(next)) break
                    parts.add(next)
                    lookAhead++
                }
                storeAddress(parts)
                index = lookAhead
                continue
            }
            index++
        }

        // Códigos sem endereço continuam na lista para correção manual.
        pendingCodes.forEach { code ->
            found[code] = Delivery(UUID.randomUUID().toString(), code, "", "", "")
        }
        return found.values.toList()
    }

    private fun addSegment(existing: RouteSegment? = null, routeId: String? = null) {
        val route = EditText(this).apply { hint = "Nome do trecho (ex.: Centro)"; setText(existing?.route ?: routeId.orEmpty()) }
        val cep = EditText(this).apply { hint = "CEP"; setText(existing?.cep ?: ""); inputType = 2 }
        val street = EditText(this).apply { hint = "Logradouro (ex.: Rua das Flores)"; setText(existing?.street ?: "") }
        val first = EditText(this).apply { hint = "Número inicial"; setText(existing?.first?.toString() ?: ""); inputType = 2 }
        val last = EditText(this).apply { hint = "Número final"; setText(existing?.last?.toString() ?: ""); inputType = 2 }
        val direction = Spinner(this).apply {
            adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_dropdown_item, listOf("Crescente", "Decrescente"))
            setSelection(if (existing?.direction == "Decrescente") 1 else 0)
        }
        val parity = Spinner(this).apply {
            adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_dropdown_item, listOf("Ambos", "Pares", "Ímpares"))
            setSelection(when (existing?.parity) { "Pares" -> 1; "Ímpares" -> 2; else -> 0 })
        }
        val form = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(4), dp(18), 0)
            addView(route); addView(cep); addView(street); addView(first); addView(last)
            addView(label("Sentido", 12f, secondaryTextColor)); addView(direction)
            addView(label("Numeração", 12f, secondaryTextColor)); addView(parity)
        }
        AlertDialog.Builder(dialogContext())
            .setTitle(if (existing == null) "Novo trecho" else "Editar trecho")
            .setView(form)
            .setNegativeButton("Cancelar", null)
            .setPositiveButton("Salvar") { _, _ ->
                val start = first.text.toString().toIntOrNull()
                val end = last.text.toString().toIntOrNull()
                if (route.text.isBlank() || street.text.isBlank() || start == null || end == null) {
                    Toast.makeText(this, "Informe roteiro, logradouro e números válidos.", Toast.LENGTH_LONG).show()
                } else {
                    val item = RouteSegment(existing?.id ?: UUID.randomUUID().toString(),
                        (routeId ?: route.text.toString().trim()), cep.text.toString().trim(),
                        street.text.toString().trim(), start, end,
                        direction.selectedItem.toString(), parity.selectedItem.toString())
                    segments.removeAll { it.id == item.id }
                    segments.add(item)
                    saveData()
                    render()
                }
            }.show()
    }

    private fun saveData() {
        val r = JSONArray()
        routes.forEach { r.put(JSONObject().put("id", it.id).put("name", it.name).put("startStreet", it.startStreet).put("startCep", it.startCep).put("startNumber", it.startNumber).put("endStreet", it.endStreet).put("endCep", it.endCep).put("endNumber", it.endNumber)) }
        val d = JSONArray()
        deliveries.forEach { d.put(JSONObject().put("id", it.id).put("code", it.code).put("address", it.address).put("number", it.number).put("cep", it.cep).put("completed", it.completed)) }
        val s = JSONArray()
        segments.forEach { s.put(JSONObject().put("id", it.id).put("route", it.route).put("cep", it.cep).put("street", it.street).put("first", it.first).put("last", it.last).put("direction", it.direction).put("parity", it.parity)) }
        val f = JSONArray()
        fixedStops.forEach { f.put(JSONObject().put("id", it.id).put("routeId", it.routeId).put("name", it.name).put("address", it.address).put("number", it.number).put("cep", it.cep).put("startTime", it.startTime).put("endTime", it.endTime)) }
        val editor = prefs.edit()
            .putString("routes", r.toString())
            .putString("deliveries", d.toString())
            .putString("segments", s.toString())
            .putString("fixed_stops", f.toString())
        selectedRouteId?.let { editor.putString("deliveries_route_$it", d.toString()).putString("selected_route_id", it) }
        editor.apply()
    }

    private fun loadDeliveriesForRoute(routeId: String?) {
        deliveries.clear()
        if (routeId.isNullOrBlank()) return
        val legacyRoute = prefs.getString("loaded_route_id", null)
        val raw = prefs.getString("deliveries_route_$routeId",
            if (legacyRoute == routeId) prefs.getString("deliveries", "[]") else "[]")
        val data = JSONArray(raw)
        for (i in 0 until data.length()) {
            val o = data.getJSONObject(i)
            deliveries.add(Delivery(o.getString("id"), o.getString("code"), o.optString("address"), o.optString("number"), o.optString("cep"), o.optBoolean("completed")))
        }
    }

    override fun onDestroy() {
        if (voiceReceiverRegistered) {
            runCatching { unregisterReceiver(voiceCommandReceiver) }
            voiceReceiverRegistered = false
        }
        if (gpsReceiverRegistered) {
            runCatching { unregisterReceiver(gpsUpdateReceiver) }
            gpsReceiverRegistered = false
        }
        super.onDestroy()
    }

    private fun loadData() {
        runCatching {
            val r = JSONArray(prefs.getString("routes", "[]"))
            for (i in 0 until r.length()) { val o = r.getJSONObject(i); routes.add(RoutePlan(o.getString("id"), o.getString("name"), o.getString("startStreet"), o.getString("startCep"), o.getString("startNumber"), o.getString("endStreet"), o.getString("endCep"), o.getString("endNumber"))) }
            selectedRouteId = prefs.getString("selected_route_id", prefs.getString("loaded_route_id", null))
            if (selectedRouteId == null) selectedRouteId = routes.firstOrNull()?.id
            loadDeliveriesForRoute(selectedRouteId)
            val f = JSONArray(prefs.getString("fixed_stops", "[]"))
            for (i in 0 until f.length()) { val o = f.getJSONObject(i); fixedStops.add(FixedStop(o.getString("id"), o.optString("routeId"), o.getString("name"), o.getString("address"), o.getString("number"), o.optString("cep"), o.optString("startTime", o.optString("time", "08:00")), o.optString("endTime", "09:00"))) }
            val s = JSONArray(prefs.getString("segments", "[]"))
            for (i in 0 until s.length()) {
                val o = s.getJSONObject(i)
                segments.add(RouteSegment(o.getString("id"), o.getString("route"), o.optString("cep"), o.getString("street"), o.getInt("first"), o.getInt("last"), o.optString("direction", "Crescente"), o.optString("parity", "Ambos")))
            }
        }
    }
}