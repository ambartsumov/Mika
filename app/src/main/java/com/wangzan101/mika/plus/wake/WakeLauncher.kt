package com.wangzan101.mika.plus.wake

import android.app.Activity
import android.app.KeyguardManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.PowerManager
import android.util.Log
import com.wangzan101.mika.ui.MainActivity

/**
 * Что делать, когда прозвучало «Эй, Мика»: короткий сигнал «слушаю» и разговор в фоне с маленьким кружком у края
 * ([WakeCall]). Только если голосовой разговор не настроен — включить экран и открыть окно Mika поверх блокировки.
 *
 * Открыть окно из фона Android разрешает не всем: сначала пробуем прямо (работает, когда Mika — ассистент по
 * умолчанию или включена её служба специальных возможностей), и всегда дублируем полноэкранным уведомлением
 * категории CALL — так же будильники и звонилки выходят поверх блокировки. Окно, открытое из уведомления,
 * заменит уже открытое (singleTask), так что разговор один.
 *
 * Поверх блокировки показывается только голосовой разговор: [onActivityIntent] включает «показ на блокировке»
 * лишь для запуска с [EXTRA_WAKE], а [onActivityStop] выключает его, как только окно ушло с экрана.
 */
object WakeLauncher {
    const val EXTRA_WAKE = "plus_wake"
    private const val TAG = "MikaWake"
    private const val CHANNEL = "mika_plus_wake_open"
    private const val NOTIFICATION_ID = 90_302

    fun wake(context: Context) {
        earcon()
        // пока человек договаривает фразу, открываем соединения к CheapRouter
        com.wangzan101.mika.core.net.NodeFailover.cheapRouter.prewarm(com.wangzan101.mika.settings.ProviderStore.modelHttp, minGapMs = 0)
        // сначала — разговор в фоне с кружком у края; окно Mika только если голосовой звонок не настроен
        val background = java.util.concurrent.CompletableFuture<Boolean>()
        android.os.Handler(android.os.Looper.getMainLooper()).post {
            background.complete(runCatching { WakeCall.start(context) }.onFailure { Log.w(TAG, "background call failed", it) }.getOrDefault(false))
        }
        if (runCatching { background.get(3, java.util.concurrent.TimeUnit.SECONDS) }.getOrDefault(false)) return
        openWindow(context)
    }

    private fun openWindow(context: Context) {
        val power = context.getSystemService(PowerManager::class.java)
        @Suppress("DEPRECATION") // ACQUIRE_CAUSES_WAKEUP: единственный способ включить экран из сервиса
        power.newWakeLock(PowerManager.SCREEN_BRIGHT_WAKE_LOCK or PowerManager.ACQUIRE_CAUSES_WAKEUP, "mika:wake")
            .acquire(5_000)
        val intent = intent(context)
        runCatching { context.startActivity(intent) }.onFailure { Log.i(TAG, "direct start refused: ${it.message}") }
        fullScreen(context, intent)
    }

    private fun intent(context: Context) = Intent(context, MainActivity::class.java)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        .putExtra(MainActivity.EXTRA_OPEN_VOICE_CALL, true)
        .putExtra(EXTRA_WAKE, true)

    private fun fullScreen(context: Context, intent: Intent) {
        val manager = context.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel(CHANNEL, "Mika: ответ на «Эй, Мика»", NotificationManager.IMPORTANCE_HIGH).apply {
            setSound(null, null)
            enableVibration(false)
        })
        val pending = PendingIntent.getActivity(context, NOTIFICATION_ID, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val n = Notification.Builder(context, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle("Мика слушает")
            .setCategory(Notification.CATEGORY_CALL)
            .setFullScreenIntent(pending, true)
            .setContentIntent(pending)
            .setAutoCancel(true)
            .setTimeoutAfter(10_000)
            .build()
        runCatching { manager.notify(NOTIFICATION_ID, n) }.onFailure { Log.w(TAG, "notify failed", it) }
    }

    private fun earcon() {
        runCatching {
            val tone = ToneGenerator(AudioManager.STREAM_MUSIC, 60)
            tone.startTone(ToneGenerator.TONE_PROP_BEEP, 120)
            Thread { Thread.sleep(300); tone.release() }.start()
        }
    }

    /** Окно сейчас показано поверх блокировки нами; [seenVoicePage] — страница разговора уже открывалась. */
    @Volatile private var overLock = false
    @Volatile private var seenVoicePage = false
    /** Номер запуска по «Эй, Мика»: охрана заново отсчитывает время на открытие разговора при каждом. */
    val wakes = kotlinx.coroutines.flow.MutableStateFlow(0)

    /** Из onCreate/onNewIntent главного окна: запуск по «Эй, Мика» — показать поверх блокировки и включить экран. */
    fun onActivityIntent(activity: Activity, intent: Intent?) {
        if (intent?.getBooleanExtra(EXTRA_WAKE, false) != true) return
        intent.removeExtra(EXTRA_WAKE)
        overLock = true
        seenVoicePage = false
        wakes.value++
        activity.setShowWhenLocked(true)
        activity.setTurnScreenOn(true)
        activity.getSystemService(NotificationManager::class.java).cancel(NOTIFICATION_ID)
    }

    /** Из onStop главного окна: ушли с экрана — больше не показываемся поверх блокировки (чаты не видны без разблокировки). */
    fun onActivityStop(activity: Activity) {
        overLock = false
        activity.setShowWhenLocked(false)
        activity.setTurnScreenOn(false)
    }

    fun locked(context: Context): Boolean = context.getSystemService(KeyguardManager::class.java).isKeyguardLocked

    /**
     * Охрана экрана блокировки: пока телефон заблокирован, поверх блокировки можно только разговаривать.
     * Ушли со страницы разговора (закончили, нажали «назад», открыли чат) — окно уходит, снова экран блокировки.
     * Если страница разговора так и не открылась за [GRACE_MS] (например, голос не настроен) — тоже уходим.
     */
    fun onVoicePage(activity: Activity, showing: Boolean) {
        if (!overLock) return
        if (showing) { seenVoicePage = true; return }
        if (seenVoicePage) leaveLockScreen(activity)
    }

    fun graceExpired(activity: Activity) {
        if (overLock && !seenVoicePage) leaveLockScreen(activity)
    }

    private fun leaveLockScreen(activity: Activity) {
        overLock = false
        activity.setShowWhenLocked(false)
        activity.setTurnScreenOn(false)
        if (locked(activity)) activity.moveTaskToBack(true)
    }

    const val GRACE_MS = 6_000L
}
