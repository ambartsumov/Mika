package com.wangzan101.mika.plus.ui

import android.Manifest
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Slider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.wangzan101.mika.BuildConfig
import com.wangzan101.mika.core.net.NodeFailover
import com.wangzan101.mika.plus.PlusPrefs
import com.wangzan101.mika.plus.tts.JarvisVoices
import com.wangzan101.mika.plus.tts.VoiceDownloads
import com.wangzan101.mika.plus.wake.WakeWordService
import com.wangzan101.mika.settings.ProviderStore
import com.wangzan101.mika.ui.components.FooterNote
import com.wangzan101.mika.ui.components.GroupCard
import com.wangzan101.mika.ui.components.GroupLabel
import com.wangzan101.mika.ui.components.ListRow
import com.wangzan101.mika.ui.components.MikaSwitch
import com.wangzan101.mika.ui.components.RowChevron
import com.wangzan101.mika.ui.components.RowValue
import com.wangzan101.mika.ui.components.SubPage
import com.wangzan101.mika.ui.theme.MikaIcons
import kotlinx.coroutines.delay
import kotlin.math.roundToInt

/** Настройки Mika Plus: «Эй, Мика», узлы CheapRouter, проверка доступов. */
@Composable
fun PlusScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val prefs = remember { PlusPrefs.get(context) }
    var wakeOn by remember { mutableStateOf(prefs.wakeWord()) }
    var sensitivity by remember { mutableFloatStateOf(prefs.wakeSensitivity()) }
    val status by WakeWordService.status.collectAsState()
    val hits by WakeWordService.hits.collectAsState()
    // раз в секунду перечитываем то, о чём система не сообщает сама (разрешения, узлы)
    var tick by remember { mutableIntStateOf(0) }
    LaunchedEffect(Unit) { while (true) { delay(1_000); tick++ } }

    SubPage("Mika Plus", onBack) {
        GroupLabel("«Эй, Мика»")
        GroupCard {
            val label = "Отвечать на «Эй, Мика»"
            ListRow(MikaIcons.Mic, label, "Даже с выключенным экраном и на блокировке", first = true) {
                MikaSwitch(wakeOn, { on ->
                    wakeOn = on
                    prefs.setWakeWord(on)
                    if (on) WakeWordService.start(context) else WakeWordService.stop(context)
                }, Modifier.semantics { contentDescription = label })
            }
            ListRow(MikaIcons.Ripple, "Состояние") {
                RowValue(when (status) {
                    WakeWordService.Status.Listening -> "слушаю"
                    WakeWordService.Status.MicBusy -> "микрофон занят — жду"
                    WakeWordService.Status.Off -> if (wakeOn) "не запущено" else "выключено"
                })
            }
            ListRow(MikaIcons.Spark, "Срабатываний за сеанс", "Скажи «Эй, Мика» с разных расстояний и смотри, растёт ли счётчик") {
                RowValue(hits.toString())
            }
            ListRow(null, "Чувствительность") { RowValue("${(sensitivity * 100).roundToInt()}%") }
            Slider(
                value = sensitivity,
                onValueChange = { sensitivity = (it * 20).roundToInt() / 20f },
                onValueChangeFinished = {
                    prefs.setWakeSensitivity(sensitivity)
                    if (wakeOn) WakeWordService.restart(context)
                },
                modifier = Modifier.padding(horizontal = 16.dp).semantics { contentDescription = "Чувствительность" },
            )
        }
        FooterNote("Распознавание фразы идёт только на телефоне, звук никуда не отправляется. Пока «Эй, Мика» включена, " +
            "Android показывает зелёную точку микрофона — так система сообщает, что приложение может слышать. " +
            "Выше чувствительность — слышит тише и дальше, но чаще срабатывает зря.")

        GroupLabel("Голос Джарвиса")
        GroupCard {
            tick.let { _ -> }
            JarvisVoices.PACKS.forEachIndexed { i, pack ->
                val title = if (pack.lang == "ru") "Русский — Ruslan" else "English — Northern English Male"
                val progress = VoiceDownloads.progress[pack.lang]
                val installed = JarvisVoices.installed(context, pack.lang)
                ListRow(if (installed) MikaIcons.Check else MikaIcons.Download, title, first = i == 0,
                    onClick = if (installed || progress != null) null else ({ VoiceDownloads.start(context, pack.lang) })) {
                    RowValue(when {
                        installed -> "готов"
                        progress != null -> "${(progress * 100).roundToInt()}%"
                        VoiceDownloads.failed.contains(pack.lang) -> "ошибка, ещё раз"
                        else -> "скачать ${pack.bytes / 1_000_000} МБ"
                    })
                }
            }
            ListRow(MikaIcons.Play, "Послушать", onClick = { VoiceDownloads.preview(context) }) { RowChevron() }
            ListRow(MikaIcons.Gear, "Сделать голосом телефона", "Выбери «Джарвис (Mika Plus)» как движок синтеза", onClick = {
                runCatching { context.startActivity(Intent("com.android.settings.TTS_SETTINGS").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
            }) { RowChevron() }
        }
        FooterNote("Голос работает без интернета. В Mika: Настройки → Голос → «Системный синтез речи», и она отвечает голосом " +
            "Джарвиса. «Отправь голосовое маме, что…» — Мика озвучит текст и откроет «Поделиться».")

        GroupLabel("Доступы")
        GroupCard {
            tick.let { _ -> }
            val mic = context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
            AccessRow("Микрофон", mic, first = true) { openAppDetails(context) }
            AccessRow("Батарея без ограничений", batteryFree(context)) {
                runCatching {
                    @Suppress("BatteryLife") // приложению-ассистенту это нужно по назначению
                    context.startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:${context.packageName}")))
                }.onFailure { openAppDetails(context) }
            }
            AccessRow("Окно поверх блокировки", fullScreenAllowed(context)) {
                if (Build.VERSION.SDK_INT >= 34) runCatching {
                    context.startActivity(Intent(Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT, Uri.parse("package:${context.packageName}")))
                }.onFailure { openAppDetails(context) }
            }
            AccessRow("Режим «Не беспокоить»", context.getSystemService(NotificationManager::class.java).isNotificationPolicyAccessGranted) {
                runCatching { context.startActivity(Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS)) }
            }
            AccessRow("Менять яркость", Settings.System.canWrite(context)) {
                runCatching { context.startActivity(Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS, Uri.parse("package:${context.packageName}"))) }
            }
            AccessRow("Поверх других окон", Settings.canDrawOverlays(context)) {
                runCatching { context.startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${context.packageName}"))) }
                    .onFailure { openAppDetails(context) }
            }
        }
        FooterNote("Всё сразу можно выдать с компьютера: tools/plus/full-access.sh (нужна отладка по USB или Wi-Fi).")

        GroupLabel("CheapRouter")
        GroupCard {
            tick.let { _ -> }
            NodeFailover.cheapRouter.snapshot().forEachIndexed { i, n ->
                ListRow(MikaIcons.Globe, n.host, first = i == 0) {
                    RowValue(when {
                        n.penalized -> "сбой, обход 1 мин"
                        n.latencyMs != null -> "${n.latencyMs} мс"
                        else -> "—"
                    })
                }
            }
            ListRow(MikaIcons.Refresh, "Замерить сейчас", onClick = {
                NodeFailover.cheapRouter.prewarm(ProviderStore.modelHttp, minGapMs = 0)
            }) { RowChevron() }
        }
        FooterNote("Запросы идут на самый быстрый живой узел; если шлюз отвечает ошибкой, тот же запрос сразу уходит на следующий.")

        GroupLabel("Версия")
        GroupCard {
            ListRow(MikaIcons.Info, "Mika Plus", "Сборка автора + доработки, обновляется сама", first = true) {
                RowValue(BuildConfig.VERSION_NAME)
            }
        }
    }
}

@Composable
private fun AccessRow(title: String, ok: Boolean, first: Boolean = false, fix: () -> Unit) {
    ListRow(if (ok) MikaIcons.Check else MikaIcons.Exclaim, title, first = first, onClick = if (ok) null else fix) {
        RowValue(if (ok) "есть" else "выдать")
        if (!ok) RowChevron()
    }
}

private fun batteryFree(context: Context): Boolean =
    context.getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(context.packageName)

private fun fullScreenAllowed(context: Context): Boolean =
    Build.VERSION.SDK_INT < 34 || context.getSystemService(NotificationManager::class.java).canUseFullScreenIntent()

private fun openAppDetails(context: Context) {
    runCatching { context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}"))) }
}
