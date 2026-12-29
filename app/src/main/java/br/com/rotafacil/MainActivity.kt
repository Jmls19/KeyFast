package br.com.rotafacil

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.BroadcastReceiver
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.graphics.pdf.PdfDocument
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.view.Gravity
import android.view.View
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
import java.util.Date
import java.net.HttpURLConnection
import java.net.URL
import java.util.UUID
import java.util.regex.Pattern
import java.io.InputStream
import java.util.zip.ZipInputStream
import org.apache.poi.ss.usermodel.WorkbookFactory
import org.apache.poi.ss.usermodel.DataFormatter

data class PdfReadResult(val text: String, val pages: Int, val source: String, val nativeText: String, val ocrText: String, val ocrError: String)

data class Delivery(
    val id: String,
    val code: String,
    val address: String,
    val number: String,
    val cep: String,
    val completed: Boolean = false,
    val sourceLoadId: String = "carga-anterior",
    val notDelivered: Boolean = false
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

internal class ConsistentActionIconDrawable(private val kind: String, iconColor: Int = android.graphics.Color.WHITE) : android.graphics.drawable.Drawable() {
    private val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
        color = iconColor
        style = android.graphics.Paint.Style.STROKE
        strokeWidth = 2.5f
        strokeCap = android.graphics.Paint.Cap.ROUND
        strokeJoin = android.graphics.Paint.Join.ROUND
    }
    override fun draw(canvas: android.graphics.Canvas) {
        val b = bounds
        if (b.width() <= 0 || b.height() <= 0) return
        val save = canvas.save()
        canvas.translate(b.left.toFloat(), b.top.toFloat())
        canvas.scale(b.width() / 24f, b.height() / 24f)
        canvas.scale(1.22f, 1.22f, 12f, 12f)
        val p = android.graphics.Path()
        when (kind) {
            "navigate" -> {
                p.moveTo(4f, 20f); p.lineTo(20f, 4f); p.lineTo(14f, 5.5f)
                p.moveTo(20f, 4f); p.lineTo(18.5f, 10f)
                p.moveTo(4f, 20f); p.lineTo(9f, 17f); p.lineTo(7f, 13f); p.close()
            }
            "delete" -> {
                p.moveTo(4f, 7f); p.lineTo(20f, 7f)
                p.moveTo(9f, 7f); p.lineTo(9f, 4f); p.lineTo(15f, 4f); p.lineTo(15f, 7f)
                p.moveTo(6.5f, 7f); p.lineTo(7.5f, 20f); p.lineTo(16.5f, 20f); p.lineTo(17.5f, 7f)
                p.moveTo(10f, 10f); p.lineTo(10f, 17f)
                p.moveTo(14f, 10f); p.lineTo(14f, 17f)
            }
            "confirm" -> {
                p.moveTo(4f, 12.5f); p.lineTo(9.5f, 18f); p.lineTo(20f, 6f)
            }
            "edit" -> {
                p.moveTo(4f, 17.5f); p.lineTo(4f, 20f); p.lineTo(6.5f, 20f); p.lineTo(19f, 7.5f)
                p.lineTo(16.5f, 5f); p.close()
                p.moveTo(14.5f, 7f); p.lineTo(17f, 9.5f)
            }
            else -> {
                p.addCircle(12f, 12f, 8f, android.graphics.Path.Direction.CW)
                p.moveTo(6.5f, 17.5f); p.lineTo(17.5f, 6.5f)
            }
        }
        // Relevo limpo: corpo principal e brilho superior, sem sombra que prejudique a leitura.
        paint.strokeWidth = 3.0f
        canvas.drawPath(p, paint)
        val highlightPaint = android.graphics.Paint(paint).apply {
            color = android.graphics.Color.argb(115, 255, 255, 255)
            strokeWidth = 1.15f
        }
        canvas.save()
        canvas.translate(-0.35f, -0.45f)
        canvas.drawPath(p, highlightPaint)
        canvas.restore()
        canvas.restoreToCount(save)
    }
    override fun setAlpha(alpha: Int) { paint.alpha = alpha }
    override fun setColorFilter(filter: android.graphics.ColorFilter?) { paint.colorFilter = filter }
    override fun getOpacity(): Int = android.graphics.PixelFormat.TRANSLUCENT
    override fun getIntrinsicWidth(): Int = 24
    override fun getIntrinsicHeight(): Int = 24
}

class MainActivity : Activity() {
    // Identidade visual Rota Fácil: azul-marinho profundo, azul elétrico e amarelo de alto contraste.
    private val navy: Int get() = if (darkTheme) Color.rgb(7, 22, 46) else Color.rgb(9, 35, 78)
    private val blue = Color.rgb(20, 86, 217)
    private val cyan = Color.rgb(255, 201, 40)
    private val ink: Int get() = if (darkTheme) Color.rgb(246, 248, 255) else Color.rgb(16, 33, 63)
    private val muted: Int get() = if (darkTheme) Color.rgb(183, 198, 222) else Color.rgb(82, 98, 124)
    private val darkTheme: Boolean get() = prefs.getBoolean("dark_theme", false)
    private val screenColor: Int get() = if (darkTheme) Color.rgb(10, 24, 48) else Color.rgb(242, 246, 253)
    private val cardColor: Int get() = if (darkTheme) Color.rgb(20, 39, 70) else Color.WHITE
    private val primaryTextColor: Int get() = if (darkTheme) Color.rgb(246, 248, 255) else ink
    private val secondaryTextColor: Int get() = if (darkTheme) Color.rgb(183, 198, 222) else muted
    private var dialogLeftAnchorView: View? = null
    private var dialogTopAnchorView: View? = null

    private fun dialogContext(): android.content.Context = android.view.ContextThemeWrapper(this, if (darkTheme) android.R.style.Theme_Material else android.R.style.Theme_Material_Light)

    // Todos os AlertDialogs criados pelo app passam pelo mesmo posicionamento.
    private inner class AnchoredAlertDialogBuilder(context: Context) : AlertDialog.Builder(context) {
        override fun create(): AlertDialog {
            val dialog = super.create()
            dialog.setOnShowListener { anchorDialogToAppColumn(dialog, fillAvailableHeight = false) }
            return dialog
        }
    }

