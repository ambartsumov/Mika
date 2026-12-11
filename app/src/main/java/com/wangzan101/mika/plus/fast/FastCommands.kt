package com.wangzan101.mika.plus.fast

import android.Manifest
import android.app.NotificationManager
import android.app.SearchManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.AudioManager
import android.net.Uri
import android.os.BatteryManager
import android.provider.AlarmClock
import android.provider.ContactsContract
import android.provider.MediaStore
import android.provider.Settings
import android.util.Log
import android.view.KeyEvent
import com.wangzan101.mika.core.agent.Turn
import com.wangzan101.mika.plus.fast.FastIntent.SettingKind
import com.wangzan101.mika.core.frontdesk.DeskBrain
import com.wangzan101.mika.core.frontdesk.ReplyContext
import kotlinx.serialization.json.JsonObject
import java.time.LocalTime

/**
 * Выполняет [FastIntent] на телефоне без сети и возвращает, что сказать: [Outcome.Done] — сделано, [Outcome.Ask] —
 * нужно уточнить (несколько похожих контактов или приложений); null — не вышло, тогда фраза уходит модели.
 */
class FastCommands(private val context: Context) {
    sealed interface Outcome {
        data class Done(val say: String) : Outcome
        /** Вопрос «какой именно?»; [options] — подписи вариантов, [act] выполняет выбранный и возвращает фразу. */
        data class Ask(val question: String, val options: List<String>, val act: (Int) -> String?) : Outcome
    }

    fun run(intent: FastIntent): Outcome? = runCatching { exec(intent) }
        .onFailure { Log.w(TAG, "fast command failed: $intent", it) }
        .getOrNull()

