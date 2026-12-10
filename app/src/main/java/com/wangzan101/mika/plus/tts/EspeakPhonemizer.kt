package com.wangzan101.mika.plus.tts

import java.io.File
import java.text.Normalizer

/**
 * Текст → фонемы IPA через встроенный espeak-ng (libmikaespeak, src/main/cpp/plus), ровно как piper-phonemize:
 * та же ревизия espeak-ng, та же пунктуация после клауз, NFD-нормализация, без флагов смены языка «(en)…(ru)».
 * sherpa-onnx >= 2.0 больше не содержит espeak, поэтому голосам Piper фонемы отдаём сами
 * (GenerationConfig.phoneme_codepoints). espeak-ng глобален и не потокобезопасен — все вызовы под одним замком.
 */
object EspeakPhonemizer {
    private val lock = Any()
    private var loadedFrom: String? = null

    /** [dataDir] — каталог espeak-ng-data из пакета голоса. false — библиотека или данные не загрузились. */
    fun init(dataDir: File): Boolean = synchronized(lock) {
        if (loadedFrom != null) return true
        val ok = runCatching {
            System.loadLibrary("mikaespeak")
            nativeInit(dataDir.parentFile!!.path) == 0
        }.getOrDefault(false)
        if (ok) loadedFrom = dataDir.path
        ok
    }

    /** Фонемы по предложениям как кодовые точки Unicode; [voice] — голос espeak («ru», «en-gb-x-rp»…). */
    fun phonemize(voice: String, text: String): Array<IntArray> = synchronized(lock) {
        val raw = nativePhonemize(voice, text) ?: return emptyArray()
        split(raw)
    }

    /** Разбор ответа библиотеки; отдельно от JNI, чтобы проверять тестами. */
    internal fun split(raw: String): Array<IntArray> = raw.split('\n')
        .map { stripLanguageFlags(Normalizer.normalize(it, Normalizer.Form.NFD)).trim() }
        .filter { it.isNotEmpty() }
        .map { s -> s.codePoints().toArray() }
        .toTypedArray()

    /** Убирает «(en)» и «(ru)», которыми espeak помечает слова на другом языке (piper-phonemize делает так же). */
    internal fun stripLanguageFlags(s: String): String = buildString {
        var inFlag = false
        for (c in s) {
            when {
                inFlag -> if (c == ')') inFlag = false
                c == '(' -> inFlag = true
                else -> append(c)
            }
        }
    }

    @JvmStatic private external fun nativeInit(dataParent: String): Int
    @JvmStatic private external fun nativePhonemize(voice: String, text: String): String?
}
