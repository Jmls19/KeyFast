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
    private val gpsHealthHandler = Handler(Looper.getMainLooper())
    private var recognizer: SpeechRecognizer? = null
    private var tts: TextToSpeech? = null
    private var routeId: String = ""
    private var waitingForCommand = false
    private var destroyed = false
    private var pendingSpeechCount = 0
    private var speechInProgress = false
    private var listeningNow = false
    private data class QueuedSpeech(val text: String, val priority: Int, val createdAt: Long, val expiresAt: Long)
    private val speechQueue = java.util.PriorityQueue<QueuedSpeech>(
        compareBy<QueuedSpeech> { it.priority }.thenBy { it.createdAt }
    )
    private val gpsHealthCheck = object : Runnable {
        override fun run() {
            if (destroyed || routeId.isBlank()) return
            val settings = getSharedPreferences("rota_facil_data", MODE_PRIVATE)
            val samples = JSONArray(settings.getString("gps_observations", "[]"))
            var latest: JSONObject? = null
            for (index in samples.length() - 1 downTo 0) {
                val sample = samples.optJSONObject(index) ?: continue
                if (sample.optString("routeId") == routeId) {
                    latest = sample
                    break
                }
            }
            val age = latest?.let { System.currentTimeMillis() - it.optLong("time") } ?: Long.MAX_VALUE
            val accuracy = latest?.optDouble("accuracy", Double.POSITIVE_INFINITY) ?: Double.POSITIVE_INFINITY
            val reliable = age in 0..45000L && accuracy.isFinite() && accuracy <= 50.0
            val lostKey = "rute_gps_lost_announced_" + routeId
            val alreadyAnnounced = settings.getBoolean(lostKey, false)
            if (!reliable && !alreadyAnnounced) {
                settings.edit().putBoolean(lostKey, true).apply()
                speak("Estou sem sinal de GPS confiável. Vou manter sua rota, mas não consigo informar distâncias ou aproximações neste momento.", priority = 0, ttlMs = 90000L)
            } else if (reliable && alreadyAnnounced) {
                settings.edit().remove(lostKey).apply()
                speak("GPS recuperado! Sua localização foi atualizada. Podemos continuar.", priority = 0, ttlMs = 90000L)
            }
            gpsHealthHandler.postDelayed(this, 15000L)
        }
    }

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
        val responseFilter = android.content.IntentFilter(ACTION_RESPONSE)
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(responseReceiver, responseFilter, android.content.Context.RECEIVER_NOT_EXPORTED)
        else {
            @Suppress("DEPRECATION")
            registerReceiver(responseReceiver, responseFilter)
        }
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
                val engine = tts ?: return@TextToSpeech
                val brazilianVoices = engine.voices.orEmpty()
                    .filter { it.locale.language == "pt" && it.locale.country.equals("BR", true) }
                val preferredVoice = brazilianVoices
                    .filter { !it.isNetworkConnectionRequired }
                    .sortedWith(compareByDescending<android.speech.tts.Voice> { it.quality }
                        .thenBy { if (it.name.contains("female", true) || it.name.contains("femin", true)) 0 else 1 })
                    .firstOrNull()
                    ?: brazilianVoices.maxByOrNull { it.quality }
                if (preferredVoice != null) engine.voice = preferredVoice
                else engine.language = Locale("pt", "BR")
                engine.setSpeechRate(0.94f)
                engine.setPitch(1.06f)
                tts?.setOnUtteranceProgressListener(object : android.speech.tts.UtteranceProgressListener() {
                    override fun onStart(utteranceId: String?) {}
                    override fun onDone(utteranceId: String?) {
                        if (utteranceId?.startsWith("rute-response-") == true) {
                            pendingSpeechCount = (pendingSpeechCount - 1).coerceAtLeast(0)
                            speechInProgress = false
                            playNextSpeech()
                        } else if (!speechInProgress && speechQueue.isNotEmpty()) {
                            playNextSpeech()
                        } else if (!speechInProgress) {
                            scheduleListening(300)
                        }
                    }
                    @Deprecated("Deprecated in Java")
                    override fun onError(utteranceId: String?) {
                        if (utteranceId?.startsWith("rute-response-") == true) {
                            pendingSpeechCount = (pendingSpeechCount - 1).coerceAtLeast(0)
                            speechInProgress = false
                            playNextSpeech()
                        } else if (!speechInProgress && speechQueue.isNotEmpty()) {
                            playNextSpeech()
                        } else if (!speechInProgress) {
                            scheduleListening(500)
                        }
                    }
                })
                if (speechQueue.isNotEmpty()) playNextSpeech()
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val settings = getSharedPreferences("rota_facil_data", MODE_PRIVATE)
        routeId = intent?.getStringExtra("route_id")?.takeIf { it.isNotBlank() }
            ?: settings.getString("voice_route_id", "").orEmpty()
        if (!settings.getBoolean("rute_enabled", false) || routeId.isBlank()) {
            stopSelf()
            return START_NOT_STICKY
        }
        destroyed = false
        scheduleListening(250)
        gpsHealthHandler.removeCallbacks(gpsHealthCheck)
        gpsHealthHandler.postDelayed(gpsHealthCheck, 15000L)
        return START_STICKY
    }

    private val responseReceiver = object : android.content.BroadcastReceiver() {
        override fun onReceive(context: android.content.Context?, intent: Intent?) {
            val response = intent?.getStringExtra("response").orEmpty()
            val priority = intent?.getIntExtra("priority", 2) ?: 2
            val ttl = intent?.getLongExtra("ttl_ms", 45000L) ?: 45000L
            if (response.isNotBlank()) speak(response, priority, ttl)
        }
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

    private fun scheduleListening(delay: Long = 1000) {
        if (destroyed || speechInProgress) return
        handler.removeCallbacksAndMessages(null)
        handler.postDelayed({ startListening() }, delay)
    }

    private fun stopRecognitionSession() {
        listeningNow = false
        runCatching { recognizer?.cancel() }
    }

    private fun startListening() {
        if (destroyed || speechInProgress || listeningNow) return
        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            handler.postDelayed({ startListening() }, 5000)
            return
        }
        runCatching {
            recognizer?.destroy()
            listeningNow = false
            recognizer = SpeechRecognizer.createSpeechRecognizer(this).apply {
                setRecognitionListener(object : RecognitionListener {
                    override fun onReadyForSpeech(params: android.os.Bundle?) { listeningNow = true }
                    override fun onBeginningOfSpeech() {}
                    override fun onRmsChanged(rmsdB: Float) {}
                    override fun onBufferReceived(buffer: ByteArray?) {}
                    override fun onEndOfSpeech() {}
                    override fun onEvent(eventType: Int, params: android.os.Bundle?) {}
                    override fun onPartialResults(partialResults: android.os.Bundle?) {}
                    override fun onResults(results: android.os.Bundle?) {
                        listeningNow = false
                        val spoken = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                            ?.firstOrNull().orEmpty()
                        processSpeech(spoken)
                    }
                    override fun onError(error: Int) {
                        listeningNow = false
                        val delay = when (error) {
                            SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> 1800L
                            SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> 1400L
                            else -> 1800L
                        }
                        scheduleListening(delay)
                    }
                })
            }
            val request = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, "pt-BR")
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, "pt-BR")
                putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
                putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, false)
                putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 5)
                putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 1800L)
                putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 1100L)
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
            val wakeWords = listOf("ei rute", "ei route", "hey rute")
            val wakeIndex = wakeWords.map { phrase.indexOf(it) }.filter { it >= 0 }.minOrNull() ?: -1
            if (wakeIndex >= 0) {
                val wakePhrase = wakeWords.firstOrNull { phrase.indexOf(it) == wakeIndex }.orEmpty()
                val commandTail = phrase.substring(wakeIndex + wakePhrase.length).trim()
                if (commandTail.isNotBlank()) {
                    executeCommand(commandTail)
                } else {
                    waitingForCommand = true
                    speak("Oi! Pode falar, estou ouvindo.", priority = 1, ttlMs = 10000L)
                }
            } else {
                scheduleListening(1000)
            }
            return
        }
        waitingForCommand = false
        executeCommand(raw)
    }

    private fun executeCommand(raw: String) {
        sendBroadcast(Intent(ACTION_COMMAND).setPackage(packageName)
            .putExtra("command", raw).putExtra("route_id", routeId))
    }

    private fun speak(message: String, priority: Int = 2, ttlMs: Long = 45000L) {
        if (message.isBlank()) return
        handler.removeCallbacksAndMessages(null)
        stopRecognitionSession()
        val now = System.currentTimeMillis()
        speechQueue.add(QueuedSpeech(message, priority.coerceIn(0, 3), now, now + ttlMs.coerceAtLeast(1000L)))
        playNextSpeech()
    }

    private fun playNextSpeech() {
        if (destroyed || speechInProgress) return
        val engine = tts ?: return
        while (speechQueue.isNotEmpty() && speechQueue.peek().expiresAt < System.currentTimeMillis()) {
            speechQueue.poll()
        }
        val next = speechQueue.poll()
        if (next == null) {
            scheduleListening(1000)
            return
        }
        speechInProgress = true
        pendingSpeechCount += 1
        val utteranceId = "rute-response-" + System.currentTimeMillis()
        val result = engine.speak(next.text, TextToSpeech.QUEUE_ADD, null, utteranceId)
        if (result == TextToSpeech.ERROR) {
            pendingSpeechCount = (pendingSpeechCount - 1).coerceAtLeast(0)
            speechInProgress = false
            playNextSpeech()
        }
    }

    override fun onDestroy() {
        destroyed = true
        speechQueue.clear()
        runCatching { unregisterReceiver(responseReceiver) }
        handler.removeCallbacksAndMessages(null)
        gpsHealthHandler.removeCallbacksAndMessages(null)
        listeningNow = false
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
        const val ACTION_RESPONSE = "br.com.rotafacil.VOICE_RESPONSE"
        private const val CHANNEL_ID = "rota_voice_channel"
        private const val NOTIFICATION_ID = 7361
    }
}
