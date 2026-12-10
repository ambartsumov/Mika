package com.wangzan101.mika.plus.tts

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.net.ConnectivityManager
import android.util.Log
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import kotlin.concurrent.thread

/** Скачивание голосов Джарвиса с прогрессом для экрана Mika Plus и проба голоса. */
object VoiceDownloads {
    /** Язык → доля скачанного 0..1, пока идёт загрузка. */
    val progress = mutableStateMapOf<String, Float>()
    val failed = mutableStateListOf<String>()

    fun start(context: Context, lang: String) {
        if (progress.containsKey(lang)) return
        val app = context.applicationContext
        progress[lang] = 0f
        failed.remove(lang)
        thread(name = "mika-voice-$lang", isDaemon = true) {
            val ok = runCatching { JarvisVoices.download(app, lang) { progress[lang] = it } }
                .onFailure { Log.w(TAG, "voice $lang download failed", it) }
                .getOrDefault(false)
            progress.remove(lang)
            if (!ok) failed += lang
        }
    }

    /** При первом запуске по Wi-Fi (сеть без лимита) голоса качаются сами — чтобы Джарвис заговорил без лишних шагов. */
    fun autoFetch(context: Context) {
        val cm = context.getSystemService(ConnectivityManager::class.java)
        if (cm.activeNetwork == null || cm.isActiveNetworkMetered) return
        JarvisVoices.PACKS.filter { !JarvisVoices.installed(context, it.lang) }.forEach { start(context, it.lang) }
    }

    fun preview(context: Context) {
        val app = context.applicationContext
        thread(name = "mika-voice-preview", isDaemon = true) {
            runCatching {
                val (lang, text) = if (JarvisVoices.installed(app, "ru")) "ru" to "Добрый день, Славик. Все системы в норме, я на связи."
                else "en" to "Good afternoon, sir. All systems are online."
                val voice = JarvisVoice.load(app, lang) ?: return@thread
                val pcm = voice.use { it.speak(text) }
                play(pcm, voice.sampleRate)
            }.onFailure { Log.w(TAG, "preview failed", it) }
        }
    }

    private fun play(pcm: FloatArray, sampleRate: Int) {
        val track = AudioTrack.Builder()
            .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ASSISTANT).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
            .setAudioFormat(AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_FLOAT).setSampleRate(sampleRate).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
            .setTransferMode(AudioTrack.MODE_STATIC)
            .setBufferSizeInBytes(pcm.size * 4)
            .build()
        track.write(pcm, 0, pcm.size, AudioTrack.WRITE_BLOCKING)
        track.play()
        Thread.sleep(pcm.size * 1000L / sampleRate + 300)
        track.release()
    }

    private const val TAG = "MikaVoice"
}