    @Suppress("ReturnCount", "CyclomaticComplexMethod") // «не вышло» в середине ветки — сразу null
    private fun exec(i: FastIntent): Outcome? { return when (i) {
        is FastIntent.Alarm -> {
            start(Intent(AlarmClock.ACTION_SET_ALARM)
                .putExtra(AlarmClock.EXTRA_HOUR, i.hour).putExtra(AlarmClock.EXTRA_MINUTES, i.minute)
                .putExtra(AlarmClock.EXTRA_SKIP_UI, true))
            done("Будильник на ${i.hour}:${"%02d".format(i.minute)}.")
        }
        is FastIntent.Timer -> {
            start(Intent(AlarmClock.ACTION_SET_TIMER).putExtra(AlarmClock.EXTRA_LENGTH, i.seconds).putExtra(AlarmClock.EXTRA_SKIP_UI, true))
            done("Таймер на ${duration(i.seconds)}.")
        }
        is FastIntent.Torch -> {
            val cam = context.getSystemService(CameraManager::class.java)
            val id = cam.cameraIdList.firstOrNull { cam.getCameraCharacteristics(it).get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true }
                ?: return null
            cam.setTorchMode(id, i.on)
            done(if (i.on) "Фонарик включён." else "Фонарик выключен.")
        }
        is FastIntent.Volume -> {
            val audio = context.getSystemService(AudioManager::class.java)
            val s = AudioManager.STREAM_MUSIC
            when (i.step) {
                FastIntent.VolumeStep.Up -> repeat(2) { audio.adjustStreamVolume(s, AudioManager.ADJUST_RAISE, 0) }
                FastIntent.VolumeStep.Down -> repeat(2) { audio.adjustStreamVolume(s, AudioManager.ADJUST_LOWER, 0) }
                FastIntent.VolumeStep.Mute -> audio.adjustStreamVolume(s, AudioManager.ADJUST_MUTE, 0)
                FastIntent.VolumeStep.Max -> audio.setStreamVolume(s, audio.getStreamMaxVolume(s), 0)
            }
            done(if (i.step == FastIntent.VolumeStep.Mute) "Без звука." else "Готово.")
        }
        is FastIntent.Media -> {
            val code = when (i.key) {
                FastIntent.MediaKey.Play -> KeyEvent.KEYCODE_MEDIA_PLAY
                FastIntent.MediaKey.Pause -> KeyEvent.KEYCODE_MEDIA_PAUSE
                FastIntent.MediaKey.Next -> KeyEvent.KEYCODE_MEDIA_NEXT
                FastIntent.MediaKey.Previous -> KeyEvent.KEYCODE_MEDIA_PREVIOUS
            }
            val audio = context.getSystemService(AudioManager::class.java)
            audio.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, code))
            audio.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, code))
            // ответ голосом поверх музыки не нужен: короткое «ок» и всё
            done("Ок.")
        }
        is FastIntent.PlayMusic -> {
            start(Intent(MediaStore.INTENT_ACTION_MEDIA_PLAY_FROM_SEARCH)
                .putExtra(MediaStore.EXTRA_MEDIA_FOCUS, "vnd.android.cursor.item/*")
                .putExtra(SearchManager.QUERY, i.query))
            done("Включаю ${i.query}.")
        }
        is FastIntent.Call -> call(i.name)
        is FastIntent.OpenApp -> openApp(i.name)
        is FastIntent.Setting -> setting(i)
        is FastIntent.VoiceNote -> {
            if (!com.wangzan101.mika.plus.tts.VoiceNote.share(context, i.text)) return done("Голос Джарвиса ещё не скачан: открой Mika Plus в настройках.")
            done(if (i.to != null) "Голосовое готово, выбери чат: ${i.to}." else "Голосовое готово, выбери, куда отправить.")
        }
        FastIntent.Time -> LocalTime.now().let { done("Сейчас ${it.hour}:${"%02d".format(it.minute)}.") }
        FastIntent.Battery -> {
            val pct = context.getSystemService(BatteryManager::class.java).getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
            done("Заряд $pct процентов.")
        }
    } }

    private fun done(say: String) = Outcome.Done(say)

    private fun start(intent: Intent) = context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))

    // ---- звонки ----

    private data class Contact(val name: String, val number: String)

    private fun call(spoken: String): Outcome? {
        if (!granted(Manifest.permission.READ_CONTACTS) || !granted(Manifest.permission.CALL_PHONE)) return null
        val all = contacts()
        return when (val p = NameMatch.pick(spoken, all, { it.name })) {
            is NameMatch.Pick.One -> dial(p.hit.item)
            is NameMatch.Pick.Ask -> {
                val opts = p.options.map { it.item }
                Outcome.Ask("Кому именно: ${opts.joinToString(", ", limit = 4) { it.name }}?", opts.map { it.name }) { k ->
                    (dial(opts[k]) as? Outcome.Done)?.say
                }
            }
            NameMatch.Pick.None -> done("Не нашёл «$spoken» в контактах.")
        }
    }

    private fun dial(c: Contact): Outcome {
        start(Intent(Intent.ACTION_CALL, Uri.fromParts("tel", c.number, null)))
        return done("Звоню: ${c.name}.")
    }

    /** Все контакты с номером; у кого несколько номеров — основной (IS_SUPER_PRIMARY) или первый. */
    private fun contacts(): List<Contact> {
        val found = linkedMapOf<String, String>()
        context.contentResolver.query(
            ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
            arrayOf(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME, ContactsContract.CommonDataKinds.Phone.NUMBER, ContactsContract.CommonDataKinds.Phone.IS_SUPER_PRIMARY),
            null, null, null,
        )?.use { c ->
            while (c.moveToNext()) {
                val name = c.getString(0) ?: continue
                val number = c.getString(1) ?: continue
                if (name !in found || c.getInt(2) == 1) found[name] = number
            }
        }
        return found.map { Contact(it.key, it.value) }
    }

    // ---- приложения ----

    private data class App(val label: String, val pkg: String)

    private fun openApp(spoken: String): Outcome? {
        val pm = context.packageManager
        val apps = pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
            .map { App(it.loadLabel(pm).toString(), it.activityInfo.packageName) }
            .distinctBy { it.pkg }
        val query = appAliases[NameMatch.norm(spoken)] ?: spoken
        // псевдоним может указывать прямо на пакет («тг» → org.telegram.messenger)
        apps.firstOrNull { it.pkg == query }?.let { return launch(it) }
        return when (val p = NameMatch.pick(query, apps, { it.label })) {
            is NameMatch.Pick.One -> launch(p.hit.item)
            is NameMatch.Pick.Ask -> {
                val opts = p.options.map { it.item }
                Outcome.Ask("Какое: ${opts.joinToString(", ") { it.label }}?", opts.map { it.label }) { k ->
                    (launch(opts[k]) as? Outcome.Done)?.say
                }
            }
            NameMatch.Pick.None -> null // не приложение — может, «открой сайт…»: пусть решает модель
        }
    }

    private fun launch(app: App): Outcome? {
        val intent = context.packageManager.getLaunchIntentForPackage(app.pkg) ?: return null
        start(intent)
        return done("Открываю ${app.label}.")
    }

    // ---- настройки ----

    @Suppress("ReturnCount")
    private fun setting(s: FastIntent.Setting): Outcome? {
        return when (s.kind) {
            SettingKind.Camera -> { start(Intent(MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA)); done("Камера.") }
            SettingKind.BrightnessUp, SettingKind.BrightnessDown -> brightness(s.kind == SettingKind.BrightnessUp)
            SettingKind.DoNotDisturb -> {
                val nm = context.getSystemService(NotificationManager::class.java)
                if (!nm.isNotificationPolicyAccessGranted) {
                    start(Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS))
                    return done("Разреши Мике доступ к режиму «Не беспокоить», и дальше буду переключать сам.")
                }
                val on = s.on ?: (nm.currentInterruptionFilter == NotificationManager.INTERRUPTION_FILTER_ALL)
                nm.setInterruptionFilter(if (on) NotificationManager.INTERRUPTION_FILTER_PRIORITY else NotificationManager.INTERRUPTION_FILTER_ALL)
                done(if (on) "Не беспокоить включено." else "Не беспокоить выключено.")
            }
            // Android 10+ не даёт приложениям переключать эти тумблеры сами: открываем панель, где это одно касание
            SettingKind.Wifi -> panel(Settings.Panel.ACTION_WIFI, "Wi-Fi")
            SettingKind.MobileData -> panel(Settings.Panel.ACTION_INTERNET_CONNECTIVITY, "интернет")
            SettingKind.Nfc -> panel(Settings.Panel.ACTION_NFC, "NFC")
            SettingKind.Bluetooth -> panel(Settings.ACTION_BLUETOOTH_SETTINGS, "Bluetooth")
            SettingKind.Airplane -> panel(Settings.ACTION_AIRPLANE_MODE_SETTINGS, "режим полёта")
            SettingKind.Location -> panel(Settings.ACTION_LOCATION_SOURCE_SETTINGS, "геолокацию")
            SettingKind.Hotspot -> panel(Settings.ACTION_WIRELESS_SETTINGS, "точку доступа")
        }
    }

    private fun panel(action: String, what: String): Outcome {
        start(Intent(action))
        return done("Открыл $what.")
    }

    private fun brightness(up: Boolean): Outcome {
        val cr = context.contentResolver
        if (!Settings.System.canWrite(context)) {
            start(Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS, Uri.parse("package:${context.packageName}")))
            return done("Разреши Мике менять настройки, и дальше яркость буду менять сам.")
        }
        Settings.System.putInt(cr, Settings.System.SCREEN_BRIGHTNESS_MODE, Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL)
        val cur = Settings.System.getInt(cr, Settings.System.SCREEN_BRIGHTNESS, 128)
        Settings.System.putInt(cr, Settings.System.SCREEN_BRIGHTNESS, (cur + if (up) 64 else -64).coerceIn(10, 255))
        return done(if (up) "Ярче." else "Темнее.")
    }

    private fun granted(p: String) = context.checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED

    private fun duration(seconds: Int): String {
        val h = seconds / 3600
        val m = seconds % 3600 / 60
        val s = seconds % 60
        return listOfNotNull(
            h.takeIf { it > 0 }?.let { "$it ч" }, m.takeIf { it > 0 }?.let { "$it мин" }, s.takeIf { it > 0 }?.let { "$it сек" },
        ).joinToString(" ")
    }

    private companion object {
        const val TAG = "MikaFast"

        /** Как приложения называют голосом → подпись или пакет. */
        val appAliases = mapOf(
            "тг" to "org.telegram.messenger", "телега" to "org.telegram.messenger", "телеграм" to "Telegram", "телеграмм" to "Telegram",
            "инста" to "com.instagram.android", "инстаграм" to "Instagram", "инстаграмм" to "Instagram",
            "ватсап" to "com.whatsapp", "вотсап" to "com.whatsapp", "вацап" to "com.whatsapp",
            "ютуб" to "YouTube", "ютюб" to "YouTube", "ютубчик" to "YouTube", "ютуб музыку" to "YouTube Music",
            "хром" to "Chrome", "браузер" to "Chrome", "карты" to "Maps", "гугл карты" to "Maps", "почту" to "Gmail", "почта" to "Gmail",
            "вк" to "com.vkontakte.android", "вконтакте" to "VK", "тикток" to "TikTok", "спотифай" to "Spotify",
            "настройки" to "Settings", "калькулятор" to "Calculator", "галерею" to "Gallery", "галерея" to "Gallery",
            "часы" to "Clock", "календарь" to "Calendar", "сообщения" to "Messages", "смс" to "Messages", "контакты" to "Contacts",
            "файлы" to "My Files", "магазин" to "Play Store", "плей маркет" to "Play Store", "гугл плей" to "Play Store",
            "яндекс" to "Yandex", "яндекс такси" to "Yandex Go", "такси" to "Yandex Go", "заметки" to "Samsung Notes",
        )
    }
}

