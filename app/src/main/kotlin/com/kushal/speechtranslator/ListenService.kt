package com.kushal.speechtranslator

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.IBinder
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.speech.tts.Voice
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.common.model.DownloadConditions
import com.google.mlkit.nl.translate.TranslateLanguage
import com.google.mlkit.nl.translate.Translation
import com.google.mlkit.nl.translate.Translator
import com.google.mlkit.nl.translate.TranslatorOptions
import com.k2fsa.sherpa.onnx.FeatureConfig
import com.k2fsa.sherpa.onnx.OfflineModelConfig
import com.k2fsa.sherpa.onnx.OfflineRecognizer
import com.k2fsa.sherpa.onnx.OfflineRecognizerConfig
import com.k2fsa.sherpa.onnx.OfflineWhisperModelConfig
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * Foreground microphone service.
 * Pipeline: microphone -> speech segments -> Whisper (language detection + text)
 * -> skip English -> ML Kit translation to English -> text and/or male or female voice.
 * No API key is used anywhere.
 */
class ListenService : Service() {

    private val sr = 16000

    @Volatile private var active = false
    private var audioThread: Thread? = null
    private var workThread: Thread? = null
    private var recognizer: OfflineRecognizer? = null
    private val queue = LinkedBlockingQueue<FloatArray>(4)
    private val translators = HashMap<String, Translator>()

    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private var maleVoice: Voice? = null
    private var femaleVoice: Voice? = null
    private var anyVoice: Voice? = null
    private val pending = AtomicInteger(0)
    @Volatile private var lastSpeak = 0L

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (active) return START_NOT_STICKY
        startInForeground()
        active = true
        Bus.changeRunning(true)
        Bus.post("Starting. Loading the speech model, please wait.")
        initVoiceEngine()
        workThread = Thread { runWorker() }.also { it.start() }
        return START_NOT_STICKY
    }

    private fun startInForeground() {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel("listen", "Listening", NotificationManager.IMPORTANCE_LOW)
        )
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE
        )
        val n = Notification.Builder(this, "listen")
            .setContentTitle("Speech Translator")
            .setContentText("Listening and translating to English")
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentIntent(open)
            .setOngoing(true)
            .build()
        startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
    }

    private fun initVoiceEngine() {
        tts = TextToSpeech(this) { status ->
            if (status == TextToSpeech.SUCCESS) {
                ttsReady = true
                pickVoices()
            } else {
                Bus.post("Voice engine could not start. Text output still works.")
            }
        }
    }

    private fun pickVoices() {
        val t = tts ?: return
        val all: List<Voice> = try {
            t.voices?.toList() ?: emptyList()
        } catch (e: Throwable) {
            emptyList()
        }
        val en = all.filter { it.name.lowercase().startsWith("en") && !it.isNetworkConnectionRequired }
        anyVoice = en.firstOrNull()
        femaleVoice = en.firstOrNull { it.name.lowercase().contains("female") }
        maleVoice = en.firstOrNull {
            val n = it.name.lowercase()
            n.contains("male") && !n.contains("female")
        }
        t.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) {}
            override fun onDone(utteranceId: String?) {
                if (pending.decrementAndGet() < 0) pending.set(0)
            }

            @Deprecated("Deprecated in Java")
            override fun onError(utteranceId: String?) {
                if (pending.decrementAndGet() < 0) pending.set(0)
            }
        })
    }

    private fun speakingNow(): Boolean =
        pending.get() > 0 && System.currentTimeMillis() - lastSpeak < 20000

    private fun speak(text: String, g: Gender) {
        val t = tts ?: return
        if (!ttsReady) return
        val matched = (g == Gender.MALE && maleVoice != null) || (g == Gender.FEMALE && femaleVoice != null)
        val chosen: Voice? = when (g) {
            Gender.MALE -> maleVoice
            Gender.FEMALE -> femaleVoice
            else -> null
        } ?: anyVoice
        if (chosen != null) t.setVoice(chosen)
        val pitch = if (matched) {
            1.0f
        } else {
            when (g) {
                Gender.MALE -> 0.75f
                Gender.FEMALE -> 1.2f
                else -> 1.0f
            }
        }
        t.setPitch(pitch)
        pending.incrementAndGet()
        lastSpeak = System.currentTimeMillis()
        t.speak(text, TextToSpeech.QUEUE_ADD, null, "u" + System.nanoTime())
    }

    private fun runWorker() {
        try {
            val whisper = OfflineWhisperModelConfig(
                encoder = "whisper/encoder.int8.onnx",
                decoder = "whisper/decoder.int8.onnx",
                language = "",
                task = "transcribe"
            )
            val model = OfflineModelConfig(
                whisper = whisper,
                tokens = "whisper/tokens.txt",
                numThreads = 4,
                debug = false,
                modelType = "whisper"
            )
            val cfg = OfflineRecognizerConfig(
                featConfig = FeatureConfig(sampleRate = sr, featureDim = 80),
                modelConfig = model,
                decodingMethod = "greedy_search"
            )
            recognizer = OfflineRecognizer(assets, cfg)
        } catch (e: Throwable) {
            Bus.post("Speech model failed to load: ${e.message}")
            stopSelf()
            return
        }
        Bus.post("Model ready. Listening now. Non-English speech will be translated to English.")
        audioThread = Thread { runAudio() }.also { it.start() }

        while (active) {
            val seg = queue.poll(500, TimeUnit.MILLISECONDS) ?: continue
            try {
                handle(seg)
            } catch (e: Throwable) {
                Bus.post("Error while processing speech: ${e.message}")
            }
        }
    }

    private fun runAudio() {
        val minBuf = AudioRecord.getMinBufferSize(
            sr, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT
        )
        val rec = AudioRecord(
            MediaRecorder.AudioSource.MIC, sr,
            AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT,
            maxOf(minBuf, sr * 2)
        )
        if (rec.state != AudioRecord.STATE_INITIALIZED) {
            Bus.post("Microphone could not start.")
            stopSelf()
            return
        }
        rec.startRecording()

        val chunkLen = sr / 10
        val chunk = ShortArray(chunkLen)
        val pre = ArrayDeque<ShortArray>()
        val seg = ArrayList<ShortArray>()
        var inSpeech = false
        var quiet = 0
        var total = 0
        var noise = 0.005f

        while (active) {
            val n = rec.read(chunk, 0, chunk.size)
            if (n < 0) break
            if (n == 0) continue

            if (speakingNow()) {
                seg.clear()
                pre.clear()
                inSpeech = false
                quiet = 0
                total = 0
                continue
            }

            val c = chunk.copyOf(n)
            var sum = 0.0
            for (s in c) {
                val f = s / 32768.0
                sum += f * f
            }
            val rms = Math.sqrt(sum / n).toFloat()
            val threshold = maxOf(0.015f, noise * 3f)

            if (rms > threshold) {
                if (!inSpeech) {
                    inSpeech = true
                    seg.addAll(pre)
                    total = pre.sumOf { it.size }
                    pre.clear()
                }
                seg.add(c)
                total += n
                quiet = 0
            } else if (!inSpeech) {
                noise = noise * 0.95f + rms * 0.05f
                pre.addLast(c)
                if (pre.size > 3) pre.removeFirst()
            } else {
                seg.add(c)
                total += n
                quiet++
            }

            if (inSpeech && (quiet >= 8 || total >= sr * 15)) {
                val speechLen = total - quiet * chunkLen
                if (speechLen >= sr * 8 / 10) {
                    val out = FloatArray(total)
                    var p = 0
                    for (a in seg) {
                        for (s in a) {
                            out[p++] = s / 32768f
                        }
                    }
                    if (!queue.offer(out)) {
                        queue.poll()
                        queue.offer(out)
                    }
                }
                seg.clear()
                inSpeech = false
                quiet = 0
                total = 0
            }
        }
        try {
            rec.stop()
        } catch (e: Throwable) {
        }
        rec.release()
    }

    private fun handle(seg: FloatArray) {
        val rec = recognizer ?: return
        val stream = rec.createStream()
        stream.acceptWaveform(seg, sr)
        rec.decode(stream)
        val result = rec.getResult(stream)
        stream.release()

        val text = result.text.trim()
        val lang = result.lang.replace("<|", "").replace("|>", "").trim().lowercase()
        if (text.isEmpty() || lang == "en") return

        val gender = PitchGender.detect(seg, sr)
        val tag = TranslateLanguage.fromLanguageTag(lang)
        if (tag == null) {
            Bus.post("[$lang] $text\n   (no translation model exists for this language)")
            return
        }
        val english = translate(tag, text) ?: return

        val prefs = getSharedPreferences("prefs", MODE_PRIVATE)
        if (prefs.getBoolean("text", true)) {
            Bus.post("[${lang.uppercase()} speaker: ${gender.label}] $english\n   original: $text")
        }
        if (prefs.getBoolean("voice", true)) {
            speak(english, gender)
        }
    }

    private fun translate(tag: String, text: String): String? {
        return try {
            if (!translators.containsKey(tag)) {
                Bus.post("Preparing the $tag to English model (one time download, needs internet).")
            }
            val t = translators.getOrPut(tag) {
                Translation.getClient(
                    TranslatorOptions.Builder()
                        .setSourceLanguage(tag)
                        .setTargetLanguage(TranslateLanguage.ENGLISH)
                        .build()
                )
            }
            Tasks.await(t.downloadModelIfNeeded(DownloadConditions.Builder().build()), 5, TimeUnit.MINUTES)
            Tasks.await(t.translate(text), 30, TimeUnit.SECONDS)
        } catch (e: Throwable) {
            Bus.post("Translation failed for $tag: ${e.message}")
            null
        }
    }

    override fun onDestroy() {
        active = false
        val rec = recognizer
        val a = audioThread
        val w = workThread
        val engine = tts
        val tr = translators.values.toList()
        Thread {
            try { a?.join(3000) } catch (e: Throwable) {}
            try { w?.join(10000) } catch (e: Throwable) {}
            if (w == null || !w.isAlive) {
                try { rec?.release() } catch (e: Throwable) {}
            }
            for (t in tr) {
                try { t.close() } catch (e: Throwable) {}
            }
            try {
                engine?.stop()
                engine?.shutdown()
            } catch (e: Throwable) {}
        }.start()
        Bus.changeRunning(false)
        Bus.post("Stopped.")
        super.onDestroy()
    }
}
