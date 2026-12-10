package com.wangzan101.mika.plus.wake

import android.content.res.AssetManager
import com.k2fsa.sherpa.onnx.FeatureConfig
import com.k2fsa.sherpa.onnx.KeywordSpotter
import com.k2fsa.sherpa.onnx.KeywordSpotterConfig
import com.k2fsa.sherpa.onnx.OnlineModelConfig
import com.k2fsa.sherpa.onnx.OnlineStream
import com.k2fsa.sherpa.onnx.OnlineTransducerModelConfig

/**
 * Офлайн-распознаватель «Эй, Мика» поверх sherpa-onnx KeywordSpotter. Модель (~5 МБ, int8) лежит в assets/plus/kws.
 * Не потокобезопасен: [accept] зовётся из одного потока чтения микрофона.
 */
class WakeWordEngine(assets: AssetManager, sensitivity: Float) : AutoCloseable {
    private val spotter = KeywordSpotter(
        assetManager = assets,
        config = KeywordSpotterConfig(
            featConfig = FeatureConfig(sampleRate = SAMPLE_RATE, featureDim = 80),
            modelConfig = OnlineModelConfig(
                transducer = OnlineTransducerModelConfig(
                    encoder = "$DIR/encoder.int8.onnx",
                    decoder = "$DIR/decoder.int8.onnx",
                    joiner = "$DIR/joiner.int8.onnx",
                ),
                tokens = "$DIR/tokens.txt",
                numThreads = 1,
                provider = "cpu",
            ),
            keywordsFile = "$DIR/keywords.txt",
            numTrailingBlanks = 1,
        ),
    )
    private val stream: OnlineStream = spotter.createStream(WakeKeywords.spec(sensitivity))
    private val buffer = FloatArray(MAX_CHUNK)

    /** Скормить кусок 16 кГц PCM16; true — фраза только что прозвучала (поток уже сброшен для следующей). */
    fun accept(pcm: ShortArray, count: Int = pcm.size): Boolean {
        var heard = false
        var offset = 0
        while (offset < count) {
            val n = minOf(MAX_CHUNK, count - offset)
            for (i in 0 until n) buffer[i] = pcm[offset + i] / 32768f
            stream.acceptWaveform(if (n == MAX_CHUNK) buffer else buffer.copyOf(n), SAMPLE_RATE)
            offset += n
            while (spotter.isReady(stream)) {
                spotter.decode(stream)
                if (spotter.getResult(stream).keyword.isNotEmpty()) {
                    spotter.reset(stream)
                    heard = true
                }
            }
        }
        return heard
    }

    override fun close() {
        stream.release()
        spotter.release()
    }

    companion object {
        const val SAMPLE_RATE = 16_000
        private const val DIR = "plus/kws"
        private const val MAX_CHUNK = 3_200
    }
}
