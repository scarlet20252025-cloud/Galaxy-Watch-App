package com.scarlet.watchagent.ttsengine

import android.media.AudioFormat
import android.speech.tts.SynthesisCallback
import android.speech.tts.SynthesisRequest
import android.speech.tts.TextToSpeech
import android.speech.tts.TextToSpeechService
import android.speech.tts.Voice
import android.util.Log
import com.k2fsa.sherpa.onnx.OfflineTts
import com.k2fsa.sherpa.onnx.OfflineTtsConfig
import com.k2fsa.sherpa.onnx.OfflineTtsModelConfig
import com.k2fsa.sherpa.onnx.OfflineTtsVitsModelConfig
import java.util.Locale

/**
 * WatchAgent's own Android TextToSpeech engine (separate APK so Galaxy Watch's
 * TTS manager can select it as the default engine; a same-package service was
 * ignored by the Samsung TTS manager).
 *
 * Voice: xiao_ya VITS from shared repo assets via sherpa-onnx OfflineTts.
 * Switch:
 *   adb shell settings put secure tts_default_synth com.scarlet.watchagent.ttsengine
 */
class WatchAgentTtsService : TextToSpeechService() {
    private val initLock = Any()
    private val synthLock = Any()
    @Volatile private var engine: OfflineTts? = null
    @Volatile private var failed = false
    @Volatile private var ackCache: FloatArray? = null
    @Volatile private var ackRate = 22050

    override fun onCreate() {
        super.onCreate()
        // Pre-load the 63 MB xiao_ya VITS model and run a tiny warm-up synthesis
        // as soon as the engine is bound (~6s on SM-L310), so the first spoken
        // reply is not delayed by model init / first-run graph warmup.
        Thread({
            val tts = ensureEngine()
            if (tts != null) {
                try {
                    tts.generate("你好", 0, 1.0f)
                    val ack = tts.generate(ACK_TEXT, 0, 1.0f / VOICE_PITCH)
                    if (ack.samples.isNotEmpty()) {
                        val samples = pitchUp(ack.samples, VOICE_PITCH)
                        ackRate = if (ack.sampleRate > 0) ack.sampleRate else tts.sampleRate()
                        ackCache = samples
                        Log.i(TAG, "prewarm + warmup done; ack cached samples=${samples.size} sr=$ackRate")
                    } else {
                        Log.i(TAG, "prewarm + warmup done (ack cache empty)")
                    }
                } catch (t: Throwable) {
                    Log.w(TAG, "warmup failed: ${t.message}")
                }
            }
        }, "tts-prewarm").start()
    }

    private fun ensureEngine(): OfflineTts? {
        engine?.let { return it }
        if (failed) return null
        synchronized(initLock) {
            engine?.let { return it }
            if (failed) return null
            return try {
                val dir = "xiao_ya"
                val config = OfflineTtsConfig(
                    model = OfflineTtsModelConfig(
                        vits = OfflineTtsVitsModelConfig(
                            model = "$dir/zh_CN-xiao_ya-medium.onnx",
                            lexicon = "$dir/lexicon.txt",
                            tokens = "$dir/tokens.txt",
                        ),
                        numThreads = 4,
                        debug = false,
                        provider = "cpu",
                    ),
                    maxNumSentences = 1,
                    silenceScale = 0.2f,
                )
                val tts = OfflineTts(assets, config)
                engine = tts
                Log.i(TAG, "engine ready: sampleRate=${tts.sampleRate()} speakers=${tts.numSpeakers()} voices=${onGetVoices().size}")
                tts
            } catch (t: Throwable) {
                failed = true
                Log.e(TAG, "engine init failed", t)
                null
            }
        }
    }

    override fun onGetLanguage(): Array<String> = arrayOf("zho", "CHN", "")

    override fun onIsValidVoiceName(voiceName: String): Int {
        return if (voiceName == VOICE_NAME) TextToSpeech.SUCCESS else TextToSpeech.ERROR
    }

