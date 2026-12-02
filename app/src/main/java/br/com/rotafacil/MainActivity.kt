package br.com.rotafacil

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.*
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.text.PDFTextStripper
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale
import java.util.UUID
import java.util.regex.Pattern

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
        root.addView(nav)
        val scroll = ScrollView(this)
        content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(8), 0, dp(18))
        }
        scroll.addView(content)
        root.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        setContentView(root)
        when (page) {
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
        panel("Visão geral", "Seu dia de entregas em um só lugar.")
        val stats = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        stats.addView(statCard("OBJETOS", deliveries.size.toString()), LinearLayout.LayoutParams(0, dp(88), 1f))
        stats.addView(statCard("PARADAS", deliveries.map { it.address.lowercase(Locale.ROOT) }.distinct().size.toString()), LinearLayout.LayoutParams(0, dp(88), 1f).apply { marginStart = dp(8) })
        stats.addView(statCard("ROTEIROS", segments.map { it.route }.distinct().size.toString()), LinearLayout.LayoutParams(0, dp(88), 1f).apply { marginStart = dp(8) })
        content.addView(stats, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(14) })
        content.addView(button("＋  IMPORTAR LISTA EM PDF", { page = "IMPORTAR"; render() }, true))
        content.addView(button("＋  CADASTRAR TRECHO DE ROTEIRO", { page = "ROTEIROS"; render(); addSegment() }))
        panel("Lista do dia", if (deliveries.isEmpty()) "Nenhum arquivo importado ainda." else deliveries.size.toString() + " objetos carregados.")
        deliveries.take(12).forEach { deliveryRow(it) }
        if (deliveries.size > 12) content.addView(label("E mais " + (deliveries.size - 12) + " objetos…", 12f, muted))
    }

    private fun statCard(title: String, value: String) = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER
        setBackgroundColor(Color.WHITE)
        addView(label(value, 23f, blue, true))
        addView(label(title, 9f, muted, true))
    }

    private fun importPage() {
        panel("Importar entregas", "Selecione o PDF da lista diária. O arquivo original não será alterado.")
        content.addView(button("ESCOLHER ARQUIVO PDF", { choosePdf() }, true))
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
        panel("Roteiros permanentes", "Cadastre os trechos uma única vez. A lista diária será organizada usando essas regras.")
        content.addView(button("＋  NOVO TRECHO", { addSegment() }, true))
        if (segments.isEmpty()) {
            content.addView(label("Nenhum trecho cadastrado. Adicione ruas e faixas de numeração para começar.", 13f, muted))
        }
        segments.forEach { segment ->
            val card = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(12), dp(10), dp(12), dp(10))
                setBackgroundColor(Color.WHITE)
            }
            card.addView(label(segment.route + "  •  " + segment.street, 15f, navy, true))
            card.addView(label("CEP " + segment.cep + "  |  " + segment.first + "–" + segment.last + "  |  " + segment.direction + "  |  " + segment.parity, 12f, muted))
            val actions = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            actions.addView(button("EDITAR", { addSegment(segment) }))
            actions.addView(button("EXCLUIR", {
                AlertDialog.Builder(this).setMessage("Excluir este trecho do roteiro?")
                    .setNegativeButton("Cancelar", null)
                    .setPositiveButton("Excluir") { _, _ -> segments.removeAll { it.id == segment.id }; saveData(); render() }.show()
            }))
            card.addView(actions)
            content.addView(card, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(10) })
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

    private fun choosePdf() {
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
                contentResolver.openInputStream(uri).use { input ->
                    requireNotNull(input) { "Não foi possível abrir o arquivo." }
                    PDDocument.load(input).use { PDFTextStripper().getText(it) }
                }
            }
            runOnUiThread {
                result.onSuccess { text ->
                    val found = parseDeliveries(text)
                    deliveries.clear()
                    deliveries.addAll(found)
                    saveData()
                    page = "IMPORTAR"
                    render()
                    Toast.makeText(this, found.size.toString() + " objetos reconhecidos.", Toast.LENGTH_LONG).show()
                }.onFailure {
                    Toast.makeText(this, "Falha ao ler PDF: " + (it.message ?: "arquivo inválido"), Toast.LENGTH_LONG).show()
                }
            }
        }.start()
    }

    private fun parseDeliveries(raw: String): List<Delivery> {
        val lines = raw.replace('\u0000', ' ').lines().map { it.replace(Regex("\\s+"), " ").trim() }.filter { it.isNotBlank() }
        val codePattern = Pattern.compile("\\b[A-Z]{2}\\d{9}[A-Z]{2}\\b", Pattern.CASE_INSENSITIVE)
        val cepPattern = Regex("\\b\\d{5}[-.]?\\d{3}\\b")
        val numberPattern = Regex("(?:,|\\s)\\s*(\\d{1,5}[A-Za-z]?)\\b")
        val streetPattern = Regex("(?i)\\b(?:rua|r\\.|avenida|av\\.?|travessa|tv\\.?|alameda|estrada|rodovia|praça|praca|largo|beco)\\b")
        val found = linkedMapOf<String, Delivery>()
        lines.forEachIndexed { index, line ->
            val matcher = codePattern.matcher(line)
            while (matcher.find()) {
                val code = matcher.group().uppercase(Locale.ROOT)
                val context = ((index - 2).coerceAtLeast(0)..(index + 2).coerceAtMost(lines.lastIndex))
                    .map { lines[it] }.distinct().joinToString(" ")
                val cleaned = context.replace(codePattern.toRegex(), " ").replace(Regex("\\s+"), " ").trim()
                val streetStart = streetPattern.find(cleaned)
                var address = if (streetStart != null) cleaned.substring(streetStart.range.first).trim() else ""
                val cep = cepPattern.find(cleaned)?.value ?: ""
                if (cep.isNotBlank()) address = address.replace(cep, "").trim()
                val number = numberPattern.find(address)?.groupValues?.getOrNull(1) ?: ""
                if (number.isNotBlank()) address = address.replace(numberPattern, " ").replace(Regex("\\s+"), " ").trim().trim(',', '-', ' ')
                found[code] = Delivery(UUID.randomUUID().toString(), code, address, number, cep)
            }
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
        val d = JSONArray()
        deliveries.forEach { d.put(JSONObject().put("id", it.id).put("code", it.code).put("address", it.address).put("number", it.number).put("cep", it.cep).put("completed", it.completed)) }
        val s = JSONArray()
        segments.forEach { s.put(JSONObject().put("id", it.id).put("route", it.route).put("cep", it.cep).put("street", it.street).put("first", it.first).put("last", it.last).put("direction", it.direction).put("parity", it.parity)) }
        prefs.edit().putString("deliveries", d.toString()).putString("segments", s.toString()).apply()
    }

    private fun loadData() {
        runCatching {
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
