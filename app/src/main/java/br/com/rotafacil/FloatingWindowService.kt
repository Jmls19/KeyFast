package br.com.rotafacil

import android.app.Service
import android.content.Intent
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.IBinder
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

class FloatingWindowService : Service() {
    private var windowManager: WindowManager? = null
    private var panel: LinearLayout? = null
    private var body: LinearLayout? = null
    private var params: WindowManager.LayoutParams? = null
    private var collapsed = false
    private var routeId = ""
    private var startX = 0
    private var startY = 0
    private var touchX = 0f
    private var touchY = 0f

    private val navy = Color.rgb(8, 43, 75)
    private val blue = Color.rgb(0, 103, 190)
    private val green = Color.rgb(16, 164, 55)
    private val amber = Color.rgb(190, 125, 20)
    private val red = Color.rgb(190, 45, 45)
    private val ink = Color.rgb(35, 45, 60)
    private val muted = Color.rgb(105, 119, 137)

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density + 0.5f).toInt()

    private fun rounded(color: Int, radius: Int): GradientDrawable =
        GradientDrawable().apply {
            setColor(color)
            cornerRadius = dp(radius).toFloat()
        }

    private fun label(value: String, size: Float, color: Int, bold: Boolean = false): TextView =
        TextView(this).apply {
            text = value
            textSize = size
            setTextColor(color)
            typeface = Typeface.create("sans-serif", if (bold) Typeface.BOLD else Typeface.NORMAL)
            includeFontPadding = false
        }

    override fun onCreate() {
        super.onCreate()
        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        routeId = intent?.getStringExtra("route_id")
            ?: getSharedPreferences("rota_facil_data", MODE_PRIVATE).getString("floating_window_route_id", "").orEmpty()
        if (intent?.action == "br.com.rotafacil.FLOAT_STOP") {
            stopSelf()
            return START_NOT_STICKY
        }
        if (Build.VERSION.SDK_INT >= 23 && !android.provider.Settings.canDrawOverlays(this)) {
            stopSelf()
            return START_NOT_STICKY
        }
        renderWindow()
        return START_STICKY
    }

    private fun sendAction(action: String, ids: List<String> = emptyList(), fixedStopId: String? = null) {
        val intent = Intent(action).setPackage(packageName)
            .putExtra("route_id", routeId)
            .putStringArrayListExtra("delivery_ids", ArrayList(ids))
        if (!fixedStopId.isNullOrBlank()) intent.putExtra("fixed_stop_id", fixedStopId)
        sendBroadcast(intent)
    }

    private fun actionButton(kind: String, color: Int, description: String, action: () -> Unit): FrameLayout =
        FrameLayout(this).apply {
            background = rounded(color, 10)
            contentDescription = description
            isClickable = true
            isFocusable = true
            addView(ImageView(this@FloatingWindowService).apply {
                setImageDrawable(ConsistentActionIconDrawable(kind))
                scaleType = ImageView.ScaleType.FIT_CENTER
                setPadding(dp(7), dp(7), dp(7), dp(7))
            }, FrameLayout.LayoutParams(-1, -1, Gravity.CENTER))
            setOnClickListener { action() }
        }

    private fun abbreviateStreet(value: String): String {
        var result = value.trim().replace(Regex("\\s+"), " ")
        listOf(
            "Avenida" to "Av.", "Rua" to "R.", "Travessa" to "Tv.",
            "Estrada" to "Est.", "Rodovia" to "Rod.", "Praça" to "Pç.",
            "Alameda" to "Al.", "Largo" to "Lg.", "Viela" to "Vl.",
            "Conjunto" to "Cj.", "Servidão" to "Serv."
        ).forEach { (full, short) ->
            result = result.replace(Regex("(?i)^" + Regex.escape(full) + "\\b"), short)
        }
        return result
    }

    private fun objectCountLabel(items: List<JSONObject>): String {
        val counts = items.groupingBy { it.optString("sourceLoadId").ifBlank { "carga-anterior" } }.eachCount()
        val total = items.size
        return if (counts.size > 1) counts.values.sortedDescending().joinToString("+") + " / " + total + " objetos"
        else "$total " + if (total == 1) "objeto" else "objetos"
    }

    private fun renderWindow() {
        val prefs = getSharedPreferences("rota_facil_data", MODE_PRIVATE)
        val deliveries = runCatching { JSONArray(prefs.getString("deliveries_route_$routeId", "[]")) }
            .getOrDefault(JSONArray())
        val grouped = linkedMapOf<String, MutableList<JSONObject>>()
        for (i in 0 until deliveries.length()) {
            val item = deliveries.optJSONObject(i) ?: continue
            if (item.optBoolean("completed", false)) continue
            val key = listOf(item.optString("address"), item.optString("number"), item.optString("cep"))
                .joinToString("|") { it.trim().lowercase(Locale.ROOT) }
            grouped.getOrPut(key) { mutableListOf() }.add(item)
        }

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(9), dp(7), dp(9), dp(8))
            background = rounded(Color.rgb(13, 35, 59), 19)
            elevation = dp(10).toFloat()
        }
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(5), dp(1), dp(2), dp(6))
        }
        val titleBlock = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        titleBlock.addView(label("Rota Fácil", 14f, Color.WHITE, true))
        titleBlock.addView(label("PRÓXIMAS PARADAS", 9f, Color.rgb(190, 211, 232), true))
        header.addView(titleBlock, LinearLayout.LayoutParams(0, -2, 1f))
        var collapseButton: TextView? = null
        val collapse = TextView(this).apply {
            text = if (collapsed) "＋" else "−"
            textSize = 20f
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            background = rounded(blue, 10)
            contentDescription = if (collapsed) "Expandir janela" else "Recolher janela"
            setOnClickListener {
                collapsed = !collapsed
                body?.visibility = if (collapsed) View.GONE else View.VISIBLE
                collapseButton?.text = if (collapsed) "＋" else "−"
                val layout = params ?: return@setOnClickListener
                layout.height = if (collapsed) dp(49) else dp(258)
                panel?.let { view -> runCatching { windowManager?.updateViewLayout(view, layout) } }
            }
        }
        collapseButton = collapse
        header.addView(collapse, LinearLayout.LayoutParams(dp(36), dp(32)))
        header.setOnTouchListener { _, event ->
            val p = params ?: return@setOnTouchListener false
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    startX = p.x
                    startY = p.y
                    touchX = event.rawX
                    touchY = event.rawY
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    p.x = startX + (event.rawX - touchX).toInt()
                    p.y = startY + (event.rawY - touchY).toInt()
                    panel?.let { view -> runCatching { windowManager?.updateViewLayout(view, p) } }
                    true
                }
                else -> false
            }
        }
        root.addView(header)

        val list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        // Entregas e pontos de coleta compartilham a mesma sequência calculada.
        val entries = mutableListOf<Pair<Int, Any>>()
        grouped.values.forEach { items ->
            entries.add((items.minOfOrNull { it.optInt("routeOrder", Int.MAX_VALUE) } ?: Int.MAX_VALUE) to items)
        }
        val fixedStops = runCatching { JSONArray(prefs.getString("fixed_stops", "[]")) }.getOrDefault(JSONArray())
        val fixedConfirmations = runCatching { JSONArray(prefs.getString("fixed_stop_confirmations", "[]")) }.getOrDefault(JSONArray())
        val dailyLoadId = prefs.getString("daily_load_id", "").orEmpty()
        val savedCoordinates = runCatching { JSONObject(prefs.getString("stop_coordinates", "{}")) }.getOrDefault(JSONObject())
        for (i in 0 until fixedStops.length()) {
            val fixed = fixedStops.optJSONObject(i) ?: continue
            if (fixed.optString("routeId") != routeId) continue
            val id = fixed.optString("id")
            val confirmed = (0 until fixedConfirmations.length()).any { index ->
                val record = fixedConfirmations.optJSONObject(index)
                record?.optString("fixedStopId") == id &&
                    record.optString("routeId") == routeId &&
                    record.optString("loadId") == dailyLoadId
            }
            if (!confirmed) entries.add(fixed.optInt("routeOrder", Int.MAX_VALUE) to fixed)
        }
        entries.sortBy { it.first }
        entries.take(3).forEach { entry ->
            if (entry.second is JSONObject) {
                val fixed = entry.second as JSONObject
                val id = fixed.optString("id")
                val card = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(dp(7), dp(5), dp(6), dp(5))
                    background = rounded(Color.rgb(27, 48, 72), 13)
                }
                val details = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_VERTICAL }
                val address = abbreviateStreet(fixed.optString("address"))
                val number = fixed.optString("number").ifBlank { "S/N" }
                details.addView(label(fixed.optString("name").ifBlank { "Ponto de coleta" }, 11f, Color.WHITE, true).apply { maxLines = 1 })
                details.addView(label("$address, $number • a partir de ${fixed.optString("startTime", "12:00")}", 10f, Color.rgb(190, 211, 232)).apply { maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END })
                card.addView(details, LinearLayout.LayoutParams(0, -2, 1f))
                val buttons = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
                buttons.addView(actionButton("confirm", green, "Confirmar coleta") {
                    sendAction("br.com.rotafacil.FLOAT_CONFIRM", fixedStopId = id)
                }, LinearLayout.LayoutParams(dp(30), dp(32)).apply { leftMargin = dp(3) })
                buttons.addView(actionButton("navigate", blue, "Navegar até a coleta") {
                    sendAction("br.com.rotafacil.FLOAT_NAVIGATE", fixedStopId = id)
                }, LinearLayout.LayoutParams(dp(30), dp(32)).apply { leftMargin = dp(3) })
                if (savedCoordinates.has("fixed:" + id)) {
                    buttons.addView(actionButton("edit", amber, "Substituir coordenadas da coleta") {
                        sendAction("br.com.rotafacil.FLOAT_REPLACE", fixedStopId = id)
                    }, LinearLayout.LayoutParams(dp(30), dp(32)).apply { leftMargin = dp(3) })
                }
                card.addView(buttons)
                list.addView(card, LinearLayout.LayoutParams(-1, dp(58)).apply { bottomMargin = dp(5) })
            } else {
                @Suppress("UNCHECKED_CAST")
                val items = entry.second as List<JSONObject>
                val first = items.first()
            val ids = items.map { it.optString("id") }.filter { it.isNotBlank() }
            val addressRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            addressRow.addView(label(abbreviateStreet(first.optString("address").ifBlank { "Endereço a revisar" }), 12f, Color.WHITE, true).apply {
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
            }, LinearLayout.LayoutParams(0, dp(22), 1f))
            val number = first.optString("number").ifBlank { "S/N" }
            addressRow.addView(label(number, 11f, navy, true).apply {
                background = rounded(Color.rgb(231, 238, 255), 7)
                setPadding(dp(6), dp(3), dp(6), dp(3))
                maxLines = 1
            }, LinearLayout.LayoutParams(-2, -2).apply { leftMargin = dp(5) })

            val card = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(7), dp(5), dp(6), dp(5))
                background = rounded(Color.rgb(27, 48, 72), 13)
            }
            val details = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_VERTICAL
            }
            details.addView(addressRow)
            details.addView(label(objectCountLabel(items), 10f, Color.rgb(190, 211, 232)).apply {
                setPadding(0, dp(3), 0, 0)
                maxLines = 1
            })
            card.addView(details, LinearLayout.LayoutParams(0, -2, 1f))
            val buttons = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            buttons.addView(actionButton("confirm", green, "Confirmar visita") {
                sendAction("br.com.rotafacil.FLOAT_CONFIRM", ids)
            }, LinearLayout.LayoutParams(dp(30), dp(32)).apply { leftMargin = dp(3) })
            buttons.addView(actionButton("navigate", blue, "Navegar") {
                sendAction("br.com.rotafacil.FLOAT_NAVIGATE", ids)
            }, LinearLayout.LayoutParams(dp(30), dp(32)).apply { leftMargin = dp(3) })
            if (items.any { it.optBoolean("hasCoordinates", false) }) {
                buttons.addView(actionButton("edit", amber, "Substituir coordenadas") {
                    sendAction("br.com.rotafacil.FLOAT_REPLACE", ids)
                }, LinearLayout.LayoutParams(dp(30), dp(32)).apply { leftMargin = dp(3) })
            }
            buttons.addView(actionButton("delete", red, "Excluir parada") {
                sendAction("br.com.rotafacil.FLOAT_DELETE", ids)
            }, LinearLayout.LayoutParams(dp(30), dp(32)).apply { leftMargin = dp(3) })
            card.addView(buttons)
            list.addView(card, LinearLayout.LayoutParams(-1, dp(58)).apply { bottomMargin = dp(5) })
            }
        }
        if (entries.isEmpty()) {
            list.addView(label("Nenhuma parada pendente.", 12f, Color.WHITE).apply {
                setPadding(dp(7), dp(8), dp(7), dp(8))
            })
        }
        val scroll = ScrollView(this).apply {
            isFillViewport = false
            addView(list)
        }
        body = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(scroll, LinearLayout.LayoutParams(-1, dp(190)))
            visibility = if (collapsed) View.GONE else View.VISIBLE
        }
        root.addView(body)
        val width = (resources.displayMetrics.widthPixels * 0.97f).toInt()
        val height = if (collapsed) dp(49) else dp(258)
        val type = if (Build.VERSION.SDK_INT >= 26) WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
            else @Suppress("DEPRECATION") WindowManager.LayoutParams.TYPE_PHONE
        val newParams = params ?: WindowManager.LayoutParams(
            width, height, type,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply { gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL; y = dp(70) }
        newParams.width = width
        newParams.height = height
        params = newParams
        val old = panel
        if (old != null) runCatching { windowManager?.removeView(old) }
        panel = root
        runCatching { windowManager?.addView(root, newParams) }
    }

    override fun onDestroy() {
        panel?.let { view -> runCatching { windowManager?.removeView(view) } }
        panel = null
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
