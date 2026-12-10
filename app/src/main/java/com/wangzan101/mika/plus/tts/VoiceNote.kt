package com.wangzan101.mika.plus.tts

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import androidx.core.content.FileProvider
import java.io.File

/**
 * Голосовое сообщение голосом «Джарвиса» для любого приложения: синтез офлайн → .m4a (AAC) → системное «Поделиться»,
 * где выбираешь Telegram, WhatsApp, Instagram и чат. Отправить как «кружок/голосовуху» без root нельзя: приложения
 * принимают извне только аудиофайл.
 */
object VoiceNote {
    /** Готовит файл и открывает «Поделиться»; false — голос не установлен или кодирование не удалось. */
    fun share(context: Context, text: String): Boolean {
        val lang = if (text.any { it in 'а'..'я' || it in 'А'..'Я' || it == 'ё' }) "ru" else "en"
        val voice = JarvisVoice.load(context, lang) ?: return false
        val pcm = voice.use { it.speak(text) }.takeIf { it.isNotEmpty() } ?: return false
        val dir = File(context.cacheDir, "attach/viewing").apply { mkdirs() }
        dir.listFiles { f -> f.name.startsWith("mika-voice-") }?.forEach { it.delete() }
        val file = File(dir, "mika-voice-${System.currentTimeMillis()}.m4a")
        encodeAac(pcm, voice.sampleRate, file)
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.attachfiles", file)
        val send = Intent(Intent.ACTION_SEND)
            .setType("audio/mp4")
            .putExtra(Intent.EXTRA_STREAM, uri)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            .apply { clipData = ClipData.newRawUri("voice", uri) }
        context.startActivity(Intent.createChooser(send, "Отправить голосовое").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION))
        return true
    }

    /** float-PCM моно → AAC-LC в контейнере MP4 (.m4a), 64 кбит/с. */
    internal fun encodeAac(pcm: FloatArray, sampleRate: Int, out: File) {
        val format = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, sampleRate, 1).apply {
            setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
            setInteger(MediaFormat.KEY_BIT_RATE, 64_000)
            setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 16_384)
        }
        val codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
        codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        codec.start()
        val muxer = MediaMuxer(out.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        var track = -1
        var pos = 0
        var inputDone = false
        val info = MediaCodec.BufferInfo()
        try {
            while (true) {
                if (!inputDone) {
                    val i = codec.dequeueInputBuffer(10_000)
                    if (i >= 0) {
                        val buf = codec.getInputBuffer(i)!!
                        buf.clear()
                        val n = minOf(buf.remaining() / 2, pcm.size - pos)
                        for (k in 0 until n) buf.putShort((pcm[pos + k].coerceIn(-1f, 1f) * 32767f).toInt().toShort())
                        val timeUs = pos * 1_000_000L / sampleRate
                        pos += n
                        if (pos >= pcm.size) {
                            codec.queueInputBuffer(i, 0, n * 2, timeUs, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            codec.queueInputBuffer(i, 0, n * 2, timeUs, 0)
                        }
                    }
                }
                val o = codec.dequeueOutputBuffer(info, 10_000)
                when {
                    o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> { track = muxer.addTrack(codec.outputFormat); muxer.start() }
                    o >= 0 -> {
                        val buf = codec.getOutputBuffer(o)!!
                        if (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0 && info.size > 0 && track >= 0) {
                            muxer.writeSampleData(track, buf, info)
                        }
                        codec.releaseOutputBuffer(o, false)
                        if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
                    }
                }
            }
        } finally {
            codec.stop()
            codec.release()
            if (track >= 0) muxer.stop()
            muxer.release()
        }
    }
}
