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

class MainActivity : Activity() {
    private val navy = Color.rgb(16, 29, 48)
    private val blue = Color.rgb(28, 91, 145)
    private val cyan = Color.rgb(28, 174, 190)
    private val ink = Color.rgb(32, 43, 56)
    private val muted = Color.rgb(104, 119, 135)
    private lateinit var root: LinearLayout
    private lateinit var content: LinearLayout
    private var page = "INÍCIO"
    private val deliveries = mutableListOf<Delivery>()
    private val segments = mutableListOf<RouteSegment>()
    private val routes = mutableListOf<RoutePlan>()
    private var selectedRouteId: String? = null
    private var importRouteId: String? = null
    private var startRouteId: String? = null
    private var activeRoute: RoutePlan? = null
    private val prefs by lazy { getSharedPreferences("rota_facil_data", MODE_PRIVATE) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        PDFBoxResourceLoader.init(applicationContext)
        loadData()
        render()
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density + 0.5f).toInt()
    private fun label(value: String, size: Float = 14f, color: Int = ink, bold: Boolean = false): TextView =
        TextView(this).apply {
            text = value
            textSize = size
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
        root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.rgb(245, 248, 251))
            setPadding(dp(18), dp(18), dp(18), dp(12))
        }
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val mark = TextView(this).apply {
            text = "↗"
            textSize = 28f
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            setBackgroundColor(cyan)
        }
        header.addView(mark, LinearLayout.LayoutParams(dp(48), dp(48)))
        val brand = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), 0, 0, 0)
        }
        brand.addView(label("ROTA FÁCIL", 21f, navy, true))
        brand.addView(label("Organização inteligente de entregas", 12f, muted))
        header.addView(brand)
        root.addView(header)
        val nav = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(12), 0, dp(8))
        }
        listOf("INÍCIO", "IMPORTAR", "ROTEIROS").forEach { tab ->
            val b = TextView(this).apply {
                text = tab
                gravity = Gravity.CENTER
                textSize = 11f
                setTypeface(typeface, android.graphics.Typeface.BOLD)
                setTextColor(if (page == tab) Color.WHITE else navy)
                setPadding(dp(8), dp(12), dp(8), dp(12))
                setBackgroundColor(if (page == tab) blue else Color.rgb(225, 233, 241))
                setOnClickListener { page = tab; render() }
            }
            nav.addView(b, LinearLayout.LayoutParams(0, dp(42), 1f).apply { marginEnd = dp(5) })
        }
        val scroll = ScrollView(this)
        content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(8), 0, dp(18))
        }
        scroll.addView(content)
        root.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        root.addView(nav, LinearLayout.LayoutParams(-1, dp(48)))
        setContentView(root)
        when (page) {
            "DISTRIBUICAO" -> activeRoute?.let { selectedRoutePage(it) } ?: routesPage()
            "IMPORTAR" -> importPage()
            "ROTEIROS" -> routesPage()
            else -> homePage()
        }
    }

    private fun panel(title: String, subtitle: String? = null) {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(12), dp(14), dp(12))
            setBackgroundColor(Color.WHITE)
        }
        box.addView(label(title, 17f, navy, true))
        if (subtitle != null) box.addView(label(subtitle, 13f, muted))
        content.addView(box, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(12) })
    }

    private fun homePage() {
        val selected = routes.firstOrNull { it.id == selectedRouteId } ?: routes.firstOrNull()
        if (selectedRouteId == null && selected != null) selectedRouteId = selected.id

        val routeHeader = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val routeSpinner = Spinner(this)
        routeSpinner.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item,
            if (routes.isEmpty()) listOf("Nenhum distrito cadastrado") else routes.map { it.name })
        val selectedIndex = routes.indexOfFirst { it.id == selectedRouteId }.coerceAtLeast(0)
        if (routes.isNotEmpty()) routeSpinner.setSelection(selectedIndex)
        routeSpinner.onItemSelectedListener = object : android.widget.AdapterView.OnItemSelectedListener {
            override fun onNothingSelected(parent: android.widget.AdapterView<*>?) {}
            override fun onItemSelected(parent: android.widget.AdapterView<*>?, view: View?, position: Int, id: Long) {
                if (position in routes.indices) selectedRouteId = routes[position].id
            }
        }
        routeHeader.addView(routeSpinner, LinearLayout.LayoutParams(0, dp(48), 1f))
        routeHeader.addView(button("＋", { addRoute() }, true), LinearLayout.LayoutParams(dp(64), dp(48)))
        content.addView(label("DISTRITOS / ROTAS", 12f, blue, true))
        content.addView(routeHeader)
        content.addView(button("📄  CARREGAR LISTA NO DISTRITO SELECIONADO", {
            val id = selectedRouteId
            if (id == null) {
                Toast.makeText(this, "Cadastre ou selecione um distrito primeiro.", Toast.LENGTH_LONG).show()
            } else choosePdf(id)
        }, true).apply { isEnabled = routes.isNotEmpty() })

        content.addView(label("MAPA E NAVEGAÇÃO", 13f, navy, true))
        val map = WebView(this).apply {
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.loadsImagesAutomatically = true
            webViewClient = WebViewClient()
            setBackgroundColor(Color.rgb(230, 236, 242))
        }
        val mapQuery = selected?.let { "${it.startStreet}, ${it.startNumber}, ${it.startCep}, Nova Friburgo, RJ, Brasil" }
            ?: "Nova Friburgo, RJ, Brasil"
        map.loadUrl("https://www.google.com/maps?q=" + Uri.encode(mapQuery) + "&output=embed")
        val mapHeight = (resources.displayMetrics.heightPixels * 0.50f).toInt().coerceAtLeast(dp(250))
        content.addView(map, LinearLayout.LayoutParams(-1, mapHeight).apply {
            topMargin = dp(4)
            bottomMargin = dp(10)
        })

        val grouped = deliveries.filter { !it.completed }
            .groupBy { listOf(it.address.trim().lowercase(Locale.ROOT), it.number.trim().lowercase(Locale.ROOT), it.cep.trim()).joinToString("|") }
            .values.toList()
        val heading = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        heading.addView(label("PRÓXIMAS PARADAS", 16f, navy, true), LinearLayout.LayoutParams(0, -2, 1f))
        heading.addView(button("🔄", {
            selected?.let { route ->
                if (android.os.Build.VERSION.SDK_INT >= 23 &&
                    checkSelfPermission(android.Manifest.permission.ACCESS_FINE_LOCATION) != android.content.pm.PackageManager.PERMISSION_GRANTED &&
                    checkSelfPermission(android.Manifest.permission.ACCESS_COARSE_LOCATION) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
                    startRouteId = route.id
                    requestPermissions(arrayOf(android.Manifest.permission.ACCESS_FINE_LOCATION, android.Manifest.permission.ACCESS_COARSE_LOCATION), 731)
                } else startDistribution(route)
            }
        }))
        heading.addView(button("📋", { page = "DISTRIBUICAO"; renderAllStops(selected) }))
        content.addView(heading)
        if (grouped.isEmpty()) {
            content.addView(label(if (deliveries.isEmpty()) "Carregue a lista de entregas para visualizar as paradas." else "Todas as paradas foram concluídas.", 13f, muted))
        } else {
            grouped.take(3).forEachIndexed { index, group ->
                val items = group.toList()
                val first = items.first()
                val row = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(dp(12), dp(9), dp(12), dp(9))
                    setBackgroundColor(Color.WHITE)
                }
                row.addView(label("${index + 1} - ${first.address.ifBlank { "Endereço pendente" }}, ${first.number}", 14f, ink, true))
                row.addView(label("${items.size} objetos", 12f, blue, true))
                row.addView(label((if (first.cep.isNotBlank()) "CEP ${first.cep}" else "CEP pendente") +
                    "  •  " + items.first().code + " - " + items.last().code, 11f, muted))
                row.addView(button("✅  CONFIRMAR PARADA", {
                    val route = selected
                    if (route == null) Toast.makeText(this, "Selecione um distrito.", Toast.LENGTH_LONG).show()
                    else confirmStop(items, route)
                }, true))
                content.addView(row, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(7) })
            }
        }
        content.addView(button("📋  ABRIR TODA A LISTA", {
            page = "DISTRIBUICAO"
            renderAllStops(selected)
        }))
    }

    private fun renderAllStops(route: RoutePlan?) {
        render()
        content.removeAllViews()
        panel("Lista completa" + (route?.let { " • " + it.name } ?: ""), "Paradas pendentes e concluídas deste distrito.")
        deliveries.groupBy { listOf(it.address.trim().lowercase(Locale.ROOT), it.number.trim().lowercase(Locale.ROOT), it.cep.trim()).joinToString("|") }
            .values.forEachIndexed { index, group ->
                val first = group.first()
                val status = if (group.all { it.completed }) "CONCLUÍDA" else "PENDENTE"
                content.addView(label("${index + 1} - ${first.address}, ${first.number} • ${group.size} objetos • $status", 13f, if (status == "CONCLUÍDA") muted else ink, true))
                content.addView(label(group.joinToString(" - ") { it.code }, 11f, muted))
            }
        content.addView(button("VOLTAR ÀS PRÓXIMAS PARADAS", { page = "INÍCIO"; render() }, true))
    }

    private fun confirmStop(items: List<Delivery>, route: RoutePlan) {
        items.forEach { item -> confirmDelivery(item, route) }
        page = "INÍCIO"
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
                AlertDialog.Builder(this).setMessage("Remover os objetos importados desta lista diária?")
                    .setNegativeButton("Cancelar", null)
                    .setPositiveButton("Limpar") { _, _ -> deliveries.clear(); saveData(); render() }.show()
            }))
            deliveries.forEach { deliveryRow(it) }
        }
    }

    private fun routesPage() {
        panel("Meus roteiros", "Cadastre um ponto inicial e um ponto final para cada roteiro.")
        content.addView(button("＋  NOVO ROTEIRO", { addRoute() }, true))
        if (routes.isEmpty()) content.addView(label("Nenhum roteiro cadastrado. Toque em Novo roteiro.", 13f, muted))
        routes.forEach { route ->
            val card = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(12), dp(10), dp(12), dp(10)); setBackgroundColor(Color.WHITE) }
            card.addView(label(route.name, 16f, navy, true))
            card.addView(label("INÍCIO • " + route.startStreet + ", " + route.startNumber + " • CEP " + route.startCep, 12f, muted))
            card.addView(label("FINAL • " + route.endStreet + ", " + route.endNumber + " • CEP " + route.endCep, 12f, muted))
            card.addView(button("SELECIONAR ROTEIRO", { selectedRouteId = route.id; selectedRoutePage(route) }, true))
            val actions = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            actions.addView(button("EDITAR", { addRoute(route) }))
            actions.addView(button("EXCLUIR", { AlertDialog.Builder(this).setMessage("Excluir este roteiro?").setNegativeButton("Cancelar", null).setPositiveButton("Excluir") { _, _ -> routes.removeAll { it.id == route.id }; saveData(); render() }.show() }))
            card.addView(actions); content.addView(card, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(10) })
        }
    }

    private fun selectedRoutePage(route: RoutePlan) {
        page = "ROTEIROS"; render(); content.removeAllViews()
        panel(route.name, "Selecione uma ação para este roteiro.")
        content.addView(label("REFERÊNCIA INICIAL", 12f, blue, true))
        content.addView(label(route.startStreet + ", " + route.startNumber + " • CEP " + route.startCep, 14f, ink))
        content.addView(label("REFERÊNCIA FINAL", 12f, blue, true))
        content.addView(label(route.endStreet + ", " + route.endNumber + " • CEP " + route.endCep, 14f, ink))
        content.addView(button("📄  CARREGAR PDF", { choosePdf(route.id) }, true))
        content.addView(button("▶  INICIAR DISTRIBUIÇÃO", { startDistribution(route) }, true))
        content.addView(button("VOLTAR AOS ROTEIROS", { render() }))
    }

    private fun addRoute(existing: RoutePlan? = null) {
        fun field(h: String, v: String) = EditText(this).apply { hint = h; setText(v); textSize = 15f; setSingleLine(true) }
        val name = field("Nome do roteiro", existing?.name ?: "")
        val ss = field("Logradouro inicial", existing?.startStreet ?: "")
        val sc = field("CEP inicial", existing?.startCep ?: "")
        val sn = field("Número inicial", existing?.startNumber ?: "")
        val es = field("Logradouro final", existing?.endStreet ?: "")
        val ec = field("CEP final", existing?.endCep ?: "")
        val en = field("Número final", existing?.endNumber ?: "")
        listOf(sc, sn, ec, en).forEach { it.inputType = 2 }
        val form = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(18), dp(4), dp(18), 0); addView(name); addView(label("REFERÊNCIA INICIAL", 12f, blue, true)); addView(ss); addView(sc); addView(sn); addView(label("REFERÊNCIA FINAL", 12f, blue, true)); addView(es); addView(ec); addView(en) }
        AlertDialog.Builder(this).setTitle(if (existing == null) "Novo roteiro" else "Editar roteiro").setView(ScrollView(this).apply { addView(form) }).setNegativeButton("Cancelar", null).setPositiveButton("Salvar") { _, _ ->
            val v = listOf(name, ss, sc, sn, es, ec, en).map { it.text.toString().trim() }
            if (v.any { it.isBlank() }) Toast.makeText(this, "Preencha todos os campos.", Toast.LENGTH_LONG).show() else {
                val item = RoutePlan(existing?.id ?: UUID.randomUUID().toString(), v[0], v[1], v[2], v[3], v[4], v[5], v[6]); routes.removeAll { it.id == item.id }; routes.add(item); selectedRouteId = item.id; saveData(); selectedRoutePage(item)
            }
        }.show()
    }

    private fun startDistribution(route: RoutePlan) {
        if (deliveries.isEmpty() || prefs.getString("loaded_route_id", null) != route.id) {
            AlertDialog.Builder(this).setMessage("Carregue o PDF deste roteiro antes de iniciar a distribuição.")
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
        val serviceIntent = Intent(this, GpsLearningService::class.java).putExtra("route_id", route.id)
        if (android.os.Build.VERSION.SDK_INT >= 26) startForegroundService(serviceIntent) else startService(serviceIntent)
        showDistribution(route, loc)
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
        page = "DISTRIBUICAO"; render(); content.removeAllViews()
        panel("Distribuição • " + route.name, "Aprendizado GPS ativo enquanto o Rota Fácil estiver aberto. As posições são armazenadas localmente neste aparelho.")
        content.addView(label("POSIÇÃO ATUAL", 12f, blue, true))
        content.addView(label(String.format(Locale.US, "%.5f, %.5f", loc.latitude, loc.longitude), 15f, ink, true))
        content.addView(label("REFERÊNCIA FINAL", 12f, blue, true))
        content.addView(label(route.endStreet + ", " + route.endNumber + " • CEP " + route.endCep, 14f, ink))
        val pending = deliveries.filter { !it.completed }
        content.addView(label(pending.size.toString() + " objetos pendentes • " + pending.map { it.address.lowercase(Locale.ROOT) + "|" + it.number }.distinct().size + " endereços identificados", 13f, muted))
        content.addView(label("PRÓXIMAS ENTREGAS DA LISTA", 12f, blue, true))
        pending.forEachIndexed { index, item ->
            val stop = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(10), dp(8), dp(10), dp(8))
                setBackgroundColor(Color.WHITE)
            }
            stop.addView(label((index + 1).toString() + ". " + item.address.ifBlank { "Endereço não identificado" } + ", " + item.number + " • " + item.code, 13f, ink, true))
            if (item.cep.isNotBlank()) stop.addView(label("CEP " + item.cep, 11f, muted))
            stop.addView(button("CONFIRMAR ENTREGA", { confirmDelivery(item, route) }, true))
            content.addView(stop, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(7) })
        }
        content.addView(button("ABRIR ROTA NO GOOGLE MAPS", { openGoogleRoute(route, loc) }, true))
        content.addView(button("ATUALIZAR GPS / RECOMENDAÇÕES", { locateAndOpenMaps(route) }))
        content.addView(button("ENCERRAR DISTRIBUIÇÃO", { stopGpsLearning(); activeRoute = null; selectedRoutePage(route) }))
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
        confirmations.put(JSONObject()
            .put("deliveryId", item.id)
            .put("routeId", route.id)
            .put("routeName", route.name)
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
        val index = deliveries.indexOfFirst { it.id == item.id }
        if (index >= 0) deliveries[index] = deliveries[index].copy(completed = true)
        prefs.edit().putString("delivery_confirmations", confirmations.toString()).apply()
        saveData()
        showDistribution(route, location)
        Toast.makeText(this, "Entrega confirmada. Coordenadas GPS e horário salvos no histórico.", Toast.LENGTH_LONG).show()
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

    private fun stopGpsLearning() { stopService(Intent(this, GpsLearningService::class.java)) }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == 731) {
            val ok = grantResults.any { it == android.content.pm.PackageManager.PERMISSION_GRANTED }
            val route = routes.firstOrNull { it.id == startRouteId }
            if (ok && route != null) locateAndOpenMaps(route) else Toast.makeText(this, "Permissão de localização necessária.", Toast.LENGTH_LONG).show()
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
            val uri = data?.data ?: return
            readPdf(uri)
        }
    }

    private fun readPdf(uri: Uri) {
        Toast.makeText(this, "Lendo PDF…", Toast.LENGTH_SHORT).show()
        Thread {
            val result = runCatching {
                val native = readPdfText(uri)
                val nativeText = native.first
                val pageCount = native.second
                val codePattern = Regex("(?i)\\b[A-Z]{2}\\s*\\d{9}\\s*[A-Z]{2}\\b")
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
                        val nativeCodes = codePattern.findAll(read.nativeText).count()
                        val ocrCodes = codePattern.findAll(read.ocrText).count()
                        val sample = text.take(900).ifBlank { "(nenhum texto foi reconhecido)" }
                        AlertDialog.Builder(this)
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
                    deliveries.clear()
                    deliveries.addAll(found)
                    prefs.edit().putString("loaded_route_id", importRouteId ?: "").apply()
                    saveData()
                    page = "ROTEIROS"
                    render()
                    Toast.makeText(this, found.size.toString() + " objetos reconhecidos; " + extractedCodes.size + " códigos • " + read.source, Toast.LENGTH_LONG).show()
                    val route = routes.firstOrNull { it.id == importRouteId }
                    if (route != null) selectedRoutePage(route)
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
        val lines = raw.replace('\u0000', ' ')
            .lines()
            .map { it.replace(Regex("\\s+"), " ").trim() }
            .filter { it.isNotBlank() }

        val codePattern = Regex("(?i)\\b[A-Z]{2}\\s*\\d{9}\\s*[A-Z]{2}\\b")
        val cepPattern = Regex("\\b\\d{5}[-.]?\\d{3}\\b")
        val markerPattern = Regex("(?i)\\bendereço\\s*:")
        val pendingCodes = linkedSetOf<String>()
        val found = linkedMapOf<String, Delivery>()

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

    private fun addSegment(existing: RouteSegment? = null) {
        val route = EditText(this).apply { hint = "Nome do roteiro (ex.: Centro)"; setText(existing?.route ?: "") }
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
            addView(label("Sentido", 12f, muted)); addView(direction)
            addView(label("Numeração", 12f, muted)); addView(parity)
        }
        AlertDialog.Builder(this)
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
                        route.text.toString().trim(), cep.text.toString().trim(),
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
        prefs.edit().putString("routes", r.toString()).putString("deliveries", d.toString()).putString("segments", s.toString()).apply()
    }

    private fun loadData() {
        runCatching {
            val r = JSONArray(prefs.getString("routes", "[]"))
            for (i in 0 until r.length()) { val o = r.getJSONObject(i); routes.add(RoutePlan(o.getString("id"), o.getString("name"), o.getString("startStreet"), o.getString("startCep"), o.getString("startNumber"), o.getString("endStreet"), o.getString("endCep"), o.getString("endNumber"))) }
            val d = JSONArray(prefs.getString("deliveries", "[]"))
            for (i in 0 until d.length()) {
                val o = d.getJSONObject(i)
                deliveries.add(Delivery(o.getString("id"), o.getString("code"), o.optString("address"), o.optString("number"), o.optString("cep"), o.optBoolean("completed")))
            }
            val s = JSONArray(prefs.getString("segments", "[]"))
            for (i in 0 until s.length()) {
                val o = s.getJSONObject(i)
                segments.add(RouteSegment(o.getString("id"), o.getString("route"), o.optString("cep"), o.getString("street"), o.getInt("first"), o.getInt("last"), o.optString("direction", "Crescente"), o.optString("parity", "Ambos")))
            }
        }
    }
}
