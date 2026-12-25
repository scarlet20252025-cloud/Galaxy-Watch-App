package com.scarlet.watchagent.voice

import android.content.Context
import android.util.Log
import com.k2fsa.sherpa.onnx.FeatureConfig
import com.k2fsa.sherpa.onnx.KeywordSpotter
import com.k2fsa.sherpa.onnx.KeywordSpotterConfig
import com.k2fsa.sherpa.onnx.OnlineModelConfig
import com.k2fsa.sherpa.onnx.OnlineStream
import com.k2fsa.sherpa.onnx.OnlineTransducerModelConfig

/**
 * Wraps sherpa-onnx KeywordSpotter (AAR 2.0.4).
 * Files are read from assets/kws/wenetspeech because the AAR only exposes
 * KeywordSpotter(AssetManager, KeywordSpotterConfig).
 */
class KwsEngine(context: Context) {
    private val assets = context.applicationContext.assets
    private var spotter: KeywordSpotter? = null
    private var stream: OnlineStream? = null

    fun init() {
        val dir = "kws/wenetspeech"
        val config = KeywordSpotterConfig(
            featConfig = FeatureConfig(sampleRate = SAMPLE_RATE, featureDim = 80, dither = 0f),
            modelConfig = OnlineModelConfig(
                transducer = OnlineTransducerModelConfig(
                    encoder = "$dir/encoder-epoch-12-avg-2-chunk-16-left-64.int8.onnx",
                    decoder = "$dir/decoder-epoch-12-avg-2-chunk-16-left-64.int8.onnx",
                    joiner = "$dir/joiner-epoch-12-avg-2-chunk-16-left-64.int8.onnx",
                ),
                tokens = "$dir/tokens.txt",
                numThreads = 1,
                debug = false,
                modelType = "zipformer2",
            ),
            keywordsFile = "$dir/keywords_watchagent.txt",
            keywordsScore = 1.5f,
            // 0.2 was too sensitive: false wake "你好小智" observed 2026-12-25 20:01:32
            // while screen was off and nobody spoke. 0.25 matches the model default.
            keywordsThreshold = 0.25f,
            maxActivePaths = 4,
            numTrailingBlanks = 2,
        )
        val k = KeywordSpotter(assetManager = assets, config = config)
        spotter = k
        stream = k.createStream()
        Log.i(TAG, "KWS ready: model=$dir")
    }

    /**
     * Feed 16 kHz mono PCM16. Returns the matched keyword and resets the
     * stream, or null when nothing matched.
     */
    fun accept(pcm16: ShortArray, samples: Int): String? {
        val k = spotter ?: return null
        val s = stream ?: return null
        val f = FloatArray(samples) { pcm16[it] / 32768.0f }
        s.acceptWaveform(f, SAMPLE_RATE)
        while (k.isReady(s)) {
            k.decode(s)
            val r = k.getResult(s)
            if (r.keyword.isNotBlank()) {
                k.reset(s)
                return r.keyword
            }
        }
        return null
    }

    /**
     * Create a fresh decoder stream. Importantly, reusing a reset()ed stream
     * after feeding a pre-roll excerpt did NOT detect the keyword (verified on
     * host with wake-test-prompt.wav); a brand-new stream does. Call this when
     * the energy gate opens so the KWS is in a clean initial state.
     */
    fun newStream() {
        val k = spotter ?: return
        try { stream?.release() } catch (_: Exception) {}
        try {
            stream = k.createStream()
        } catch (t: Throwable) {
            Log.w(TAG, "createStream failed: ${t.message}")
        }
    }

    fun release() {
        try { stream?.release() } catch (_: Exception) {}
        stream = null
        try { spotter?.release() } catch (_: Exception) {}
        spotter = null
    }

    companion object {
        private const val TAG = "KwsEngine"
        const val SAMPLE_RATE = 16000
    }
}
