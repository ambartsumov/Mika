package com.wangzan101.mika.plus.tts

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
import java.io.File
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

/**
 * Mika Plus: системный движок синтеза речи «Джарвис» (офлайн, sherpa-onnx). Появляется в Android как обычный
 * движок, и Mika выбирает его через свой пункт «Системный синтез речи» — код голосового каталога автора не трогаем.
 * Язык фразы: что попросил вызывающий, а если не сказал — кириллица → русский, иначе английский.
 */
class JarvisTtsService : TextToSpeechService() {
    private val engines = ConcurrentHashMap<String, OfflineTts>()
    private val fx = JarvisFx()
    @Volatile private var lang = "ru"
    @Volatile private var stopped = false

    override fun onIsLanguageAvailable(language: String?, country: String?, variant: String?): Int {
        val l = code(language) ?: return TextToSpeech.LANG_NOT_SUPPORTED
        return if (JarvisVoices.installed(this, l)) TextToSpeech.LANG_AVAILABLE else TextToSpeech.LANG_MISSING_DATA
    }

    override fun onGetLanguage(): Array<String> =
        if (lang == "en") arrayOf("eng", "GBR", "") else arrayOf("rus", "RUS", "")

    override fun onLoadLanguage(language: String?, country: String?, variant: String?): Int {
        val r = onIsLanguageAvailable(language, country, variant)
        if (r >= TextToSpeech.LANG_AVAILABLE) lang = code(language)!!
        return r
    }

    override fun onGetVoices(): List<Voice> = JarvisVoices.PACKS.filter { JarvisVoices.installed(this, it.lang) }.map {
        Voice("jarvis-${it.lang}", locale(it.lang), Voice.QUALITY_HIGH, Voice.LATENCY_LOW, false, emptySet())
    }

    override fun onIsValidVoiceName(voiceName: String?): Int =
        if (voiceName?.removePrefix("jarvis-")?.let { JarvisVoices.installed(this, it) } == true) TextToSpeech.SUCCESS else TextToSpeech.ERROR

    override fun onLoadVoice(voiceName: String?): Int {
        val l = voiceName?.removePrefix("jarvis-") ?: return TextToSpeech.ERROR
        if (!JarvisVoices.installed(this, l)) return TextToSpeech.ERROR
        lang = l
        return TextToSpeech.SUCCESS
    }

    override fun onGetDefaultVoiceNameFor(language: String?, country: String?, variant: String?): String? =
        code(language)?.takeIf { JarvisVoices.installed(this, it) }?.let { "jarvis-$it" }

    override fun onStop() {
        stopped = true
    }

    override fun onSynthesizeText(request: SynthesisRequest, callback: SynthesisCallback) {
        stopped = false
        val text = request.charSequenceText?.toString().orEmpty().ifBlank { return callback.done().let { } }
        val l = request.voiceName?.removePrefix("jarvis-")?.takeIf { JarvisVoices.installed(this, it) }
            ?: code(request.language)?.takeIf { JarvisVoices.installed(this, it) }
            ?: (if (text.any { it in 'а'..'я' || it in 'А'..'Я' }) "ru" else "en").takeIf { JarvisVoices.installed(this, it) }
            ?: lang.takeIf { JarvisVoices.installed(this, it) }
        if (l == null) { callback.error(TextToSpeech.ERROR_NOT_INSTALLED_YET); return }
        val tts = runCatching { engine(l) }.getOrElse {
            Log.e(TAG, "voice $l failed to load", it); callback.error(TextToSpeech.ERROR_SYNTHESIS); return
        }
        // скорость из настроек вызывающего (100 = обычная); модель говорит быстрее на столько же, на сколько fx потом растянет
        val rate = (request.speechRate / 100f).coerceIn(0.5f, 2.5f)
        val audio = tts.generate(text, 0, rate / fx.pitch)
        if (stopped) { callback.done(); return }
        val pcm = fx.process(audio.samples, audio.sampleRate)
        callback.start(audio.sampleRate, AudioFormat.ENCODING_PCM_16BIT, 1)
        val bytes = toPcm16(pcm)
        val max = callback.maxBufferSize
        var off = 0
        while (off < bytes.size && !stopped) {
            val n = minOf(max, bytes.size - off)
            callback.audioAvailable(bytes, off, n)
            off += n
        }
        callback.done()
    }

    private fun engine(l: String): OfflineTts = engines.getOrPut(l) {
        val dir = JarvisVoices.dir(this, l)
        OfflineTts(
            assetManager = null,
            config = OfflineTtsConfig(
                model = OfflineTtsModelConfig(
                    vits = OfflineTtsVitsModelConfig(
                        model = File(dir, "model.onnx").path,
                        tokens = File(dir, "tokens.txt").path,
                        dataDir = File(dir, "espeak-ng-data").path,
                    ),
                    numThreads = 2,
                ),
            ),
        )
    }

    override fun onDestroy() {
        engines.values.forEach { runCatching { it.release() } }
        engines.clear()
        super.onDestroy()
    }

    private fun code(language: String?): String? = when (language?.lowercase()?.take(2)) {
        "ru" -> "ru"
        "en" -> "en"
        else -> null
    }

    private fun locale(l: String) = if (l == "en") Locale.UK else Locale.forLanguageTag("ru-RU")

    private fun toPcm16(x: FloatArray): ByteArray {
        val out = ByteArray(x.size * 2)
        for (i in x.indices) {
            val v = (x[i].coerceIn(-1f, 1f) * 32767f).toInt()
            out[2 * i] = (v and 0xff).toByte()
            out[2 * i + 1] = (v shr 8 and 0xff).toByte()
        }
        return out
    }

    private companion object { const val TAG = "MikaJarvis" }
}