    private fun languageSupport(lang: String): Int {
        val l = lang.lowercase(Locale.ROOT)
        return if (l == "zho" || l == "chi" || l == "zh" || l == "cmn") {
            TextToSpeech.LANG_AVAILABLE
        } else {
            TextToSpeech.LANG_NOT_SUPPORTED
        }
    }

    override fun onIsLanguageAvailable(lang: String, country: String, variant: String): Int {
        return languageSupport(lang)
    }

    override fun onLoadLanguage(lang: String, country: String, variant: String): Int {
        return languageSupport(lang)
    }

    override fun onGetDefaultVoiceNameFor(lang: String, country: String, variant: String): String? {
        return if (onIsLanguageAvailable(lang, country, variant) == TextToSpeech.LANG_AVAILABLE) VOICE_NAME else null
    }

    override fun onGetVoices(): List<Voice> {
        return listOf(
            Voice(
                VOICE_NAME,
                Locale.SIMPLIFIED_CHINESE,
                400,   // Voice.QUALITY_HIGH
                300,   // Voice.LATENCY_NORMAL
                false,
                emptySet(),
            ),
        )
    }

    override fun onSynthesizeText(request: SynthesisRequest, callback: SynthesisCallback) {
        val text = request.charSequenceText?.toString()?.trim().orEmpty()
        if (text.isEmpty()) {
            callback.error(TextToSpeech.ERROR)
            return
        }
        val tts = ensureEngine()
        if (tts == null) {
            callback.error(TextToSpeech.ERROR)
            return
        }
        val speed = (request.speechRate / 100.0f).coerceIn(0.5f, 2.0f)
        // Wake acknowledgement: serve a pre-synthesized "我在" PCM buffer so the
        // user starts speaking immediately instead of waiting ~1.7s for TTS.
        val cached = ackCache
        if (cached != null && text == ACK_TEXT && kotlin.math.abs(speed - 1.0f) < 0.01f) {
            try {
                synchronized(synthLock) {
                    if (streamCached(callback, cached, ackRate)) {
                        Log.i(TAG, "ack cache hit samples=${cached.size} sr=$ackRate")
                        return
                    }
                }
            } catch (t: Throwable) {
                Log.w(TAG, "ack cache play failed: ${t.message}")
            }
        }
        try {
            synchronized(synthLock) {
                // Sentence-clause streaming: synthesize the first clause and start
                // delivering audio before generating the rest. First audio is heard
                // much sooner on long replies (TextToSpeech consumes audio concurrently).
                val segments = splitSegments(text)
                val genSpeed = (speed / VOICE_PITCH).coerceIn(0.5f, 2.0f)
                val maxBuf = callback.maxBufferSize.coerceAtLeast(1024)
                var started = false
                var sr = tts.sampleRate()
                var totalSamples = 0
                var firstAt = 0L
                val t0 = System.nanoTime()
                for ((idx, seg) in segments.withIndex()) {
                    val audio = tts.generate(seg, 0, genSpeed)
                    val raw = audio.samples
                    if (raw.isEmpty()) continue
                    sr = if (audio.sampleRate > 0) audio.sampleRate else tts.sampleRate()
                    // Slight pitch-up via resampling (compensated by slower generation)
                    // makes xiao_ya sound younger/softer, closer to the soft-child timbre.
                    val samples = pitchUp(raw, VOICE_PITCH)
                    if (!started) {
                        if (callback.start(sr, AudioFormat.ENCODING_PCM_16BIT, 1) != TextToSpeech.SUCCESS) {
                            Log.w(TAG, "callback.start failed")
                            return
                        }
                        started = true
                        firstAt = System.nanoTime()
                        Log.i(TAG, "first audio seg=${idx + 1}/${segments.size} chars=${seg.length} samples=${samples.size}")
                    }
                    val pcm = ByteArray(samples.size * 2)
                    for (i in samples.indices) {
                        val v = (samples[i].coerceIn(-1f, 1f) * 32767f).toInt()
                        pcm[i * 2] = (v and 0xff).toByte()
                        pcm[i * 2 + 1] = ((v shr 8) and 0xff).toByte()
                    }
                    var off = 0
                    while (off < pcm.size) {
                        val n = minOf(maxBuf, pcm.size - off)
                        val r = callback.audioAvailable(pcm, off, n)
                        if (r != TextToSpeech.SUCCESS) {
                            Log.w(TAG, "audioAvailable failed=$r at $off")
                            return
                        }
                        off += n
                    }
                    totalSamples += samples.size
                }
                if (!started) {
                    callback.error(TextToSpeech.ERROR)
                    return
                }
                callback.done()
                Log.i(TAG, "synth done chars=${text.length} segments=${segments.size} samples=$totalSamples sr=$sr first_ms=${(firstAt - t0) / 1_000_000} total_ms=${(System.nanoTime() - t0) / 1_000_000}")
            }
        } catch (t: Throwable) {
            Log.e(TAG, "synth failed", t)
            try {
                callback.error(TextToSpeech.ERROR)
            } catch (_: Exception) {
            }
        }
    }

