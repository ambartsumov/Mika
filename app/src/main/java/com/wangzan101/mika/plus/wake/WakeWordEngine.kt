package com.wangzan101.mika.plus.wake

import android.content.res.AssetManager
import com.k2fsa.sherpa.onnx.FeatureConfig
import com.k2fsa.sherpa.onnx.KeywordSpotter
import com.k2fsa.sherpa.onnx.KeywordSpotterConfig
import com.k2fsa.sherpa.onnx.OnlineModelConfig
import com.k2fsa.sherpa.onnx.OnlineRecognizer
import com.k2fsa.sherpa.onnx.OnlineRecognizerConfig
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
 *
 * Дообученная модель уверенно «слышит» фразу и в шорохе телефона в руке, и пороги этого не меняют. Поэтому каждое
 * срабатывание перепроверяется исходной (не дообученной) моделью как обычным распознавателем на последних
 * [CHECK_SAMPLES]: засчитывается, только если в тексте есть имя ([NAME]: «мика», «эмика», «эй мика», «мига», «ника»).
 * На записях с телефона владельца отсекло 20 из 20 ложных (шорохи, тапы, чужая речь), из настоящих фраз осталось
 * вблизи 20/24, из кармана 19/24, со стола 18/27, при ТВ 11/19; издалека почти нет — нужны новые записи и дообучение.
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
    /** Загружается при первом срабатывании (~28 МБ): пока фраза не звучала, память не занимает. */
    private val checkerLazy = lazy {
    OnlineRecognizer(
        assetManager = assets,
        config = OnlineRecognizerConfig(
            featConfig = FeatureConfig(sampleRate = SAMPLE_RATE, featureDim = 80),
            modelConfig = OnlineModelConfig(
                transducer = OnlineTransducerModelConfig(
                    encoder = "$DIR/check/encoder.int8.onnx",
                    decoder = "$DIR/check/decoder.int8.onnx",
                    joiner = "$DIR/check/joiner.int8.onnx",
                ),
                tokens = "$DIR/tokens.txt",
                numThreads = 1,
                provider = "cpu",
            ),
        ),
    )
    }
    private val checker by checkerLazy
    private val keywords = WakeKeywords.spec(sensitivity)

    /** Последние [CHECK_SAMPLES] звука (уже после АРУ) — для перепроверки срабатывания. */
    private val recent = FloatArray(CHECK_SAMPLES)
    private var recentPos = 0
    private var stream: OnlineStream = spotter.createStream(keywords)

    /** Последние [PRE_ROLL] отсчётов до начала речи — отдаём модели, когда VAD её заметил. */
    private val ring = FloatArray(PRE_ROLL)
    private var ringPos = 0
    private var ringFull = false
    private val window = FloatArray(VAD_WINDOW)
    private var windowFill = 0

    /** Сколько ещё отсчётов кормить модель после конца речи (хвост фразы). */
    private var hangover = 0

    /** Сколько срабатываний перепроверка отбросила (шорох, стук) — сервис сохраняет их звук для дообучения. */
    var rejected = 0
        private set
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
        for (v in chunk) {
            recent[recentPos] = v
            recentPos = (recentPos + 1) % CHECK_SAMPLES
        }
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
                if (spoken()) heard = true else rejected++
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

    /**
     * Прозвучало ли в последних секундах само имя по мнению исходной модели. Шорох и стук дают пустой текст,
     * чужая речь (ТВ, видео, разговор в комнате) — слова без имени; и то и другое отбрасывается.
     */
    private fun spoken(): Boolean {
        val audio = FloatArray(CHECK_SAMPLES) { recent[(recentPos + it) % CHECK_SAMPLES] }
        var peak = 1e-4f
        for (v in audio) peak = maxOf(peak, kotlin.math.abs(v))
        val k = 0.5f / peak // тихая далёкая фраза и громкая ближняя — одинаково
        for (i in audio.indices) audio[i] *= k
        val s = checker.createStream()
        return try {
            s.acceptWaveform(audio, SAMPLE_RATE)
            s.acceptWaveform(FloatArray(SAMPLE_RATE / 2), SAMPLE_RATE)
            s.inputFinished()
            while (checker.isReady(s)) checker.decode(s)
            NAME.containsMatchIn(checker.getResult(s).text.lowercase().replace('ё', 'е'))
        } finally {
            s.release()
        }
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
        if (checkerLazy.isInitialized()) checker.release()
        vad.release()
    }

    companion object {
        const val SAMPLE_RATE = 16_000
        private const val DIR = "plus/kws"
        private const val VAD_WINDOW = 512 // 32 мс — окно Silero VAD
        private const val PRE_ROLL = SAMPLE_RATE * 6 / 10
        private const val HANGOVER = SAMPLE_RATE / VAD_WINDOW // ~1 с после конца речи
        private const val CHECK_SAMPLES = SAMPLE_RATE * 5 / 2 // 2.5 с — фраза целиком
        /** Имя отдельным словом, с «эй/э/и/ай/хей» впереди или слитно; «никому», «микро» не подходят. */
        internal val NAME = Regex("""(^|\s)(эй|э|и|ай|хей)?\s?ми[кг]а(\s|$)|(^|\s)ника(\s|$)""")
    }
}
