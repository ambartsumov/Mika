package com.wangzan101.mika.plus.tts

import android.content.Context
import com.wangzan101.mika.settings.ProviderStore
import okhttp3.Request
import java.io.File
import java.security.MessageDigest
import java.util.zip.ZipInputStream

/**
 * Голоса «Джарвиса» (офлайн VITS/Piper для sherpa-onnx): по одному на язык. Модели большие (~60 МБ), поэтому не в
 * APK, а в релизе форка `plus-voices-v1`; качаются один раз в files/plus/voices/<lang>/ и сверяются по SHA-256.
 */
object JarvisVoices {
    data class Pack(val lang: String, val file: String, val sha256: String, val bytes: Long)

    private const val BASE = "https://github.com/ambartsumov/Mika/releases/download/plus-voices-v1/"

    /** Архивы релиза plus-voices-v1: ruslan (RUSLAN, CC BY-NC-SA 4.0) и northern_english_male (OpenSLR 83, CC BY-SA 4.0). */
    val PACKS = listOf(
        Pack("ru", "jarvis-ru.zip", "852996c70538eca69c9f640a966d5aeda80e2edd8fd59224abfb700f8ac83121", 63_646_528),
        Pack("en", "jarvis-en.zip", "847ef4dea20b69a4f3e1f0ec1ab5043cc56980781c2047404fe6a7cb5852c11c", 58_857_819),
    )

    fun dir(context: Context, lang: String) = File(context.filesDir, "plus/voices/$lang")

    fun installed(context: Context, lang: String): Boolean =
        File(dir(context, lang), "model.onnx").isFile && File(dir(context, lang), "espeak-ng-data/phontab").isFile

    /** Скачать и распаковать голос; true — готов. Блокирующий, звать не с главного потока. */
    fun download(context: Context, lang: String, onProgress: (Float) -> Unit = {}): Boolean {
        val pack = PACKS.firstOrNull { it.lang == lang && it.sha256.isNotEmpty() } ?: return false
        val tmp = File(context.cacheDir, pack.file)
        val request = Request.Builder().url(BASE + pack.file).build()
        ProviderStore.modelHttp.newCall(request).execute().use { r ->
            if (!r.isSuccessful) return false
            val body = r.body ?: return false
            val total = body.contentLength().takeIf { it > 0 } ?: pack.bytes
            val md = MessageDigest.getInstance("SHA-256")
            body.byteStream().use { input ->
                tmp.outputStream().use { out ->
                    val buf = ByteArray(64 * 1024)
                    var done = 0L
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        md.update(buf, 0, n)
                        out.write(buf, 0, n)
                        done += n
                        if (total > 0) onProgress(done.toFloat() / total)
                    }
                }
            }
            val hex = md.digest().joinToString("") { "%02x".format(it) }
            if (hex != pack.sha256) { tmp.delete(); return false }
        }
        val target = dir(context, lang)
        val staging = File(target.parentFile, "$lang.staging").apply { deleteRecursively(); mkdirs() }
        ZipInputStream(tmp.inputStream()).use { zip ->
            while (true) {
                val e = zip.nextEntry ?: break
                val out = File(staging, e.name).canonicalFile
                // защита от zip-slip: всё только внутри staging
                if (!out.path.startsWith(staging.canonicalPath + File.separator)) return false
                if (e.isDirectory) out.mkdirs() else { out.parentFile?.mkdirs(); out.outputStream().use { zip.copyTo(it) } }
            }
        }
        tmp.delete()
        target.deleteRecursively()
        return staging.renameTo(target)
    }
}