    private fun anchorDialogToAppColumn(dialog: android.app.Dialog, heightFraction: Float = 1f, fillAvailableHeight: Boolean = true) {
        val window = dialog.window ?: return
        val leftAnchor = dialogLeftAnchorView
        val topAnchor = dialogTopAnchorView
        val applyPosition = {
            val leftLocation = IntArray(2)
            val topLocation = IntArray(2)
            leftAnchor?.getLocationOnScreen(leftLocation)
            topAnchor?.getLocationOnScreen(topLocation)
            val left = if (leftAnchor is RotaWordmarkView) leftAnchor.textRightEdgeOnScreen()
                else if ((leftAnchor?.width ?: 0) > 0) leftLocation[0] + leftAnchor!!.width else dp(80)
            // Todas as janelas começam na mesma linha do topo visível da palavra ROTA.
            // O wordmark fornece a posição real do texto, sem usar a altura do cabeçalho.
            val top = if (topAnchor is RotaWordmarkView) topAnchor.textTopOnScreen()
                else if ((topAnchor?.height ?: 0) > 0) topLocation[1] else dp(88)
            val screenWidth = resources.displayMetrics.widthPixels
            val screenHeight = resources.displayMetrics.heightPixels
            val width = (screenWidth - left - dp(6)).coerceAtLeast(dp(180))
            val availableHeight = (screenHeight - top - dp(8)).coerceAtLeast(dp(180))
            // AlertDialogs padrão mantêm o fundo opaco definido pelo tema;
            // somente diálogos customizados controlam seu próprio fundo.
            window.setGravity(Gravity.TOP or Gravity.LEFT)
            val height = if (fillAvailableHeight) (availableHeight * heightFraction.coerceIn(0.72f, 1f)).toInt()
                else android.view.ViewGroup.LayoutParams.WRAP_CONTENT
            window.setLayout(width, height)
            window.attributes = window.attributes.apply { x = left; y = top }
        }
        window.decorView.post { applyPosition() }
    }
    private lateinit var root: LinearLayout
    private lateinit var content: LinearLayout
    private lateinit var fixedHeader: LinearLayout
    private var nativeRouteMap: NativeRouteMap? = null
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
    private var pendingStatsExportText: String = ""
    private var startRouteId: String? = null
    private var activeRoute: RoutePlan? = null
    private val prefs by lazy { getSharedPreferences("rota_facil_data", MODE_PRIVATE) }
    private val stopCoordinates = mutableMapOf<String, Pair<Double, Double>>()
    private val stopOrder = mutableMapOf<String, Int>()
    private var liveLocationTextView: TextView? = null
    private val liveGpsHandler = Handler(Looper.getMainLooper())
    @Volatile private var reverseGeocodeRunning = false
    private var lastReverseGeocodeLocation: android.location.Location? = null
    private var lastReverseGeocodeAt = 0L
    private var liveGpsSequence = 0L
    @Volatile private var deliveryBatchInProgress = false
    private val liveGpsReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            val routeId = intent?.getStringExtra("route_id") ?: return
            if (routeId != selectedRouteId) return
            updateLiveGpsHeader(routeId)
            updateLiveMap(routeId)
            maybeFinishJourneyAtBase(routeId)
        }
    }
    @Volatile private var distanceLookupRunning = false
    @Volatile private var routeGpsRefreshPending = false
    private fun saveRoutePlanCache(routeId: String) {
        val orderJson = JSONObject()
        stopOrder.forEach { (key, value) -> orderJson.put(key, value) }
        val savedAt = System.currentTimeMillis()
        val cache = JSONObject().put("order", orderJson).put("savedAt", savedAt)
        prefs.edit().putString("route_plan_cache_" + routeId, cache.toString()).apply()
    }

    private fun restoreRoutePlanCache(routeId: String): Boolean {
        val cache = runCatching {
            JSONObject(prefs.getString("route_plan_cache_" + routeId, "{}") ?: "{}")
        }.getOrNull() ?: return false
        val savedAt = cache.optLong("savedAt", 0L)
        if (savedAt <= 0L || System.currentTimeMillis() - savedAt > 7L * 24L * 60L * 60L * 1000L) return false
        stopOrder.clear()
        val order = cache.optJSONObject("order") ?: JSONObject()
        val orderKeys = order.keys()
        while (orderKeys.hasNext()) {
            val key = orderKeys.next()
            stopOrder[key] = order.optInt(key)
        }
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

    private fun latestLiveGpsLocation(routeId: String?): android.location.Location? {
        if (routeId.isNullOrBlank()) return null
        val samples = JSONArray(prefs.getString("gps_observations", "[]"))
        val sample = (0 until samples.length()).mapNotNull { samples.optJSONObject(it) }
            .filter { it.optString("routeId") == routeId }
            .maxByOrNull { it.optLong("time") } ?: return null
        val sampleTime = sample.optLong("time")
        if (sampleTime <= 0L || System.currentTimeMillis() - sampleTime !in 0..20000L) return null
        return android.location.Location("rota-facil").apply {
            latitude = sample.optDouble("lat", 0.0)
            longitude = sample.optDouble("lon", 0.0)
            accuracy = sample.optDouble("accuracy", 999.0).toFloat()
            this.time = sampleTime
            if (sample.has("speed")) speed = sample.optDouble("speed", 0.0).toFloat()
            if (sample.has("bearing")) bearing = sample.optDouble("bearing", 0.0).toFloat()
        }
    }

    private fun updateLiveGpsHeader(routeId: String?) {
        val view = liveLocationTextView ?: return
        val location = latestLiveGpsLocation(routeId)
        if (location == null) {
            view.text = "Aguardando posição GPS atualizada…"
            return
        }
        val accuracyText = if (location.hasAccuracy()) "±${location.accuracy.toInt()} m" else "precisão indisponível"
        val ageSeconds = ((System.currentTimeMillis() - location.time).coerceAtLeast(0L) / 1000L)
        val status = if (ageSeconds <= 8L) "GPS ao vivo" else "GPS atualizado há ${ageSeconds}s"
        val existingStreet = view.text.toString().substringBefore("\n").takeIf {
            it.isNotBlank() && !it.startsWith("Aguardando") && !it.startsWith("GPS") && !it.startsWith("Identificando")
        }
        view.text = (existingStreet ?: "Identificando rua…") + "\n" + status + " • $accuracyText"
        val previous = lastReverseGeocodeLocation
        val movedMeters = previous?.distanceTo(location) ?: Float.MAX_VALUE
        val elapsed = System.currentTimeMillis() - lastReverseGeocodeAt
        if (location.hasAccuracy() && location.accuracy.isFinite() && location.accuracy > 0f && !reverseGeocodeRunning &&
            (previous == null || movedMeters >= 25f || elapsed >= 12000L)) {
            reverseGeocodeRunning = true
            liveGpsSequence++
            val sequence = liveGpsSequence
            lastReverseGeocodeLocation = android.location.Location(location)
            lastReverseGeocodeAt = System.currentTimeMillis()
            Thread {
                val street = runCatching {
                    @Suppress("DEPRECATION")
                    android.location.Geocoder(this, Locale("pt", "BR"))
                        .getFromLocation(location.latitude, location.longitude, 1)
                        ?.firstOrNull()?.let { result ->
                            val road = result.thoroughfare?.takeIf { it.isNotBlank() }
                            val number = result.subThoroughfare?.takeIf { it.isNotBlank() }
                            when {
                                road != null && number != null -> "$road, $number"
                                road != null -> road
                                else -> result.getAddressLine(0).orEmpty()
                            }
                        }
                }.getOrNull().orEmpty()
                runOnUiThread {
                    reverseGeocodeRunning = false
                    val newestLocation = latestLiveGpsLocation(routeId)
                    val resultStillRelevant = newestLocation == null || newestLocation.distanceTo(location) <= 35f
                    if (sequence == liveGpsSequence && resultStillRelevant && liveLocationTextView === view && !isFinishing) {
                        if (street.isNotBlank()) {
                            val current = latestLiveGpsLocation(routeId)
                            val currentStatus = if (current != null) {
                                val age = ((System.currentTimeMillis() - current.time).coerceAtLeast(0L) / 1000L)
                                val acc = if (current.hasAccuracy()) "±${current.accuracy.toInt()} m" else "precisão indisponível"
                                (if (age <= 8L) "GPS ao vivo" else "GPS atualizado há ${age}s") + " • $acc"
                            } else "GPS aguardando atualização"
                            view.text = street + "\n" + currentStatus
                        }
                    }
                    liveGpsHandler.removeCallbacksAndMessages(null)
                    liveGpsHandler.postDelayed({ updateLiveGpsHeader(routeId) }, 2500L)
                }
            }.start()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Respeita a orientação escolhida pelo usuário: retrato ou paisagem.
        requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        PDFBoxResourceLoader.init(applicationContext)
        appendNextLoad = prefs.getBoolean("append_next_load", false)
        importRouteId = prefs.getString("append_target_route_id", null)
        // Preserva integralmente as coordenadas e o histórico geográfico já aprendidos.
        loadSavedStopCoordinates()
        loadData()
        saveData()
        val gpsFilter = android.content.IntentFilter("br.com.rotafacil.GPS_LOCATION_UPDATED")
        if (android.os.Build.VERSION.SDK_INT >= 33) registerReceiver(liveGpsReceiver, gpsFilter, Context.RECEIVER_NOT_EXPORTED)
        else @Suppress("DEPRECATION") registerReceiver(liveGpsReceiver, gpsFilter)
        handleSharedGoogleMapsIntent(intent)
        render()
    }

    override fun onStart() { super.onStart(); nativeRouteMap?.onStart() }
    override fun onResume() { super.onResume(); nativeRouteMap?.onResume() }
    override fun onPause() { nativeRouteMap?.onPause(); super.onPause() }
    override fun onStop() { nativeRouteMap?.onStop(); super.onStop() }
    override fun onLowMemory() { super.onLowMemory(); nativeRouteMap?.onLowMemory() }
    override fun onSaveInstanceState(outState: Bundle) { super.onSaveInstanceState(outState); nativeRouteMap?.onSaveInstanceState(outState) }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleSharedGoogleMapsIntent(intent)
    }

    override fun onDestroy() {
        runCatching { unregisterReceiver(liveGpsReceiver) }
        liveGpsHandler.removeCallbacksAndMessages(null)

        liveLocationTextView = null
        nativeRouteMap?.onDestroy()
        nativeRouteMap = null
        super.onDestroy()
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density + 0.5f).toInt()
    private fun dp(v: Float) = (v * resources.displayMetrics.density + 0.5f).toInt()

    private fun showBrandedMessage(message: String, duration: Int = Toast.LENGTH_SHORT) {
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(9), dp(16), dp(9))
            background = android.graphics.drawable.GradientDrawable(
                android.graphics.drawable.GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(Color.rgb(31, 65, 116), navy)
            ).apply { cornerRadius = dp(16).toFloat(); setStroke(dp(1), Color.argb(150, 255, 201, 40)) }
            elevation = 0f
        }
        panel.addView(ImageView(this).apply {
            setImageResource(R.drawable.rota_facil_logo)
            scaleType = ImageView.ScaleType.FIT_CENTER
        }, LinearLayout.LayoutParams(dp(30), dp(30)).apply { rightMargin = dp(10) })
        panel.addView(TextView(this).apply {
            text = message
            textSize = 13f
            setTextColor(Color.WHITE)
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            maxLines = 3
        }, LinearLayout.LayoutParams(0, -2, 1f))
        Toast(this).apply {
            view = panel
            this.duration = duration
            setGravity(Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL, 0, dp(54))
        }.show()
    }
    private fun label(value: String, size: Float = 14f, color: Int = primaryTextColor, bold: Boolean = false): TextView =
        TextView(this).apply {
            text = value
            textSize = size
            includeFontPadding = false
            setTextColor(color)
            if (bold) setTypeface(typeface, android.graphics.Typeface.BOLD)
            setPadding(0, dp(4), 0, dp(4))
        }

    private fun actionIconButton(kind: String, backgroundColor: Int, action: () -> Unit): FrameLayout {
        val iconColor = when (kind) {
            "navigate" -> Color.rgb(20, 86, 217)
            "delete" -> Color.rgb(220, 48, 55)
            "confirm" -> Color.rgb(20, 145, 76)
            "edit" -> Color.rgb(181, 119, 0)
            else -> navy
        }
        val softBackground = when (kind) {
            "navigate" -> if (darkTheme) Color.rgb(28, 62, 61) else Color.rgb(229, 242, 238)
            "delete" -> if (darkTheme) Color.rgb(75, 36, 43) else Color.rgb(253, 235, 236)
            "confirm" -> if (darkTheme) Color.rgb(25, 68, 53) else Color.rgb(230, 247, 237)
            "edit" -> if (darkTheme) Color.rgb(73, 58, 31) else Color.rgb(250, 243, 224)
            else -> if (darkTheme) cardColor else Color.rgb(238, 242, 247)
        }
        return FrameLayout(this).apply {
            // Superfície elevada com leve degradê, contorno e resposta ao toque.
            background = android.graphics.drawable.GradientDrawable(
                android.graphics.drawable.GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(
                    if (darkTheme) Color.rgb(
                        (android.graphics.Color.red(softBackground) + 9).coerceAtMost(255),
                        (android.graphics.Color.green(softBackground) + 9).coerceAtMost(255),
                        (android.graphics.Color.blue(softBackground) + 9).coerceAtMost(255)
                    ) else Color.rgb(
                        (android.graphics.Color.red(softBackground) + 8).coerceAtMost(255),
                        (android.graphics.Color.green(softBackground) + 8).coerceAtMost(255),
                        (android.graphics.Color.blue(softBackground) + 8).coerceAtMost(255)
                    ),
                    softBackground
                )
            ).apply {
                cornerRadius = dp(11).toFloat()
                setStroke(dp(1), if (darkTheme) Color.rgb(55, 105, 170) else Color.rgb(35, 91, 160))
            }
            elevation = 0f
            translationZ = 0f
            contentDescription = when (kind) {
                "navigate" -> "Navegar"
                "delete" -> "Excluir"
                "confirm" -> "Confirmar visita"
                "edit" -> "Substituir coordenadas"
                else -> "Ação"
            }
            isClickable = true
            isFocusable = true
            foreground = android.graphics.drawable.RippleDrawable(
                android.content.res.ColorStateList.valueOf(if (darkTheme) Color.argb(55, 255, 255, 255) else Color.argb(45, 20, 50, 80)),
                null, rounded(Color.WHITE, 11)
            )
            addView(ImageView(this@MainActivity).apply {
                setImageDrawable(ConsistentActionIconDrawable(kind, iconColor))
                scaleType = ImageView.ScaleType.FIT_CENTER
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }, FrameLayout.LayoutParams(dp(23), dp(23), Gravity.CENTER))
            setOnClickListener { action() }
        }
    }

    private fun button(value: String, action: () -> Unit, primary: Boolean = false): Button =
        Button(this).apply {
            text = value
            isAllCaps = false
            setTextColor(Color.WHITE)
            background = android.graphics.drawable.GradientDrawable(
                android.graphics.drawable.GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(if (primary) Color.rgb(42, 112, 235) else Color.rgb(24, 55, 99),
                    if (primary) blue else navy)
            ).apply {
                cornerRadius = dp(12).toFloat()
                setStroke(dp(1), Color.rgb(35, 91, 160))
            }
            elevation = 0f
            translationZ = 0f

            setOnClickListener { action() }
        }

    private fun render() {
        // Barra de status integrada à identidade visual, com ícones claros.
        window.statusBarColor = navy
        window.navigationBarColor = if (darkTheme) Color.rgb(12,21,22) else navy
        window.decorView.systemUiVisibility = 0
        window.decorView.setBackgroundColor(navy)
        root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            // A área externa/insets usa o mesmo azul-marinho para não criar
            // uma faixa clara entre a barra do Android e o conteúdo do app.
            background = rounded(navy, 24)
            clipToOutline = true
            setOnApplyWindowInsetsListener { view, insets ->
                view.setPadding(
                    insets.systemWindowInsetLeft,
                    insets.systemWindowInsetTop,
                    insets.systemWindowInsetRight,
                    insets.systemWindowInsetBottom
                )
                insets
            }
        }
        content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(4), dp(2), dp(4), dp(4))
            setBackgroundColor(screenColor)
            clipToOutline = false
        }
        val isLandscape = resources.configuration.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE
        val split = LinearLayout(this).apply {
            orientation = if (isLandscape) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
            setPadding(0, 0, 0, 0)
            background = rounded(navy, 22)
            clipToOutline = true
        }
        fixedHeader = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(4), dp(2), dp(4), dp(2))
            setBackgroundColor(screenColor)
        }
        val scroll = ScrollView(this).apply {
            isFillViewport = true
            clipToPadding = true
            setBackgroundColor(screenColor)
            addView(content)
        }
        val rightPane = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.TRANSPARENT)
            addView(fixedHeader, LinearLayout.LayoutParams(-1, -2))
            addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
            addView(createBottomNavigation(), LinearLayout.LayoutParams(-1, dp(52)))
        }
        if (isLandscape) {
            // A coluna esquerda é exclusiva do mapa/navegador: nenhuma função do app
            // é desenhada sobre ela. Cabeçalho, cartões e navegação ficam à direita.
            split.addView(createLiveMapView(), LinearLayout.LayoutParams(0, -1, 0.30f))
            split.addView(rightPane, LinearLayout.LayoutParams(0, -1, 0.70f))
        } else {
            split.addView(rightPane, LinearLayout.LayoutParams(-1, -1))
        }
        root.addView(split, LinearLayout.LayoutParams(-1, 0, 1f))
        setContentView(root)
        homePage()
    }

    private fun createLiveMapView(): View {
        // Área reservada para a janela PiP do Waze/Google Maps.
        return FrameLayout(this).apply {
            setBackgroundColor(Color.rgb(9, 20, 39))
            contentDescription = "Área reservada para o navegador em janela PiP"
        }
    }

    private fun showConfiguredBaseOnLiveMap() {
        if (!prefs.contains("base_lat") || !prefs.contains("base_lon")) return
        val latitude = prefs.getFloat("base_lat", 0f).toDouble()
        val longitude = prefs.getFloat("base_lon", 0f).toDouble()
        val title = prefs.getString("base_name", null)?.takeIf { it.isNotBlank() } ?: "Base cadastrada"
        nativeRouteMap?.showBaseLocation(latitude, longitude, title)
    }

    private fun updateLiveMap(routeId: String?) {
        showConfiguredBaseOnLiveMap()
        val id = routeId ?: return
        updateJourneyTrackOnMap(id)
        val location = latestFreshRouteLocation(id, 20000L) ?: return
        runOnUiThread {
            nativeRouteMap?.updateVehicle(
                location.latitude,
                location.longitude,
                if (location.hasAccuracy()) location.accuracy else 20f,
                if (android.os.Build.VERSION.SDK_INT >= 26 && location.hasBearing()) location.bearing else null,
                if (android.os.Build.VERSION.SDK_INT >= 26 && location.hasSpeed()) location.speed else null
            )
        }
    }

    /**
     * Mostra o rastro GPS da jornada atual ou, após a Chegada, o último percurso
     * concluído da rota selecionada. O desenho usa somente pontos efetivamente registrados.
     */
    private fun updateJourneyTrackOnMap(routeId: String) {
        val startedAt = prefs.getLong("journey_started_" + routeId, 0L)
        if (startedAt > 0L) {
            val gpsHistory = runCatching {
                JSONArray(prefs.getString("gps_observations", "[]"))
            }.getOrDefault(JSONArray())
            val samples = (0 until gpsHistory.length()).mapNotNull { gpsHistory.optJSONObject(it) }
                .filter { it.optString("routeId") == routeId && it.optLong("time") in startedAt..System.currentTimeMillis() }
                .map { row ->
                    JourneyGpsSample(
                        row.optDouble("lat", Double.NaN),
                        row.optDouble("lon", Double.NaN),
                        row.optDouble("accuracy", Double.NaN),
                        row.optLong("time")
                    )
                }
            val result = JourneyDistance.analyze(samples)
            nativeRouteMap?.setJourneyTrack(result.segments.map { segment ->
                segment.map { it.latitude to it.longitude }
            })
            return
        }

        val closings = runCatching {
            JSONArray(prefs.getString("daily_closings", "[]"))
        }.getOrDefault(JSONArray())
        val lastClosing = (0 until closings.length()).mapNotNull { closings.optJSONObject(it) }
            .lastOrNull { it.optString("routeId") == routeId && it.optJSONArray("journeyTrack") != null }
        val storedSegments = lastClosing?.optJSONArray("journeyTrack") ?: JSONArray()
        val segments = (0 until storedSegments.length()).mapNotNull segmentLoop@ { segmentIndex ->
            val storedSegment = storedSegments.optJSONArray(segmentIndex) ?: return@segmentLoop null
            val points = (0 until storedSegment.length()).mapNotNull pointLoop@ { pointIndex ->
                val point = storedSegment.optJSONObject(pointIndex) ?: return@pointLoop null
                val lat = point.optDouble("lat", Double.NaN)
                val lon = point.optDouble("lon", Double.NaN)
                if (lat.isFinite() && lon.isFinite() && lat in -90.0..90.0 && lon in -180.0..180.0) lat to lon else null
            }
            points.takeIf { it.size >= 2 }
        }
        nativeRouteMap?.setJourneyTrack(segments)
    }

    private fun createBottomNavigation(): View = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER; setPadding(dp(4), dp(3), dp(4), dp(3)); setBackgroundColor(navy)
        fun raisedGlyph(glyph: String): View = FrameLayout(this@MainActivity).apply {
            fun layer(color: Int, x: Float, y: Float) = TextView(this@MainActivity).apply {
                text = glyph
                textSize = 17f
                gravity = Gravity.CENTER
                includeFontPadding = false
                setTypeface(typeface, android.graphics.Typeface.BOLD)
                setTextColor(color)
                translationX = dp(x).toFloat()
                translationY = dp(y).toFloat()
            }
            // Camadas de sombra, chanfro e brilho para um relevo 3D mais perceptível.
            addView(layer(Color.rgb(3, 12, 31), 1.1f, 1.5f), FrameLayout.LayoutParams(-1, -1))
            addView(layer(Color.rgb(91, 133, 190), 0.45f, 0.65f), FrameLayout.LayoutParams(-1, -1))
            addView(layer(Color.argb(175, 255, 255, 255), -0.45f, -0.55f), FrameLayout.LayoutParams(-1, -1))
            addView(layer(Color.WHITE, 0f, 0f), FrameLayout.LayoutParams(-1, -1))
        }
        fun item(icon: String, title: String, action: () -> Unit) {
            val tile = LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER
                isClickable = true; isFocusable = true
                background = android.graphics.drawable.GradientDrawable(
                    android.graphics.drawable.GradientDrawable.Orientation.TOP_BOTTOM,
                    intArrayOf(Color.rgb(54, 91, 145), Color.rgb(12, 31, 65), navy)
                ).apply {
                    cornerRadius = dp(13).toFloat()
                    setStroke(dp(1), Color.rgb(38, 91, 155))
                }
                elevation = 0f
                translationZ = 0f
                foreground = android.graphics.drawable.RippleDrawable(
                    android.content.res.ColorStateList.valueOf(Color.argb(65, 255, 255, 255)),
                    null, rounded(Color.WHITE, 13)
                )
                setPadding(0, dp(2), 0, dp(2))
                setOnClickListener { action() }
                addView(raisedGlyph(icon), LinearLayout.LayoutParams(-1, dp(20)))
                addView(TextView(this@MainActivity).apply {
                    text=title; textSize=9f; gravity=Gravity.CENTER; setTextColor(Color.WHITE); includeFontPadding=false
                    setTypeface(typeface, android.graphics.Typeface.BOLD)

                })
            }
            addView(tile, LinearLayout.LayoutParams(0, -1, 1f))
        }
        item("⌘", "Rotas") { routesPageDialog() }
        item("▣", "Cargas") { showLoadMenu() }
        val pendingStops = deliveries.filter { !it.completed }
            .groupBy { listOf(it.address.trim().lowercase(Locale.ROOT), it.number.trim().lowercase(Locale.ROOT), it.cep.trim()).joinToString("|") }.size +
            fixedStops.count { it.routeId == selectedRouteId && !isFixedStopConfirmed(it) && !isFixedStopExcludedToday(it) }
        val statsTile = LinearLayout(this@MainActivity).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER; isClickable = true; isFocusable = true
            background = android.graphics.drawable.GradientDrawable(android.graphics.drawable.GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(Color.rgb(54,91,145), Color.rgb(12,31,65), navy)).apply { cornerRadius = dp(13).toFloat(); setStroke(dp(1), Color.rgb(38, 91, 155)) }
            elevation = 0f; translationZ = 0f
            foreground = android.graphics.drawable.RippleDrawable(android.content.res.ColorStateList.valueOf(Color.argb(65,255,255,255)), null, rounded(Color.WHITE,13))
            setOnClickListener { showReportsDialog() }
            addView(raisedGlyph("▥"), LinearLayout.LayoutParams(-1, dp(20)))
            addView(TextView(this@MainActivity).apply { text="Estatísticas"; textSize=9f; gravity=Gravity.CENTER; setTextColor(Color.WHITE); includeFontPadding=false; setTypeface(typeface, android.graphics.Typeface.BOLD) })
        }
        addView(statsTile, LinearLayout.LayoutParams(0, -1, 1f))
        val settingsTile = LinearLayout(this@MainActivity).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER; isClickable = true; isFocusable = true
            background = android.graphics.drawable.GradientDrawable(android.graphics.drawable.GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(Color.rgb(54,91,145), Color.rgb(12,31,65), navy)).apply { cornerRadius = dp(13).toFloat(); setStroke(dp(1), Color.argb(175,210,229,255)) }
            elevation = 0f; translationZ = 0f
            foreground = android.graphics.drawable.RippleDrawable(android.content.res.ColorStateList.valueOf(Color.argb(65,255,255,255)), null, rounded(Color.WHITE,13))
            setOnClickListener { showSettingsDialog() }
            addView(raisedGlyph("⚙"), LinearLayout.LayoutParams(-1, dp(20)))
            addView(TextView(this@MainActivity).apply { text="Configurações"; textSize=9f; gravity=Gravity.CENTER; setTextColor(Color.WHITE); includeFontPadding=false; setTypeface(typeface, android.graphics.Typeface.BOLD) })
        }
        addView(settingsTile, LinearLayout.LayoutParams(0, -1, 1f))
        val countTile = LinearLayout(this@MainActivity).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_VERTICAL or Gravity.RIGHT
            setPadding(0, 0, dp(7), 0)
            addView(TextView(this@MainActivity).apply {
                text = "Total $pendingStops"
                textSize = 10f
                gravity = Gravity.RIGHT
                setTextColor(Color.WHITE)
                includeFontPadding = false
                setTypeface(typeface, android.graphics.Typeface.BOLD)
            })
            addView(TextView(this@MainActivity).apply {
                text = "paradas"
                textSize = 9f
                gravity = Gravity.RIGHT
                setTextColor(Color.rgb(213, 226, 245))
                includeFontPadding = false
            })
        }
        addView(countTile, LinearLayout.LayoutParams(0, -1, 1f))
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

    private fun gpsAcceptanceRadius(accuracy: Float): Float {
        if (!accuracy.isFinite() || accuracy <= 0f) return 0f
        var radius = 50f
        while (accuracy > radius) radius += 50f
        return radius
    }

    private fun hasLocationPermission(): Boolean {
        if (android.os.Build.VERSION.SDK_INT < 23) return true
        return checkSelfPermission(android.Manifest.permission.ACCESS_FINE_LOCATION) == android.content.pm.PackageManager.PERMISSION_GRANTED ||
            checkSelfPermission(android.Manifest.permission.ACCESS_COARSE_LOCATION) == android.content.pm.PackageManager.PERMISSION_GRANTED
    }

    // Build trigger: GPS em tempo real sem reordenar automaticamente a lista.
    // Última posição realmente recente: prioriza a amostra do serviço ativo e
    // nunca trata uma localização antiga do cache do Android como posição atual.
    private fun latestFreshRouteLocation(routeId: String, maxAgeMs: Long = 15000L): android.location.Location? {
        val now = System.currentTimeMillis()
        val candidates = mutableListOf<android.location.Location>()
        currentDeviceLocation()?.takeIf { fix ->
            val age = now - fix.time
            age in 0..maxAgeMs && fix.accuracy.isFinite() && fix.accuracy > 0f &&
                fix.latitude.isFinite() && fix.longitude.isFinite() &&
                fix.latitude in -90.0..90.0 && fix.longitude in -180.0..180.0
        }?.let { candidates.add(it) }
        val observations = runCatching { JSONArray(prefs.getString("gps_observations", "[]")) }.getOrDefault(JSONArray())
        for (i in 0 until observations.length()) {
            val sample = observations.optJSONObject(i) ?: continue
            if (sample.optString("routeId") != routeId) continue
            val time = sample.optLong("time", 0L)
            val age = now - time
            val lat = sample.optDouble("lat", Double.NaN)
            val lon = sample.optDouble("lon", Double.NaN)
            val accuracy = sample.optDouble("accuracy", Double.POSITIVE_INFINITY)
            if (age !in 0..maxAgeMs || !accuracy.isFinite() || accuracy <= 0.0 ||
                !lat.isFinite() || !lon.isFinite() || lat !in -90.0..90.0 || lon !in -180.0..180.0) continue
            val location = android.location.Location("rota-facil-live").apply {
                latitude = lat
                longitude = lon
                this.accuracy = accuracy.toFloat()
                this.time = time
                if (sample.has("bearing")) bearing = sample.optDouble("bearing", 0.0).toFloat()
                if (sample.has("speed")) speed = sample.optDouble("speed", 0.0).toFloat()
            }
            candidates.add(location)
        }
        return candidates.maxByOrNull { it.time }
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
            AnchoredAlertDialogBuilder(dialogContext())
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
        // Recarrega o banco persistido antes de navegar: a Activity pode ter sido recriada.
        loadSavedStopCoordinates()
        val sharedKey = sharedCoordinateKey(address, number, cep)
        val oldAddressKey = deliveryAddressKey(address, number, "")
        val savedPoint = (
            stopCoordinates[coordinateKey]
                ?: stopCoordinates[sharedKey]
                ?: stopCoordinates[oldAddressKey]
                ?: stopCoordinates["shared:" + oldAddressKey]
                ?: stopCoordinates[legacySharedCoordinateKey(address, number, cep)]
            )?.takeIf { (lat, lon) ->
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
        selectedMapStopKey = coordinateKey
        if (savedPoint != null) {
            showDestinationOnLiveMap(savedPoint.first, savedPoint.second, listOf(address, number).filter { it.isNotBlank() }.joinToString(", "))
        } else {
            Toast.makeText(this, "Localizando o endereço para exibir no mapa…", Toast.LENGTH_SHORT).show()
            Thread {
                val point = runCatching {
                    @Suppress("DEPRECATION")
                    android.location.Geocoder(this, Locale.getDefault()).getFromLocationName(destination, 1)?.firstOrNull()?.let { it.latitude to it.longitude }
                }.getOrNull()
                runOnUiThread {
                    if (point != null) {
                        loadSavedStopCoordinates()
                        stopCoordinates[coordinateKey] = point
                        stopCoordinates[sharedKey] = point
                        persistStopCoordinates()
                        showDestinationOnLiveMap(point.first, point.second, listOf(address, number).filter { it.isNotBlank() }.joinToString(", "))
                    } else {
                        Toast.makeText(this, "Não encontrei coordenadas para este endereço. Use o botão de marcar no cartão.", Toast.LENGTH_LONG).show()
                    }
                }
            }.start()
        }
    }

    private var selectedMapStopKey: String? = null
    private var pendingMapCapture: Triple<String, String, String>? = null

    private fun handleNativeMapTap(lat: Double, lon: Double) {
        runOnUiThread {
            val pending = pendingMapCapture ?: return@runOnUiThread
            AnchoredAlertDialogBuilder(dialogContext())
                .setTitle("Salvar coordenada")
                .setMessage("Usar esta posição para ${pending.second}?\\nLat: %.6f  Lon: %.6f".format(Locale.US, lat, lon))
                .setNegativeButton("Ajustar novamente") { _, _ -> nativeRouteMap?.setCaptureMode(true) }
                .setPositiveButton("Salvar") { _, _ -> saveMapCapturedCoordinate(pending, lat, lon) }
                .show()
        }
    }

    private fun showDestinationOnLiveMap(lat: Double, lon: Double, title: String) {
        if (!lat.isFinite() || !lon.isFinite() || lat !in -90.0..90.0 || lon !in -180.0..180.0) return
        openExternalDestination(lat, lon, title)
    }

    private fun openExternalDestination(latitude: Double, longitude: Double, title: String) {
        val packageName = prefs.getString("external_navigation_package", null)
        if (packageName.isNullOrBlank()) { showExternalNavigationChooser(); return }
        val uri = when (packageName) {
            "com.google.android.apps.maps" -> Uri.parse("geo:" + latitude + "," + longitude + "?q=" + latitude + "," + longitude + "(" + Uri.encode(title) + ")")
            "com.waze" -> Uri.parse("https://waze.com/ul?ll=" + latitude + "," + longitude + "&navigate=no")
            else -> Uri.parse("geo:" + latitude + "," + longitude)
        }
        val intent = Intent(Intent.ACTION_VIEW, uri).apply {
            setPackage(packageName)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_LAUNCH_ADJACENT or Intent.FLAG_ACTIVITY_MULTIPLE_TASK)
        }
        runCatching { startActivity(intent) }.onFailure {
            Toast.makeText(this, "Não consegui abrir o destino no navegador escolhido.", Toast.LENGTH_LONG).show()
        }
    }

    private fun beginMapCoordinateCapture(key: String, address: String, number: String, cep: String) {
        selectedMapStopKey = key
        pendingMapCapture = Triple(key, listOf(address, number).filter { it.isNotBlank() }.joinToString(", "), cep)
        val location = currentDeviceLocation()?.takeIf {
            val age = System.currentTimeMillis() - it.time
            age in 0..60000L && it.hasAccuracy() && it.accuracy.isFinite() && it.accuracy in 1f..100f
        }
        if (location == null) {
            Toast.makeText(this, "Aguardando uma posição GPS válida para marcar este ponto.", Toast.LENGTH_LONG).show()
            return
        }
        AnchoredAlertDialogBuilder(dialogContext())
            .setTitle("Marcar coordenada pelo GPS")
            .setMessage("Usar sua posição atual para " + pendingMapCapture?.second +
                "?\nPrecisão informada: ±" + location.accuracy.toInt() + " m")
            .setNegativeButton("Cancelar", null)
            .setPositiveButton("Salvar") { _, _ ->
                pendingMapCapture?.let { saveMapCapturedCoordinate(it, location.latitude, location.longitude) }
            }.show()
    }

    private fun showExternalNavigationChooser() {
        val available = listOf("Google Maps" to "com.google.android.apps.maps", "Waze" to "com.waze")
            .filter { (_, packageName) -> packageManager.getLaunchIntentForPackage(packageName) != null }
        if (available.isEmpty()) {
            AnchoredAlertDialogBuilder(dialogContext()).setTitle("Nenhum navegador encontrado")
                .setMessage("Instale o Google Maps ou o Waze para usar a navegação externa.")
                .setPositiveButton("OK", null).show()
            return
        }
        AnchoredAlertDialogBuilder(dialogContext()).setTitle("Escolher aplicativo de navegação")
            .setItems(available.map { it.first }.toTypedArray()) { _, which ->
                val packageName = available[which].second
                prefs.edit().putString("external_navigation_package", packageName)
                    .putBoolean("external_navigation_mode", true).apply()
                render()
                packageManager.getLaunchIntentForPackage(packageName)?.let { launch ->
                    launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_LAUNCH_ADJACENT or Intent.FLAG_ACTIVITY_MULTIPLE_TASK)
                    runCatching { startActivity(launch) }.onFailure {
                        Toast.makeText(this, "Se o Android não abrir em tela dividida, use o seletor de janelas recentes.", Toast.LENGTH_LONG).show()
                    }
                }
            }.setNegativeButton("Cancelar", null).show()
    }

    private fun launchExternalNavigation(latitude: Double, longitude: Double) {
        val packageName = prefs.getString("external_navigation_package", null)
        if (packageName.isNullOrBlank()) {
            showExternalNavigationChooser()
            return
        }
        val uri = when (packageName) {
            "com.google.android.apps.maps" -> Uri.parse("google.navigation:q=$latitude,$longitude&mode=d")
            "com.waze" -> Uri.parse("https://waze.com/ul?ll=$latitude,$longitude&navigate=yes")
            else -> Uri.parse("geo:$latitude,$longitude")
        }
        val intent = Intent(Intent.ACTION_VIEW, uri).apply {
            setPackage(packageName)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_LAUNCH_ADJACENT or Intent.FLAG_ACTIVITY_MULTIPLE_TASK)
        }
        runCatching { startActivity(intent) }.onFailure {
            Toast.makeText(this, "Não consegui abrir o navegador escolhido. Verifique se ele está instalado.", Toast.LENGTH_LONG).show()
        }
    }

    private fun saveMapCapturedCoordinate(pending: Triple<String, String, String>, lat: Double, lon: Double) {
        if (!lat.isFinite() || !lon.isFinite() || lat !in -90.0..90.0 || lon !in -180.0..180.0) {
            Toast.makeText(this, "Coordenadas inválidas.", Toast.LENGTH_LONG).show()
            return
        }
        if (pending.first == "base") {
            prefs.edit().putFloat("base_lat", lat.toFloat()).putFloat("base_lon", lon.toFloat()).apply()
            showConfiguredBaseOnLiveMap()
            pendingMapCapture = null
            Toast.makeText(this, "Coordenada da base salva.", Toast.LENGTH_LONG).show()
            return
        }
        loadSavedStopCoordinates()
        val key = pending.first
        stopCoordinates[key] = lat to lon
        val addressParts = pending.second.split(",").map { it.trim() }
        val address = addressParts.firstOrNull().orEmpty()
        val number = addressParts.getOrNull(1).orEmpty()
        stopCoordinates[sharedCoordinateKey(address, number, pending.third)] = lat to lon
        persistStopCoordinates()
        pendingMapCapture = null
        Toast.makeText(this, "Coordenada salva no banco geográfico do Rota Fácil.", Toast.LENGTH_LONG).show()
        // Salvar/ajustar uma coordenada não inicia navegação; somente o botão
        // Navegar do cartão pode fixar um destino e desenhar o percurso.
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

    private fun hasSavedDeliveryCoordinates(item: Delivery): Boolean {
        loadSavedStopCoordinates()
        val key = deliveryAddressKey(item.address, item.number, item.cep)
        val oldKey = deliveryAddressKey(item.address, item.number, "")
        val candidates = listOf(key, sharedCoordinateKey(item.address, item.number, item.cep),
            oldKey, "shared:" + oldKey, legacySharedCoordinateKey(item.address, item.number, item.cep))
        return candidates.any { candidate ->
            stopCoordinates[candidate]?.let { (lat, lon) ->
                lat.isFinite() && lon.isFinite() && lat in -90.0..90.0 && lon in -180.0..180.0
            } == true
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
        if (key == "base") {
            prefs.edit().putFloat("base_lat", lat.toFloat()).putFloat("base_lon", lon.toFloat())
                .remove("pending_google_coordinate_key").apply()
            Toast.makeText(this, "Localização da base salva pelo Google Maps.", Toast.LENGTH_LONG).show()
            showBaseSettings()
            return
        }
        loadSavedStopCoordinates()
        stopCoordinates[key] = lat to lon
        persistStopCoordinates()
        val manualKeys = prefs.getStringSet("manual_coordinate_keys", emptySet())?.toMutableSet() ?: mutableSetOf()
        manualKeys.add(key)
        val approximateKeys = prefs.getStringSet("approximate_coordinate_keys", emptySet())?.toMutableSet() ?: mutableSetOf()
        approximateKeys.remove(key)
        prefs.edit().putStringSet("manual_coordinate_keys", manualKeys)
            .putStringSet("approximate_coordinate_keys", approximateKeys)
            .remove("pending_google_coordinate_key").apply()
        Toast.makeText(this, "Coordenadas atualizadas.", Toast.LENGTH_LONG).show()
    }

    private fun importRouteCoordinates() {
        val intent = Intent(Intent.ACTION_GET_CONTENT).apply {
            type = "*/*"
            putExtra(Intent.EXTRA_MIME_TYPES, arrayOf("text/plain", "text/csv", "application/gpx+xml", "application/json", "application/geo+json",
                "application/vnd.google-earth.kml+xml", "application/vnd.ms-excel",
                "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet", "application/vnd.oasis.opendocument.spreadsheet"))
            addCategory(Intent.CATEGORY_OPENABLE)
        }
        startActivityForResult(Intent.createChooser(intent, "Importar coordenadas (ODS, XLS, XLSX, TXT, CSV, GPX ou KML)"), 741)
    }

    private fun normalizeCoordinateText(value: String): String =
        java.text.Normalizer.normalize(value.trim().lowercase(Locale.ROOT), java.text.Normalizer.Form.NFD)
            .replace(Regex("\\p{Mn}+"), "").replace(Regex("[^a-z0-9]+"), " ").trim()

    private fun coordinateKeyForLabel(value: String, route: RoutePlan): String? {
        val normalized = normalizeCoordinateText(value)
        if (normalized in listOf("inicio", "referencia inicial", "start")) return "route-start:" + route.id
        if (normalized in listOf("final", "referencia final", "destino final", "end")) return "route-end:" + route.id
        if (value.trim() == "route-start:" + route.id || value.trim() == "route-end:" + route.id) return value.trim()
        fixedStops.firstOrNull { it.routeId == route.id && normalizeCoordinateText(it.name) == normalized }?.let { return "fixed:" + it.id }
        return null
    }

    private data class ImportedCoordinateRow(val address: String, val number: String, val cep: String, val latitude: Double, val longitude: Double)
    private data class CoordinateImportResult(val imported: Int, val alreadySaved: Int, val unmatched: Int)

    private fun readOdsRows(input: InputStream): List<List<String>> {
        // ODS é um ZIP com o XML da planilha. Use um parser XML real:
        // regex não consegue tratar corretamente namespaces, células vazias,
        // texto formatado em spans e atributos de repetição do LibreOffice.
        val content = ZipInputStream(input).use { zip ->
            var bytes: ByteArray? = null
            while (true) {
                val entry = zip.nextEntry ?: break
                if (entry.name == "content.xml") {
                    bytes = zip.readBytes()
                    break
                }
            }
            bytes
        } ?: throw IllegalArgumentException("ODS sem conteúdo de planilha (content.xml).")
        require(content.isNotEmpty()) { "A planilha ODS está vazia." }

        val tableNs = "urn:oasis:names:tc:opendocument:xmlns:table:1.0"
        val officeNs = "urn:oasis:names:tc:opendocument:xmlns:office:1.0"
        val parser = android.util.Xml.newPullParser()
        parser.setFeature(org.xmlpull.v1.XmlPullParser.FEATURE_PROCESS_NAMESPACES, true)
        parser.setInput(java.io.ByteArrayInputStream(content), "UTF-8")

        val rows = mutableListOf<List<String>>()
        var depth = 0
        var sheetDepth = -1
        var rowDepth = -1
        var cellDepth = -1
        var rowRepeat = 1
        var cellRepeat = 1
        var cellValue: String? = null
        var cellText = StringBuilder()
        var currentRow = mutableListOf<String>()

        fun repeatedCount(value: String?, limit: Int): Int =
            value?.toIntOrNull()?.coerceIn(1, limit) ?: 1

        while (true) {
            when (parser.next()) {
                org.xmlpull.v1.XmlPullParser.START_TAG -> {
                    depth++
                    val name = parser.name
                    val namespace = parser.namespace.orEmpty()
                    if (sheetDepth < 0 && name == "table" && namespace == tableNs) {
                        sheetDepth = depth // somente a primeira aba
                    } else if (sheetDepth > 0 && rowDepth < 0 &&
                        name == "table-row" && namespace == tableNs && depth > sheetDepth) {
                        rowDepth = depth
                        rowRepeat = repeatedCount(
                            parser.getAttributeValue(tableNs, "number-rows-repeated"), 1000
                        )
                        currentRow = mutableListOf()
                    } else if (rowDepth > 0 && cellDepth < 0 && depth > rowDepth &&
                        (name == "table-cell" || name == "covered-table-cell") && namespace == tableNs) {
                        cellDepth = depth
                        cellText = StringBuilder()
                        cellValue = parser.getAttributeValue(officeNs, "value")
                            ?: parser.getAttributeValue(officeNs, "string-value")
                        cellRepeat = repeatedCount(
                            parser.getAttributeValue(tableNs, "number-columns-repeated"), 256
                        )
                    }
                }
                org.xmlpull.v1.XmlPullParser.TEXT,
                org.xmlpull.v1.XmlPullParser.CDSECT,
                org.xmlpull.v1.XmlPullParser.ENTITY_REF -> {
                    if (cellDepth > 0) cellText.append(parser.text.orEmpty())
                }
                org.xmlpull.v1.XmlPullParser.END_TAG -> {
                    if (cellDepth == depth && cellDepth > 0) {
                        val value = (cellValue ?: cellText.toString())
                            .replace('\u0000', ' ').trim()
                        repeat(cellRepeat) { currentRow.add(value) }
                        cellDepth = -1
                        cellValue = null
                        cellText = StringBuilder()
                    } else if (rowDepth == depth && rowDepth > 0) {
                        if (currentRow.isNotEmpty()) {
                            repeat(rowRepeat) {
                                if (rows.size < 10000) rows.add(currentRow.toList())
                            }
                        }
                        rowDepth = -1
                        currentRow = mutableListOf()
                        if (rows.size >= 10000) break
                    } else if (sheetDepth == depth && sheetDepth > 0) {
                        break // encerra após a primeira planilha
                    }
                    depth--
                }
                org.xmlpull.v1.XmlPullParser.END_DOCUMENT -> break
            }
            if (rows.size >= 10000) break
        }
        return rows
    }

    private fun readSpreadsheetRows(uri: Uri, extension: String): List<List<String>> {
        contentResolver.openInputStream(uri).use { input ->
            requireNotNull(input) { "Não foi possível abrir a planilha." }
            if(extension=="ods")return readOdsRows(input)
            val workbook=WorkbookFactory.create(input)
            workbook.use { book ->
                val formatter=DataFormatter(Locale.ROOT); val sheet=book.getSheetAt(0); val rows=mutableListOf<List<String>>()
                for(ri in sheet.firstRowNum..sheet.lastRowNum){
                    val row=sheet.getRow(ri)
                    if(row==null)rows.add(emptyList()) else {
                        val last=row.lastCellNum.toInt().coerceIn(0,64)
                        rows.add((0 until last).map{c->row.getCell(c)?.let{formatter.formatCellValue(it)}?.trim().orEmpty()})
                    }
                    if(rows.size>=10000)break
                }
                return rows
            }
        }
    }

    private fun readCoordinateTextRows(uri: Uri): List<List<String>> {
        val bytes = contentResolver.openInputStream(uri).use { input ->
            requireNotNull(input) { "Não foi possível abrir o arquivo TXT." }
            input.readBytes()
        }
        val decoded = when {
            bytes.size >= 2 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xFE.toByte() ->
                String(bytes, 2, bytes.size - 2, Charsets.UTF_16LE)
            bytes.size >= 2 && bytes[0] == 0xFE.toByte() && bytes[1] == 0xFF.toByte() ->
                String(bytes, 2, bytes.size - 2, Charsets.UTF_16BE)
            bytes.size >= 3 && bytes[0] == 0xEF.toByte() && bytes[1] == 0xBB.toByte() && bytes[2] == 0xBF.toByte() ->
                String(bytes, 3, bytes.size - 3, Charsets.UTF_8)
            else -> {
                val utf8 = String(bytes, Charsets.UTF_8)
                if (utf8.contains('\uFFFD')) String(bytes, java.nio.charset.Charset.forName("windows-1252")) else utf8
            }
        }
        return splitCoordinateCsv(decoded)
    }

    private fun splitCoordinateCsv(raw: String): List<List<String>> {
        val lines = raw.removePrefix("\uFEFF").lineSequence().filter { it.isNotBlank() }.toList()
        if (lines.isEmpty()) return emptyList()
        fun delimiterCount(line: String, delimiter: Char): Int {
            var quoted = false
            var count = 0
            var i = 0
            while (i < line.length) {
                val ch = line[i]
                if (ch == '"') {
                    if (quoted && i + 1 < line.length && line[i + 1] == '"') i++
                    else quoted = !quoted
                } else if (ch == delimiter && !quoted) count++
                i++
            }
            return count
        }
        val sample = lines.first()
        val delimiter = listOf('\t', ';', ',').maxByOrNull { delimiterCount(sample, it) }
            ?.takeIf { delimiterCount(sample, it) > 0 } ?: '\t'
        return lines.map { line ->
            val cells = mutableListOf<String>()
            val cell = StringBuilder()
            var quoted = false
            var i = 0
            while (i < line.length) {
                val ch = line[i]
                when {
                    ch == '"' && quoted && i + 1 < line.length && line[i + 1] == '"' -> { cell.append('"'); i++ }
                    ch == '"' -> quoted = !quoted
                    ch == delimiter && !quoted -> { cells.add(cell.toString().trim()); cell.setLength(0) }
                    else -> cell.append(ch)
                }
                i++
            }
            cells.add(cell.toString().trim())
            cells
        }
    }

    private fun parseCoordinateRows(rows: List<List<String>>): List<ImportedCoordinateRow> {
        if (rows.isEmpty()) return emptyList()
        fun h(v: String) = normalizeCoordinateText(v).replace(" ", "")
        val headers = rows.first().map(::h)
        fun col(vararg names: String) = headers.indexOfFirst { it in names.map(::h) }
        val addressCol = col("endereco", "logradouro", "rua", "address", "street", "endereco completo")
        val numberCol = col("numero", "num", "number")
        val cepCol = col("cep", "codigo postal", "zipcode", "zip")
        val coordinateCol = col("coordenadas", "coordenada", "coordinates", "coordinate", "gps", "localizacao")
        val latCol = col("latitude", "lat")
        val lonCol = col("longitude", "lon", "lng", "long")
        val headed = addressCol >= 0 && (coordinateCol >= 0 || (latCol >= 0 && lonCol >= 0))
        val data = if (headed) rows.drop(1) else rows
        val out = mutableListOf<ImportedCoordinateRow>()
        for (cells in data) {
            fun cell(i: Int) = cells.getOrNull(i).orEmpty().trim().trim('"')
            val addressIndex = if (headed) addressCol else 0
            val coordinateText = if (headed && coordinateCol >= 0) cell(coordinateCol) else ""
            var address = cell(addressIndex)
            var number = if (headed && numberCol >= 0) cell(numberCol) else ""
            val cep = if (headed && cepCol >= 0) cell(cepCol).filter(Char::isDigit) else ""
            if (number.isBlank()) {
                val m = Regex("(?i)(?:[,;]\\s*|\\s+)(\\d{1,5}[A-Z]?|S\\s*/?\\s*N|N\\s*/?\\s*A)\\s*$").find(address)
                if (m != null) {
                    number = m.groupValues[1].replace(Regex("\\s+"), "").uppercase(Locale.ROOT)
                    address = address.substring(0, m.range.first).trim().trim(',', ';', '-', ' ')
                }
            }
            val pair = if (coordinateText.isNotBlank()) {
                Regex("(-?\\d+(?:[.,]\\d+)?)\\s*[,;\\s]+\\s*(-?\\d+(?:[.,]\\d+)?)").find(coordinateText)
            } else null
            val latitude = if (pair != null) pair.groupValues[1].replace(',', '.').toDoubleOrNull()
                else cell(if (headed) latCol else cells.size - 2).replace(',', '.').toDoubleOrNull()
            val longitude = if (pair != null) pair.groupValues[2].replace(',', '.').toDoubleOrNull()
                else cell(if (headed) lonCol else cells.size - 1).replace(',', '.').toDoubleOrNull()
            if (address.isNotBlank() && number.isNotBlank() && latitude != null && longitude != null &&
                latitude.isFinite() && longitude.isFinite() && latitude in -90.0..90.0 && longitude in -180.0..180.0) {
                out.add(ImportedCoordinateRow(address, number, cep, latitude, longitude))
            }
        }
        return out
    }

    private fun matchImportedAddress(row:ImportedCoordinateRow,route:RoutePlan):String?{
        val exact=buildDeliveryAddressKey(row.address,row.number,row.cep);val noCep=buildDeliveryAddressKey(row.address,row.number,"")
        val matches=linkedSetOf<String>()
        deliveries.filter{it.address.isNotBlank()&&it.number.isNotBlank()}.forEach{
            val key=deliveryAddressKey(it.address,it.number,it.cep)
            if(key==exact||(row.cep.isBlank()&&deliveryAddressKey(it.address,it.number,"")==noCep))matches.add(key)
        }
        fixedStops.filter{it.routeId==route.id&&it.address.isNotBlank()&&it.number.isNotBlank()}.forEach{
            val key=buildDeliveryAddressKey(it.address,it.number,it.cep)
            if(key==exact||(row.cep.isBlank()&&buildDeliveryAddressKey(it.address,it.number,"")==noCep))matches.add("fixed:"+it.id)
        }
        if(buildDeliveryAddressKey(route.startStreet,route.startNumber,route.startCep)==exact)matches.add("route-start:"+route.id)
        if(buildDeliveryAddressKey(route.endStreet,route.endNumber,route.endCep)==exact)matches.add("route-end:"+route.id)
        return matches.singleOrNull()
    }

    private fun importAddressCoordinates(rows:List<ImportedCoordinateRow>,route:RoutePlan):CoordinateImportResult{
        loadSavedStopCoordinates();var imported=0;var saved=0;var unmatched=0;val seen=mutableSetOf<String>()
        rows.forEach{row->
            val key=matchImportedAddress(row,route)
            if(key==null||!seen.add(key)){unmatched++;return@forEach}
            val exists=if(key.startsWith("fixed:")||key.startsWith("route-"))stopCoordinates.containsKey(key)
                else deliveries.firstOrNull{deliveryAddressKey(it.address,it.number,it.cep)==key}?.let{hasSavedDeliveryCoordinates(it)}?:stopCoordinates.containsKey(key)
            if(exists){saved++;return@forEach}
            stopCoordinates[key]=row.latitude to row.longitude
            if(!key.startsWith("fixed:")&&!key.startsWith("route-")){
                deliveries.firstOrNull{deliveryAddressKey(it.address,it.number,it.cep)==key}?.let{
                    stopCoordinates[sharedCoordinateKey(it.address,it.number,it.cep)]=row.latitude to row.longitude
                }
            }
            imported++
        }
        if(imported>0)persistStopCoordinates()
        return CoordinateImportResult(imported,saved,unmatched)
    }

    private fun parseCoordinateImport(raw:String,route:RoutePlan):Int{
        val addressRows=parseCoordinateRows(splitCoordinateCsv(raw))
        if(addressRows.isNotEmpty())return importAddressCoordinates(addressRows,route).imported
        val imported=mutableMapOf<String,Pair<Double,Double>>()
        raw.lineSequence().forEach{line->
            val cells=line.trim().split(';','\t').takeIf{it.size>=3}?:line.trim().split(',').takeIf{it.size>=3}?:return@forEach
            val lat=cells[cells.size-2].trim().replace(',','.').toDoubleOrNull();val lon=cells.last().trim().replace(',','.').toDoubleOrNull()
            val key=coordinateKeyForLabel(cells.first().trim().trim('"'),route)
            if(key!=null&&lat!=null&&lon!=null&&lat in -90.0..90.0&&lon in -180.0..180.0)imported[key]=lat to lon
        }
        Regex("(?is)<wpt\\b([^>]*)>(.*?)</wpt>").findAll(raw).forEach{m->
            val attrs=m.groupValues[1];val body=m.groupValues[2]
            val lat=Regex("lat=[\\\"']([^\\\"']+)").find(attrs)?.groupValues?.get(1)?.toDoubleOrNull()
            val lon=Regex("lon=[\\\"']([^\\\"']+)").find(attrs)?.groupValues?.get(1)?.toDoubleOrNull()
            val name=Regex("(?is)<name[^>]*>(.*?)</name>").find(body)?.groupValues?.get(1)?.replace(Regex("<[^>]+>"),"")?.trim()
            val key=name?.let{coordinateKeyForLabel(it,route)}
            if(key!=null&&lat!=null&&lon!=null&&lat in -90.0..90.0&&lon in -180.0..180.0)imported[key]=lat to lon
        }
        Regex("(?is)<Placemark[^>]*>(.*?)</Placemark>").findAll(raw).forEach{m->
            val body=m.groupValues[1];val name=Regex("(?is)<name[^>]*>(.*?)</name>").find(body)?.groupValues?.get(1)?.replace(Regex("<[^>]+>"),"")?.trim()
            val pair=Regex("<coordinates>\\s*(-?[0-9.]+),(-?[0-9.]+)").find(body);val key=name?.let{coordinateKeyForLabel(it,route)}
            val lon=pair?.groupValues?.get(1)?.toDoubleOrNull();val lat=pair?.groupValues?.get(2)?.toDoubleOrNull()
            if(key!=null&&lat!=null&&lon!=null&&lat in -90.0..90.0&&lon in -180.0..180.0)imported[key]=lat to lon
        }
        loadSavedStopCoordinates();var added=0
        imported.forEach{(key,point)->if(!stopCoordinates.containsKey(key)){stopCoordinates[key]=point;added++}}
        if(added>0)persistStopCoordinates()
        return added
    }

    private fun handleCoordinateImport(uri:Uri?){
        if(uri==null)return
        val route=routes.firstOrNull{it.id==(coordinateImportRouteId?:selectedRouteId)}?:return
        coordinateImportRouteId=null
        val mime=contentResolver.getType(uri).orEmpty().lowercase(Locale.ROOT)
        val displayName = runCatching {
            contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) cursor.getString(0).orEmpty() else ""
            }.orEmpty()
        }.getOrDefault("")
        val path = (displayName.ifBlank { uri.lastPathSegment.orEmpty() }).lowercase(Locale.ROOT)
        val ext=when{
            path.endsWith(".xlsx")||mime.contains("spreadsheetml")->"xlsx"
            path.endsWith(".xls")||mime.contains("ms-excel")->"xls"
            path.endsWith(".ods")||mime.contains("opendocument.spreadsheet")->"ods"
            path.endsWith(".txt")||mime.startsWith("text/")->"txt"
            else->"txt"
        }
        val result = runCatching {
            val rows = if (ext in listOf("xlsx", "xls", "ods")) readSpreadsheetRows(uri, ext)
                else readCoordinateTextRows(uri)
            importAddressCoordinates(parseCoordinateRows(rows), route)
        }.getOrElse {
            Toast.makeText(this, "Falha ao ler arquivo: " + (it.message ?: "formato inválido"), Toast.LENGTH_LONG).show()
            return
        }
        if (result.imported == 0 && result.alreadySaved == 0 && result.unmatched == 0) {
            val raw = runCatching { contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() } }.getOrNull().orEmpty()
            val legacyCount = parseCoordinateImport(raw, route)
            if (legacyCount > 0) {
                Toast.makeText(this, "$legacyCount coordenada(s) importada(s).", Toast.LENGTH_LONG).show()
                return
            }
        }
        Toast.makeText(this, result.imported.toString() + " importada(s), " + result.alreadySaved +
            " preservada(s) por já existirem e " + result.unmatched + " sem correspondência.", Toast.LENGTH_LONG).show()
        if (result.imported > 0) Toast.makeText(this, "Use Atualizar lista para recalcular a sequência.", Toast.LENGTH_LONG).show()
    }


    private fun loadMapAt(location: android.location.Location) {
        nativeRouteMap?.updateVehicle(
            location.latitude,
            location.longitude,
            if (location.hasAccuracy()) location.accuracy else 20f
        )
        nativeRouteMap?.centerOnVehicle()
        Toast.makeText(this, "Mapa centralizado na sua posição.", Toast.LENGTH_SHORT).show()
    }

    private fun centerMapOnCurrentLocation() {
        if (!hasLocationPermission()) {
            requestMapLocationPermission()
            return
        }
        val manager = getSystemService(LOCATION_SERVICE) as android.location.LocationManager
        val recent = currentDeviceLocation()?.takeIf { location ->
            val age = System.currentTimeMillis() - location.time
            age in 0..60000L && location.hasAccuracy() &&
                location.accuracy.isFinite() && location.accuracy > 0f
        }
        if (recent != null) {
            loadMapAt(recent)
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
        Toast.makeText(this, "Obtendo uma posição GPS atual…", Toast.LENGTH_LONG).show()
        runCatching {
            manager.requestSingleUpdate(provider, { fresh ->
                val age = System.currentTimeMillis() - fresh.time
                if (age in 0..120000L && fresh.hasAccuracy() &&
                    fresh.accuracy.isFinite() && fresh.accuracy > 0f) {
                    loadMapAt(fresh)
                } else {
                    Toast.makeText(this, "A posição recebida ainda não é confiável. Aguarde o GPS e tente novamente.", Toast.LENGTH_LONG).show()
                }
            }, mainLooper)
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
        val items = listOf("⊕" to "Mapa", "⌘" to "Rotas", "▤" to "Histórico", "⚙" to "Configurações")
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
                        3 -> showSettingsDialog()
                    }
                }
            }
            cell.addView(label(pair.first, 21f, if (active) cyan else Color.WHITE, true).apply { gravity = Gravity.CENTER })
            cell.addView(label(pair.second, 9f, if (active) cyan else Color.WHITE, true).apply { gravity = Gravity.CENTER })
            bar.addView(cell, LinearLayout.LayoutParams(0, -1, 1f))
            if (index < items.lastIndex) bar.addView(View(this).apply { setBackgroundColor(Color.rgb(91, 119, 116)) },
                LinearLayout.LayoutParams(dp(1), dp(42)).apply { gravity = Gravity.CENTER_VERTICAL })
        }
        return bar
    }

    private fun routesPageDialog() {
        val dialog=android.app.Dialog(dialogContext())
        val outer=LinearLayout(this).apply { orientation=LinearLayout.VERTICAL;setPadding(dp(16),dp(8),dp(16),dp(2));background=rounded(screenColor,18) }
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
        anchorDialogToAppColumn(dialog, 0.82f)
    }


    // Espelho estatístico independente: a limpeza de relatórios nunca altera
    // confirmações operacionais, cartões, coordenadas ou aprendizagem geográfica.
    private fun statisticsRecordId(key: String, row: JSONObject): String {
        val time = if (key == "stats_journey_closings") row.optLong("closedAt") else row.optLong("confirmedAt")
        val identity = when (key) {
            "stats_delivery_events" -> row.optString("deliveryId") + "|" + row.optString("code")
            "stats_fixed_events" -> row.optString("fixedStopId")
            "stats_quick_events" -> row.optString("operation") + "|" + row.optString("stopKey")
            "stats_journey_closings" -> row.optString("loadId") + "|" + row.optString("dayKey")
            else -> row.optString("stopKey")
        }
        return key + "|" + row.optString("routeId") + "|" + time + "|" + identity
    }

    private fun ensureStatisticsHistory() {
        if (prefs.getBoolean("stats_history_migrated_v1", false)) return
        fun copyHistory(sourceKey: String, targetKey: String): String {
            val source = runCatching { JSONArray(prefs.getString(sourceKey, "[]") ?: "[]") }.getOrDefault(JSONArray())
            val copied = JSONArray()
            for (i in 0 until source.length()) {
                val row = source.optJSONObject(i) ?: continue
                copied.put(JSONObject(row.toString()).put("statsId", statisticsRecordId(targetKey, row)))
            }
            return copied.toString()
        }
        prefs.edit()
            .putString("stats_delivery_events", copyHistory("delivery_confirmations", "stats_delivery_events"))
            .putString("stats_fixed_events", copyHistory("fixed_stop_confirmations", "stats_fixed_events"))
            .putString("stats_casual_events", copyHistory("casual_collection_confirmations", "stats_casual_events"))
            .putString("stats_quick_events", copyHistory("quick_operation_history", "stats_quick_events"))
            .putString("stats_journey_closings", copyHistory("daily_closings", "stats_journey_closings"))
            .putBoolean("stats_history_migrated_v1", true)
            .apply()
    }

    private fun appendStatisticsRecord(key: String, record: JSONObject) {
        ensureStatisticsHistory()
        val id = statisticsRecordId(key, record)
        val history = runCatching { JSONArray(prefs.getString(key, "[]") ?: "[]") }.getOrDefault(JSONArray())
        if ((0 until history.length()).any { history.optJSONObject(it)?.optString("statsId") == id }) return
        history.put(JSONObject(record.toString()).put("statsId", id))
        prefs.edit().putString(key, history.toString()).apply()
    }

    private fun statisticsDayKey(timestamp: Long): String =
        java.text.SimpleDateFormat("yyyyMMdd", Locale.ROOT).format(Date(timestamp))

    private fun fixedPointsCount(rows: List<JSONObject>): Int =
        rows.map { row ->
            val day = row.optString("dayKey").ifBlank { statisticsDayKey(row.optLong("confirmedAt")) }
            day + "|" + row.optString("fixedStopId").ifBlank { row.optString("name") + "|" + row.optString("address") }
        }.distinct().size


    private fun guPointSummaries(routeId: String, startAt: Long, endExclusive: Long): List<JSONObject> {
        ensureStatisticsHistory()
        val raw = JSONArray(prefs.getString("stats_delivery_events", "[]") ?: "[]")
        val rows = (0 until raw.length()).mapNotNull { raw.optJSONObject(it) }.filter {
            it.optString("routeId") == routeId && it.optLong("confirmedAt", 0L) in startAt until endExclusive &&
                it.optLong("confirmedAt", 0L) > 0L && it.optString("address").isNotBlank()
        }
        val calendar = java.util.Calendar.getInstance()
        val groups = rows.groupBy { row ->
            calendar.timeInMillis = row.optLong("confirmedAt")
            calendar.set(java.util.Calendar.DAY_OF_WEEK, java.util.Calendar.MONDAY)
            calendar.set(java.util.Calendar.HOUR_OF_DAY, 0); calendar.set(java.util.Calendar.MINUTE, 0)
            calendar.set(java.util.Calendar.SECOND, 0); calendar.set(java.util.Calendar.MILLISECOND, 0)
            calendar.timeInMillis.toString() + "|" + deliveryAddressKey(row.optString("address"), row.optString("number"), row.optString("cep"))
        }
        return groups.mapNotNull { (groupKey, visits) ->
            val daysVisited = visits.map { it.optString("dayKey").ifBlank { statisticsDayKey(it.optLong("confirmedAt")) } }.distinct().size
            if (daysVisited < 3 || visits.size <= 30) return@mapNotNull null
            val first = visits.first()
            JSONObject().put("key", groupKey.substringAfter("|")).put("address", first.optString("address"))
                .put("number", first.optString("number")).put("objects", visits.size).put("visits", daysVisited)
        }.sortedWith(compareByDescending<JSONObject> { it.optInt("objects") }.thenByDescending { it.optInt("visits") })
    }

    private fun currentWeekGuAddressKeys(routeId: String): Set<String> {
        val week = java.util.Calendar.getInstance()
        week.set(java.util.Calendar.DAY_OF_WEEK, java.util.Calendar.MONDAY)
        week.set(java.util.Calendar.HOUR_OF_DAY, 0); week.set(java.util.Calendar.MINUTE, 0)
        week.set(java.util.Calendar.SECOND, 0); week.set(java.util.Calendar.MILLISECOND, 0)
        val start = week.timeInMillis
        return guPointSummaries(routeId, start, start + 7L * 24L * 60L * 60L * 1000L).map { it.optString("key") }.toSet()
    }

    private fun buildStatisticsSummary(routeId: String, startAt: Long, endExclusive: Long): JSONObject {
        ensureStatisticsHistory()
        val rangeStart = startAt
        val rangeEnd = endExclusive.coerceAtLeast(rangeStart + 1L)
        fun read(key: String): List<JSONObject> {
            val raw = runCatching { JSONArray(prefs.getString(key, "[]") ?: "[]") }.getOrDefault(JSONArray())
            return (0 until raw.length()).mapNotNull { raw.optJSONObject(it) }.filter { it.optString("routeId") == routeId }
        }
        val closings = read("stats_journey_closings").filter {
            val started = it.optLong("journeyStartedAt", 0L)
            val closed = it.optLong("closedAt", 0L)
            closed >= rangeStart && closed < rangeEnd && started > 0L && closed > started
        }.groupBy { it.optString("dayKey").ifBlank { statisticsDayKey(it.optLong("closedAt")) } }
            .values.mapNotNull { it.maxByOrNull { row -> row.optLong("closedAt") } }
        val workDays = closings.map { it.optString("dayKey").ifBlank { statisticsDayKey(it.optLong("closedAt")) } }.toSet()
        fun events(key: String): List<JSONObject> = read(key).filter { row ->
            val timestamp = row.optLong("confirmedAt", 0L)
            timestamp >= rangeStart && timestamp < rangeEnd && timestamp > 0L && statisticsDayKey(timestamp) in workDays
        }
        val deliveries = events("stats_delivery_events")
        val fixed = events("stats_fixed_events")
        val casual = events("stats_casual_events")
        val quick = events("stats_quick_events")
        val delivered = deliveries.count { it.optString("outcome", "delivered") != "not_delivered" }
        val notDelivered = deliveries.size - delivered
        val totalObjects = delivered + notDelivered
        val fixedObjects = fixed.sumOf { it.optInt("collectedObjects", 0).coerceAtLeast(0) }
        val casualObjects = casual.sumOf { it.optInt("collectedObjects", 0).coerceAtLeast(0) }
        fun quickTotal(operation: String) = quick.filter { it.optString("operation") == operation }
            .sumOf { it.optInt("quantity", 0).coerceAtLeast(0) }
        val mailbagsDelivered = quickTotal("Malote entregue")
        val mailbagsCollected = quickTotal("Malote recebido")
        val reverseObjects = quickTotal("Logística Reversa (recebimento de objetos)") + casualObjects
        val simpleObjects = quickTotal("Objeto simples")
        fun normalizedStop(address: String, number: String): String =
            java.text.Normalizer.normalize((address + " " + number).trim().lowercase(Locale.ROOT), java.text.Normalizer.Form.NFD)
                .replace(Regex("\\p{Mn}+"), "").replace(Regex("[^a-z0-9]+"), " ").trim()
        val stopKeys = linkedSetOf<String>()
        deliveries.forEach { row ->
            val key = normalizedStop(row.optString("address"), row.optString("number")).ifBlank { row.optString("stopKey") }
            if (key.isNotBlank()) stopKeys.add(statisticsDayKey(row.optLong("confirmedAt")) + "|" + key)
        }
        fixed.forEach { row ->
            val key = normalizedStop(row.optString("address"), row.optString("number")).ifBlank { row.optString("fixedStopId") }
            if (key.isNotBlank()) stopKeys.add(statisticsDayKey(row.optLong("confirmedAt")) + "|" + key)
        }
        quick.filter { !it.optBoolean("extraStop", false) && it.optString("address").isNotBlank() }.forEach { row ->
            val key = normalizedStop(row.optString("address"), row.optString("number")).ifBlank { row.optString("stopKey") }
            if (key.isNotBlank()) stopKeys.add(statisticsDayKey(row.optLong("confirmedAt")) + "|" + key)
        }
        quick.filter { it.optBoolean("extraStop", false) }.forEach { row ->
            row.optString("stopKey").takeIf { it.isNotBlank() }?.let {
                stopKeys.add(statisticsDayKey(row.optLong("confirmedAt")) + "|extra:" + it)
            }
        }
        val totalMinutes = closings.sumOf {
            ((it.optLong("closedAt") - it.optLong("journeyStartedAt")) / 60000L).coerceAtLeast(0L)
        }
        val totalMeters = closings.filter { it.optBoolean("distanceComplete", false) }.sumOf { row ->
            row.optDouble("distanceMeters", 0.0).takeIf { it.isFinite() && it > 0.0 } ?: 0.0
        }
        val distanceDays = closings.count { it.optBoolean("distanceComplete", false) && it.optDouble("distanceMeters", 0.0) > 0.0 }
        val days = workDays.size
        val efficiency = if (totalObjects > 0) delivered * 100.0 / totalObjects else 0.0
        val objectsPerPoint = if (stopKeys.isNotEmpty()) delivered.toDouble() / stopKeys.size else 0.0
        return JSONObject()
            .put("days", days).put("totalMinutes", totalMinutes).put("totalMeters", totalMeters)
            .put("distanceDays", distanceDays).put("totalObjects", totalObjects)
            .put("delivered", delivered).put("notDelivered", notDelivered).put("efficiency", efficiency)
            .put("fixedObjects", fixedObjects).put("fixedPoints", fixedPointsCount(fixed))
            .put("casualObjects", casualObjects).put("mailbagsDelivered", mailbagsDelivered)
            .put("mailbagsCollected", mailbagsCollected).put("reverseObjects", reverseObjects)
            .put("simpleObjects", simpleObjects).put("stops", stopKeys.size)
            .put("objectsPerPoint", objectsPerPoint)
            .put("averageMinutes", if (days > 0) totalMinutes.toDouble() / days else 0.0)
            .put("averageMeters", if (days > 0) totalMeters / days else 0.0)
            .put("averageObjects", if (days > 0) totalObjects.toDouble() / days else 0.0)
            .put("averageDelivered", if (days > 0) delivered.toDouble() / days else 0.0)
            .put("averageNotDelivered", if (days > 0) notDelivered.toDouble() / days else 0.0)
            .put("averageFixedObjects", if (days > 0) fixedObjects.toDouble() / days else 0.0)
            .put("averageFixedPoints", if (days > 0) fixedPointsCount(fixed).toDouble() / days else 0.0)
            .put("averageMailbagsDelivered", if (days > 0) mailbagsDelivered.toDouble() / days else 0.0)
            .put("averageMailbagsCollected", if (days > 0) mailbagsCollected.toDouble() / days else 0.0)
            .put("averageReverseObjects", if (days > 0) reverseObjects.toDouble() / days else 0.0)
            .put("averageSimpleObjects", if (days > 0) simpleObjects.toDouble() / days else 0.0)
    }

    private fun showReportsDialog() {
        val routeId = selectedRouteId.orEmpty()
        val routeName = routes.firstOrNull { it.id == routeId }?.name ?: "Rota"
        val dialog = android.app.Dialog(dialogContext())
        val outer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(10), dp(14), dp(8))
            background = rounded(screenColor, 18)
        }
        outer.addView(label("Estatísticas", 20f, primaryTextColor, true))
        outer.addView(label("Rota " + routeName, 12f, secondaryTextColor))
        outer.addView(label("Período", 12f, secondaryTextColor, true).apply {
            setPadding(0, dp(10), 0, dp(4))
        })

        val startCalendar = java.util.Calendar.getInstance().apply {
            set(java.util.Calendar.HOUR_OF_DAY, 0)
            set(java.util.Calendar.MINUTE, 0)
            set(java.util.Calendar.SECOND, 0)
            set(java.util.Calendar.MILLISECOND, 0)
        }
        val endCalendar = (startCalendar.clone() as java.util.Calendar)
        fun dateLabel(calendar: java.util.Calendar): String =
            java.text.SimpleDateFormat("dd/MM/yyyy", Locale("pt", "BR")).format(calendar.time)
        lateinit var updateDateButtons: () -> Unit
        lateinit var renderReport: () -> Unit
        val dateActions = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val startButton = modernButton("De: " + dateLabel(startCalendar), {
            android.app.DatePickerDialog(this, { _, year, month, day ->
                startCalendar.set(year, month, day, 0, 0, 0)
                startCalendar.set(java.util.Calendar.MILLISECOND, 0)
                if (startCalendar.timeInMillis > endCalendar.timeInMillis) {
                    endCalendar.timeInMillis = startCalendar.timeInMillis
                }
                updateDateButtons()
                renderReport()
            }, startCalendar.get(java.util.Calendar.YEAR), startCalendar.get(java.util.Calendar.MONTH),
                startCalendar.get(java.util.Calendar.DAY_OF_MONTH)).show()
        }, true)
        val endButton = modernButton("Até: " + dateLabel(endCalendar), {
            android.app.DatePickerDialog(this, { _, year, month, day ->
                endCalendar.set(year, month, day, 0, 0, 0)
                endCalendar.set(java.util.Calendar.MILLISECOND, 0)
                if (endCalendar.timeInMillis < startCalendar.timeInMillis) {
                    startCalendar.timeInMillis = endCalendar.timeInMillis
                }
                updateDateButtons()
                renderReport()
            }, endCalendar.get(java.util.Calendar.YEAR), endCalendar.get(java.util.Calendar.MONTH),
                endCalendar.get(java.util.Calendar.DAY_OF_MONTH)).show()
        })
        updateDateButtons = {
            startButton.text = "De: " + dateLabel(startCalendar)
            endButton.text = "Até: " + dateLabel(endCalendar)
        }
        dateActions.addView(startButton, LinearLayout.LayoutParams(0, dp(44), 1f).apply { rightMargin = dp(4) })
        dateActions.addView(endButton, LinearLayout.LayoutParams(0, dp(44), 1f).apply { leftMargin = dp(4) })
        outer.addView(dateActions)

        val report = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        outer.addView(ScrollView(this).apply {
            isFillViewport = true
            addView(report)
        }, LinearLayout.LayoutParams(-1, 0, 1f).apply { topMargin = dp(8) })

        fun fmt(value: Double, decimals: Int = 1): String =
            String.format(Locale("pt", "BR"), "%." + decimals + "f", value)
        fun section(title: String) {
            report.addView(label(title, 13f, primaryTextColor, true).apply {
                setPadding(0, dp(12), 0, dp(5))
            })
        }
        fun metric(title: String, total: String, average: String) {
            val card = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(10), dp(8), dp(10), dp(8))
                background = rounded(cardColor, 9)
            }
            card.addView(label(title, 12f, primaryTextColor, true))
            val values = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(0, dp(6), 0, 0)
            }
            val totalColumn = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                addView(label("TOTAL", 10f, secondaryTextColor, true))
                addView(label(total, 13f, primaryTextColor, true).apply {
                    setPadding(0, dp(2), 0, 0)
                })
            }
            val averageColumn = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                addView(label("MÉDIA", 10f, secondaryTextColor, true))
                addView(label(average, 13f, primaryTextColor, true).apply {
                    setPadding(0, dp(2), 0, 0)
                })
            }
            values.addView(totalColumn, LinearLayout.LayoutParams(0, -2, 1f))
            values.addView(averageColumn, LinearLayout.LayoutParams(0, -2, 1f))
            card.addView(values)
            report.addView(card, LinearLayout.LayoutParams(-1, -2).apply {
                bottomMargin = dp(4)
            })
        }
        fun highlightRow(leftTitle: String, leftValue: String, rightTitle: String, rightValue: String) {
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            fun tile(title: String, value: String): LinearLayout = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(10), dp(10), dp(8), dp(10))
                background = rounded(cardColor, 11)
                addView(label(title, 11f, secondaryTextColor, true))
                addView(label(value, 19f, primaryTextColor, true).apply {
                    setPadding(0, dp(3), 0, 0)
                })
            }
            row.addView(tile(leftTitle, leftValue),
                LinearLayout.LayoutParams(0, -2, 1f).apply { rightMargin = dp(4) })
            row.addView(tile(rightTitle, rightValue),
                LinearLayout.LayoutParams(0, -2, 1f).apply { leftMargin = dp(4) })
            report.addView(row, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(4) })
        }

        val exportActions = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        exportActions.addView(modernButton("Exportar PDF", {
            exportStatistics(routeId, startCalendar.timeInMillis,
                endCalendar.timeInMillis + 86400000L, true)
        }, true), LinearLayout.LayoutParams(0, dp(42), 1f).apply { rightMargin = dp(4) })
        exportActions.addView(modernButton("Exportar CSV", {
            exportStatistics(routeId, startCalendar.timeInMillis,
                endCalendar.timeInMillis + 86400000L, false)
        }), LinearLayout.LayoutParams(0, dp(42), 1f).apply { leftMargin = dp(4) })
        outer.addView(exportActions)

        val countActions = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        countActions.addView(modernButton("Zerar contagem", {
            AnchoredAlertDialogBuilder(dialogContext()).setTitle("Zerar contagem estatística")
                .setMessage("Os próximos relatórios começarão a contar a partir de agora. O histórico operacional, cartões, endereços, coordenadas e aprendizagem geográfica serão preservados.")
                .setNegativeButton("Cancelar", null)
                .setPositiveButton("Zerar") { _, _ ->
                    prefs.edit().putLong("stats_counter_start_" + routeId, System.currentTimeMillis()).apply()
                    Toast.makeText(this, "Contagem estatística reiniciada.", Toast.LENGTH_LONG).show()
                    dialog.dismiss()
                    showReportsDialog()
                }.show()
        }, true), LinearLayout.LayoutParams(0, dp(42), 1f).apply { rightMargin = dp(4) })
        countActions.addView(modernButton("Limpar período", {
            val rangeStart = startCalendar.timeInMillis
            val rangeEnd = endCalendar.timeInMillis + 86400000L
            AnchoredAlertDialogBuilder(dialogContext()).setTitle("Limpar histórico estatístico")
                .setMessage("Serão removidos somente os registros estatísticos da Rota " + routeName + " no período selecionado. Os históricos operacionais, cartões, endereços, coordenadas e dados usados pela roteirização não serão alterados.")
                .setNegativeButton("Cancelar", null)
                .setPositiveButton("Limpar") { _, _ ->
                    val keys = listOf(
                        "stats_delivery_events" to "confirmedAt", "stats_fixed_events" to "confirmedAt",
                        "stats_casual_events" to "confirmedAt", "stats_quick_events" to "confirmedAt",
                        "stats_journey_closings" to "closedAt"
                    )
                    val editor = prefs.edit()
                    keys.forEach { (key, timeKey) ->
                        val source = runCatching { JSONArray(prefs.getString(key, "[]") ?: "[]") }.getOrDefault(JSONArray())
                        val kept = JSONArray()
                        for (i in 0 until source.length()) {
                            val row = source.optJSONObject(i) ?: continue
                            if (row.optString("routeId") != routeId ||
                                row.optLong(timeKey, 0L) !in rangeStart until rangeEnd) kept.put(row)
                        }
                        editor.putString(key, kept.toString())
                    }
                    editor.apply()
                    Toast.makeText(this, "Histórico estatístico do período removido.", Toast.LENGTH_LONG).show()
                    dialog.dismiss()
                    showReportsDialog()
                }.show()
        }), LinearLayout.LayoutParams(0, dp(42), 1f).apply { leftMargin = dp(4) })
        outer.addView(countActions)
        outer.addView(modernButton("Limpar tudo", {
            AnchoredAlertDialogBuilder(dialogContext()).setTitle("Limpar todas as estatísticas")
                .setMessage("Isso apagará somente o histórico estatístico desta rota. Os registros operacionais e todos os dados de cartões, endereços, coordenadas e aprendizagem geográfica permanecerão intactos.")
                .setNegativeButton("Cancelar", null)
                .setPositiveButton("Limpar tudo") { _, _ ->
                    val keys = listOf("stats_delivery_events", "stats_fixed_events", "stats_casual_events",
                        "stats_quick_events", "stats_journey_closings")
                    val editor = prefs.edit()
                    keys.forEach { key ->
                        val source = runCatching { JSONArray(prefs.getString(key, "[]") ?: "[]") }.getOrDefault(JSONArray())
                        val kept = JSONArray()
                        for (i in 0 until source.length()) {
                            val row = source.optJSONObject(i) ?: continue
                            if (row.optString("routeId") != routeId) kept.put(row)
                        }
                        editor.putString(key, kept.toString())
                    }
                    editor.putLong("stats_counter_start_" + routeId, System.currentTimeMillis()).apply()
                    Toast.makeText(this, "Histórico estatístico da rota removido.", Toast.LENGTH_LONG).show()
                    dialog.dismiss()
                    showReportsDialog()
                }.show()
        }), LinearLayout.LayoutParams(-1, dp(42)).apply { topMargin = dp(6) })


        var showAllGuPoints = false
        renderReport = {
            report.removeAllViews()
            val data = buildStatisticsSummary(routeId, startCalendar.timeInMillis, endCalendar.timeInMillis + 86400000L)
            val days = data.optInt("days")
            val totalMinutes = data.optLong("totalMinutes")
            val totalHours = totalMinutes / 60.0
            val delivered = data.optInt("delivered")
            val totalObjects = data.optInt("totalObjects")
            val notDelivered = data.optInt("notDelivered")
            val stops = data.optInt("stops")
            val totalKm = data.optDouble("totalMeters") / 1000.0
            val efficiency = data.optDouble("efficiency")
            val objectsPerHour = if (totalHours > 0.0) totalObjects / totalHours else 0.0
            val stopsPerHour = if (totalHours > 0.0) stops / totalHours else 0.0
            val kmPerDelivered = if (delivered > 0) totalKm / delivered else 0.0
            val collectedObjects = data.optInt("fixedObjects") + data.optInt("casualObjects")
            val collectionPoints = data.optInt("fixedPoints")
            val avg = { value: Double -> if (days > 0) fmt(value / days) + "/dia" else "—" }

            section("INDICADORES PRINCIPAIS")
            metric("Objetos processados", totalObjects.toString(), avg(totalObjects.toDouble()))
            metric("Objetos entregues", delivered.toString(), avg(delivered.toDouble()))
            metric("Objetos não entregues", notDelivered.toString(), avg(notDelivered.toDouble()))
            metric("Taxa de sucesso", fmt(efficiency) + "%", if (days > 0) fmt(efficiency) + "% no período" else "—")
            metric("Total de paradas", stops.toString(), avg(stops.toDouble()))
            metric("Tempo de jornada", durationText(totalMinutes), if (days > 0) durationText(data.optDouble("averageMinutes").toLong()) + "/dia" else "—")
            metric("Distância percorrida", if (totalKm > 0.0) fmt(totalKm) + " km" else "—", if (days > 0) fmt(data.optDouble("averageMeters") / 1000.0) + " km/dia" else "—")
            metric("Produtividade", fmt(objectsPerHour) + " objetos/h", if (days > 0) fmt(totalObjects.toDouble() / days) + " objetos/dia" else "—")
            metric("Ritmo de atendimento", fmt(stopsPerHour) + " paradas/h", if (days > 0) fmt(stops.toDouble() / days) + " paradas/dia" else "—")
            metric("Aproveitamento da distância", if (delivered > 0) fmt(kmPerDelivered, 3) + " km/objeto" else "—", if (delivered > 0) fmt(kmPerDelivered, 3) + " km/objeto" else "—")

            section("COLETAS E OPERAÇÕES")
            metric("Malotes coletados", data.optInt("mailbagsCollected").toString(), if (days > 0) fmt(data.optDouble("averageMailbagsCollected")) + "/dia" else "—")
            metric("Malotes entregues", data.optInt("mailbagsDelivered").toString(), if (days > 0) fmt(data.optDouble("averageMailbagsDelivered")) + "/dia" else "—")
            metric("Objetos de logística reversa", data.optInt("reverseObjects").toString(), if (days > 0) fmt(data.optDouble("averageReverseObjects")) + "/dia" else "—")
            metric("Objetos de coleta", collectedObjects.toString(), if (days > 0) fmt(collectedObjects.toDouble() / days) + "/dia" else "—")
            metric("Pontos de coleta", collectionPoints.toString(), if (days > 0) fmt(data.optDouble("averageFixedPoints")) + "/dia" else "—")

            section("PONTOS DE INTERESSE GU")
            val guPoints = guPointSummaries(routeId, startCalendar.timeInMillis, endCalendar.timeInMillis + 86400000L)
            if (guPoints.isEmpty()) {
                report.addView(label("Nenhum endereço atingiu os critérios GU neste período.", 12f, secondaryTextColor))
            } else {
                val visiblePoints = if (showAllGuPoints) guPoints else guPoints.take(5)
                visiblePoints.forEach { point ->
                    val pointLabel = listOf(point.optString("address"), point.optString("number")).filter { it.isNotBlank() }.joinToString(", ")
                    report.addView(label("GU  •  " + pointLabel, 12f, primaryTextColor, true).apply {
                        setPadding(dp(8), dp(7), dp(8), dp(7)); background = rounded(cardColor, 8)
                    }, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(3) })
                }
                if (guPoints.size > 5) {
                    report.addView(modernButton(if (showAllGuPoints) "Mostrar menos" else "Ver todos (" + guPoints.size + ")",
                        { showAllGuPoints = !showAllGuPoints; renderReport() }, true),
                        LinearLayout.LayoutParams(-1, dp(38)).apply { topMargin = dp(2) })
                }
            }
            if (days == 0) {
                report.addView(label("Nenhuma jornada completa de Partida e Chegada foi encontrada neste período. As médias e os indicadores por hora dependem dessas jornadas concluídas.", 12f, secondaryTextColor).apply {
                    setPadding(dp(4), dp(10), dp(4), dp(8))
                })
            } else if (data.optInt("distanceDays") < days) {
                report.addView(label("A quilometragem considera somente os dias com registro de distância válido (" + data.optInt("distanceDays") + " de " + days + ").", 11f, secondaryTextColor).apply {
                    setPadding(dp(4), dp(8), dp(4), dp(8))
                })
            }
        }
        renderReport()

        outer.addView(modernButton("Fechar", { dialog.dismiss() }),
            LinearLayout.LayoutParams(-1, dp(44)).apply { topMargin = dp(8) })
        dialog.setContentView(outer)
        dialog.show()
        dialog.window?.setBackgroundDrawableResource(android.R.color.transparent)
        anchorDialogToAppColumn(dialog)
    }

    private fun durationText(minutes: Long): String {
        if (minutes <= 0L) return "—"
        return if (minutes >= 60L) (minutes / 60L).toString() + "h " + (minutes % 60L) + "min"
        else minutes.toString() + "min"
    }

    private fun exportStatistics(routeId: String, startAt: Long, endExclusive: Long, asPdf: Boolean) {
        val data = buildStatisticsSummary(routeId, startAt, endExclusive)
        val routeName = routes.firstOrNull { it.id == routeId }?.name ?: "Rota"
        val dateFormat = java.text.SimpleDateFormat("dd/MM/yyyy", Locale("pt", "BR"))
        val periodName = dateFormat.format(Date(startAt)) + " a " + dateFormat.format(Date(endExclusive - 1L))
        fun decimal(value: Double, digits: Int = 1) =
            String.format(Locale("pt", "BR"), "%." + digits + "f", value)
        val days = data.optInt("days")
        val distanceKm = data.optDouble("totalMeters") / 1000.0
        val averageKm = data.optDouble("averageMeters") / 1000.0
        val rows = listOf(
            Triple("Dias trabalhados", data.optInt("days").toString(), "—"),
            Triple("Tempo trabalhado", durationText(data.optLong("totalMinutes")), if (days > 0) durationText(data.optDouble("averageMinutes").toLong()) else "—"),
            Triple("Quilometragem", if (distanceKm > 0.0) decimal(distanceKm) + " km" else "—", if (days > 0 && averageKm > 0.0) decimal(averageKm) + " km" else "—"),
            Triple("Objetos", data.optInt("totalObjects").toString(), if (days > 0) decimal(data.optDouble("averageObjects")) else "—"),
            Triple("Entregues", data.optInt("delivered").toString(), if (days > 0) decimal(data.optDouble("averageDelivered")) else "—"),
            Triple("Não entregues", data.optInt("notDelivered").toString(), if (days > 0) decimal(data.optDouble("averageNotDelivered")) else "—"),
            Triple("Eficiência", decimal(data.optDouble("efficiency")) + "%", "Percentual global"),
            Triple("Pontos de parada", data.optInt("stops").toString(), if (days > 0) decimal(data.optInt("stops").toDouble() / days) else "—"),
            Triple("Objetos por ponto", decimal(data.optDouble("objectsPerPoint"), 2), "Relação global"),
            Triple("Objetos em pontos de coleta", data.optInt("fixedObjects").toString(), if (days > 0) decimal(data.optDouble("averageFixedObjects")) else "—"),
            Triple("Pontos de coleta visitados", data.optInt("fixedPoints").toString(), if (days > 0) decimal(data.optDouble("averageFixedPoints")) else "—"),
            Triple("Malotes entregues", data.optInt("mailbagsDelivered").toString(), if (days > 0) decimal(data.optDouble("averageMailbagsDelivered")) else "—"),
            Triple("Malotes coletados", data.optInt("mailbagsCollected").toString(), if (days > 0) decimal(data.optDouble("averageMailbagsCollected")) else "—"),
            Triple("Logística reversa", data.optInt("reverseObjects").toString(), if (days > 0) decimal(data.optDouble("averageReverseObjects")) else "—"),
            Triple("Objetos simples", data.optInt("simpleObjects").toString(), if (days > 0) decimal(data.optDouble("averageSimpleObjects")) else "—")
        )
        pendingStatsExportText = if (asPdf) {
            buildString {
                appendLine("ROTA FÁCIL - ESTATÍSTICAS")
                appendLine("Rota: " + routeName)
                appendLine("Período: " + periodName)
                appendLine()
                appendLine("Indicador | Total | Média por dia")
                rows.forEach { (name, total, average) -> appendLine(name + " | " + total + " | " + average) }
                appendLine()
                appendLine("As médias diárias consideram somente jornadas concluídas com Partida e Chegada.")
            }
        } else {
            buildString {
                appendLine("Indicador;Total;Média por dia")
                appendLine("Rota;" + routeName.replace(";", ",") + ";")
                appendLine("Período;" + periodName + ";")
                rows.forEach { (name, total, average) ->
                    appendLine(name.replace(";", ",") + ";" + total.replace(";", ",") + ";" + average.replace(";", ","))
                }
                appendLine("Observação;Médias calculadas somente com jornadas concluídas;")
            }
        }
        val intent = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = if (asPdf) "application/pdf" else "text/csv"
            putExtra(Intent.EXTRA_TITLE, "RotaFacil-" + routeName + "-estatisticas." + if (asPdf) "pdf" else "csv")
        }
        startActivityForResult(intent, if (asPdf) 744 else 743)
    }

    private fun writeStatisticsExport(uri: Uri, asPdf: Boolean) {
        runCatching {
            contentResolver.openOutputStream(uri)?.use { output ->
                if (!asPdf) {
                    output.write(byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()))
                    output.write(pendingStatsExportText.toByteArray(Charsets.UTF_8))
                } else {
                    val document = PdfDocument()
                    val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
                        color = Color.BLACK
                        textSize = 11f
                    }
                    val lines = pendingStatsExportText.lines().flatMap { line ->
                        if (line.length <= 92) listOf(line) else line.chunked(92)
                    }
                    val width = 595
                    val height = 842
                    var pageNumber = 1
                    var page = document.startPage(PdfDocument.PageInfo.Builder(width, height, pageNumber).create())
                    var y = 42f
                    lines.forEach { line ->
                        if (y > height - 42) {
                            document.finishPage(page)
                            pageNumber++
                            page = document.startPage(PdfDocument.PageInfo.Builder(width, height, pageNumber).create())
                            y = 42f
                        }
                        page.canvas.drawText(line.take(105), 36f, y, paint)
                        y += 17f
                    }
                    document.finishPage(page)
                    document.writeTo(output)
                    document.close()
                }
            } ?: throw IllegalStateException("Não foi possível gravar o arquivo.")
            Toast.makeText(this, "Relatório exportado com sucesso.", Toast.LENGTH_LONG).show()
        }.onFailure {
            Toast.makeText(this, "Falha ao exportar: " + (it.message ?: "erro desconhecido"), Toast.LENGTH_LONG).show()
        }
    }

    private fun showStyledMenu(title: String, options: List<String>, footer: String? = null, onFooter: (() -> Unit)? = null, onSelect: (Int) -> Unit) {
        val dialog = android.app.Dialog(dialogContext())
        val outer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(8), dp(16), dp(2))
            background = rounded(screenColor, 20)
        }
        outer.addView(label(title, 19f, Color.WHITE, true).apply {
            setPadding(dp(16), dp(8), dp(16), dp(2))
            background = rounded(if (darkTheme) Color.rgb(22, 43, 43) else navy, 14)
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
                elevation = 0f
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
        anchorDialogToAppColumn(dialog)
    }

    private fun showSettingsDialog() {
        val locationEnabled=prefs.getBoolean("location_enabled",true)
        showStyledMenu("Configurações",listOf(
            "Localização: "+if(locationEnabled) "Ligada" else "Desligada",
            "Cadastrar base",
            "Comando de Voz",
            "Tema: "+if(darkTheme) "Escuro" else "Claro"
        )) { which ->
            when(which) {
                0 -> if(locationEnabled && !hasLocationPermission()) requestLocationPermissionForSetting() else toggleLocationMode()
                1 -> showBaseSettings()
                2 -> Toast.makeText(this,"Comando de voz será implementado futuramente.",Toast.LENGTH_LONG).show()
                3 -> { prefs.edit().putBoolean("dark_theme",!darkTheme).apply(); render(); showSettingsDialog() }
            }
        }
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


    private fun showQuickOperationMenu(collection: Boolean) {
        val choices = if (collection) listOf("Malotes", "Logística Reversa")
            else listOf("Malotes", "Objetos Simples")
        showStyledMenu(if (collection) "COLETAS" else "ENTREGA+", choices) { index ->
            val operation = when {
                collection && index == 0 -> "Malote recebido"
                collection -> "Logística Reversa (recebimento de objetos)"
                index == 0 -> "Malote entregue"
                else -> "Objeto simples"
            }
            chooseQuickOperationAddress(operation)
        }
    }

    private fun chooseQuickOperationAddress(operation: String) {
        val routeId = selectedRouteId.orEmpty()
        if (routeId.isBlank()) {
            Toast.makeText(this, "Selecione uma rota primeiro.", Toast.LENGTH_SHORT).show()
            return
        }
        requestQuickOperationExtraAndQuantity(operation, routeId)
    }

    private fun requestQuickOperationExtraAndQuantity(operation: String, routeId: String) {
        showStyledMenu("Parada extra?", listOf("Sim", "Não")) { index ->
            requestQuickOperationQuantityWithoutAddress(operation, routeId, index == 0)
        }
    }

    private fun requestQuickOperationQuantityWithoutAddress(operation: String, routeId: String, extraStop: Boolean) {
        val quantity = EditText(this).apply {
            hint = if (operation.startsWith("Malote")) "Quantidade de malotes" else "Quantidade de objetos"
            inputType = android.text.InputType.TYPE_CLASS_NUMBER
            setText("1")
            textSize = 20f
            gravity = Gravity.CENTER
            setPadding(dp(12), dp(10), dp(12), dp(10))
            background = rounded(cardColor, 12)
            setTextColor(primaryTextColor)
        }
        val dialog = android.app.Dialog(dialogContext())
        val outer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(8), dp(18), dp(2))
            background = rounded(screenColor, 20)
        }
        outer.addView(label("Quantidade?", 19f, Color.WHITE, true).apply {
            gravity = Gravity.CENTER
            setPadding(dp(12), dp(14), dp(12), dp(14))
            background = rounded(navy, 14)
        }, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(12) })
        outer.addView(label(operation, 13f, secondaryTextColor, true).apply {
            gravity = Gravity.CENTER
        }, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(8) })
        outer.addView(quantity, LinearLayout.LayoutParams(-1, dp(54)).apply { bottomMargin = dp(10) })
        outer.addView(label(if (extraStop) "Parada extra" else "Parada vinculada à rota", 12f, secondaryTextColor).apply {
            gravity = Gravity.CENTER
        }, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(12) })
        val actions = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }
        actions.addView(modernButton("Cancelar", { dialog.dismiss() }, false), LinearLayout.LayoutParams(0, dp(44), 1f).apply { rightMargin = dp(6) })
        actions.addView(modernButton("Registrar", {
            val amount = quantity.text.toString().toIntOrNull()
            if (amount == null || amount < 0) {
                quantity.error = "Informe uma quantidade válida."
                return@modernButton
            }
            val now = System.currentTimeMillis()
            val day = java.text.SimpleDateFormat("yyyyMMdd", Locale.ROOT).format(Date(now))
            val stopKey = if (extraStop) "extra:$now" else "included:$operation:$day"
            val location = currentDeviceLocation()?.takeIf {
                now - it.time in 0..60000L && it.hasAccuracy() && it.accuracy <= 100f
            }
            val history = JSONArray(prefs.getString("quick_operation_history", "[]"))
            val row = JSONObject().put("routeId", routeId)
                .put("routeName", routes.firstOrNull { it.id == routeId }?.name ?: "Rota")
                .put("operation", operation).put("quantity", amount)
                .put("address", "").put("stopKey", stopKey)
                .put("listedAddress", !extraStop).put("extraStop", extraStop)
                .put("confirmedAt", now)
            if (location != null) row.put("latitude", location.latitude)
                .put("longitude", location.longitude).put("accuracy", location.accuracy)
            history.put(row)
            appendStatisticsRecord("stats_quick_events", row)
            prefs.edit().putString("quick_operation_history", history.toString()).apply()
            dialog.dismiss()
            showBrandedMessage("$operation registrado.", Toast.LENGTH_LONG)
            render()
        }, true), LinearLayout.LayoutParams(0, dp(44), 1f).apply { leftMargin = dp(6) })
        outer.addView(actions, LinearLayout.LayoutParams(-1, dp(44)))
        dialog.setContentView(outer)
        dialog.window?.setBackgroundDrawableResource(android.R.color.transparent)
        dialog.show()
        dialog.window?.setBackgroundDrawableResource(android.R.color.transparent)
        anchorDialogToAppColumn(dialog)
    }

    private fun chooseListedQuickOperationAddress(operation: String, routeId: String) {
        val entries = mutableListOf<Pair<String, String>>()
        deliveries.groupBy { deliveryAddressKey(it.address, it.number, it.cep) }.forEach { (key, group) ->
            val first = group.first()
            entries.add((listOf(first.address, first.number, first.cep).filter { it.isNotBlank() }.joinToString(", ")) to key)
        }
        fixedStops.filter { it.routeId == routeId }.forEach { stop ->
            entries.add((listOf(stop.address, stop.number, stop.cep).filter { it.isNotBlank() }.joinToString(", ")) to ("fixed:" + stop.id))
        }
        if (entries.isEmpty()) {
            Toast.makeText(this, "Não há endereços cadastrados nesta rota.", Toast.LENGTH_LONG).show()
            return
        }
        AnchoredAlertDialogBuilder(dialogContext()).setTitle("Selecione o endereço")
            .setItems(entries.map { it.first }.toTypedArray()) { _, which ->
                requestQuickOperationQuantity(operation, routeId, entries[which].first, entries[which].second, true)
            }.setNegativeButton("Cancelar", null).show()
    }

    private fun enterUnlistedQuickOperationAddress(operation: String, routeId: String) {
        val address = EditText(this).apply { hint = "Endereço e número" }
        val form = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(8), dp(20), 0); addView(address) }
        AnchoredAlertDialogBuilder(dialogContext()).setTitle("Novo endereço")
            .setView(form).setNegativeButton("Cancelar", null)
            .setPositiveButton("Continuar", null).create().also { dialog ->
                dialog.setOnShowListener {
                    dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                        val value = address.text.toString().trim()
                        if (value.isBlank()) { address.error = "Informe o endereço."; return@setOnClickListener }
                        dialog.dismiss()
                        val key = "casual:" + value.lowercase(Locale.ROOT).replace(Regex("\\s+"), " ")
                        requestQuickOperationQuantity(operation, routeId, value, key, false)
                    }
                }
            }.show()
    }

    private fun requestQuickOperationQuantity(operation: String, routeId: String, address: String, stopKey: String, listed: Boolean) {
        val quantity = EditText(this).apply {
            hint = "Quantidade"
            inputType = android.text.InputType.TYPE_CLASS_NUMBER
            setText("1")
        }
        val form = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(8), dp(20), 0); addView(label(address, 13f, secondaryTextColor)); addView(quantity) }
        AnchoredAlertDialogBuilder(dialogContext()).setTitle(operation).setView(form)
            .setNegativeButton("Cancelar", null).setPositiveButton("Registrar", null).create().also { dialog ->
                dialog.setOnShowListener {
                    dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                        val amount = quantity.text.toString().toIntOrNull()
                        if (amount == null || amount < 0) { quantity.error = "Informe uma quantidade válida."; return@setOnClickListener }
                        val now = System.currentTimeMillis()
                        val location = currentDeviceLocation()?.takeIf { now - it.time in 0..60000L && it.hasAccuracy() && it.accuracy <= 100f }
                        val history = JSONArray(prefs.getString("quick_operation_history", "[]"))
                        val row = JSONObject().put("routeId", routeId)
                            .put("routeName", routes.firstOrNull { it.id == routeId }?.name ?: "Rota")
                            .put("operation", operation).put("quantity", amount)
                            .put("address", address).put("stopKey", stopKey)
                            .put("listedAddress", listed).put("confirmedAt", now)
                        if (location != null) row.put("latitude", location.latitude).put("longitude", location.longitude).put("accuracy", location.accuracy)
                        history.put(row)
                        appendStatisticsRecord("stats_quick_events", row)
                        prefs.edit().putString("quick_operation_history", history.toString()).apply()
                        dialog.dismiss()
                        Toast.makeText(this, "$operation registrado.", Toast.LENGTH_LONG).show()
                        render()
                    }
                }
            }.show()
    }

    private fun showBaseSettings() {
        val name = EditText(this).apply { hint = "Nome da base"; setText(prefs.getString("base_name", "")) }
        val address = EditText(this).apply { hint = "Endereço da base"; setText(prefs.getString("base_address", "")) }
        val lat = EditText(this).apply { hint = "Latitude"; inputType = android.text.InputType.TYPE_CLASS_NUMBER or android.text.InputType.TYPE_NUMBER_FLAG_DECIMAL or android.text.InputType.TYPE_NUMBER_FLAG_SIGNED; setText(if (prefs.contains("base_lat")) prefs.getFloat("base_lat", 0f).toString() else "") }
        val lon = EditText(this).apply { hint = "Longitude"; inputType = android.text.InputType.TYPE_CLASS_NUMBER or android.text.InputType.TYPE_NUMBER_FLAG_DECIMAL or android.text.InputType.TYPE_NUMBER_FLAG_SIGNED; setText(if (prefs.contains("base_lon")) prefs.getFloat("base_lon", 0f).toString() else "") }
        val form = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(18), dp(8), dp(18), 0); addView(name); addView(address); addView(lat); addView(lon) }
        AnchoredAlertDialogBuilder(dialogContext()).setTitle("Cadastrar base")
            .setMessage("Marque a localização exata da base pelo Google Maps e compartilhe o pino com o Rota Fácil. A coordenada será usada para registrar saída e retorno.")
            .setView(form).setNeutralButton("Marcar pelo Maps") { _, _ ->
                val title = listOf(name.text.toString().trim(), address.text.toString().trim()).filter { it.isNotBlank() }.joinToString(" — ").ifBlank { "Base" }
                val initial = if (prefs.contains("base_lat") && prefs.contains("base_lon"))
                    prefs.getFloat("base_lat", 0f).toDouble() to prefs.getFloat("base_lon", 0f).toDouble()
                else null
                launchGoogleMapsPicker(title, initial, "base")
            }.setNegativeButton("Cancelar", null).setPositiveButton("Salvar") { _, _ ->
                val latitude = lat.text.toString().toDoubleOrNull()
                val longitude = lon.text.toString().toDoubleOrNull()
                if (latitude == null || longitude == null || latitude !in -90.0..90.0 || longitude !in -180.0..180.0) {
                    Toast.makeText(this, "Informe coordenadas válidas usando o mapa ou os campos.", Toast.LENGTH_LONG).show()
                    return@setPositiveButton
                }
                prefs.edit().putString("base_name", name.text.toString().trim())
                    .putString("base_address", address.text.toString().trim())
                    .putFloat("base_lat", latitude.toFloat()).putFloat("base_lon", longitude.toFloat()).apply()
                showConfiguredBaseOnLiveMap()
                Toast.makeText(this, "Base cadastrada.", Toast.LENGTH_LONG).show()
            }.show()
    }

    private fun clearCurrentLoad() {
        val route = routes.firstOrNull { it.id == selectedRouteId }
        if (route == null) {
            Toast.makeText(this, "Selecione um roteiro primeiro.", Toast.LENGTH_SHORT).show()
            return
        }
        if (deliveries.isEmpty()) {
            Toast.makeText(this, "A carga atual já está vazia.", Toast.LENGTH_SHORT).show()
            return
        }
        AnchoredAlertDialogBuilder(dialogContext())
            .setTitle("Limpar carga atual?")
            .setMessage("Os objetos desta lista serão removidos da carga selecionada. Coordenadas aprendidas, confirmações e histórico geográfico serão preservados.")
            .setNegativeButton("Cancelar", null)
            .setPositiveButton("Limpar carga") { _, _ ->
                deliveries.clear()
                stopOrder.clear()
                appendNextLoad = false
                importRouteId = null
                prefs.edit()
                    .remove("append_next_load")
                    .remove("append_target_route_id")
                    .remove("route_plan_cache_" + route.id)
                    .remove("route_recalc_pending_" + route.id)
                    .putString("loaded_route_id", route.id)
                    .apply()
                saveData()
                render()
                Toast.makeText(this, "Carga atual limpa. O aprendizado geográfico foi preservado.", Toast.LENGTH_LONG).show()
            }
            .show()
    }

    private fun chooseNewLoad() {
        val routeId = selectedRouteId ?: run { Toast.makeText(this, "Selecione um roteiro primeiro.", Toast.LENGTH_LONG).show(); return }
        showStyledMenu("+ Carga", listOf("Adicionar PDF à carga atual", "Adicionar lista colada à carga atual")) { which ->
            // O sinalizador precisa ser definido neste menu principal: este é o
            // caminho realmente usado pelo botão Carga > + Carga.
            appendNextLoad = true
            importRouteId = routeId
            prefs.edit().putBoolean("append_next_load", true).putString("append_target_route_id", routeId).apply()
            if (which == 0) choosePdf(routeId) else pasteDeliveriesDialog()
        }
    }

    private fun finishCurrentRoute() {
        val routeId = selectedRouteId.orEmpty()
        val routeName = routes.firstOrNull { it.id == routeId }?.name ?: "Rota"
        val now = System.currentTimeMillis()
        val quick = JSONArray(prefs.getString("quick_operation_history", "[]"))
        val todayQuick = (0 until quick.length()).mapNotNull { quick.optJSONObject(it) }
            .filter { it.optString("routeId") == routeId && it.optLong("confirmedAt") > 0L &&
                java.text.SimpleDateFormat("yyyyMMdd", Locale.ROOT).format(Date(it.optLong("confirmedAt"))) == fixedStopDayKey() }
        val fixedToday = JSONArray(prefs.getString("fixed_stop_confirmations", "[]"))
        val fixedCount = (0 until fixedToday.length()).mapNotNull { fixedToday.optJSONObject(it) }
            .count { it.optString("routeId") == routeId && it.optString("dayKey") == fixedStopDayKey() }
        val journeyKey = "journey_started_" + routeId
        val journeyStartedAt = prefs.getLong(journeyKey, 0L)
        val gpsHistory = JSONArray(prefs.getString("gps_observations", "[]"))
        val journeySamples = (0 until gpsHistory.length()).mapNotNull { gpsHistory.optJSONObject(it) }
            .filter { it.optString("routeId") == routeId && it.optLong("time") in journeyStartedAt..now }
            .map { row ->
                JourneyGpsSample(row.optDouble("lat", Double.NaN), row.optDouble("lon", Double.NaN),
                    row.optDouble("accuracy", Double.NaN), row.optLong("time"))
            }
        val journeyAnalysis = if (journeyStartedAt > 0L) {
            JourneyDistance.analyze(journeySamples)
        } else {
            JourneyDistanceResult(0.0, emptyList())
        }
        val journeyTrack = JSONArray()
        journeyAnalysis.segments.forEach { segment ->
            val storedSegment = JSONArray()
            segment.forEach { sample ->
                storedSegment.put(JSONObject()
                    .put("lat", sample.latitude)
                    .put("lon", sample.longitude)
                    .put("accuracy", sample.accuracyMeters)
                    .put("time", sample.timeMillis))
            }
            journeyTrack.put(storedSegment)
        }
        val journeyMeters = journeyAnalysis.distanceMeters
        val baseConfigured = prefs.contains("base_lat") && prefs.contains("base_lon")
        val history = JSONArray(prefs.getString("daily_closings", "[]"))
        val closing = JSONObject().put("routeId", routeId).put("routeName", routeName)
            .put("dayKey", fixedStopDayKey()).put("loadId", currentDailyLoadId())
            .put("closedAt", now).put("journeyStartedAt", journeyStartedAt)
            .put("distanceMeters", journeyMeters).put("gpsSampleCount", journeySamples.size)
            .put("journeyTrack", journeyTrack)
            .put("baseConfigured", baseConfigured).put("distanceComplete", baseConfigured).put("quickOperationCount", todayQuick.size)
            .put("deliveryCount", (0 until JSONArray(prefs.getString("delivery_confirmations", "[]")).length()).count { i -> JSONArray(prefs.getString("delivery_confirmations", "[]")).optJSONObject(i)?.let { it.optString("routeId") == routeId && it.optString("dayKey") == fixedStopDayKey() && it.optString("outcome") == "delivered" } == true })
            .put("notDeliveredCount", (0 until JSONArray(prefs.getString("delivery_confirmations", "[]")).length()).count { i -> JSONArray(prefs.getString("delivery_confirmations", "[]")).optJSONObject(i)?.let { it.optString("routeId") == routeId && it.optString("dayKey") == fixedStopDayKey() && it.optString("outcome") == "not_delivered" } == true })
            .put("fixedCollectionVisits", fixedCount)
            .put("mailbagsDelivered", todayQuick.filter { it.optString("operation") == "Malote entregue" }.sumOf { it.optInt("quantity", 0).coerceAtLeast(0) })
            .put("mailbagsCollected", todayQuick.filter { it.optString("operation") == "Malote recebido" }.sumOf { it.optInt("quantity", 0).coerceAtLeast(0) })
            .put("mailbagPoints", todayQuick.filter { it.optString("operation") == "Malote entregue" || it.optString("operation") == "Malote recebido" }.map { it.optString("stopKey") }.filter { it.isNotBlank() }.distinct().size)
            .put("casualCollections", todayQuick.filter { it.optString("operation") == "Logística Reversa (recebimento de objetos)" }.sumOf { it.optInt("quantity", 0).coerceAtLeast(0) })
            .put("casualCollectionPoints", todayQuick.filter { it.optString("operation") == "Logística Reversa" && (it.optBoolean("extraStop", it.optString("listedAddress") == "false")) }.map { it.optString("stopKey") }.filter { it.isNotBlank() }.distinct().size)
        closing.put("durationMinutes", if (journeyStartedAt > 0L) ((now - journeyStartedAt) / 60000L).coerceAtLeast(0L) else 0L)
        history.put(closing)
        appendStatisticsRecord("stats_journey_closings", closing)
        prefs.edit().putString("daily_closings", history.toString()).remove(journeyKey)
            .remove("awaiting_base_return_route_id").apply()
        // O map matching roda em segundo plano. O fechamento não fica bloqueado:
        // o GPS original já foi salvo e só será substituído se a correspondência
        // com a malha viária tiver cobertura e confiança suficientes.
        if (journeyStartedAt > 0L && journeySamples.size >= 2) {
            val routeIdForMatching = routeId
            val closingTimeForMatching = now
            val rawSampleCount = journeySamples.size
            Thread({
                val matched = JourneyMapMatcher.match(journeySamples)
                if (matched != null) {
                    val updatedHistory = runCatching {
                        JSONArray(prefs.getString("daily_closings", "[]"))
                    }.getOrDefault(JSONArray())
                    for (index in 0 until updatedHistory.length()) {
                        val item = updatedHistory.optJSONObject(index) ?: continue
                        if (item.optString("routeId") != routeIdForMatching ||
                            item.optLong("closedAt") != closingTimeForMatching) continue
                        val matchedTrack = JSONArray()
                        matched.segments.forEach { segment ->
                            val storedSegment = JSONArray()
                            segment.forEach { point ->
                                storedSegment.put(JSONObject()
                                    .put("lat", point.first)
                                    .put("lon", point.second)
                                    .put("accuracy", 5.0)
                                    .put("time", 0L))
                            }
                            if (storedSegment.length() >= 2) matchedTrack.put(storedSegment)
                        }
                        item.put("distanceMeters", matched.distanceMeters)
                            .put("journeyTrack", matchedTrack)
                            .put("distanceSource", "osrm_map_matching")
                            .put("mapMatchedSampleCount", matched.matchedSampleCount)
                            .put("gpsSampleCount", rawSampleCount)
                        prefs.edit().putString("daily_closings", updatedHistory.toString()).apply()
                        runOnUiThread {
                            if (selectedRouteId == routeIdForMatching) {
                                nativeRouteMap?.setJourneyTrack(matched.segments)
                            }
                        }
                        break
                    }
                }
            }, "RotaFacil-MapMatching").start()
        }
        stopGpsLearning()
        deliveries.clear()
        stopOrder.clear()
        startNewDailyLoad()
        prefs.edit().remove("loaded_route_id").apply()
        saveData()
        render()
        showJourneySummary(closing)
        Toast.makeText(this, "Rota concluída. Registros consolidados automaticamente.", Toast.LENGTH_LONG).show()
    }

    private fun journeyEventCard(kind: String, arrival: Boolean, route: RoutePlan): LinearLayout {
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(5), dp(2), dp(4), dp(2)); background = rounded(cardColor, 15); elevation = 0f
        }
        card.addView(TextView(this).apply {
            text = if (arrival) "⌂⚑" else "⌂"; textSize = if (arrival) 15f else 19f
            gravity = Gravity.CENTER; setTextColor(Color.WHITE); background = rounded(navy, 40)
        }, LinearLayout.LayoutParams(dp(27), dp(27)))
        val details = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setPadding(dp(8), 0, dp(4), 0)
            addView(label(kind, 14f, primaryTextColor, true))
            addView(label(if (arrival) "Retorno à base • encerrar jornada" else "Saída da base • iniciar jornada", 11f, secondaryTextColor))
        }
        card.addView(details, LinearLayout.LayoutParams(0, -2, 1f))
        val actions = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER }
        if (arrival) actions.addView(actionIconButton("navigate", navy) {
            val address = prefs.getString("base_address", "").orEmpty()
            val lat = if (prefs.contains("base_lat")) prefs.getFloat("base_lat", 0f).toDouble() else null
            val lon = if (prefs.contains("base_lon")) prefs.getFloat("base_lon", 0f).toDouble() else null
            val destination = if (lat != null && lon != null) "$lat,$lon" else address
            if (destination.isBlank()) Toast.makeText(this, "Cadastre a localização da base nas Configurações.", Toast.LENGTH_LONG).show()
            else runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://www.google.com/maps/dir/?api=1&destination=" + Uri.encode(destination) + "&travelmode=driving"))) }
                .onFailure { Toast.makeText(this, "Não foi possível abrir a navegação.", Toast.LENGTH_LONG).show() }
        }, LinearLayout.LayoutParams(dp(30), dp(30)).apply { rightMargin = dp(3) })
        actions.addView(actionIconButton("confirm", Color.rgb(28, 145, 82)) {
            val loadId = currentDailyLoadId()
            if (!arrival) {
                prefs.edit().putBoolean("journey_departure_confirmed_" + loadId, true)
                    .putLong("journey_started_" + route.id, System.currentTimeMillis()).apply()
                nativeRouteMap?.setJourneyTrack(emptyList())
                startGpsLearning(route.id)
                Toast.makeText(this, "Partida confirmada. Jornada iniciada.", Toast.LENGTH_SHORT).show()
                render()
            } else {
                if (!prefs.getBoolean("journey_departure_confirmed_" + loadId, false)) {
                    Toast.makeText(this, "Confirme primeiro o cartão Partida.", Toast.LENGTH_LONG).show()
                    return@actionIconButton
                }
                if (deliveries.any { !it.completed } || fixedStops.any { it.routeId == route.id && !isFixedStopConfirmed(it) }) {
                    Toast.makeText(this, "Ainda existem visitas pendentes nesta rota.", Toast.LENGTH_LONG).show()
                    return@actionIconButton
                }
                prefs.edit().putBoolean("journey_arrival_confirmed_" + loadId, true).apply()
                finishCurrentRoute()
            }
        }, LinearLayout.LayoutParams(dp(32), dp(30)))
        card.addView(actions); card.minimumHeight = dp(60)
        return card
    }

    private fun showJourneySummary(closing: JSONObject) {
        val fmt = java.text.SimpleDateFormat("dd/MM/yyyy HH:mm", Locale("pt", "BR"))
        val start = closing.optLong("journeyStartedAt", 0L)
        val end = closing.optLong("closedAt", 0L)
        val durationMs = if (start > 0L && end > start) end - start else 0L
        val duration = if (durationMs > 0L) "${durationMs / 3600000L}h ${(durationMs % 3600000L) / 60000L}min" else "—"
        val summary = buildString {
            append("Partida: ").append(if (start > 0L) fmt.format(Date(start)) else "não registrada")
            append("\nChegada: ").append(if (end > 0L) fmt.format(Date(end)) else "não registrada")
            append("\nDuração: ").append(duration)
            append("\nQuilometragem: ").append(String.format(Locale("pt", "BR"), "%.1f km", closing.optDouble("distanceMeters", 0.0) / 1000.0))
            append("\nEntregas: ").append(closing.optInt("deliveryCount", 0))
            append("\nNão entregues: ").append(closing.optInt("notDeliveredCount", 0))
            append("\nVisitas a pontos de coleta: ").append(closing.optInt("fixedCollectionVisits", 0))
            append("\nMalotes entregues: ").append(closing.optInt("mailbagsDelivered", 0))
            append("\nMalotes coletados: ").append(closing.optInt("mailbagsCollected", 0))
            append("\nObjetos recebidos: ").append(closing.optInt("casualCollections", 0))
        }
        lateinit var dialog: AlertDialog
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(label("Resumo da jornada", 18f, primaryTextColor, true), LinearLayout.LayoutParams(0, -2, 1f))
            addView(TextView(this@MainActivity).apply {
                text = "×"; textSize = 24f; gravity = Gravity.CENTER
                setTextColor(secondaryTextColor); setPadding(dp(10), 0, dp(2), 0)
                setOnClickListener { dialog.dismiss() }
            }, LinearLayout.LayoutParams(dp(36), dp(36)))
        }
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(14), dp(20), dp(4))
            addView(header)
            addView(TextView(this@MainActivity).apply {
                text = summary; textSize = 14f; setTextColor(primaryTextColor)
                setPadding(0, dp(10), 0, dp(8))
            })
        }
        dialog = AnchoredAlertDialogBuilder(dialogContext()).setView(panel)
            .setPositiveButton("Fechar", null).create()
        dialog.show()
    }

    private fun maybePromptDailyClosing(route: RoutePlan) {
        if (route.id != selectedRouteId || deliveries.isEmpty() || deliveries.any { !it.completed }) return
        val stops = fixedStops.filter { it.routeId == route.id }
        if (stops.any { !isFixedStopConfirmed(it) }) return
        val loadId = currentDailyLoadId()
        val key = "daily_closing_prompted_" + route.id + "_" + loadId
        if (prefs.getBoolean(key, false)) return
        prefs.edit().putBoolean(key, true).apply()
        Toast.makeText(this, "Todas as visitas foram concluídas. Confirme o cartão Chegada ao retornar à base para encerrar a jornada.", Toast.LENGTH_LONG).show()
    }

    private fun maybeFinishJourneyAtBase(routeId: String) {
        // Encerramento manual pelo cartão Chegada; GPS é usado apenas para medir o percurso.
    }

    private fun manageFixedStops(routeId: String? = selectedRouteId) {
        showStyledMenu("Pontos de coleta", listOf("Adicionar", "Editar", "Excluir")) { action ->
            if (action == 0) {
                editFixedStop(null, routeId)
            } else {
                val current = fixedStops.filter { it.routeId == routeId }.sortedBy { it.name.lowercase(Locale.ROOT) }
                if (current.isEmpty()) {
                    Toast.makeText(this, "Não há pontos de coleta cadastrados.", Toast.LENGTH_SHORT).show()
                    return@showStyledMenu
                }
                val entries = current.map { "${it.name} • a partir das ${it.startTime}" }.toTypedArray()
                AnchoredAlertDialogBuilder(dialogContext())
                    .setTitle(if (action == 1) "Editar ponto de coleta" else "Excluir ponto de coleta")
                    .setItems(entries) { _, which ->
                        val item = current[which]
                        if (action == 1) {
                            editFixedStop(item)
                        } else {
                            AnchoredAlertDialogBuilder(dialogContext())
                                .setMessage("Excluir o ponto de coleta \"${item.name}\"?")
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

    private fun isFixedStopExcludedToday(stop: FixedStop): Boolean {
        val excluded = prefs.getStringSet("excluded_fixed_stop_ids_" + currentDailyLoadId(), emptySet()) ?: emptySet()
        return stop.id in excluded
    }

    private fun excludeFixedStopFromToday(stop: FixedStop) {
        val key = "excluded_fixed_stop_ids_" + currentDailyLoadId()
        val excluded = prefs.getStringSet(key, emptySet())?.toMutableSet() ?: mutableSetOf()
        excluded.add(stop.id)
        prefs.edit().putStringSet(key, excluded).apply()
    }

    private fun hasSavedFixedStopCoordinates(stop: FixedStop): Boolean {
        loadSavedStopCoordinates()
        val point = stopCoordinates["fixed:" + stop.id]
            ?: stopCoordinates[deliveryAddressKey(stop.address, stop.number, stop.cep)]
            ?: stopCoordinates[sharedCoordinateKey(stop.address, stop.number, stop.cep)]
        return point?.let { it.first.isFinite() && it.second.isFinite() && it.first in -90.0..90.0 && it.second in -180.0..180.0 } == true
    }

    private fun confirmFixedStop(stop: FixedStop, route: RoutePlan, replaceExistingCoordinates: Boolean = false) {
        val dialog = android.app.Dialog(dialogContext())
        val quantityInput = EditText(this).apply {
            hint = "Quantidade de objetos"
            inputType = android.text.InputType.TYPE_CLASS_NUMBER
            setText("0")
            selectAll()
            textSize = 18f
            setTextColor(primaryTextColor)
            setHintTextColor(secondaryTextColor)
            setPadding(dp(12), dp(10), dp(12), dp(10))
            background = rounded(if (darkTheme) Color.rgb(31, 48, 73) else Color.rgb(239, 245, 252), 10)
        }
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(16), dp(18), dp(14))
            background = android.graphics.drawable.GradientDrawable(
                android.graphics.drawable.GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(if (darkTheme) Color.rgb(24, 43, 73) else Color.rgb(255, 255, 255),
                    if (darkTheme) Color.rgb(10, 25, 49) else Color.rgb(237, 243, 252))
            ).apply {
                cornerRadius = dp(20).toFloat()
                setStroke(dp(1), if (darkTheme) Color.rgb(55, 105, 170) else Color.rgb(35, 91, 160))
            }
            elevation = 0f
            addView(label("Quantidade coletada", 18f, primaryTextColor, true))
            addView(label(stop.name, 13f, secondaryTextColor).apply {
                setPadding(0, dp(5), 0, dp(12))
                maxLines = 2
            })
            addView(quantityInput, LinearLayout.LayoutParams(-1, dp(50)))
            val actions = LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER
                setPadding(0, dp(14), 0, 0)
                addView(modernButton("Cancelar", { dialog.dismiss() }), LinearLayout.LayoutParams(0, dp(44), 1f).apply { rightMargin = dp(6) })
                addView(modernButton("Confirmar", {
                    val quantity = quantityInput.text.toString().toIntOrNull()
                    if (quantity == null || quantity < 0) {
                        quantityInput.error = "Informe uma quantidade válida."
                    } else {
                        dialog.dismiss()
                        requestFreshGpsForConfirmation(route) { freshLocation ->
                            confirmFixedStopWithQuantity(stop, route, quantity, freshLocation, replaceExistingCoordinates)
                        }
                    }
                }, true), LinearLayout.LayoutParams(0, dp(44), 1f).apply { leftMargin = dp(6) })
            }
            addView(actions, LinearLayout.LayoutParams(-1, dp(44)))
        }
        dialog.setContentView(panel)
        dialog.window?.setBackgroundDrawableResource(android.R.color.transparent)
        dialog.setOnShowListener { anchorDialogToAppColumn(dialog) }
        dialog.show()
        dialog.window?.setBackgroundDrawableResource(android.R.color.transparent)
        anchorDialogToAppColumn(dialog)
    }

    // Solicita uma amostra nova no instante da confirmação. Não usa lastKnownLocation
    // como substituto: sem uma leitura recente e precisa, a visita não é gravada.
    private fun requestFreshGpsForConfirmation(route: RoutePlan, onReady: (android.location.Location?) -> Unit) {
        // A visita sempre pode ser confirmada. O GPS serve apenas para aprender
        // coordenadas novas; sem uma leitura nova, não vinculamos posição antiga.
        if (!hasLocationPermission()) {
            Toast.makeText(this, "Visita será confirmada sem atualizar as coordenadas: permissão GPS ausente.", Toast.LENGTH_LONG).show()
            requestMapLocationPermission()
            onReady(null)
            return
        }
        val manager = getSystemService(LOCATION_SERVICE) as android.location.LocationManager
        val providers = runCatching {
            manager.getProviders(true).filter { provider ->
                provider == android.location.LocationManager.GPS_PROVIDER ||
                    provider == android.location.LocationManager.NETWORK_PROVIDER
            }
        }.getOrDefault(emptyList())
        if (providers.isEmpty()) {
            Toast.makeText(this, "Visita será confirmada sem atualizar as coordenadas: localização desativada.", Toast.LENGTH_LONG).show()
            onReady(null)
            return
        }
        val requestedAt = System.currentTimeMillis()
        val handler = Handler(Looper.getMainLooper())
        var finished = false
        lateinit var listener: android.location.LocationListener
        fun finish(location: android.location.Location?) {
            if (finished) return
            finished = true
            handler.removeCallbacksAndMessages(null)
            runCatching { manager.removeUpdates(listener) }
            if (location == null) {
                Toast.makeText(this, "GPS não forneceu uma posição nova e válida. A visita será confirmada sem alterar as coordenadas.", Toast.LENGTH_LONG).show()
            } else {
                activeRoute = route
                saveGpsSample(route.id, location)
            }
            onReady(location)
        }
        listener = object : android.location.LocationListener {
            override fun onLocationChanged(location: android.location.Location) {
                val age = System.currentTimeMillis() - location.time
                var acceptanceRadius = 50f
                while (location.hasAccuracy() && location.accuracy > acceptanceRadius) acceptanceRadius += 50f
                val valid = location.time >= requestedAt - 1000L &&
                    age in 0..10000L &&
                    location.hasAccuracy() && location.accuracy.isFinite() &&
                    location.accuracy > 0f && location.accuracy <= acceptanceRadius &&
                    location.latitude.isFinite() && location.longitude.isFinite() &&
                    location.latitude in -90.0..90.0 && location.longitude in -180.0..180.0
                if (valid) finish(location)
            }
            @Deprecated("Deprecated in Android")
            override fun onStatusChanged(provider: String?, status: Int, extras: android.os.Bundle?) {}
            override fun onProviderEnabled(provider: String) {}
            override fun onProviderDisabled(provider: String) {}
        }
        var requested = false
        providers.forEach { provider ->
            requested = runCatching {
                manager.requestLocationUpdates(provider, 0L, 0f, listener, Looper.getMainLooper())
                true
            }.getOrDefault(requested)
        }
        if (!requested) {
            finish(null)
            return
        }
        handler.postDelayed({
            val lastUsable = currentDeviceLocation()?.takeIf { last ->
                val age = System.currentTimeMillis() - last.time
                age in 0..600000L && last.hasAccuracy() && last.accuracy.isFinite() &&
                    last.accuracy > 0f && last.latitude.isFinite() && last.longitude.isFinite() &&
                    last.latitude in -90.0..90.0 && last.longitude in -180.0..180.0
            }?.also { last ->
                last.extras = (last.extras ?: Bundle()).apply { putBoolean("rota_approximate_fix", true) }
            }
            finish(lastUsable)
        }, 15000L)
    }

    private fun confirmFixedStopWithQuantity(stop: FixedStop, route: RoutePlan, collectedObjects: Int, location: android.location.Location?, replaceExistingCoordinates: Boolean = false) {
        val history = JSONArray(prefs.getString("fixed_stop_confirmations", "[]"))
        val loadId = currentDailyLoadId()
        val alreadyConfirmedToday = isFixedStopConfirmed(stop)
        if (alreadyConfirmedToday && !replaceExistingCoordinates) {
            Toast.makeText(this, "Este ponto de coleta já foi confirmado hoje.", Toast.LENGTH_SHORT).show()
            return
        }
        val record = JSONObject()
            .put("fixedStopId", stop.id)
            .put("routeId", route.id)
            .put("routeName", route.name)
            .put("dayKey", fixedStopDayKey())
            .put("loadId", loadId)
            .put("name", stop.name)
            .put("address", stop.address)
            .put("number", stop.number)
            .put("cep", stop.cep)
            .put("collectedObjects", collectedObjects.coerceAtLeast(0))
            .put("confirmedAt", System.currentTimeMillis())
        val key = "fixed:" + stop.id
        val alreadyKnown = hasSavedFixedStopCoordinates(stop)
        val manualKeys = prefs.getStringSet("manual_coordinate_keys", emptySet()) ?: emptySet()
        val hasManualCoordinate = key in manualKeys
        if (location != null && ((replaceExistingCoordinates && !hasManualCoordinate) || !alreadyKnown) && location.accuracy > 0f && location.accuracy <= gpsAcceptanceRadius(location.accuracy) &&
            location.latitude.isFinite() && location.longitude.isFinite() &&
            location.latitude in -90.0..90.0 && location.longitude in -180.0..180.0) {
            record.put("latitude", location.latitude)
                .put("longitude", location.longitude)
                .put("accuracy", location.accuracy)
            stopCoordinates[key] = location.latitude to location.longitude
            val approximateKeys = prefs.getStringSet("approximate_coordinate_keys", emptySet())?.toMutableSet() ?: mutableSetOf()
            if (location.extras?.getBoolean("rota_approximate_fix", false) == true) approximateKeys.add(key) else approximateKeys.remove(key)
            prefs.edit().putStringSet("approximate_coordinate_keys", approximateKeys).apply()
        }
        if (!alreadyConfirmedToday) {
            history.put(record)
            appendStatisticsRecord("stats_fixed_events", record)
        }
        val coordinates = JSONObject()
        stopCoordinates.forEach { (k, point) -> coordinates.put(k, JSONObject().put("lat", point.first).put("lon", point.second)) }
        prefs.edit()
            .putString("fixed_stop_confirmations", history.toString())
            .putString("stop_coordinates", coordinates.toString())
            .apply()
        activeRoute = route
        selectedRouteId = route.id
        if (location != null) showDistribution(route, location) else render()
        showBrandedMessage("Visita confirmada.")
        if (!alreadyKnown && location != null && stopCoordinates.containsKey(key)) {
            Handler(Looper.getMainLooper()).postDelayed({
                showBrandedMessage("Nova coordenada recebida.", Toast.LENGTH_LONG)
            }, 1100L)
        }
    }

    private var pendingNewDailyPointId: String = ""

    private fun editFixedStop(existing: FixedStop?, routeId: String? = selectedRouteId) {
        loadSavedStopCoordinates()
        if (existing == null) pendingNewDailyPointId = UUID.randomUUID().toString()
        val name = EditText(this).apply { hint = "Nome do ponto"; setText(existing?.name ?: "") }
        val address = EditText(this).apply { hint = "Logradouro"; setText(existing?.address ?: "") }
        val number = EditText(this).apply { hint = "Número"; setText(existing?.number ?: "") }
        val cep = EditText(this).apply { hint = "CEP"; setText(existing?.cep ?: ""); inputType = 2 }
        var selectedStartTime = existing?.startTime?.takeIf { Regex("^([01]\\d|2[0-3]):[0-5]\\d$").matches(it) } ?: "12:00"
        lateinit var timeButton: TextView
        timeButton = modernButton("⏱  Liberado a partir de $selectedStartTime", {
            val parts = selectedStartTime.split(":")
            android.app.TimePickerDialog(this, { _, hour, minute ->
                selectedStartTime = String.format(Locale.ROOT, "%02d:%02d", hour, minute)
                timeButton.text = "⏱  Liberado a partir de $selectedStartTime"
            }, parts[0].toInt(), parts[1].toInt(), true).show()
        }, true)
        val mapButton = modernButton("⌖  Escolher no Google Maps", { launchGoogleMapsPicker("Ponto de coleta", existing?.let { stopCoordinates["fixed:" + it.id] }, "fixed:" + (existing?.id ?: pendingNewDailyPointId)) }, false)
        val form = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(6), dp(18), 0)
            addView(name); addView(address); addView(number); addView(cep)
            addView(label("HORÁRIO DE LIBERAÇÃO", 11f, blue, true))
            addView(timeButton, LinearLayout.LayoutParams(-1, dp(44)).apply { bottomMargin = dp(6) })
            addView(label("O horário também orienta o melhor momento de passar pelo corredor viário e atender as entregas próximas.", 11f, secondaryTextColor))
            addView(mapButton)
        }
        AnchoredAlertDialogBuilder(dialogContext()).setTitle(if (existing == null) "Novo ponto de coleta" else "Editar ponto de coleta").setView(form)
            .setNegativeButton("Cancelar", null).setPositiveButton("Salvar") { _, _ ->
                if (routeId.isNullOrBlank()) { Toast.makeText(this, "Selecione uma rota para cadastrar o ponto de coleta.", Toast.LENGTH_LONG).show(); return@setPositiveButton }
                if (name.text.isBlank() || address.text.isBlank() || number.text.isBlank()) {
                    Toast.makeText(this, "Informe nome, endereço e número.", Toast.LENGTH_LONG).show(); return@setPositiveButton
                }
                val item = FixedStop(existing?.id ?: pendingNewDailyPointId, routeId.orEmpty(), name.text.toString().trim(), address.text.toString().trim(), number.text.toString().trim(), cep.text.toString().trim(), selectedStartTime, existing?.endTime ?: "23:59")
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
            val face = if (primary) blue else if (darkTheme) Color.rgb(31, 43, 64) else Color.rgb(231, 242, 238)
            background = android.graphics.drawable.GradientDrawable(
                android.graphics.drawable.GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(
                    if (primary) Color.rgb(76, 145, 255) else if (darkTheme) Color.rgb(62, 80, 108) else Color.rgb(255, 255, 255),
                    face,
                    if (primary) Color.rgb(10, 57, 151) else if (darkTheme) Color.rgb(17, 30, 49) else Color.rgb(194, 211, 225)
                )
            ).apply {
                cornerRadius = dp(15).toFloat()
                setStroke(dp(1), if (darkTheme) Color.rgb(55, 105, 170) else Color.rgb(35, 91, 160))
            }
            elevation = 0f
            translationZ = 0f

            isClickable = true
            isFocusable = true
            foreground = android.graphics.drawable.RippleDrawable(
                android.content.res.ColorStateList.valueOf(if (darkTheme) Color.argb(55, 255, 255, 255) else Color.argb(45, 7, 22, 46)),
                null, rounded(Color.WHITE, 14)
            )
            setOnClickListener { action() }
        }

    private fun surface(): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(14), dp(14), dp(14), dp(14))
        background = rounded(cardColor, 20)
        elevation = 0f
    }

    private fun panel(title: String, subtitle: String? = null) {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(8), dp(14), dp(2))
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
        // PDF novo inicia um ciclo diário; + Carga preserva o ciclo e mescla
        // os objetos à lista existente, mantendo a origem de cada PDF.
        val isAppend = appendNextLoad || prefs.getBoolean("append_next_load", false)
        // Recarrega a lista persistida do distrito-alvo antes de mesclar. Isso evita
        // usar uma lista vazia/stale após o Android recriar a Activity no seletor.
        if (isAppend) loadDeliveriesForRoute(routeId)
        val calculateFirstPlan = !isAppend
        if (calculateFirstPlan) {
            startNewDailyLoad()
            prefs.edit()
                .remove("route_gps_origin_" + routeId)
                .remove("route_plan_cache_" + routeId)
                .remove("route_eta_minutes_" + routeId)
                .remove("route_eta_updated_" + routeId)
                .remove("route_eta_finish_at_" + routeId)
                .apply()
        }
        val sourceId = UUID.randomUUID().toString()
        val incoming = found.map { it.copy(sourceLoadId = sourceId) }
        val combined = if (isAppend) deliveries.toList() + incoming else incoming
        val unique = linkedMapOf<String, Delivery>()
        combined.forEach { item ->
            val code = item.code.trim().uppercase(Locale.ROOT)
            if (code.isBlank()) return@forEach
            val previous = unique[code]
            if (previous == null) unique[code] = item
            else if (previous.address.isBlank() && item.address.isNotBlank()) {
                unique[code] = item.copy(
                    id = previous.id,
                    completed = previous.completed || item.completed,
                    sourceLoadId = previous.sourceLoadId
                )
            }
        }
        deliveries.clear()
        deliveries.addAll(unique.values)
        appendNextLoad = false
        importRouteId = null
        prefs.edit().remove("append_next_load").remove("append_target_route_id").apply()
        if (calculateFirstPlan) {
            stopOrder.clear()
        } else {
            // A lista inteira precisa ser replanejada: novas numerações podem
            // entrar entre paradas já carregadas, sem reiniciar pontos diários.
            stopOrder.clear()
        }
        selectedRouteId = routeId
        activeRoute = routes.firstOrNull { it.id == routeId }
        prefs.edit().putString("loaded_route_id", routeId).putString("selected_route_id", routeId).apply()
        saveData()
        refreshStopDistances()
        if (isAppend) {
            Toast.makeText(this, "Carga adicionada. Recalculando a sequência completa.", Toast.LENGTH_LONG).show()
        }
    }

    private fun objectCountLabel(items: List<Delivery>): String {
        val counts = items.groupingBy { it.sourceLoadId.ifBlank { "carga-anterior" } }.eachCount()
        val total = items.size
        return if (counts.size > 1) {
            counts.values.sortedDescending().joinToString("+") + " / " + total + " objetos"
        } else {
            "$total " + if (total == 1) "objeto" else "objetos"
        }
    }

    // A atualização manual exige uma leitura GPS obtida depois do toque.
    // Não reutiliza lastKnownLocation nem observações antigas como origem do novo circuito.
    private fun requestFreshGpsForRoute(route: RoutePlan, onReady: (android.location.Location?) -> Unit) {
        if (!hasLocationPermission()) {
            Toast.makeText(this, "Ative a permissão de localização para atualizar a rota.", Toast.LENGTH_LONG).show()
            onReady(null)
            return
        }
        val manager = getSystemService(LOCATION_SERVICE) as android.location.LocationManager
        val providers = runCatching {
            manager.getProviders(true).filter { it == android.location.LocationManager.GPS_PROVIDER || it == android.location.LocationManager.NETWORK_PROVIDER }
        }.getOrDefault(emptyList())
        if (providers.isEmpty()) {
            Toast.makeText(this, "Localização desativada. Não foi possível atualizar a rota.", Toast.LENGTH_LONG).show()
            onReady(null)
            return
        }
        val requestedAt = System.currentTimeMillis()
        val handler = Handler(Looper.getMainLooper())
        var finished = false
        lateinit var listener: android.location.LocationListener
        fun finish(location: android.location.Location?) {
            if (finished) return
            finished = true
            handler.removeCallbacksAndMessages(null)
            runCatching { manager.removeUpdates(listener) }
            onReady(location)
        }
        listener = object : android.location.LocationListener {
            override fun onLocationChanged(location: android.location.Location) {
                val age = System.currentTimeMillis() - location.time
                val valid = location.time >= requestedAt - 1000L && age in 0..10000L &&
                    location.hasAccuracy() && location.accuracy.isFinite() && location.accuracy > 0f && location.latitude.isFinite() && location.longitude.isFinite() &&
                    location.latitude in -90.0..90.0 && location.longitude in -180.0..180.0
                if (valid) finish(location)
            }
            @Deprecated("Deprecated in Android")
            override fun onStatusChanged(provider: String?, status: Int, extras: android.os.Bundle?) {}
            override fun onProviderEnabled(provider: String) {}
            override fun onProviderDisabled(provider: String) {}
        }
        var requested = false
        providers.forEach { provider ->
            requested = runCatching {
                manager.requestLocationUpdates(provider, 0L, 0f, listener, Looper.getMainLooper())
                true
            }.getOrDefault(requested)
        }
        if (!requested) {
            finish(null)
            return
        }
        handler.postDelayed({ finish(null) }, 20000L)
    }

    private fun refreshStopDistances(freshGpsLocation: android.location.Location? = null, gpsRequestCompleted: Boolean = false) {
        if (distanceLookupRunning || routeGpsRefreshPending) {
            Toast.makeText(this, "A atualização da rota já está em andamento.", Toast.LENGTH_SHORT).show()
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
        if (useGpsAsOrigin && !gpsRequestCompleted) {
            routeGpsRefreshPending = true
            Toast.makeText(this, "Obtendo uma nova posição GPS para reorganizar a rota...", Toast.LENGTH_SHORT).show()
            requestFreshGpsForRoute(route) { freshLocation ->
                routeGpsRefreshPending = false
                if (freshLocation == null) {
                    Toast.makeText(this, "Não obtive uma leitura GPS nova com precisão de até 100 m em 20 segundos. A lista não foi alterada.", Toast.LENGTH_LONG).show()
                    return@requestFreshGpsForRoute
                }
                saveGpsSample(route.id, freshLocation)
                refreshStopDistances(freshLocation, true)
            }
            return
        }
        val userOrigin = if (useGpsAsOrigin) {
            freshGpsLocation?.takeIf { location ->
                location.hasAccuracy() && location.accuracy.isFinite() && location.accuracy > 0f && location.time >= System.currentTimeMillis() - 10000L &&
                    location.latitude.isFinite() && location.longitude.isFinite() &&
                    location.latitude in -90.0..90.0 && location.longitude in -180.0..180.0
            }?.let { it.latitude to it.longitude }
        } else null
        if (useGpsAsOrigin && userOrigin == null) {
            Toast.makeText(this, "A posição GPS recebida perdeu a validade. Toque em Atualizar lista novamente.", Toast.LENGTH_LONG).show()
            return
        }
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
                    // Uma coordenada já marcada/aprendida manualmente é a
                    // referência principal. O histórico só preenche lacunas.
                    if (stopCoordinates[key] == null) {
                        estimateStoredCoordinate(samples)?.let { stopCoordinates.putIfAbsent(key, it) }
                    }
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
                    // Prioridade absoluta: coordenada já marcada para a
                    // parada ou endereço global aprendido em confirmação GPS.
                    val learnedPoint = stopCoordinates[key]
                        ?: stopCoordinates[sharedKey]
                        ?: stopCoordinates[oldAddressKey]
                        ?: stopCoordinates[legacySharedCoordinateKey(first.address, first.number, first.cep)]
                        ?: stopCoordinates[oldSharedKey]
                    if (learnedPoint != null) {
                        stopCoordinates[key] = learnedPoint
                        stopCoordinates[sharedKey] = learnedPoint
                    } else {
                        // Só consulta o geocodificador quando não existe nenhuma
                        // coordenada previamente marcada/aprendida.
                        val historical = coordinateSamples[sharedKey]?.let { samples ->
                            estimateStoredCoordinate(samples)
                        }
                        val resolved = historical
                            ?: geocode(key, first.address, first.number, first.cep)
                        if (resolved != null) {
                            stopCoordinates[sharedKey] = resolved
                            stopCoordinates[key] = resolved
                        }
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

                // Aprende o horário habitual por endereço e por roteiro. Coordenadas
                // são globais, mas este perfil nunca mistura roteiros diferentes.
                data class HabitTimeProfile(val preferredMinute: Double, val samples: Int)
                // Um endereço conta uma vez por dia: vários objetos do mesmo
                // lote não podem simular várias visitas e criar um hábito falso.
                val habitSamples = mutableMapOf<String, MutableMap<String, Double>>()
                for (historyIndex in 0 until confirmations.length()) {
                    val record = confirmations.optJSONObject(historyIndex) ?: continue
                    if (record.optString("routeId") != route.id) continue
                    if (record.optString("outcome") == "not_delivered") continue
                    val address = record.optString("address")
                    if (address.isBlank()) continue
                    val timestamp = record.optLong("confirmedAt", 0L)
                    if (timestamp <= 0L) continue
                    val calendar = java.util.Calendar.getInstance().apply { timeInMillis = timestamp }
                    val minute = calendar.get(java.util.Calendar.HOUR_OF_DAY) * 60.0 +
                        calendar.get(java.util.Calendar.MINUTE) + calendar.get(java.util.Calendar.SECOND) / 60.0
                    val historyKey = deliveryAddressKey(address, record.optString("number"), record.optString("cep"))
                    val visitDay = record.optString("dayKey").ifBlank {
                        java.text.SimpleDateFormat("yyyyMMdd", Locale.ROOT).format(java.util.Date(timestamp))
                    }
                    habitSamples.getOrPut(historyKey) { mutableMapOf() }.putIfAbsent(visitDay, minute)
                }
                val habitualTimes = mutableMapOf<String, HabitTimeProfile>()
                habitSamples.forEach { (key, dailySamples) ->
                    val samples = dailySamples.values.toList()
                    // Uma única ocorrência não define hábito. A média circular evita
                    // distorções em atendimentos próximos da meia-noite.
                    if (samples.size < 2) return@forEach
                    val radians = samples.map { it * 2.0 * Math.PI / 1440.0 }
                    val sinMean = radians.sumOf { kotlin.math.sin(it) } / radians.size
                    val cosMean = radians.sumOf { kotlin.math.cos(it) } / radians.size
                    val concentration = kotlin.math.sqrt(sinMean * sinMean + cosMean * cosMean)
                    if (concentration < 0.50) return@forEach
                    var mean = kotlin.math.atan2(sinMean, cosMean) * 1440.0 / (2.0 * Math.PI)
                    if (mean < 0.0) mean += 1440.0
                    habitualTimes[key] = HabitTimeProfile(mean, samples.size)
                }

                fun habitualTimePenalty(nodeIndex: Int, arrivalMinute: Double): Double {
                    val node = nodes[nodeIndex]
                    if (node.fixed != null) return 0.0
                    val profile = habitualTimes[node.key] ?: return 0.0
                    val rawDifference = kotlin.math.abs(arrivalMinute - profile.preferredMinute)
                    val circularDifference = minOf(rawDifference, 1440.0 - rawDifference)
                    // Tolerância de 45 min; preferência suave e limitada para que
                    // a eficiência viária continue prevalecendo sobre o hábito.
                    val outsideTolerance = (circularDifference - 45.0).coerceAtLeast(0.0)
                    val confidence = (profile.samples / 4.0).coerceIn(0.5, 1.0)
                    return (outsideTolerance * 0.20 * confidence).coerceAtMost(18.0)
                }

                fun fixedStopEarliestMinute(stop: FixedStop): Double {
                    val parts = stop.startTime.split(":")
                    val hour = parts.getOrNull(0)?.toIntOrNull()
                    val minute = parts.getOrNull(1)?.toIntOrNull()
                    return if (hour != null && minute != null && hour in 0..23 && minute in 0..59) {
                        hour * 60.0 + minute
                    } else 12 * 60.0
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
                // Agrupa cada ponto de coleta com as entregas localizadas até
                // 300 m dele. Se uma entrega estiver perto de mais de uma coleta,
                // pertence à coleta geograficamente mais próxima.
                // O grupo será tratado como uma única oportunidade de passagem.
                val collectionClusterOf = IntArray(nodes.size) { -1 }
                val fixedNodeIndexes = nodes.indices.filter { nodes[it].fixed != null }
                fixedNodeIndexes.forEach { fixedIndex ->
                    collectionClusterOf[fixedIndex] = fixedIndex
                }
                nodes.indices.filter { nodes[it].fixed == null }.forEach { deliveryIndex ->
                    val nearestCollection = fixedNodeIndexes
                        .map { fixedIndex -> fixedIndex to directMeters(nodes[deliveryIndex].point, nodes[fixedIndex].point) }
                        .filter { it.second <= 300.0 }
                        .minByOrNull { it.second }
                    if (nearestCollection != null) {
                        collectionClusterOf[deliveryIndex] = nearestCollection.first
                    }
                }

                // A divisão territorial usa a distância REAL pela malha viária.
                // Isso evita agrupar pontos apenas porque parecem próximos em linha reta,
                // mesmo quando uma divisória, mão única ou falta de acesso os separa.
                val roadDistanceMatrix = Array(nodes.size + 2) { row ->
                    DoubleArray(nodes.size + 2) { column ->
                        distances.optJSONArray(row)?.optDouble(column, Double.NaN) ?: Double.NaN
                    }
                }
                val roadDurationMatrix = Array(nodes.size + 2) { row ->
                    DoubleArray(nodes.size + 2) { column ->
                        durations.optJSONArray(row)?.optDouble(column, Double.NaN) ?: Double.NaN
                    }
                }
                val territorialSectors = TerritorialCoveragePlanner.buildSectors(
                    stopCount = nodes.size,
                    roadDistancesMeters = roadDistanceMatrix,
                    roadDurationsSeconds = roadDurationMatrix
                )

                // Pontos de coleta mantêm o agrupamento com entregas próximas;
                // cada um respeita seu próprio horário de liberação.
                val regionOf = territorialSectors.sectorByStop
                val nearestRoadStop = TerritorialCoveragePlanner.nearestReachableStop(
                    roadDistanceMatrix[0], nodes.size
                )
                val initialRegion = nearestRoadStop?.let { regionOf[it] }
                    ?: nodes.indices.minByOrNull { directMeters(originPoint, nodes[it].point) }
                        ?.let { regionOf[it] }

                // O perfil de tempo de atendimento é consultado repetidamente durante
                // as avaliações 2-opt/Or-opt. Carrega cada endereço uma única vez
                // por recálculo, sem alterar a média aprendida nem sua persistência.
                val serviceMinutesCache = mutableMapOf<String, Double>()
                fun cachedServiceMinutes(nodeIndex: Int, fallback: Double): Double {
                    val key = nodes[nodeIndex].key
                    return serviceMinutesCache.getOrPut(key) {
                        learnedServiceMinutes(route.id, key, fallback)
                    }
                }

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
                    var habitualPenalty = 0.0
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
                        if (fixed == null) {
                            habitualPenalty += habitualTimePenalty(nodeIndex, clock)
                        }
                        if (fixed != null) {
                            // Aguarda somente até o horário configurado para este ponto.
                            val waitUntilStart = (fixedStopEarliestMinute(fixed) - clock).coerceAtLeast(0.0)
                            waiting += waitUntilStart
                            elapsed += waitUntilStart
                            clock += waitUntilStart
                            val serviceMinutes = cachedServiceMinutes(nodeIndex, 10.0)
                            elapsed += serviceMinutes
                            clock += serviceMinutes
                        } else {
                            val serviceMinutes = cachedServiceMinutes(nodeIndex, 5.0)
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
                    val cost = routeObjectiveCost(lateStops, late, elapsed) + habitualPenalty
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
                        minutes += cachedServiceMinutes(next, if (nodes[next].fixed != null) 10.0 else 5.0)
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
                    // Uma vez iniciada a passagem por um grupo de coleta, todas
                    // as paradas desse grupo devem ser concluídas antes de sair.
                    // Penalidade alta impede 2-opt/Or-opt de separar a coleta das
                    // entregas próximas e provocar retorno posterior à mesma rua.
                    val closedCollectionClusters = mutableSetOf<Int>()
                    var activeCollectionCluster: Int? = null
                    order.forEachIndexed { position, candidate ->
                        val candidateCluster = collectionClusterOf[candidate].takeIf { it >= 0 }
                        if (candidateCluster != activeCollectionCluster) {
                            activeCollectionCluster?.let { closedCollectionClusters.add(it) }
                            if (candidateCluster != null && candidateCluster in closedCollectionClusters) {
                                penalty += 100000.0
                            }
                            activeCollectionCluster = candidateCluster
                        }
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
                                    // A aresta é direcional e vinculada ao nome da via.
                                    // Percorrer a pista oposta ou o mesmo eixo em sentido
                                    // contrário não é repetição automática nem desperdício.
                                    val roadName = normalizeAddressPart(
                                        steps.optJSONObject(stepIndex)?.optString("name").orEmpty()
                                    )
                                    val segment = roadName + "|" + previous + ">" + current
                                    segmentsForLeg.add(segment)
                                    if (!seen.add(segment)) repeated++
                                }
                                previous = current
                            }
                        }
                        legSegments.add(segmentsForLeg)
                    }
                    // Não há mais "passagem antecipada" por ponto diário:
                    // cada ponto respeita seu próprio horário mínimo de liberação.
                    return RoadPattern(repeated, 0)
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
                    // Se a passagem por um grupo de coleta já começou,
                    // prioriza todas as entregas e a coleta daquele raio antes
                    // de permitir que o roteiro siga para outro local.
                    val activeCollectionCluster = order.lastOrNull()
                        ?.let { collectionClusterOf[it] }
                        ?.takeIf { it >= 0 }
                    val clusterRemaining = if (activeCollectionCluster != null) {
                        remaining.filter { collectionClusterOf[it] == activeCollectionCluster }
                    } else emptyList()
                    val eligibleRemaining = clusterRemaining.ifEmpty { remaining }
                    val candidateScores = eligibleRemaining.mapNotNull { idx ->
                        val seconds = row.optDouble(idx + 1, Double.NaN)
                        if (!seconds.isFinite()) return@mapNotNull null
                        val travelMinutes = seconds / 60.0
                        val fixed = nodes[idx].fixed
                        var score = travelMinutes + habitualTimePenalty(idx, clockEstimate + travelMinutes)
                        if (fixed != null) {
                            // Favorece chegar ao ponto no horário configurado, aproveitando
                            // as entregas próximas antes de acessar o corredor.
                            score += (fixedStopEarliestMinute(fixed) - (clockEstimate + travelMinutes)).coerceAtLeast(0.0) * 0.75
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
                            if (finishSeconds.isFinite() && finishMeters.isFinite() &&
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
                        clockEstimate = maxOf(clockEstimate, fixedStopEarliestMinute(fixed)) + learnedServiceMinutes(route.id, nodes[next].key, 10.0)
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
                while (improved && passes < 5 && order.size >= 3) {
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
                while (orOptImproved && orOptPass < 2 && order.size >= 3) {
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
                    for ((candidate, matrixCost) in alternatives.sortedBy { it.second }.take(5)) {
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

                val cacheJson = JSONObject()
                stopCoordinates.forEach { (key, point) ->
                    cacheJson.put(key, JSONObject().put("lat", point.first).put("lon", point.second))
                }
                prefs.edit().putString("stop_coordinates", cacheJson.toString())
                    .remove("route_recalc_pending_" + route.id).apply()
                val calculatedStopOrder = order.mapIndexed { sequence, nodeIndex ->
                    nodes[nodeIndex].key to sequence
                }.toMap()

                runOnUiThread {
                    distanceLookupRunning = false
                    stopOrder.clear()
                    stopOrder.putAll(calculatedStopOrder)
                    saveRoutePlanCache(route.id)
                    saveData()
                    render()
                    val routeMessage = when {
                        roadPattern.repeated == 0 && roadPattern.prematureAnchorPassages == 0 ->
                            "Circuito atualizado: zonas agrupadas e compromissos encaixados."
                        roadPattern.prematureAnchorPassages > 0 ->
                            "Circuito atualizado. Há ${roadPattern.prematureAnchorPassages} passagem(ns) antecipada(s) por corredor de ponto de coleta."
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
    private inner class RotaWordmarkView(context: Context) : View(context) {
        private val facePaint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            typeface = android.graphics.Typeface.create("sans-serif-condensed", android.graphics.Typeface.BOLD_ITALIC)
            textAlign = android.graphics.Paint.Align.LEFT
        }
        private val edgePaint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(8, 25, 54)
            style = android.graphics.Paint.Style.STROKE
            strokeJoin = android.graphics.Paint.Join.ROUND
            strokeWidth = dp(1.1f).toFloat()
            typeface = android.graphics.Typeface.create("sans-serif-condensed", android.graphics.Typeface.BOLD_ITALIC)
            textAlign = android.graphics.Paint.Align.LEFT
        }
        private val accentPaint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(255, 201, 40)
            typeface = android.graphics.Typeface.create("sans-serif-condensed", android.graphics.Typeface.BOLD)
            textAlign = android.graphics.Paint.Align.LEFT
        }
        override fun onDraw(canvas: android.graphics.Canvas) {
            super.onDraw(canvas)
            val x = dp(1).toFloat()
            facePaint.textSize = dp(16).toFloat()
            edgePaint.textSize = facePaint.textSize
            canvas.drawText("ROTA", x, dp(16).toFloat(), edgePaint)
            canvas.drawText("ROTA", x, dp(15).toFloat(), facePaint)
            accentPaint.textSize = dp(15).toFloat()
            canvas.drawText("FÁCIL", x, dp(32).toFloat(), edgePaint.apply { textSize = accentPaint.textSize })
            canvas.drawText("FÁCIL", x, dp(31).toFloat(), accentPaint)
        }
        fun textRightEdgeOnScreen(): Int {
            val location = IntArray(2)
            getLocationOnScreen(location)
            val measurePaint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
                typeface = android.graphics.Typeface.create("sans-serif-condensed", android.graphics.Typeface.BOLD)
                textSize = dp(15).toFloat()
            }
            return location[0] + dp(1) + measurePaint.measureText("FÁCIL").toInt()
        }
        fun textTopOnScreen(): Int {
            val location = IntArray(2)
            getLocationOnScreen(location)
            val measurePaint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
                typeface = android.graphics.Typeface.create("sans-serif-condensed", android.graphics.Typeface.BOLD_ITALIC)
                textSize = dp(16).toFloat()
            }
            val bounds = android.graphics.Rect()
            measurePaint.getTextBounds("ROTA", 0, 4, bounds)
            // O texto é desenhado com a linha de base em dp(15) dentro da view.
            return location[1] + dp(15) + bounds.top
        }
        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            setMeasuredDimension(resolveSize(dp(46), widthMeasureSpec), resolveSize(dp(36), heightMeasureSpec))
        }
    }

    private fun homePage() {
        val selected = routes.firstOrNull { it.id == selectedRouteId } ?: routes.firstOrNull()
        if (stopOrder.isEmpty()) selected?.let { restoreRoutePlanCache(it.id) }
        if (selectedRouteId == null && selected != null) selectedRouteId = selected.id

        content.setPadding(dp(4), dp(2), dp(4), dp(4))
        val headerMain = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(4), dp(2), dp(4), dp(2))
            background = rounded(navy, 0)
            val brand = LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                addView(ImageView(this@MainActivity).apply {
                    setImageResource(R.drawable.rota_facil_logo)
                    scaleType = ImageView.ScaleType.FIT_CENTER
                    contentDescription = "Logotipo Rota Fácil"
                }, LinearLayout.LayoutParams(dp(27), dp(30)))
                val wordmark = RotaWordmarkView(this@MainActivity)
                dialogLeftAnchorView = wordmark
                dialogTopAnchorView = wordmark
                addView(wordmark, LinearLayout.LayoutParams(dp(46), dp(36)).apply { leftMargin = dp(2) })
            }
            addView(brand, LinearLayout.LayoutParams(dp(76), dp(36)))
            addView(modernButton(selected?.let { it.name + " ▾" } ?: "Selecionar ▾", {
                showActiveRouteSelector()
            }).apply {
                textSize = 9.5f
                minHeight = dp(29)
                setPadding(dp(3), 0, dp(3), 0)
            }, LinearLayout.LayoutParams(0, dp(31), 1f).apply { leftMargin = dp(3) })
            addView(modernButton(if (prefs.getBoolean("external_navigation_mode", false)) "NAV" else "🗺", {
                if (prefs.getBoolean("external_navigation_mode", false)) {
                    prefs.edit().putBoolean("external_navigation_mode", false).apply()
                    render()
                } else showExternalNavigationChooser()
            }).apply {
                textSize = if (prefs.getBoolean("external_navigation_mode", false)) 9.5f else 17f
                minHeight = dp(29)
                setPadding(dp(3), 0, dp(3), 0)
            }, LinearLayout.LayoutParams(0, dp(31), 0.85f).apply { leftMargin = dp(3) })
            addView(modernButton("↻", {
                if (!hasLocationPermission()) requestMapLocationPermission()
                else { selected?.let { prefs.edit().putBoolean("route_gps_origin_" + it.id, true).apply() }; refreshStopDistances() }
            }, false).apply {
                textSize = 19f
                minHeight = dp(29)
                setPadding(dp(3), 0, dp(3), 0)
                background = android.graphics.drawable.GradientDrawable(
                    android.graphics.drawable.GradientDrawable.Orientation.TOP_BOTTOM,
                    intArrayOf(Color.rgb(255, 224, 105), Color.rgb(225, 157, 24), Color.rgb(151, 93, 8))
                ).apply { cornerRadius = dp(15).toFloat(); setStroke(dp(1), Color.rgb(255, 205, 65)) }
                setTextColor(Color.rgb(31, 37, 34))
            }, LinearLayout.LayoutParams(0, dp(31), 0.95f).apply { leftMargin = dp(3) })
        }
        fixedHeader.addView(headerMain, LinearLayout.LayoutParams(-1, dp(38)).apply { bottomMargin = dp(3) })

        fixedHeader.addView(LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(dp(3), dp(2), dp(3), dp(2))
            val collectButton = modernButton("COLETAS", { showQuickOperationMenu(true) }, true)
            addView(collectButton, LinearLayout.LayoutParams(0, dp(32), 1f).apply { rightMargin = dp(4) })
            addView(modernButton("ENTREGA+", { showQuickOperationMenu(false) }, true), LinearLayout.LayoutParams(0, dp(32), 1f).apply { leftMargin = dp(4) })
        }, LinearLayout.LayoutParams(-1, dp(36)).apply { bottomMargin = dp(2) })
        // A borda superior de menus, diálogos e janelas fica alinhada ao topo
        // da palavra ROTA; a borda esquerda continua alinhada ao fim de FÁCIL.

        liveLocationTextView = null
        updateLiveMap(selectedRouteId)
        val pending = deliveries.filter { !it.completed }
        val grouped = pending.groupBy {
            listOf(it.address.trim().lowercase(Locale.ROOT), it.number.trim().lowercase(Locale.ROOT), it.cep.trim()).joinToString("|")
        }.values.sortedBy { group -> stopOrder[stopKey(group)] ?: Int.MAX_VALUE }
        val fixedForRoute = fixedStops.filter { it.routeId == selected?.id && !isFixedStopConfirmed(it) && !isFixedStopExcludedToday(it) }.sortedBy { stopOrder["fixed:" + it.id] ?: Int.MAX_VALUE }


        val routeEntries = mutableListOf<Pair<Int, Any>>()
        grouped.forEach { group -> routeEntries.add((stopOrder[stopKey(group)] ?: Int.MAX_VALUE) to group) }
        fixedForRoute.forEach { stop -> routeEntries.add((stopOrder["fixed:" + stop.id] ?: Int.MAX_VALUE) to stop) }
        val visibleRouteEntries = routeEntries.sortedBy { it.first }
        val loadActive = selected != null && deliveries.isNotEmpty() && prefs.getString("loaded_route_id", null) == selected.id
        if (loadActive && !prefs.getBoolean("journey_departure_confirmed_" + currentDailyLoadId(), false)) {
            content.addView(journeyEventCard("Partida", false, selected!!), LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(4) })
        }
        if (visibleRouteEntries.isEmpty()) {
            val empty = surface()
            empty.gravity = Gravity.CENTER
            empty.addView(label(if (deliveries.isEmpty()) "Sua rota começa aqui" else "Tudo entregue por hoje!", 16f, primaryTextColor, true))
            empty.addView(label(if (deliveries.isEmpty()) "Adicione uma rota e carregue sua lista de entregas." else "Nenhuma entrega ou ponto de coleta pendente.", 12f, muted))
            content.addView(empty, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(8) })
        } else {
            visibleRouteEntries.forEachIndexed { index, entry ->
                when (val item = entry.second) {
                    is FixedStop -> {
                        val stop = item
                        val card = LinearLayout(this).apply {
                            orientation = LinearLayout.VERTICAL
                            setPadding(dp(5), dp(3), dp(5), dp(3))
                            background = rounded(cardColor, 15)
                            elevation = 0f
                        }
                        val addressRow = LinearLayout(this).apply {
                            orientation = LinearLayout.HORIZONTAL
                            gravity = Gravity.CENTER_VERTICAL
                        }
                        addressRow.addView(TextView(this).apply {
                            text = (index + 1).toString()
                            textSize = 12f
                            gravity = Gravity.CENTER
                            setTypeface(typeface, android.graphics.Typeface.BOLD)
                            setTextColor(Color.rgb(31, 37, 34))
                            background = rounded(Color.rgb(239, 177, 60), 40)
                        }, LinearLayout.LayoutParams(dp(27), dp(27)))
                        addressRow.addView(label(abbreviateStreet(stop.address), 14f, ink, true).apply {
                            setPadding(dp(8), 0, dp(4), 0)
                            maxLines = 1
                            ellipsize = android.text.TextUtils.TruncateAt.END
                        }, LinearLayout.LayoutParams(0, -2, 1f))
                        if (stop.number.isNotBlank()) {
                            addressRow.addView(label(stop.number, 13f, if (darkTheme) primaryTextColor else navy, true).apply {
                                gravity = Gravity.CENTER
                                setPadding(dp(5), dp(3), dp(5), dp(3))
                                background = rounded(if (darkTheme) Color.rgb(31, 51, 52) else Color.rgb(231, 242, 238), 7)
                            }, LinearLayout.LayoutParams(dp(48), -2).apply { leftMargin = dp(4) })
                        }
                        card.addView(addressRow, LinearLayout.LayoutParams(-1, -2))
                        val lowerRow = LinearLayout(this).apply {
                            orientation = LinearLayout.HORIZONTAL
                            gravity = Gravity.CENTER_VERTICAL
                            setPadding(dp(35), dp(1), 0, 0)
                        }
                        val details = LinearLayout(this).apply {
                            orientation = LinearLayout.VERTICAL
                            setPadding(dp(1), 0, dp(4), 0)
                        }
                        details.addView(label((if (stop.cep.isNotBlank()) stop.cep + " / " else "") + stop.name, 12f, if (darkTheme) secondaryTextColor else navy, true).apply {
                            maxLines = 1
                            ellipsize = android.text.TextUtils.TruncateAt.END
                        })
                        details.addView(label("A partir de ${stop.startTime}", 10f, secondaryTextColor).apply {
                            maxLines = 1
                            ellipsize = android.text.TextUtils.TruncateAt.END
                        })
                        lowerRow.addView(details, LinearLayout.LayoutParams(0, -2, 1f))
                        val actions = LinearLayout(this).apply {
                            orientation = LinearLayout.HORIZONTAL
                            gravity = Gravity.CENTER
                        }
                        actions.addView(actionIconButton("navigate", navy) { navigateToFixedStop(stop) },
                            LinearLayout.LayoutParams(dp(30), dp(30)).apply { leftMargin = dp(2); rightMargin = dp(2) })
                        actions.addView(actionIconButton("delete", Color.rgb(190, 45, 45)) {
                            AnchoredAlertDialogBuilder(dialogContext())
                                .setMessage("Retirar este ponto da lista de hoje? O cadastro permanente e as coordenadas serão preservados.")
                                .setNegativeButton("Cancelar", null)
                                .setPositiveButton("Retirar") { _, _ ->
                                    excludeFixedStopFromToday(stop)
                                    render()
                                }.show()
                        }, LinearLayout.LayoutParams(dp(30), dp(30)).apply { leftMargin = dp(2); rightMargin = dp(2) })
                        actions.addView(actionIconButton("edit", Color.rgb(194, 135, 35)) {
                            launchGoogleMapsPicker(
                                listOf(stop.address, stop.number).filter { it.isNotBlank() }.joinToString(", "),
                                stopCoordinates["fixed:" + stop.id],
                                "fixed:" + stop.id
                            )
                        }, LinearLayout.LayoutParams(dp(30), dp(30)).apply { leftMargin = dp(2); rightMargin = dp(2) })
                        lowerRow.addView(actions)
                        card.addView(lowerRow, LinearLayout.LayoutParams(-1, -2))
                        card.setOnClickListener { confirmVisitForCard(emptyList(), selected, stop) }
                        card.minimumHeight = dp(60)
                        content.addView(card, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(4) })
                    }
                    is List<*> -> {
                        val items = item.filterIsInstance<Delivery>()
                        if (items.isNotEmpty()) {
                            val first = items.first()
                            val card = LinearLayout(this).apply {
                                orientation = LinearLayout.VERTICAL
                                setPadding(dp(6), dp(4), dp(5), dp(4))
                                background = rounded(cardColor, 16)
                                elevation = 0f
                            }
                            // Endereço ocupa toda a primeira linha; os demais dados e ações permanecem abaixo.
                            val guKeys = currentWeekGuAddressKeys(selectedRouteId.orEmpty())
                            val firstAddressKey = deliveryAddressKey(first.address, first.number, first.cep)
                            val addressRow = LinearLayout(this).apply {
                                orientation = LinearLayout.HORIZONTAL
                                gravity = Gravity.CENTER_VERTICAL
                            }
                            if (firstAddressKey in guKeys) {
                                addressRow.addView(TextView(this).apply {
                                    text = "GU"; textSize = 9f; letterSpacing = 0.08f; gravity = Gravity.CENTER
                                    setTypeface(typeface, android.graphics.Typeface.BOLD)
                                    setTextColor(if (darkTheme) Color.rgb(255, 219, 112) else Color.rgb(120, 73, 12))
                                    background = android.graphics.drawable.GradientDrawable().apply {
                                        setColor(if (darkTheme) Color.rgb(57, 46, 25) else Color.rgb(255, 247, 222))
                                        setStroke(dp(1), if (darkTheme) Color.rgb(220, 166, 54) else Color.rgb(166, 111, 24))
                                        cornerRadius = dp(3).toFloat()
                                    }
                                    rotation = -6f
                                }, LinearLayout.LayoutParams(dp(28), dp(22)).apply { rightMargin = dp(4) })
                            }
                            addressRow.addView(TextView(this).apply {
                                text = (index + 1).toString()
                                textSize = 13f
                                gravity = Gravity.CENTER
                                setTypeface(typeface, android.graphics.Typeface.BOLD)
                                setTextColor(Color.WHITE)
                                background = rounded(navy, 50)
                            }, LinearLayout.LayoutParams(dp(27), dp(27)))
                            val deliveryAddressLine = LinearLayout(this).apply {
                                orientation = LinearLayout.HORIZONTAL
                                gravity = Gravity.CENTER_VERTICAL
                                setPadding(dp(9), 0, dp(5), 0)
                            }
                            deliveryAddressLine.addView(label(
                                abbreviateStreet(first.address.ifBlank { "Endereço para revisar" }),
                                15f, primaryTextColor, true
                            ).apply {
                                setPadding(0, 0, 0, 0)
                                maxLines = 2
                                ellipsize = android.text.TextUtils.TruncateAt.END
                            }, LinearLayout.LayoutParams(0, -2, 1f))
                            if (first.number.isNotBlank()) {
                                deliveryAddressLine.addView(label(first.number, 14f, if (darkTheme) primaryTextColor else navy, true).apply {
                                    setPadding(dp(6), dp(3), dp(6), dp(3))
                                    background = rounded(if (darkTheme) Color.rgb(31, 51, 52) else Color.rgb(231, 242, 238), 8)
                                }, LinearLayout.LayoutParams(-2, -2).apply { leftMargin = dp(4) })
                            }
                            addressRow.addView(deliveryAddressLine, LinearLayout.LayoutParams(0, -2, 1f))
                            card.addView(addressRow)

                            val deliveryKey = stopKey(items)
                            val details = LinearLayout(this).apply {
                                orientation = LinearLayout.VERTICAL
                                setPadding(dp(36), dp(2), dp(5), 0)
                            }
                            val examples = items.firstOrNull()?.code.orEmpty()
                            val identificationRow = LinearLayout(this).apply {
                                orientation = LinearLayout.HORIZONTAL
                                gravity = Gravity.CENTER_VERTICAL
                            }
                            identificationRow.addView(label("CEP  " + first.cep, 10f, ink, true).apply {
                                setPadding(0, 0, dp(8), 0)
                                maxLines = 1
                                ellipsize = android.text.TextUtils.TruncateAt.END
                            }, LinearLayout.LayoutParams(0, -2, 1f))
                            if (examples.isNotBlank()) {
                                identificationRow.addView(label(examples, 9f, secondaryTextColor, true).apply {
                                    maxLines = 1
                                    ellipsize = android.text.TextUtils.TruncateAt.MIDDLE
                                    gravity = Gravity.END
                                }, LinearLayout.LayoutParams(0, -2, 1f))
                            }
                            details.addView(identificationRow)
                            val barcodeRow = LinearLayout(this).apply {
                                orientation = LinearLayout.HORIZONTAL
                                gravity = Gravity.CENTER_VERTICAL
                            }
                            if (examples.isNotBlank()) {
                                createObjectBarcodeView(examples)?.let { barcode ->
                                    barcodeRow.addView(barcode, LinearLayout.LayoutParams(0, dp(23), 1f).apply {
                                        topMargin = dp(2)
                                    })
                                }
                            }
                            barcodeRow.addView(label(objectCountLabel(items), 11f, ink, true).apply {
                                gravity = Gravity.END or Gravity.CENTER_VERTICAL
                                setPadding(dp(8), 0, 0, 0)
                                maxLines = 1
                            }, LinearLayout.LayoutParams(dp(76), dp(25)))
                            details.addView(barcodeRow)

                            val actions = LinearLayout(this).apply {
                                orientation = LinearLayout.HORIZONTAL
                                gravity = Gravity.CENTER
                            }
                            // Cartões mantêm somente navegar, excluir e coordenadas.
                            actions.addView(actionIconButton("navigate", navy) { navigateToStop(items) },
                                LinearLayout.LayoutParams(dp(30), dp(30)).apply { leftMargin = dp(2); rightMargin = dp(2) })
                            actions.addView(actionIconButton("delete", Color.rgb(190, 45, 45)) {
                                AnchoredAlertDialogBuilder(dialogContext()).setMessage("Excluir esta parada e seus objetos somente da lista atual? O histórico GPS será preservado.")
                                    .setNegativeButton("Cancelar", null).setPositiveButton("Excluir") { _, _ ->
                                        val ids = items.map { it.id }.toSet(); deliveries.removeAll { it.id in ids }
                                        saveData(); render()
                                    }.show()
                            }, LinearLayout.LayoutParams(dp(30), dp(30)).apply { leftMargin = dp(2); rightMargin = dp(2) })
                            actions.addView(actionIconButton("edit", Color.rgb(194, 135, 35)) {
                                launchGoogleMapsPicker(
                                    listOf(first.address, first.number).filter { it.isNotBlank() }.joinToString(", "),
                                    stopCoordinates[deliveryKey],
                                    deliveryKey
                                )
                            }, LinearLayout.LayoutParams(dp(30), dp(30)).apply { leftMargin = dp(2); rightMargin = dp(2) })

                            val infoAndActions = LinearLayout(this).apply {
                                orientation = LinearLayout.HORIZONTAL
                                gravity = Gravity.CENTER_VERTICAL
                            }
                            infoAndActions.addView(details, LinearLayout.LayoutParams(0, -2, 1f))
                            infoAndActions.addView(View(this).apply {
                                setBackgroundColor(if (darkTheme) Color.rgb(65, 78, 98) else Color.rgb(220, 226, 235))
                            }, LinearLayout.LayoutParams(dp(1), dp(32)).apply { rightMargin = dp(3) })
                            infoAndActions.addView(actions)
                            card.addView(infoAndActions)
                            card.setOnClickListener { confirmVisitForCard(items, selected, null) }
                            card.minimumHeight = dp(60)
                            content.addView(card, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(4) })
                        }
                    }
                }
            }
        }

        if (loadActive && !prefs.getBoolean("journey_arrival_confirmed_" + currentDailyLoadId(), false)) {
            content.addView(journeyEventCard("Chegada", true, selected!!), LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(4) })
        }
        // Ações de navegação foram movidas para a barra inferior fixa.
        refreshNativeMapMarkers(visibleRouteEntries)
    }

    private fun refreshNativeMapMarkers(entries: List<Pair<Int, Any>>) {
        loadSavedStopCoordinates()
        val markers = entries.mapNotNull { entry ->
            when (val item = entry.second) {
                is FixedStop -> {
                    val key = "fixed:" + item.id
                    val point = stopCoordinates[key]
                        ?: stopCoordinates[sharedCoordinateKey(item.address, item.number, item.cep)]
                        ?: stopCoordinates[legacySharedCoordinateKey(item.address, item.number, item.cep)]
                    point?.let {
                        MapStopMarker(key, listOf(item.address, item.number).filter { part -> part.isNotBlank() }.joinToString(", "), it.first, it.second)
                    }
                }
                is List<*> -> {
                    val group = item.filterIsInstance<Delivery>()
                    val first = group.firstOrNull() ?: return@mapNotNull null
                    val key = stopKey(group)
                    val point = stopCoordinates[key]
                        ?: stopCoordinates[sharedCoordinateKey(first.address, first.number, first.cep)]
                        ?: stopCoordinates[legacySharedCoordinateKey(first.address, first.number, first.cep)]
                    point?.let {
                        MapStopMarker(key, listOf(first.address, first.number).filter { part -> part.isNotBlank() }.joinToString(", "), it.first, it.second)
                    }
                }
                else -> null
            }
        }
        nativeRouteMap?.setStops(markers)
    }

    private fun showActiveRouteSelector() {
        val ordered=routes.sortedWith(compareBy<RoutePlan>{it.name.trim().toIntOrNull()?:Int.MAX_VALUE}.thenBy{it.name.trim().lowercase(Locale.ROOT)})
        if(ordered.isEmpty()){Toast.makeText(this,"Cadastre ou importe uma rota primeiro.",Toast.LENGTH_SHORT).show();return}
        val dialog=android.app.Dialog(dialogContext())
        val box=LinearLayout(this).apply{orientation=LinearLayout.VERTICAL;setPadding(dp(16),dp(8),dp(16),dp(2));background=rounded(screenColor,18)}
        box.addView(label("Selecionar rota ativa",18f,primaryTextColor,true))
        val list=LinearLayout(this).apply{orientation=LinearLayout.VERTICAL}
        ordered.forEach { route ->
            list.addView(modernButton((if(route.id==selectedRouteId) "✓  " else "")+route.name,{
                selectedRouteId=route.id;activeRoute=route
                prefs.edit().putString("selected_route_id",route.id).apply()
                loadDeliveriesForRoute(route.id);stopOrder.clear();restoreRoutePlanCache(route.id)
                dialog.dismiss();render()
                if (deliveries.any { !it.completed }) Toast.makeText(this, "Rota selecionada. Toque em Atualizar lista para calcular a sequência.", Toast.LENGTH_LONG).show()
            },route.id==selectedRouteId),LinearLayout.LayoutParams(-1,dp(48)).apply{bottomMargin=dp(7)})
        }
        box.addView(ScrollView(this).apply{addView(list)},LinearLayout.LayoutParams(-1,0,1f))
        box.addView(modernButton("Fechar",{dialog.dismiss()}),LinearLayout.LayoutParams(-1,dp(42)))
        dialog.setContentView(box);dialog.show();dialog.window?.setBackgroundDrawableResource(android.R.color.transparent)
        anchorDialogToAppColumn(dialog)
    }

    private fun showLoadMenu() {
        showStyledMenu("Carga",listOf("Carregar PDF","Colar Lista","+ Carga","Limpar carga")) { which ->
            when(which) {
                0 -> { appendNextLoad = false; prefs.edit().remove("append_next_load").remove("append_target_route_id").apply(); choosePdf(selectedRouteId) }
                1 -> { appendNextLoad = false; prefs.edit().remove("append_next_load").remove("append_target_route_id").apply(); pasteDeliveriesDialog() }
                2 -> {
                    appendNextLoad = true
                    importRouteId = selectedRouteId
                    selectedRouteId?.let { prefs.edit().putBoolean("append_next_load", true).putString("append_target_route_id", it).apply() }
                    choosePdf(selectedRouteId)
                }
                3 -> clearCurrentLoad()
            }
        }
    }

    private fun openOverviewMap() {
        loadSavedStopCoordinates()
        fun destination(address: String, number: String, cep: String, key: String): String {
            val point = stopCoordinates[key] ?: stopCoordinates[sharedCoordinateKey(address, number, cep)]
                ?: stopCoordinates[legacySharedCoordinateKey(address, number, cep)]
            return if (point != null && point.first.isFinite() && point.second.isFinite())
                point.first.toString() + "," + point.second
            else listOf(address, number, cep, "Brasil").filter { it.isNotBlank() }.joinToString(", ")
        }
        val deliveryStops = deliveries.filter { !it.completed }
            .groupBy { deliveryAddressKey(it.address, it.number, it.cep) }.values
            .map { group ->
                val first = group.first()
                (stopOrder[stopKey(group)] ?: Int.MAX_VALUE) to
                    destination(first.address, first.number, first.cep, stopKey(group))
            }
        val dailyStops = fixedStops.filter { it.routeId == selectedRouteId && !isFixedStopConfirmed(it) }
            .map { stop ->
                (stopOrder["fixed:" + stop.id] ?: Int.MAX_VALUE) to
                    destination(stop.address, stop.number, stop.cep, "fixed:" + stop.id)
            }
        val stops = (deliveryStops + dailyStops).sortedBy { it.first }.take(5).map { it.second }
        val origin = if (prefs.getBoolean("location_enabled", true) && hasLocationPermission())
            currentDeviceLocation()?.let { it.latitude.toString() + "," + it.longitude } else null
        val url = if (stops.isEmpty()) {
            if (origin != null) "https://www.google.com/maps/search/?api=1&query=" + Uri.encode(origin) else "https://www.google.com/maps"
        } else {
            val waypoints = stops.dropLast(1).joinToString("|")
            "https://www.google.com/maps/dir/?api=1" + (origin?.let { "&origin=" + Uri.encode(it) } ?: "") +
                "&destination=" + Uri.encode(stops.last()) +
                (if (waypoints.isNotBlank()) "&waypoints=" + Uri.encode(waypoints) else "") + "&travelmode=driving"
        }
        runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
            .onFailure { Toast.makeText(this, "Não foi possível abrir o mapa.", Toast.LENGTH_LONG).show() }
    }

    private fun deliveryAddressKey(address:String,number:String,cep:String):String =
        buildDeliveryAddressKey(address, number, cep)

    private fun showAllStopsDialog(route: RoutePlan?) {
        val dialog = AnchoredAlertDialogBuilder(dialogContext())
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
                    is FixedStop -> item.name.lowercase(Locale.ROOT)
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
                            background = rounded(if (darkTheme) cardColor else Color.rgb(250, 244, 229), 12)
                        }
                        card.addView(label("${index + 1}. PARADA DIÁRIA • ${stop.name}", 12f, primaryTextColor, true))
                        card.addView(label("A partir de ${stop.startTime} • ${stop.address}, ${stop.number}", 10f, ink))
                        if (stop.cep.isNotBlank()) card.addView(label("CEP ${stop.cep}", 9f, muted))
                        val actions = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER }
                        actions.addView(actionIconButton("navigate", navy) { navigateToFixedStop(stop) },
                            LinearLayout.LayoutParams(0, dp(40), 1f).apply { leftMargin = dp(2); rightMargin = dp(2) })
                        actions.addView(actionIconButton("confirm", Color.rgb(16, 164, 55)) {
                            val selectedRoute = route
                            if (selectedRoute == null) Toast.makeText(this, "Selecione um roteiro.", Toast.LENGTH_SHORT).show()
                            else {
                                dialog.dismiss()
                                confirmFixedStop(stop, selectedRoute)
                                showAllStopsDialog(selectedRoute)
                            }
                        }, LinearLayout.LayoutParams(0, dp(34), 1f).apply { leftMargin = dp(2); rightMargin = dp(2) })
                        if (hasSavedFixedStopCoordinates(stop)) {
                            actions.addView(actionIconButton("edit", Color.rgb(194, 135, 35)) {
                                dialog.dismiss()
                                val selectedRoute = route
                                if (selectedRoute != null) confirmFixedStop(stop, selectedRoute, true)
                            }, LinearLayout.LayoutParams(0, dp(34), 1f).apply { leftMargin = dp(2); rightMargin = dp(2) })
                        }
                        actions.addView(actionIconButton("delete", Color.rgb(190, 45, 45)) {
                            AnchoredAlertDialogBuilder(dialogContext())
                                .setMessage("Excluir este ponto de coleta da lista de pontos cadastrados? A coordenada geográfica será preservada.")
                                .setNegativeButton("Cancelar", null)
                                .setPositiveButton("Excluir") { _, _ ->
                                    fixedStops.removeAll { it.id == stop.id }
                                    saveData()
                                    dialog.dismiss()
                                    render()
                                }.show()
                        }, LinearLayout.LayoutParams(0, dp(34), 1f).apply { leftMargin = dp(2); rightMargin = dp(2) })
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
                        card.addView(label("${index + 1}. ${listOf(first.address.ifBlank { "Endereço não identificado" }, first.number).filter { it.isNotBlank() }.joinToString(", ")}", 13f, primaryTextColor, true))
                        card.addView(label("${objectCountLabel(group)}  ·  CEP ${first.cep}  ·  PENDENTE", 11f, muted, true))
                        card.addView(label(group.joinToString("  ·  ") { it.code }, 10f, muted))
                        val actions = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER }
                        actions.addView(actionIconButton("navigate", navy) { navigateToStop(group) },
                            LinearLayout.LayoutParams(0, dp(34), 1f).apply { leftMargin = dp(2); rightMargin = dp(2) })
                        actions.addView(actionIconButton("delete", Color.rgb(190, 45, 45)) {
                            AnchoredAlertDialogBuilder(dialogContext()).setMessage("Excluir esta parada e seus objetos somente da lista atual? O histórico GPS será preservado.")
                                .setNegativeButton("Cancelar", null).setPositiveButton("Excluir") { _, _ ->
                                    val ids = group.map { it.id }.toSet(); deliveries.removeAll { it.id in ids }
                                    saveData(); dialog.dismiss(); render()
                                }.show()
                        }, LinearLayout.LayoutParams(0, dp(34), 1f).apply { leftMargin = dp(2); rightMargin = dp(2) })
                        actions.addView(actionIconButton("confirm", Color.rgb(16, 164, 55)) {
                            val selectedRoute = route
                            if (selectedRoute == null) {
                                Toast.makeText(this, "Selecione um distrito para registrar a confirmação.", Toast.LENGTH_SHORT).show()
                            } else {
                                dialog.dismiss()
                                confirmStop(group, selectedRoute)
                                showAllStopsDialog(selectedRoute)
                            }
                        }, LinearLayout.LayoutParams(0, dp(34), 1f).apply { leftMargin = dp(2); rightMargin = dp(2) })
                        if (group.any { hasSavedDeliveryCoordinates(it) }) {
                            actions.addView(actionIconButton("edit", Color.rgb(194, 135, 35)) {
                                dialog.dismiss()
                                val selectedRoute = route
                                if (selectedRoute != null) confirmStop(group, selectedRoute, true)
                            }, LinearLayout.LayoutParams(0, dp(34), 1f).apply { leftMargin = dp(2); rightMargin = dp(2) })
                        }
                        card.addView(actions, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(7) })
                        body.addView(card, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(8) })
                    }
                }
            }
            if (sortedEntries.isEmpty()) {
                val message = if (deliveries.isNotEmpty() && deliveries.all { it.completed }) "Todas as entregas foram confirmadas. Lista concluída!" else "Nenhuma entrega ou ponto de coleta pendente nesta lista."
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

    private fun confirmVisitForCard(items: List<Delivery>, route: RoutePlan?, fixedStop: FixedStop?) {
        if (route == null) { Toast.makeText(this, "Selecione uma rota.", Toast.LENGTH_SHORT).show(); return }
        val address = fixedStop?.let { listOf(it.address, it.number).filter(String::isNotBlank).joinToString(", ") }
            ?: items.firstOrNull()?.let { listOf(it.address, it.number).filter(String::isNotBlank).joinToString(", ") }.orEmpty()
        if (address.isBlank()) { Toast.makeText(this, "Este cartão não possui endereço para registrar a visita.", Toast.LENGTH_LONG).show(); return }
        AnchoredAlertDialogBuilder(dialogContext()).setTitle("Confirmar visita").setMessage(address)
            .setNegativeButton("Cancelar", null).setPositiveButton("Confirmar") { _, _ ->
                requestFreshGpsForConfirmation(route) { location ->
                    val now = System.currentTimeMillis()
                    loadSavedStopCoordinates()
                    val key = if (fixedStop != null) "fixed:" + fixedStop.id else stopKey(items)
                    val first = items.firstOrNull()
                    val oldPoint = stopCoordinates[key]
                        ?: first?.let { stopCoordinates[sharedCoordinateKey(it.address, it.number, it.cep)] }
                        ?: fixedStop?.let { stopCoordinates[sharedCoordinateKey(it.address, it.number, it.cep)] }
                    if (oldPoint == null && location != null && location.latitude.isFinite() && location.longitude.isFinite() &&
                        location.latitude in -90.0..90.0 && location.longitude in -180.0..180.0) {
                        stopCoordinates[key] = location.latitude to location.longitude
                        persistStopCoordinates()
                    }
                    if (fixedStop != null) {
                        val history = JSONArray(prefs.getString("fixed_stop_confirmations", "[]"))
                        history.put(JSONObject().put("fixedStopId", fixedStop.id).put("routeId", route.id)
                            .put("routeName", route.name).put("dayKey", fixedStopDayKey()).put("loadId", currentDailyLoadId())
                            .put("name", fixedStop.name).put("address", fixedStop.address).put("number", fixedStop.number)
                            .put("cep", fixedStop.cep).put("confirmedAt", now))
                        prefs.edit().putString("fixed_stop_confirmations", history.toString()).apply()
                    } else {
                        items.forEach { item ->
                            val index = deliveries.indexOfFirst { it.id == item.id }
                            if (index >= 0) deliveries[index] = deliveries[index].copy(completed = true, notDelivered = false)
                        }
                        val history = JSONArray(prefs.getString("delivery_confirmations", "[]"))
                        items.forEach { item -> history.put(JSONObject().put("deliveryId", item.id).put("routeId", route.id)
                            .put("routeName", route.name).put("stopKey", key)
                            .put("dayKey", java.text.SimpleDateFormat("yyyyMMdd", Locale.ROOT).format(Date(now)))
                            .put("address", item.address).put("number", item.number).put("cep", item.cep)
                            .put("confirmedAt", now).put("outcome", "visited")) }
                        prefs.edit().putString("delivery_confirmations", history.toString()).apply()
                    }
                    val timeHistory = JSONArray(prefs.getString("visit_time_history", "[]"))
                    val calendar = java.util.Calendar.getInstance().apply { timeInMillis = now }
                    timeHistory.put(JSONObject().put("routeId", route.id).put("stopKey", key).put("confirmedAt", now)
                        .put("minuteOfDay", calendar.get(java.util.Calendar.HOUR_OF_DAY) * 60 + calendar.get(java.util.Calendar.MINUTE)))
                    while (timeHistory.length() > 10000) timeHistory.remove(0)
                    prefs.edit().putString("visit_time_history", timeHistory.toString()).apply()
                    activeRoute = route; selectedRouteId = route.id
                    saveData(); render(); markFirstPendingDestination()
                    Toast.makeText(this, "Visita confirmada.", Toast.LENGTH_SHORT).show()
                }
            }.show()
    }

    private fun markFirstPendingDestination() {
        if (!prefs.getBoolean("external_navigation_mode", false)) return
        val route = routes.firstOrNull { it.id == selectedRouteId } ?: return
        val pendingDeliveries = deliveries.filter { !it.completed }
            .groupBy { deliveryAddressKey(it.address, it.number, it.cep) }
            .values.sortedBy { stopOrder[stopKey(it)] ?: Int.MAX_VALUE }
        val pendingFixed = fixedStops.filter {
            it.routeId == route.id && !isFixedStopConfirmed(it) && !isFixedStopExcludedToday(it)
        }.sortedBy { stopOrder["fixed:" + it.id] ?: Int.MAX_VALUE }
        val firstDelivery = pendingDeliveries.firstOrNull()
        val firstFixed = pendingFixed.firstOrNull()
        val deliveryOrder = firstDelivery?.let { stopOrder[stopKey(it)] ?: Int.MAX_VALUE } ?: Int.MAX_VALUE
        val fixedOrder = firstFixed?.let { stopOrder["fixed:" + it.id] ?: Int.MAX_VALUE } ?: Int.MAX_VALUE
        val key: String
        val address: String
        val number: String
        val cep: String
        if (firstDelivery != null && deliveryOrder <= fixedOrder) {
            val item = firstDelivery.first()
            key = stopKey(firstDelivery); address = item.address; number = item.number; cep = item.cep
        } else if (firstFixed != null) {
            key = "fixed:" + firstFixed.id; address = firstFixed.address; number = firstFixed.number; cep = firstFixed.cep
        } else return
        if (prefs.getString("last_external_destination_key", null) == key) return
        prefs.edit().putString("last_external_destination_key", key).apply()
        navigateToDestination(address, number, cep, key,
            "A primeira visita pendente está sem endereço ou coordenadas. Revise o cadastro.")
    }

    private fun showStopResultDialog(items: List<Delivery>, route: RoutePlan?, fixedStop: FixedStop?) {
        if (route == null) {
            Toast.makeText(this, "Selecione uma rota.", Toast.LENGTH_SHORT).show()
            return
        }
        val isCollection = fixedStop != null
        val address = if (isCollection) {
            listOf(fixedStop!!.address, fixedStop.number).filter { it.isNotBlank() }.joinToString(", ")
        } else {
            items.firstOrNull()?.let { listOf(it.address, it.number).filter { part -> part.isNotBlank() }.joinToString(", ") }.orEmpty()
        }

        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(18), dp(20), dp(14))
            background = android.graphics.drawable.GradientDrawable(
                android.graphics.drawable.GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(if (darkTheme) Color.rgb(24, 43, 73) else Color.rgb(255, 255, 255),
                    if (darkTheme) Color.rgb(10, 25, 49) else Color.rgb(237, 243, 252))
            ).apply {
                cornerRadius = dp(22).toFloat()
                setStroke(dp(1), if (darkTheme) Color.rgb(55, 105, 170) else Color.rgb(35, 91, 160))
            }
            elevation = 0f
            addView(label(if (isCollection) "Registrar coleta" else "Registrar visita",
                19f, primaryTextColor, true).apply {
                setTypeface(typeface, android.graphics.Typeface.BOLD)
                setPadding(0, 0, 0, dp(10))
            })
            addView(label(address, 15f, primaryTextColor, true))
            addView(label(
                if (isCollection) "Selecione o resultado da coleta:" else "Selecione o resultado da visita:",
                13f, secondaryTextColor
            ).apply { setPadding(0, dp(8), 0, dp(14)) })
        }

        val dialog = AnchoredAlertDialogBuilder(dialogContext())
            .setView(content)
            .create()

        fun addResultButton(title: String, color: Int, action: () -> Unit) {
            val darker = android.graphics.Color.rgb(
                (Color.red(color) * 0.72f).toInt(),
                (Color.green(color) * 0.72f).toInt(),
                (Color.blue(color) * 0.72f).toInt()
            )
            val resultButton = Button(this).apply {
                text = title
                isAllCaps = false
                textSize = 14f
                includeFontPadding = false
                setTypeface(typeface, android.graphics.Typeface.BOLD)
                setTextColor(Color.WHITE)

                background = android.graphics.drawable.GradientDrawable(
                    android.graphics.drawable.GradientDrawable.Orientation.TOP_BOTTOM,
                    intArrayOf(color, darker)
                ).apply {
                    cornerRadius = dp(14).toFloat()
                    setStroke(dp(1), Color.rgb(35, 91, 160))
                }
                elevation = 0f
                translationZ = 0f
                minHeight = dp(42)
                isClickable = true
                isFocusable = true
                foreground = android.graphics.drawable.RippleDrawable(
                    android.content.res.ColorStateList.valueOf(Color.argb(55, 255, 255, 255)),
                    null, rounded(Color.WHITE, 14)
                )
                setOnClickListener {
                    dialog.dismiss()
                    action()
                }
            }
            content.addView(resultButton, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(44)
            ).apply { bottomMargin = dp(6) })
        }

        addResultButton(
            if (isCollection) "Confirmar" else "Entregue",
            Color.rgb(22, 145, 78)
        ) {
            if (isCollection) confirmFixedStop(fixedStop!!, route, false)
            else confirmStop(items, route, false)
        }

        addResultButton(
            if (isCollection) "Sem Objeto" else "Não entregue",
            Color.rgb(190, 55, 62)
        ) {
            if (isCollection) {
                recordCollectionWithoutObjects(fixedStop!!, route)
            } else {
                val reasons = arrayOf("Ausente", "Recusado", "Desconhecido", "Outro Motivo")
                AnchoredAlertDialogBuilder(dialogContext())
                    .setTitle("Motivo da não entrega")
                    .setItems(reasons) { _, reasonIndex ->
                        val reason = reasons[reasonIndex]
                        items.forEach { item -> confirmDelivery(item, route, false, null, false, false, reason) }
                        render()
                        Toast.makeText(this, "Não entregue registrado", Toast.LENGTH_SHORT).show()
                    }.show()
            }
        }

        // O botão Fechar faz parte do mesmo painel personalizado; assim ele
        // permanece dentro da caixa em retrato e paisagem, mesmo quando estreita.
        content.addView(TextView(this).apply {
            text = "Fechar"
            textSize = 13f
            includeFontPadding = false
            gravity = Gravity.CENTER
            setTextColor(if (darkTheme) Color.rgb(220, 231, 247) else Color.rgb(20, 48, 88))
            typeface = android.graphics.Typeface.DEFAULT_BOLD
            isClickable = true
            isFocusable = true
            setPadding(dp(12), dp(7), dp(12), dp(7))
            setOnClickListener { dialog.dismiss() }
        }, LinearLayout.LayoutParams(-1, dp(34)).apply {
            topMargin = dp(1)
        })

        dialog.show()
        dialog.window?.apply {
            setBackgroundDrawable(rounded(Color.TRANSPARENT, 22))
            decorView.elevation = 0f
        }
        anchorDialogToAppColumn(dialog)
    }

    private fun recordCollectionWithoutObjects(stop: FixedStop, route: RoutePlan) {
        requestFreshGpsForConfirmation(route) { freshLocation ->
            confirmFixedStopWithQuantity(stop, route, 0, freshLocation, false)
            showBrandedMessage("Parada registrada • nenhum objeto coletado.")
        }
    }

    private fun confirmStop(items: List<Delivery>, route: RoutePlan, replaceExistingCoordinates: Boolean = false) {
        if (items.isEmpty() || deliveryBatchInProgress) return
        deliveryBatchInProgress = true
        requestFreshGpsForConfirmation(route) { freshLocation ->
            val needsCoordinate = items.any { !hasSavedDeliveryCoordinates(it) }
            val validFix = freshLocation != null && freshLocation.hasAccuracy() &&
                freshLocation.accuracy.isFinite() && freshLocation.accuracy > 0f &&
                freshLocation.latitude.isFinite() && freshLocation.longitude.isFinite()
            // O lote roda fora da thread principal: o diálogo modal impede novas
            // ações na lista enquanto as estruturas operacionais são atualizadas.
            val progress = android.app.ProgressDialog(this).apply {
                setTitle("Confirmando visitas")
                setMessage("Processando ${items.size} objeto(s)…")
                setCancelable(false)
                setCanceledOnTouchOutside(false)
                show()
                anchorDialogToAppColumn(this)
            }
            Thread({
                val originalDeliveries = deliveries.toList()
                val originalCoordinates = stopCoordinates.toMap()
                try {
                    // Coordenadas e histórico são carregados uma única vez.
                    loadSavedStopCoordinates()
                    val batchHistory = JSONArray(prefs.getString("delivery_confirmations", "[]"))
                    val batchApproximateKeys = prefs.getStringSet("approximate_coordinate_keys", emptySet())?.toMutableSet() ?: mutableSetOf()
                    items.forEach { item ->
                        confirmDelivery(
                            item, route, true, freshLocation, replaceExistingCoordinates, false,
                            batchConfirmations = batchHistory,
                            deferBatchWrites = true,
                            batchApproximateKeys = batchApproximateKeys
                        )
                    }
                    persistStopCoordinates()
                    items.forEach { item ->
                        val matching = (0 until batchHistory.length()).mapNotNull { batchHistory.optJSONObject(it) }
                            .lastOrNull { it.optString("deliveryId") == item.id }
                        if (matching != null) appendStatisticsRecord("stats_delivery_events", matching)
                    }
                    prefs.edit()
                        .putString("delivery_confirmations", batchHistory.toString())
                        .putStringSet("approximate_coordinate_keys", batchApproximateKeys)
                        .apply()
                    freshLocation?.let { saveGpsSample(route.id, it) }
                    saveData()
                    runOnUiThread {
                        activeRoute = route
                        selectedRouteId = route.id
                        deliveryBatchInProgress = false
                        progress.dismiss()
                        render()
                        Toast.makeText(this, "Visita Confirmada", Toast.LENGTH_SHORT).show()
                        if (needsCoordinate && validFix) {
                            Handler(Looper.getMainLooper()).postDelayed({
                                Toast.makeText(this, "Nova Coordenada Recebida", Toast.LENGTH_LONG).show()
                            }, 1100L)
                        }
                    }
                } catch (error: Throwable) {
                    // Evita deixar a lista parcialmente confirmada em memória se
                    // ocorrer falha antes da gravação final do lote.
                    deliveries.clear()
                    deliveries.addAll(originalDeliveries)
                    stopCoordinates.clear()
                    stopCoordinates.putAll(originalCoordinates)
                    runOnUiThread {
                        deliveryBatchInProgress = false
                        progress.dismiss()
                        render()
                        showBrandedMessage(
                            "Não foi possível concluir a confirmação. Nenhum lote foi finalizado: ${error.message ?: "erro inesperado"}.",
                            Toast.LENGTH_LONG
                        )
                    }
                }
            }, "rota-facil-confirm-batch").start()
        }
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
        content.addView(label("Objetos reconhecidos: " + deliveries.size, 16f, primaryTextColor, true))
        if (deliveries.isNotEmpty()) {
            content.addView(button("LIMPAR LISTA DO DIA", {
                AnchoredAlertDialogBuilder(dialogContext()).setMessage("Remover os objetos importados desta lista diária?")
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
        showStyledMenu("Rota "+route.name,listOf("Pontos de coleta","Editar","Excluir","Compartilhar","Importar dados","Receber coordenadas")) { which ->
            when(which) {
                0 -> manageFixedStops(route.id)
                1 -> addRoute(route)
                2 -> AnchoredAlertDialogBuilder(dialogContext()).setMessage("Excluir a rota "+route.name+"?").setNegativeButton("Cancelar",null).setPositiveButton("Excluir") { _,_ -> deleteRoute(route) }.show()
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
        AnchoredAlertDialogBuilder(dialogContext()).setTitle("Nova rota").setView(form).setNegativeButton("Cancelar",null)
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
        AnchoredAlertDialogBuilder(dialogContext()).setTitle("Configurar rota "+route.name).setView(ScrollView(this).apply{addView(form)})
            .setNegativeButton("Fechar",null).setNeutralButton("Trechos") { _,_ -> manageRouteSegments(route) }
            .setPositiveButton("Salvar") { _,_ ->
                val updated=route.copy(startStreet=ss.text.toString().trim(),startCep=sc.text.toString().trim(),startNumber=sn.text.toString().trim(),endStreet=es.text.toString().trim(),endCep=ec.text.toString().trim(),endNumber=en.text.toString().trim())
                routes.removeAll{it.id==route.id};routes.add(updated);saveData()
                Toast.makeText(this,"Referências salvas.",Toast.LENGTH_SHORT).show()
            }.show()
    }

    private fun manageRouteSegments(route: RoutePlan) {
        val dialog=android.app.Dialog(dialogContext())
        val outer=LinearLayout(this).apply{orientation=LinearLayout.VERTICAL;setPadding(dp(16),dp(8),dp(16),dp(2));background=rounded(screenColor,18)}
        outer.addView(label("Trechos • Rota "+route.name,18f,primaryTextColor,true))
        val list=LinearLayout(this).apply{orientation=LinearLayout.VERTICAL}
        fun refresh() {
            list.removeAllViews()
            val items=segments.filter{it.route==route.id}
            items.forEach { segment ->
                list.addView(modernButton(segment.street+" • "+segment.first+"–"+segment.last+" • "+segment.direction+" • "+segment.parity,{
                    showStyledMenu(segment.street,listOf("Editar","Excluir")) { action ->
                        if(action==0) addSegment(segment,route.id)
                        else AnchoredAlertDialogBuilder(dialogContext()).setMessage("Excluir este trecho?").setNegativeButton("Cancelar",null).setPositiveButton("Excluir"){_,_->segments.removeAll{it.id==segment.id};saveData();refresh()}.show()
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
        anchorDialogToAppColumn(dialog, 0.78f)
    }

    private fun startDistribution(route: RoutePlan) {
        if (deliveries.isEmpty() || prefs.getString("loaded_route_id", null) != route.id) {
            AnchoredAlertDialogBuilder(dialogContext()).setMessage("Carregue o PDF deste roteiro antes de iniciar a distribuição.")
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
        startGpsLearning(route.id)
        showDistribution(route, loc)
    }

    private fun saveGpsSample(routeId: String, loc: android.location.Location) {
        if (!loc.hasAccuracy() || !loc.accuracy.isFinite() || loc.accuracy <= 0f ||
            !loc.latitude.isFinite() || !loc.longitude.isFinite() ||
            loc.latitude !in -90.0..90.0 || loc.longitude !in -180.0..180.0) return
        val samples = JSONArray(prefs.getString("gps_observations", "[]"))
        val last = if (samples.length() > 0) samples.optJSONObject(samples.length() - 1) else null
        if (last != null && last.optString("routeId") == routeId && System.currentTimeMillis() - last.optLong("time") < 3000L) return
        val acceptanceRadius = gpsAcceptanceRadius(loc.accuracy)
        samples.put(JSONObject().put("routeId", routeId).put("lat", loc.latitude).put("lon", loc.longitude)
            .put("accuracy", loc.accuracy).put("acceptanceRadius", acceptanceRadius).put("time", loc.time))
        while (samples.length() > 5000) samples.remove(0)
        prefs.edit().putString("gps_observations", samples.toString()).apply()
    }

    private fun showDistribution(route: RoutePlan, loc: android.location.Location) {
        // A distribuição permanece no dashboard; mapa e paradas são exibidos
        // na página principal, sem abrir uma tela paralela.
        activeRoute = route
        selectedRouteId = route.id
        saveGpsSample(route.id, loc)
        render()
    }

    private fun confirmDelivery(
        item: Delivery,
        route: RoutePlan,
        delivered: Boolean = true,
        freshLocation: android.location.Location?,
        replaceExistingCoordinates: Boolean = false,
        showMessages: Boolean = true,
        outcomeReason: String = "",
        batchConfirmations: JSONArray? = null,
        deferBatchWrites: Boolean = false,
        batchApproximateKeys: MutableSet<String>? = null
    ) {
        // No fluxo individual mantém o comportamento original. No lote, os dados
        // compartilhados são carregados uma vez e gravados somente após todos os itens.
        val confirmations = batchConfirmations ?: JSONArray(prefs.getString("delivery_confirmations", "[]"))
        // A confirmação usa exatamente a mesma chave canônica do otimizador.
        // Os campos do endereço também permitem migrar registros antigos com chave legada.
        val key = deliveryAddressKey(item.address, item.number, item.cep)
        val sharedKey = sharedCoordinateKey(item.address, item.number, item.cep)
        val legacyKey = legacySharedCoordinateKey(item.address, item.number, item.cep)
        if (!deferBatchWrites) loadSavedStopCoordinates()
        val oldAddressKey = deliveryAddressKey(item.address, item.number, "")
        val alreadyKnownPoint = stopCoordinates[key]
            ?: stopCoordinates[sharedKey]
            ?: stopCoordinates[oldAddressKey]
            ?: stopCoordinates["shared:" + oldAddressKey]
            ?: stopCoordinates[legacyKey]
        val manualKeys = prefs.getStringSet("manual_coordinate_keys", emptySet()) ?: emptySet()
        val hasManualCoordinate = listOf(key, sharedKey, oldAddressKey, "shared:" + oldAddressKey, legacyKey)
            .any { it in manualKeys }
        // A marcação manual só pode ser substituída por outra marcação manual.
        // Um ponto já marcado/aprendido nunca é substituído pela posição de outra visita.
        val confirmationFix = if ((alreadyKnownPoint == null || (replaceExistingCoordinates && !hasManualCoordinate)) && freshLocation != null &&
            freshLocation.accuracy > 0f && freshLocation.accuracy <= gpsAcceptanceRadius(freshLocation.accuracy) &&
            freshLocation.latitude.isFinite() && freshLocation.longitude.isFinite() &&
            freshLocation.latitude in -90.0..90.0 && freshLocation.longitude in -180.0..180.0
        ) freshLocation.latitude to freshLocation.longitude else null
        val learnedPoint = if (freshLocation != null) { if (replaceExistingCoordinates && !hasManualCoordinate) confirmationFix else alreadyKnownPoint ?: confirmationFix } else null
        if (learnedPoint != null) {
            stopCoordinates[key] = learnedPoint
            stopCoordinates[sharedKey] = learnedPoint
            val approximateKeys = batchApproximateKeys
                ?: (prefs.getStringSet("approximate_coordinate_keys", emptySet())?.toMutableSet() ?: mutableSetOf())
            if (freshLocation?.extras?.getBoolean("rota_approximate_fix", false) == true) {
                approximateKeys.add(key)
                approximateKeys.add(sharedKey)
            } else {
                approximateKeys.remove(key)
                approximateKeys.remove(sharedKey)
            }
            if (!deferBatchWrites) {
                prefs.edit().putStringSet("approximate_coordinate_keys", approximateKeys).apply()
                persistStopCoordinates()
            }
        }
        val today = java.text.SimpleDateFormat("yyyyMMdd", Locale.ROOT).format(java.util.Date())
        val todayStops = (0 until confirmations.length()).mapNotNull { i -> confirmations.optJSONObject(i) }
            .filter { it.optString("routeId") == route.id && it.optString("dayKey") == today }
            .map { record ->
                val address = record.optString("address")
                if (address.isNotBlank()) deliveryAddressKey(address, record.optString("number"), record.optString("cep"))
                else record.optString("stopKey")
            }.filter { it.isNotBlank() }.distinct()
        val learnedSequence = todayStops.size
        val confirmationRecord = JSONObject()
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
            .put("confirmedAt", System.currentTimeMillis())
            .put("outcome", if (delivered) "delivered" else "not_delivered")
            .put("reason", outcomeReason)
            .put("coordinatesReplacedByUser", replaceExistingCoordinates && alreadyKnownPoint != null && confirmationFix != null)
            .put("referenceStart", route.startStreet + ", " + route.startNumber + ", " + route.startCep)
            .put("referenceEnd", route.endStreet + ", " + route.endNumber + ", " + route.endCep)
        // Grava a posição no histórico somente quando aprende um endereço novo ou quando o usuário pediu substituição.
        if ((alreadyKnownPoint == null || replaceExistingCoordinates) && confirmationFix != null) {
            val accuracy = freshLocation?.accuracy?.toDouble() ?: 0.0
            confirmationRecord.put("latitude", confirmationFix.first)
                .put("longitude", confirmationFix.second)
                .put("accuracy", accuracy)
        }
        confirmations.put(confirmationRecord)
        if (!deferBatchWrites) appendStatisticsRecord("stats_delivery_events", confirmationRecord)
        if (!deferBatchWrites) freshLocation?.let { saveGpsSample(route.id, it) }
        val index = deliveries.indexOfFirst { it.id == item.id }
        if (index >= 0) deliveries[index] = deliveries[index].copy(completed = true, notDelivered = !delivered)
        if (!deferBatchWrites) {
            prefs.edit().putString("delivery_confirmations", confirmations.toString()).apply()
            saveData()
            activeRoute = route
            selectedRouteId = route.id
            render()
        }
        if (showMessages) {
            Toast.makeText(this, "Visita Confirmada", Toast.LENGTH_SHORT).show()
            if (alreadyKnownPoint == null && confirmationFix != null) {
                Handler(Looper.getMainLooper()).postDelayed({
                    Toast.makeText(this, "Nova Coordenada Recebida", Toast.LENGTH_LONG).show()
                }, 1100L)
            }
        }
    }

    private fun openGoogleRoute(route: RoutePlan, loc: android.location.Location) {
        loadSavedStopCoordinates()
        fun destination(address: String, number: String, cep: String, key: String): String {
            val point = stopCoordinates[key] ?: stopCoordinates[sharedCoordinateKey(address, number, cep)]
                ?: stopCoordinates[legacySharedCoordinateKey(address, number, cep)]
            return if (point != null && point.first.isFinite() && point.second.isFinite())
                point.first.toString() + "," + point.second
            else listOf(address, number, cep, "Brasil").filter { it.isNotBlank() }.joinToString(", ")
        }
        val pending = deliveries.filter { !it.completed }
        val stops = pending.map { item ->
            destination(item.address, item.number, item.cep, deliveryAddressKey(item.address, item.number, item.cep))
        }.filter { it.isNotBlank() }
        val destination = destination(route.endStreet, route.endNumber, route.endCep, "route-end:" + route.id)
        val waypoints = stops.take(9).joinToString("|")
        val url = "https://www.google.com/maps/dir/?api=1&origin=" +
            Uri.encode(loc.latitude.toString() + "," + loc.longitude) + "&destination=" + Uri.encode(destination) +
            (if (waypoints.isNotBlank()) "&waypoints=" + Uri.encode("optimize:false|" + waypoints) else "") +
            "&travelmode=driving"
        runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
            .onFailure { Toast.makeText(this, "Não foi possível abrir o Google Maps.", Toast.LENGTH_LONG).show() }
        if (stops.size > 9) Toast.makeText(this, "O Google Maps recebeu os primeiros 9 pontos. Os demais continuam na lista do Rota Fácil.", Toast.LENGTH_LONG).show()
    }

    private fun startGpsLearning(routeId: String) {
        if (!prefs.getBoolean("location_enabled", true) || !hasLocationPermission()) return
        prefs.edit().putString("gps_active_route_id", routeId).apply()
        val serviceIntent = Intent(this, GpsLearningService::class.java).putExtra("route_id", routeId)
        runCatching {
            if (android.os.Build.VERSION.SDK_INT >= 26) startForegroundService(serviceIntent) else startService(serviceIntent)
        }.onFailure {
            Toast.makeText(this, "Não foi possível iniciar o registro GPS da jornada.", Toast.LENGTH_LONG).show()
        }
    }

    private fun stopGpsLearning() {
        prefs.edit().remove("gps_active_route_id").apply()
        stopService(Intent(this, GpsLearningService::class.java))
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == 735) { if(grantResults.any { it == android.content.pm.PackageManager.PERMISSION_GRANTED }) { prefs.edit().putBoolean("location_enabled",true).apply(); showSettingsDialog() } else Toast.makeText(this,"Permissão de localização não concedida.",Toast.LENGTH_LONG).show()
        } else if (requestCode == 731) {
            val ok = grantResults.any { it == android.content.pm.PackageManager.PERMISSION_GRANTED }
            val route = routes.firstOrNull { it.id == startRouteId }
            if (ok && route != null) locateAndOpenMaps(route) else Toast.makeText(this, "Permissão de localização necessária.", Toast.LENGTH_LONG).show()
        } else if (requestCode == 732) {
            if (grantResults.any { it == android.content.pm.PackageManager.PERMISSION_GRANTED }) centerMapOnCurrentLocation()
            else Toast.makeText(this, "Permita o acesso à localização para mostrar onde você está no mapa.", Toast.LENGTH_LONG).show()
        }
    }
    private fun createObjectBarcodeView(value: String): ImageView? {
        return runCatching {
            val matrix = com.google.zxing.MultiFormatWriter().encode(
                value,
                com.google.zxing.BarcodeFormat.CODE_128,
                520,
                90,
                mapOf(com.google.zxing.EncodeHintType.MARGIN to 0)
            )
            val bitmap = Bitmap.createBitmap(matrix.width, matrix.height, Bitmap.Config.ARGB_8888)
            for (x in 0 until matrix.width) {
                for (y in 0 until matrix.height) {
                    bitmap.setPixel(x, y, if (matrix[x, y]) Color.BLACK else Color.WHITE)
                }
            }
            ImageView(this).apply {
                setImageBitmap(bitmap)
                scaleType = ImageView.ScaleType.FIT_CENTER
                setBackgroundColor(Color.WHITE)
                contentDescription = "Código de barras Code 128 do objeto $value"
                setPadding(dp(3), dp(1), dp(3), dp(1))
            }
        }.getOrNull()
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
        AnchoredAlertDialogBuilder(dialogContext())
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
                            AnchoredAlertDialogBuilder(dialogContext())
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
        if (appendNextLoad) prefs.edit().putBoolean("append_next_load", true).putString("append_target_route_id", routeId).apply()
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
            val uri = data?.data ?: run { appendNextLoad = false; importRouteId = null; prefs.edit().remove("append_next_load").remove("append_target_route_id").apply(); return }
            readPdf(uri)
        } else if (requestCode == 410) {
            appendNextLoad = false
            importRouteId = null
            prefs.edit().remove("append_next_load").remove("append_target_route_id").apply()
        } else if (requestCode == 741 && resultCode == RESULT_OK) {
            handleCoordinateImport(data?.data)
        } else if (requestCode == 742 && resultCode == RESULT_OK) {
            handleRouteFileImport(data?.data)
        } else if ((requestCode == 743 || requestCode == 744) && resultCode == RESULT_OK) {
            data?.data?.let { writeStatisticsExport(it, requestCode == 744) }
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
                        importRouteId = null
                        prefs.edit().remove("append_next_load").remove("append_target_route_id").apply()
                        val nativeCodes = codePattern.findAll(read.nativeText).count()
                        val ocrCodes = codePattern.findAll(read.ocrText).count()
                        val sample = text.take(900).ifBlank { "(nenhum texto foi reconhecido)" }
                        AnchoredAlertDialogBuilder(dialogContext())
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
            .filterNot { Regex("(?i)^Remessa\\s+Local\\s*:.*\\bTOTAL\\s*:").containsMatchIn(it) }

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
        AnchoredAlertDialogBuilder(dialogContext())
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
        deliveries.sortedBy { delivery ->
            stopOrder[deliveryAddressKey(delivery.address, delivery.number, delivery.cep)] ?: Int.MAX_VALUE
        }.forEach { delivery ->
            d.put(JSONObject()
                .put("id", delivery.id).put("code", delivery.code)
                .put("address", delivery.address).put("number", delivery.number).put("cep", delivery.cep)
                .put("completed", delivery.completed).put("sourceLoadId", delivery.sourceLoadId)
                .put("notDelivered", delivery.notDelivered)
                .put("hasCoordinates", hasSavedDeliveryCoordinates(delivery))
                .put("routeOrder", stopOrder[deliveryAddressKey(delivery.address, delivery.number, delivery.cep)] ?: Int.MAX_VALUE))
        }
        val s = JSONArray()
        segments.forEach { s.put(JSONObject().put("id", it.id).put("route", it.route).put("cep", it.cep).put("street", it.street).put("first", it.first).put("last", it.last).put("direction", it.direction).put("parity", it.parity)) }
        val f = JSONArray()
        fixedStops.forEach { f.put(JSONObject().put("id", it.id).put("routeId", it.routeId).put("name", it.name).put("address", it.address).put("number", it.number).put("cep", it.cep).put("startTime", it.startTime).put("endTime", it.endTime).put("routeOrder", stopOrder["fixed:" + it.id] ?: Int.MAX_VALUE)) }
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
            deliveries.add(Delivery(o.getString("id"), o.getString("code"), o.optString("address"), o.optString("number"), o.optString("cep"), o.optBoolean("completed"), o.optString("sourceLoadId", "carga-anterior"), o.optBoolean("notDelivered", false)))
        }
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