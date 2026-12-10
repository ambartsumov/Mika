package com.wangzan101.mika.plus.tts

import android.content.Context
import com.k2fsa.sherpa.onnx.GenerationConfig
import com.k2fsa.sherpa.onnx.OfflineTts
import com.k2fsa.sherpa.onnx.OfflineTtsConfig
import com.k2fsa.sherpa.onnx.OfflineTtsModelConfig
import com.k2fsa.sherpa.onnx.OfflineTtsVitsModelConfig
import java.io.File
import kotlin.math.abs

/**
 * Голос «Джарвис» целиком: текст → фонемы (espeak-ng) → Piper/VITS (sherpa-onnx) → [JarvisFx].
 * По предложениям: синтез, обрезка тишины по краям, пауза между предложениями; обработка поверх всей фразы.
 * Все числа подобраны на ноутбуке (tools/plus/jarvis_fx.py) замером разборчивости через ASR и темпа в словах/мин.
 */
class JarvisVoice private constructor(private val tts: OfflineTts, private val espeakVoice: String, private val speed: Float) :
    AutoCloseable {
    private val fx = JarvisFx()
    val sampleRate: Int get() = tts.sampleRate()

    /** Синтез фразы; [rate] — множитель скорости вызывающего (1 = как подобрано). [stop] прерывает между предложениями. */
    fun speak(text: String, rate: Float = 1f, stop: () -> Boolean = { false }): FloatArray {
        val parts = sentences(text)
        val pause = FloatArray((PAUSE_S * sampleRate).toInt())
        val chunks = ArrayList<FloatArray>()
        for (part in parts) {
            if (stop()) break
            val ph = EspeakPhonemizer.phonemize(espeakVoice, part)
            if (ph.isEmpty()) continue
            val audio = tts.generateWithConfig(part, GenerationConfig(speed = speed * rate, sid = 0, phonemeCodepoints = ph))
            if (chunks.isNotEmpty()) chunks += pause
            chunks += trim(audio.samples, sampleRate)
        }
        if (chunks.isEmpty()) return FloatArray(0)
        val joined = FloatArray(chunks.sumOf { it.size })
        var off = 0
        for (c in chunks) { c.copyInto(joined, off); off += c.size }
        return fx.process(joined, sampleRate)
    }

    override fun close() = tts.release()

    companion object {
        /** Темп модели по языку: ~130 слов/мин по-русски, ~155 по-английски (вместе с растяжкой JarvisFx). */
        private val SPEED = mapOf("ru" to 0.8f, "en" to 0.65f)
        private const val NOISE_SCALE = 0.5f
        private const val NOISE_W = 0.6f
        private const val PAUSE_S = 0.28f

        /** Голос из каталога пакета (model.onnx, model.onnx.json, tokens.txt, espeak-ng-data); null — не установлен. */
        fun load(context: Context, lang: String): JarvisVoice? {
            val dir = JarvisVoices.dir(context, lang)
            val model = File(dir, "model.onnx")
            val data = File(dir, "espeak-ng-data")
            if (!model.isFile || !data.isDirectory || !EspeakPhonemizer.init(data)) return null
            val json = File(dir, "model.onnx.json").takeIf { it.isFile }?.readText().orEmpty()
            val voice = Regex(""""voice"\s*:\s*"([^"]+)"""").find(json)?.groupValues?.get(1) ?: if (lang == "en") "en-gb-x-rp" else "ru"
            val tts = OfflineTts(
                assetManager = null,
                config = OfflineTtsConfig(
                    model = OfflineTtsModelConfig(
                        vits = OfflineTtsVitsModelConfig(
                            model = model.path,
                            tokens = File(dir, "tokens.txt").path,
                            noiseScale = NOISE_SCALE,
                            noiseScaleW = NOISE_W,
                        ),
                        numThreads = 2,
                    ),
                ),
            )
            return JarvisVoice(tts, voice, SPEED[lang] ?: 1f)
        }

        internal fun sentences(text: String): List<String> =
            text.trim().split(Regex("""(?<=[.!?…])\s+""")).map { it.trim() }.filter { it.isNotEmpty() }

        /** Срезает тишину по краям, оставляя 40 мс, чтобы не обрубить согласные. */
        internal fun trim(x: FloatArray, sr: Int): FloatArray {
            val peak = x.maxOfOrNull { abs(it) } ?: return x
            val th = 0.01f * peak
            val first = x.indexOfFirst { abs(it) > th }
            if (first < 0) return x
            val last = x.indexOfLast { abs(it) > th }
            val keep = (0.04f * sr).toInt()
            return x.copyOfRange((first - keep).coerceAtLeast(0), (last + keep).coerceAtMost(x.size))
        }
    }
}
