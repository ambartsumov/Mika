package com.wangzan101.mika.plus.wake

import android.content.res.AssetManager
import com.k2fsa.sherpa.onnx.FeatureConfig
import com.k2fsa.sherpa.onnx.KeywordSpotter
import com.k2fsa.sherpa.onnx.KeywordSpotterConfig
import com.k2fsa.sherpa.onnx.OnlineModelConfig
import com.k2fsa.sherpa.onnx.OnlineStream
import com.k2fsa.sherpa.onnx.OnlineTransducerModelConfig
import com.k2fsa.sherpa.onnx.SileroVadModelConfig
import com.k2fsa.sherpa.onnx.Vad
import com.k2fsa.sherpa.onnx.VadModelConfig

/**
 * Офлайн-распознаватель «Эй, Мика»: русская потоковая модель (vosk small-streaming-ru, int8, ~28 МБ в
 * assets/plus/kws) в режиме keyword spotting, перед ней — Silero VAD. Пока вокруг тишина или шум без речи,
 * работает только крошечный VAD; модель включается, когда слышна речь, и получает ещё ~0.6 с звука до неё,
 * чтобы не потерять начало «Эй». Так батарея почти не тратится, а фраза не обрезается.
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
                    decoder = "$DIR/decoder.onnx",
                    joiner = "$DIR/joiner.onnx",
                ),
                tokens = "$DIR/tokens.txt",
                numThreads = 1,
                provider = "cpu",
            ),
            keywordsFile = "$DIR/keywords.txt",
            maxActivePaths = 4,
            numTrailingBlanks = 1,
        ),
    )
    private val vad = Vad(
        assetManager = assets,
        config = VadModelConfig(
            sileroVadModelConfig = SileroVadModelConfig(
                model = "$DIR/silero_vad.onnx",
                threshold = 0.4f,
                minSilenceDuration = 0.3f,
                minSpeechDuration = 0.1f,
                windowSize = VAD_WINDOW,
                maxSpeechDuration = 20f,
            ),
            sampleRate = SAMPLE_RATE,
            numThreads = 1,
        ),
    )
    private val keywords = WakeKeywords.spec(sensitivity)
    private var stream: OnlineStream = spotter.createStream(keywords)

    /** Последние [PRE_ROLL] отсчётов до начала речи — отдаём модели, когда VAD её заметил. */
    private val ring = FloatArray(PRE_ROLL)
    private var ringPos = 0
    private var ringFull = false
    private val window = FloatArray(VAD_WINDOW)
    private var windowFill = 0

    /** Сколько ещё отсчётов кормить модель после конца речи (хвост фразы). */
    private var hangover = 0
    private var active = false

    /** Скормить кусок 16 кГц PCM16; true — фраза только что прозвучала (поток уже сброшен для следующей). */
    fun accept(pcm: ShortArray, count: Int = pcm.size): Boolean {
        var heard = false
        for (i in 0 until count) {
            window[windowFill++] = pcm[i] / 32768f
            if (windowFill == VAD_WINDOW) {
                heard = step(window.copyOf()) || heard
                windowFill = 0
            }
        }
        return heard
    }

    private fun step(chunk: FloatArray): Boolean {
        vad.acceptWaveform(chunk)
        while (!vad.empty()) vad.pop() // сегменты не нужны, только флаг «идёт речь»
        val speech = vad.isSpeechDetected()
        if (speech) hangover = HANGOVER
        if (!active && speech) {
            active = true
            stream.acceptWaveform(preRoll(), SAMPLE_RATE)
        }
        if (!active) {
            remember(chunk)
            return false
        }
        stream.acceptWaveform(chunk, SAMPLE_RATE)
        var heard = false
        while (spotter.isReady(stream)) {
            spotter.decode(stream)
            if (spotter.getResult(stream).keyword.isNotEmpty()) {
                spotter.reset(stream)
                heard = true
            }
        }
        if (!speech && --hangover <= 0) {
            // речь кончилась: новый поток, чтобы состояние модели не тянулось в следующую фразу
            active = false
            stream.release()
            stream = spotter.createStream(keywords)
            ringFull = false
            ringPos = 0
        }
        remember(chunk)
        return heard
    }

    private fun remember(chunk: FloatArray) {
        for (v in chunk) {
            ring[ringPos] = v
            ringPos = (ringPos + 1) % PRE_ROLL
            if (ringPos == 0) ringFull = true
        }
    }

    private fun preRoll(): FloatArray =
        if (!ringFull) ring.copyOf(ringPos) else FloatArray(PRE_ROLL) { ring[(ringPos + it) % PRE_ROLL] }

    override fun close() {
        stream.release()
        spotter.release()
        vad.release()
    }

    companion object {
        const val SAMPLE_RATE = 16_000
        private const val DIR = "plus/kws"
        private const val VAD_WINDOW = 512 // 32 мс — окно Silero VAD
        private const val PRE_ROLL = SAMPLE_RATE * 6 / 10
        private const val HANGOVER = SAMPLE_RATE / VAD_WINDOW // ~1 с после конца речи
    }
}