/**
 * Обёртка над мозгом голосового разговора: фразу, которую телефон может выполнить сам ([FastIntent]), выполняем
 * мгновенно и отвечаем коротко; всё остальное — как раньше, модели. Выполненное записываем в историю модели,
 * чтобы следующий ответ знал, что уже сделано.
 */
class FastBrain(private val inner: DeskBrain, private val commands: FastCommands) : DeskBrain by inner {
    /** Ждём ответа на «кому именно?»; живёт до следующей реплики или [PENDING_MS]. */
    private var pending: FastCommands.Outcome.Ask? = null
    private var pendingAt = 0L

    override suspend fun reply(userText: String, ctx: ReplyContext) {
        pending?.takeIf { System.currentTimeMillis() - pendingAt < PENDING_MS }?.let { ask ->
            pending = null
            // сбой разбора не должен ронять разговор: фраза тогда просто идёт модели
            when (val k = runCatching { NameMatch.choose(userText, ask.options) }.getOrNull()) {
                NameMatch.CANCEL -> return say(userText, "Хорошо, отменил.", ctx)
                null -> Unit // ответ не про выбор — обычная фраза
                else -> return say(userText, ask.act(k) ?: "Не получилось.", ctx)
            }
        }
        pending = null
        val intent = runCatching { FastIntent.parse(userText) }
            .onFailure { Log.w("MikaFast", "fast intent parse failed", it) }.getOrNull()
        when (val out = intent?.let(commands::run)) {
            null -> inner.reply(userText, ctx)
            is FastCommands.Outcome.Done -> say(userText, out.say, ctx)
            is FastCommands.Outcome.Ask -> {
                pending = out
                pendingAt = System.currentTimeMillis()
                ctx.say(out.question)
                inner.remember("[$userText → уточняю] ${out.question}")
            }
        }
    }

    private suspend fun say(userText: String, answer: String, ctx: ReplyContext) {
        ctx.say(answer)
        inner.remember("[$userText → выполнено на телефоне] $answer")
    }

    override suspend fun lateResult(name: String, result: JsonObject, ctx: ReplyContext) = inner.lateResult(name, result, ctx)
    override suspend fun notice(text: String, ctx: ReplyContext) = inner.notice(text, ctx)
    override fun remember(assistantText: String) = inner.remember(assistantText)
    override fun seed(prior: List<Turn>) = inner.seed(prior)

    companion object {
        private const val PENDING_MS = 45_000L

        /** Только для разговора с самим владельцем; в звонках с другими людьми команды телефона не выполняем. */
        fun wrap(context: Context, ownerTalking: Boolean, brain: DeskBrain): DeskBrain =
            if (ownerTalking) FastBrain(brain, FastCommands(context.applicationContext)) else brain
    }
}
