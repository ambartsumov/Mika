package com.wangzan101.mika.plus.wake

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Build
import android.os.IBinder
import android.os.SystemClock
import android.util.Log
import com.wangzan101.mika.enterForeground
import com.wangzan101.mika.plus.PlusPrefs
import com.wangzan101.mika.ui.MainActivity
import kotlin.concurrent.thread
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * «Эй, Мика»: микрофонный foreground-сервис, который держит маленький офлайн-распознаватель ключевой фразы.
 * Работает при выключенном экране и на заблокированном телефоне (процесс держит foreground-сервис, а не экран).
 *
 * Микрофон отдаём сразу, как только он нужен кому-то ещё: идёт звонок (режим аудио не NORMAL), записывает другое
 * приложение или наш же голосовой разговор, система заглушила нашу запись. Возвращаемся, когда микрофон свободен
 * [FREE_FOR_MS] подряд. После срабатывания сами уходим в паузу — дальше слушает голосовой разговор Mika.
 *
 * Android 14+: микрофонный foreground-сервис можно поднять только пока Mika на экране, поэтому [start] зовётся
 * из настроек / при открытии приложения; после перезагрузки телефона надо один раз открыть Mika.
 */
class WakeWordService : Service() {
    @Volatile private var running = false
    private var worker: Thread? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP || !PlusPrefs.get(this).wakeWord()) {
            stopEverything()
            return START_NOT_STICKY
        }
        if (running) return START_STICKY
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            stopEverything()
            return START_NOT_STICKY
        }
        val promoted = enterForeground(
            NOTIFICATION_ID,
            type = ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE,
            typeSince = Build.VERSION_CODES.R,
            onFailure = { Log.w(TAG, "cannot enter foreground", it) },
        ) { notification() }
        if (!promoted) {
            stopSelf(startId)
            return START_NOT_STICKY
        }
        running = true
        _status.value = Status.Listening
        worker = thread(name = "mika-wake", priority = Thread.NORM_PRIORITY) { loop() }
        return START_STICKY
    }

    private fun loop() {
        val engine = try {
            WakeWordEngine(assets, PlusPrefs.get(this).wakeSensitivity())
        } catch (e: Throwable) {
            Log.e(TAG, "wake engine failed", e)
            running = false
            stopSelf()
            return
        }
        val audio = getSystemService(AudioManager::class.java)
        val chunk = ShortArray(WakeWordEngine.SAMPLE_RATE / 10)
        val gain = WakeGain()
        val tape = HitTape(this)
        var lastHit = 0L
        engine.use {
            while (running) {
                if (!micFree(audio)) {
                    _status.value = Status.MicBusy
                    SystemClock.sleep(POLL_MS)
                    continue
                }
                val record = openMic() ?: run { _status.value = Status.MicBusy; SystemClock.sleep(RETRY_MS); null } ?: continue
                _status.value = Status.Listening
                try {
                    while (running) {
                        val n = record.read(chunk, 0, chunk.size)
                        if (n <= 0) break
                        if (silenced(record) || audio.mode != AudioManager.MODE_NORMAL) break
                        tape.add(chunk, n)
                        gain.apply(chunk, n)
                        val before = engine.rejected
                        val hit = engine.accept(chunk, n)
                        if (engine.rejected != before) tape.save(gain.gain, "rejected")
                        if (hit) {
                            val now = SystemClock.elapsedRealtime()
                            if (now - lastHit < DEBOUNCE_MS) continue
                            lastHit = now
                            _hits.value = _hits.value + 1
                            tape.save(gain.gain, "hit")
                            record.stop()
                            WakeLauncher.wake(this)
                            // отдаём микрофон разговору; вернёмся, когда он освободится
                            SystemClock.sleep(HANDOFF_MS)
                            break
                        }
                    }
                } finally {
                    runCatching { record.stop() }
                    record.release()
                }
            }
        }
    }

    @SuppressLint("MissingPermission") // проверено в onStartCommand
    private fun openMic(): AudioRecord? {
        val min = AudioRecord.getMinBufferSize(WakeWordEngine.SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        if (min <= 0) return null
        val record = try {
            // VOICE_RECOGNITION: без АРУ и шумодава телефонного режима — лучше слышно издалека
            AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, WakeWordEngine.SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, maxOf(min, WakeWordEngine.SAMPLE_RATE))
        } catch (e: RuntimeException) {
            Log.w(TAG, "mic unavailable", e)
            return null
        }
        if (record.state != AudioRecord.STATE_INITIALIZED) {
            record.release()
            return null
        }
        return try {
            record.startRecording()
            if (record.recordingState == AudioRecord.RECORDSTATE_RECORDING) record else { record.release(); null }
        } catch (e: IllegalStateException) {
            record.release()
            null
        }
    }

    private fun silenced(record: AudioRecord): Boolean =
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && record.activeRecordingConfiguration?.isClientSilenced == true

    /** Микрофон свободен: нет разговора по «Эй, Мика», нет звонка и никто (в том числе наш голосовой разговор) не пишет [FREE_FOR_MS] подряд. */
    private var busySince = 0L
    private fun micFree(audio: AudioManager): Boolean {
        val now = SystemClock.elapsedRealtime()
        if (WakeCall.live || audio.mode != AudioManager.MODE_NORMAL || audio.activeRecordingConfigurations.isNotEmpty()) busySince = now
        return now - busySince >= FREE_FOR_MS
    }

    private fun stopEverything() {
        running = false
        _status.value = Status.Off
        worker = null
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        running = false
        _status.value = Status.Off
        super.onDestroy()
    }

    private fun notification(): Notification {
        val manager = checkNotNull(getSystemService(NotificationManager::class.java))
        manager.createNotificationChannel(NotificationChannel(CHANNEL, "«Эй, Мика»", NotificationManager.IMPORTANCE_MIN).apply {
            setSound(null, null)
            enableVibration(false)
            setShowBadge(false)
        })
        val open = PendingIntent.getActivity(
            this, NOTIFICATION_ID, Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val stop = PendingIntent.getService(
            this, NOTIFICATION_ID, Intent(this, WakeWordService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle("Слушаю «Эй, Мика»")
            .setContentText("Микрофон не записывается и не уходит из телефона")
            .setContentIntent(open)
            .setOngoing(true)
            .setVisibility(Notification.VISIBILITY_SECRET)
            .apply {
                if (Build.VERSION.SDK_INT >= 31) setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
                addAction(Notification.Action.Builder(null, "Выключить", stop).build())
            }
            .build()
    }

    enum class Status { Off, Listening, MicBusy }

    companion object {
        private val _status = MutableStateFlow(Status.Off)
        /** Для экрана настроек: слушает ли сейчас и сколько раз сработало с запуска процесса. */
        val status: StateFlow<Status> = _status.asStateFlow()
        private val _hits = MutableStateFlow(0)
        val hits: StateFlow<Int> = _hits.asStateFlow()

        private const val TAG = "MikaWake"
        private const val CHANNEL = "mika_plus_wake"
        private const val NOTIFICATION_ID = 90_301
        private const val ACTION_STOP = "com.wangzan101.mika.plus.wake.STOP"
        private const val DEBOUNCE_MS = 2_000L
        private const val HANDOFF_MS = 1_500L
        private const val FREE_FOR_MS = 2_500L
        private const val POLL_MS = 500L
        private const val RETRY_MS = 3_000L

        /** Поднять сервис, если «Эй, Мика» включена. Звать, пока Mika на экране (ограничение Android 14+). */
        fun start(context: Context) {
            if (!PlusPrefs.get(context).wakeWord()) return
            // без микрофона сервис не смог бы стать foreground, а остановка foreground-сервиса до startForeground
            // роняет весь процесс (ForegroundServiceDidNotStartInTimeException) — поэтому не поднимаем его вовсе
            if (context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) return
            runCatching { context.startForegroundService(Intent(context, WakeWordService::class.java)) }
                .onFailure { Log.w(TAG, "start refused", it) }
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, WakeWordService::class.java))
        }

        /** Чувствительность поменялась: перезапустить, чтобы распознаватель взял новые пороги. */
        fun restart(context: Context) {
            stop(context)
            start(context)
        }
    }
}
