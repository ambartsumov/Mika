package com.wangzan101.mika.plus

import android.app.Activity
import android.app.Application
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.core.util.Consumer
import com.wangzan101.mika.core.net.NodeFailover
import com.wangzan101.mika.plus.wake.WakeLauncher
import com.wangzan101.mika.plus.wake.WakeWordService
import com.wangzan101.mika.settings.ProviderStore
import com.wangzan101.mika.ui.MainActivity

/**
 * Mika Plus: единственная точка подключения к коду автора (одна строка в MikaApp.onCreate).
 * Всё остальное — через колбэки жизненного цикла окон, чтобы при обновлениях автора правок в его файлах было минимум.
 */
object Plus {
    fun install(app: Application) {
        (app as? com.wangzan101.mika.MikaApp)?.let { mika ->
            runCatching { PlusPersona.seed(mika) }
            PlusPlugin.ensureInstalled(mika)
        }
        app.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {
                if (activity !is MainActivity) return
                WakeLauncher.onActivityIntent(activity, activity.intent)
                (activity as ComponentActivity).addOnNewIntentListener(Consumer<Intent> { WakeLauncher.onActivityIntent(activity, it) })
            }

            override fun onActivityResumed(activity: Activity) {
                if (activity !is MainActivity) return
                // Android 14+: микрофонный сервис поднимается только пока Mika на экране
                WakeWordService.start(activity)
                // соединения к CheapRouter открываем заранее: первый запрос не ждёт TLS-рукопожатия
                NodeFailover.cheapRouter.prewarm(ProviderStore.modelHttp)
                // голоса Джарвиса докачиваются сами по Wi-Fi, если их ещё нет
                com.wangzan101.mika.plus.tts.VoiceDownloads.autoFetch(activity)
                // факты о владельце из других ассистентов (файлы в files/import) — в память
                MemoryImport.runOnce(activity)
            }

            override fun onActivityStopped(activity: Activity) {
                if (activity is MainActivity) WakeLauncher.onActivityStop(activity)
            }

            override fun onActivityStarted(activity: Activity) = Unit
            override fun onActivityPaused(activity: Activity) = Unit
            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
            override fun onActivityDestroyed(activity: Activity) = Unit
        })
    }
}
