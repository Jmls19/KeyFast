package br.com.rotafacil

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import org.json.JSONArray
import org.json.JSONObject
import java.text.Normalizer
import java.util.Locale

/**
 * Escuta "Ei, Rute" durante uma distribuição ativa.
 *
 * Usa o serviço de reconhecimento de fala disponibilizado pelo Android com preferência
 * por reconhecimento offline. A disponibilidade offline depende do pacote de voz do
 * aparelho; o serviço reinicia a escuta quando o reconhecedor encerra uma sessão.
 */
class VoiceWakeService : Service() {
    private val handler = Handler(Looper.getMainLooper())
    private var recognizer: SpeechRecognizer? = null
    private var tts: TextToSpeech? = null
    private var routeId: String = ""
    private var waitingForCommand = false
    private var destroyed = false

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
        val notification = Notification.Builder(this, CHANNEL_ID)
            .setContentTitle("Rota Fácil • voz ativa")
            .setContentText("Diga “Ei, Rute” para falar com o assistente.")
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setOngoing(true)
            .build()
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(NOTIFICATION_ID, notification, android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
        tts = TextToSpeech(this) { status ->
            if (status == TextToSpeech.SUCCESS) {
                tts?.language = Locale("pt", "BR")
                // Perfil padrão da Rute: fala natural em português brasileiro, ritmo normal.
                tts?.setSpeechRate(1.0f)
                tts?.setPitch(1.0f)
                tts?.setOnUtteranceProgressListener(object : android.speech.tts.UtteranceProgressListener() {
                    override fun onStart(utteranceId: String?) {}
                    override fun onDone(utteranceId: String?) { scheduleListening(300) }
                    @Deprecated("Deprecated in Java")
                    override fun onError(utteranceId: String?) { scheduleListening(500) }
                })
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        routeId = intent?.getStringExtra("route_id").orEmpty()
        val settings = getSharedPreferences("rota_facil_data", MODE_PRIVATE)
        if (!settings.getBoolean("rute_enabled", false) || routeId.isBlank()) {
            stopSelf()
            return START_NOT_STICKY
        }
        destroyed = false
        scheduleListening(250)
        return START_STICKY
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= 26) {
            val manager = getSystemService(NotificationManager::class.java)
            manager.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "Assistente de voz", NotificationManager.IMPORTANCE_LOW)
            )
        }
    }

    private fun normalize(value: String): String =
        Normalizer.normalize(value.lowercase(Locale.ROOT), Normalizer.Form.NFD)
            .replace(Regex("\\p{Mn}+"), "")
            .replace(Regex("[^a-z0-9 ]"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()

    private fun scheduleListening(delay: Long = 500) {
        if (destroyed) return
        handler.removeCallbacksAndMessages(null)
        handler.postDelayed({ startListening() }, delay)
    }

    private fun startListening() {
        if (destroyed) return
        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            handler.postDelayed({ startListening() }, 5000)
            return
        }
        runCatching {
            recognizer?.cancel()
            recognizer?.destroy()
            recognizer = SpeechRecognizer.createSpeechRecognizer(this).apply {
                setRecognitionListener(object : RecognitionListener {
                    override fun onReadyForSpeech(params: android.os.Bundle?) {}
                    override fun onBeginningOfSpeech() {}
                    override fun onRmsChanged(rmsdB: Float) {}
                    override fun onBufferReceived(buffer: ByteArray?) {}
                    override fun onEndOfSpeech() {}
                    override fun onEvent(eventType: Int, params: android.os.Bundle?) {}
                    override fun onPartialResults(partialResults: android.os.Bundle?) {}
                    override fun onResults(results: android.os.Bundle?) {
                        val spoken = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                            ?.firstOrNull().orEmpty()
                        processSpeech(spoken)
                    }
                    override fun onError(error: Int) {
                        scheduleListening(if (error == SpeechRecognizer.ERROR_RECOGNIZER_BUSY) 1200 else 650)
                    }
                })
            }
            val request = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, "pt-BR")
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, "pt-BR")
                putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
                putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 3)
                putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 1200L)
                putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 700L)
            }
            recognizer?.startListening(request)
        }.onFailure {
            scheduleListening(1800)
        }
    }

    private fun processSpeech(raw: String) {
        val phrase = normalize(raw)
        if (phrase.isBlank()) {
            scheduleListening(400)
            return
        }
        if (!waitingForCommand) {
            if (phrase.contains("ei rute") || phrase.contains("ei route")) {
                waitingForCommand = true
                tts?.speak("Estou ouvindo.", TextToSpeech.QUEUE_FLUSH, null, "wake-prompt")
            } else {
                scheduleListening(350)
            }
            return
        }
        waitingForCommand = false
        executeCommand(raw)
        scheduleListening(500)
    }

    private fun executeCommand(raw: String) {
        val command = normalize(raw)
        val prefs = getSharedPreferences("rota_facil_data", MODE_PRIVATE)
        val data = runCatching {
            JSONArray(prefs.getString("deliveries_route_$routeId", prefs.getString("deliveries", "[]")))
        }.getOrDefault(JSONArray())
        val cache = runCatching { JSONObject(prefs.getString("route_plan_cache_$routeId", "{}") ?: "{}") }.getOrDefault(JSONObject())
        val order = cache.optJSONObject("order") ?: JSONObject()
        val pending = (0 until data.length()).mapNotNull { index ->
            val item = data.optJSONObject(index) ?: return@mapNotNull null
            if (item.optBoolean("completed")) return@mapNotNull null
            val id = item.optString("id")
            Triple(order.optInt(id, Int.MAX_VALUE), item.optString("address"), item.optString("number"))
        }.sortedBy { it.first }
        val response = when {
            command.contains("quantas faltam") || command.contains("entregas restantes") ->
                "Faltam ${pending.size} entregas."
            command.contains("proxima entrega") || command == "proxima" || command.contains("repetir endereco") ->
                pending.firstOrNull()?.let { "Próxima entrega: ${it.second}, número ${it.third.ifBlank { "não informado" }}." }
                    ?: "Não há entregas pendentes."
            command.contains("listar proximas") ->
                if (pending.isEmpty()) "Não há entregas pendentes." else "Próximas entregas: " +
                    pending.take(3).joinToString(". ") { "${it.second}, número ${it.third}" }
            command.contains("navegar") -> {
                sendBroadcast(Intent(ACTION_COMMAND).setPackage(packageName).putExtra("command", raw).putExtra("route_id", routeId))
                "Solicitando navegação para a próxima entrega."
            }
            command.contains("confirmar entrega") ->
                "Para evitar uma baixa incorreta, confirme a entrega pelo controle de confirmação na tela."
            else -> "Não reconheci. Diga próxima entrega, quantas faltam, listar próximas ou navegar."
        }
        tts?.speak(response, TextToSpeech.QUEUE_FLUSH, null, "rota-command-response")
    }

    override fun onDestroy() {
        destroyed = true
        handler.removeCallbacksAndMessages(null)
        runCatching { recognizer?.cancel() }
        runCatching { recognizer?.destroy() }
        recognizer = null
        runCatching { tts?.stop() }
        runCatching { tts?.shutdown() }
        tts = null
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        const val ACTION_COMMAND = "br.com.rotafacil.VOICE_COMMAND"
        private const val CHANNEL_ID = "rota_voice_channel"
        private const val NOTIFICATION_ID = 7361
    }
}
