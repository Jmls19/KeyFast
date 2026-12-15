package br.com.rotafacil

import android.app.Service
import android.content.Intent
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.os.Build
import android.os.IBinder
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import org.json.JSONArray
import org.json.JSONObject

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

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density + 0.5f).toInt()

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

    private fun sendAction(action: String, ids: List<String>) {
        val intent = Intent(action).setPackage(packageName)
            .putExtra("route_id", routeId)
            .putStringArrayListExtra("delivery_ids", ArrayList(ids))
        sendBroadcast(intent)
    }

    private fun makeButton(text: String, color: Int, action: () -> Unit): Button =
        Button(this).apply {
            this.text = text
            textSize = 10f
            isAllCaps = false
            setTextColor(Color.WHITE)
            setBackgroundColor(color)
            minWidth = 0
            minimumWidth = 0
            minHeight = dp(34)
            minimumHeight = dp(34)
            setPadding(dp(5), 0, dp(5), 0)
            setOnClickListener { action() }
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
                .joinToString("|") { it.trim().lowercase() }
            grouped.getOrPut(key) { mutableListOf() }.add(item)
        }

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(7), dp(5), dp(7), dp(6))
            setBackgroundColor(Color.rgb(13, 35, 59))
            elevation = dp(9).toFloat()
        }
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(5), dp(2), dp(3), dp(5))
        }
        val title = TextView(this).apply {
            text = "ROTA FÁCIL  •  JANELA"
            textSize = 12f
            setTextColor(Color.WHITE)
            setTypeface(typeface, Typeface.BOLD)
            setPadding(dp(5), dp(5), 0, dp(5))
        }
        header.addView(title, LinearLayout.LayoutParams(0, -2, 1f))
        val collapse = makeButton(if (collapsed) "＋" else "－", Color.rgb(0, 103, 190)) {
            collapsed = !collapsed
            body?.visibility = if (collapsed) View.GONE else View.VISIBLE
            collapseLabelUpdate()
        }
        header.addView(collapse, LinearLayout.LayoutParams(dp(38), dp(32)))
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
        grouped.values.take(3).forEach { items ->
            val first = items.first()
            val ids = items.map { it.optString("id") }.filter { it.isNotBlank() }
            val address = (first.optString("address") + ", " + first.optString("number"))
                .trim().trim(',')
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(5), dp(3), dp(3), dp(3))
                setBackgroundColor(Color.rgb(27, 48, 72))
            }
            row.addView(TextView(this).apply {
                text = address.ifBlank { "Endereço para revisar" }
                textSize = 12f
                setTextColor(Color.WHITE)
                setTypeface(typeface, Typeface.BOLD)
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
            }, LinearLayout.LayoutParams(0, dp(38), 1f))
            row.addView(makeButton("✓", Color.rgb(16, 164, 55)) {
                sendAction("br.com.rotafacil.FLOAT_CONFIRM", ids)
            }, LinearLayout.LayoutParams(dp(38), dp(34)).apply { leftMargin = dp(3) })
            row.addView(makeButton("↗", Color.rgb(35, 61, 96)) {
                sendAction("br.com.rotafacil.FLOAT_NAVIGATE", ids)
            }, LinearLayout.LayoutParams(dp(38), dp(34)).apply { leftMargin = dp(3) })
            if (first.optBoolean("hasCoordinates", false)) {
                row.addView(makeButton("GPS", Color.rgb(190, 125, 20)) {
                    sendAction("br.com.rotafacil.FLOAT_REPLACE", ids)
                }, LinearLayout.LayoutParams(dp(43), dp(34)).apply { leftMargin = dp(3) })
            }
            row.addView(makeButton("×", Color.rgb(175, 45, 45)) {
                sendAction("br.com.rotafacil.FLOAT_DELETE", ids)
            }, LinearLayout.LayoutParams(dp(34), dp(34)).apply { leftMargin = dp(3) })
            list.addView(row, LinearLayout.LayoutParams(-1, dp(43)).apply { bottomMargin = dp(4) })
        }
        if (grouped.isEmpty()) {
            list.addView(TextView(this).apply {
                text = "Nenhuma parada pendente."
                textSize = 12f
                setTextColor(Color.WHITE)
                setPadding(dp(7), dp(8), dp(7), dp(8))
            })
        }
        val scroll = ScrollView(this).apply {
            isFillViewport = false
            addView(list)
        }
        body = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(scroll, LinearLayout.LayoutParams(-1, dp(145)))
            visibility = if (collapsed) View.GONE else View.VISIBLE
        }
        root.addView(body)
        val width = (resources.displayMetrics.widthPixels * 0.96f).toInt()
        val height = if (collapsed) dp(47) else dp(218)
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

    private fun collapseLabelUpdate() {
        // A janela é redesenhada apenas quando o estado de recolhimento muda.
        val p = params ?: return
        p.height = if (collapsed) dp(47) else dp(218)
        runCatching { windowManager?.updateViewLayout(panel, p) }
        val button = (panel?.getChildAt(0) as? LinearLayout)?.getChildAt(1) as? Button
        button?.text = if (collapsed) "＋" else "－"
    }

    override fun onDestroy() {
        panel?.let { view -> runCatching { windowManager?.removeView(view) } }
        panel = null
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