    /** Stream a pre-computed float buffer as 16-bit mono PCM. */
    private fun streamCached(callback: SynthesisCallback, samples: FloatArray, sr: Int): Boolean {
        if (callback.start(sr, AudioFormat.ENCODING_PCM_16BIT, 1) != TextToSpeech.SUCCESS) return false
        val pcm = ByteArray(samples.size * 2)
        for (i in samples.indices) {
            val v = (samples[i].coerceIn(-1f, 1f) * 32767f).toInt()
            pcm[i * 2] = (v and 0xff).toByte()
            pcm[i * 2 + 1] = ((v shr 8) and 0xff).toByte()
        }
        val maxBuf = callback.maxBufferSize.coerceAtLeast(1024)
        var off = 0
        while (off < pcm.size) {
            val n = minOf(maxBuf, pcm.size - off)
            if (callback.audioAvailable(pcm, off, n) != TextToSpeech.SUCCESS) return false
            off += n
        }
        callback.done()
        return true
    }

    /** Split at clause punctuation so the first synthesized clause can play early. */
    private fun splitSegments(text: String): List<String> {
        val out = ArrayList<String>()
        val sb = StringBuilder()
        for (ch in text) {
            sb.append(ch)
            if (ch == '，' || ch == '。' || ch == '！' || ch == '？' || ch == '；' ||
                ch == ',' || ch == '.' || ch == '!' || ch == '?' || ch == ';') {
                val seg = sb.toString().trim()
                if (seg.isNotEmpty()) out.add(seg)
                sb.setLength(0)
            }
        }
        val rest = sb.toString().trim()
        if (rest.isNotEmpty()) out.add(rest)
        if (out.isEmpty()) out.add(text.trim())
        return out
    }

    /** Pitch shift by resampling (also compensates length via genSpeed above). */
    private fun pitchUp(src: FloatArray, factor: Float): FloatArray {
        if (factor == 1f || src.isEmpty()) return src
        val outLen = (src.size / factor).toInt().coerceAtLeast(1)
        val out = FloatArray(outLen)
        val last = src.size - 1
        for (i in 0 until outLen) {
            val pos = i * factor
            val i0 = pos.toInt().coerceAtMost(last)
            val i1 = (i0 + 1).coerceAtMost(last)
            val frac = pos - i0
            out[i] = src[i0] + (src[i1] - src[i0]) * frac
        }
        return out
    }

    override fun onStop() {
        // Synthesis is short and synchronous; nothing queued to cancel.
    }

    override fun onDestroy() {
        engine?.let {
            try {
                it.release()
            } catch (_: Exception) {
            }
        }
        engine = null
        super.onDestroy()
    }

    companion object {
        private const val TAG = "WatchAgentTts"
        private const val ACK_TEXT = "我在"
        // soft-child-design-2 reference median F0 ≈326 Hz; xiao_ya base ≈269 Hz.
        // A 1.20 resampling factor gives ≈329 Hz median (closest, measured 2026-12-25).
        private const val VOICE_PITCH = 1.20f
        const val VOICE_NAME = "zh-CN-xiaoya"
    }
}
