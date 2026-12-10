package com.wangzan101.mika.plus.fast

import android.Manifest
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
import android.util.Log
import android.view.KeyEvent
import com.wangzan101.mika.core.agent.Turn
import com.wangzan101.mika.core.frontdesk.DeskBrain
import com.wangzan101.mika.core.frontdesk.ReplyContext
import kotlinx.serialization.json.JsonObject
import java.time.LocalTime

/**
 * Выполняет [FastIntent] на телефоне и возвращает короткую фразу для ответа голосом; null — не вышло,
 * тогда фраза уходит модели как обычно.
 */
class FastCommands(private val context: Context) {
    fun run(intent: FastIntent): String? = runCatching { exec(intent) }
        .onFailure { Log.w(TAG, "fast command failed: $intent", it) }
        .getOrNull()

    @Suppress("ReturnCount") // «не вышло» в середине ветки — сразу null
    private fun exec(i: FastIntent): String? { return when (i) {
        is FastIntent.Alarm -> {
            start(Intent(AlarmClock.ACTION_SET_ALARM)
                .putExtra(AlarmClock.EXTRA_HOUR, i.hour).putExtra(AlarmClock.EXTRA_MINUTES, i.minute)
                .putExtra(AlarmClock.EXTRA_SKIP_UI, true))
            "Будильник на ${i.hour}:${"%02d".format(i.minute)}."
        }
        is FastIntent.Timer -> {
            start(Intent(AlarmClock.ACTION_SET_TIMER).putExtra(AlarmClock.EXTRA_LENGTH, i.seconds).putExtra(AlarmClock.EXTRA_SKIP_UI, true))
            "Таймер на ${duration(i.seconds)}."
        }
        is FastIntent.Torch -> {
            val cam = context.getSystemService(CameraManager::class.java)
            val id = cam.cameraIdList.firstOrNull { cam.getCameraCharacteristics(it).get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true }
                ?: return null
            cam.setTorchMode(id, i.on)
            if (i.on) "Включила." else "Выключила."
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
            if (i.step == FastIntent.VolumeStep.Mute) "Без звука." else "Готово."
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
            "Ок."
        }
        is FastIntent.PlayMusic -> {
            start(Intent(MediaStore.INTENT_ACTION_MEDIA_PLAY_FROM_SEARCH)
                .putExtra(MediaStore.EXTRA_MEDIA_FOCUS, "vnd.android.cursor.item/*")
                .putExtra(SearchManager.QUERY, i.query))
            "Включаю ${i.query}."
        }
        is FastIntent.Call -> {
            val (name, number) = contact(i.name) ?: return null
            if (context.checkSelfPermission(Manifest.permission.CALL_PHONE) != PackageManager.PERMISSION_GRANTED) return null
            start(Intent(Intent.ACTION_CALL, Uri.fromParts("tel", number, null)))
            "Звоню: $name."
        }
        FastIntent.Time -> LocalTime.now().let { "Сейчас ${it.hour}:${"%02d".format(it.minute)}." }
        FastIntent.Battery -> {
            val pct = context.getSystemService(BatteryManager::class.java).getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
            "Заряд $pct процентов."
        }
    } }

    private fun start(intent: Intent) = context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))

    /**
     * Контакт по тому, как его назвали голосом: «маме» → «Мама», «диме» → «Дима». Совпадение по началу слова
     * без последних 1–2 букв (падежи); несколько подходящих — null, пусть уточняет модель.
     */
    private fun contact(spoken: String): Pair<String, String>? {
        if (context.checkSelfPermission(Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) return null
        val stem = spoken.lowercase().trim().let { if (it.length > 4) it.dropLast(2) else if (it.length > 3) it.dropLast(1) else it }
        val found = mutableMapOf<String, String>()
        context.contentResolver.query(
            ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
            arrayOf(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME, ContactsContract.CommonDataKinds.Phone.NUMBER, ContactsContract.CommonDataKinds.Phone.IS_SUPER_PRIMARY),
            null, null, null,
        )?.use { c ->
            while (c.moveToNext()) {
                val name = c.getString(0) ?: continue
                val number = c.getString(1) ?: continue
                if (name.lowercase().split(' ', '-').any { it.startsWith(stem) }) {
                    if (name !in found || c.getInt(2) == 1) found[name] = number
                }
            }
        }
        return found.entries.singleOrNull()?.toPair()
    }

    private fun duration(seconds: Int): String {
        val h = seconds / 3600
        val m = seconds % 3600 / 60
        val s = seconds % 60
        return listOfNotNull(
            h.takeIf { it > 0 }?.let { "$it ч" }, m.takeIf { it > 0 }?.let { "$it мин" }, s.takeIf { it > 0 }?.let { "$it сек" },
        ).joinToString(" ")
    }

    private companion object { const val TAG = "MikaFast" }
}

/**
 * Обёртка над мозгом голосового разговора: фразу, которую телефон может выполнить сам ([FastIntent]), выполняем
 * мгновенно и отвечаем коротко; всё остальное — как раньше, модели. Выполненное записываем в историю модели,
 * чтобы следующий ответ знал, что уже сделано.
 */
class FastBrain(private val inner: DeskBrain, private val commands: FastCommands) : DeskBrain by inner {
    override suspend fun reply(userText: String, ctx: ReplyContext) {
        val intent = FastIntent.parse(userText)
        val answer = intent?.let(commands::run)
        if (answer == null) return inner.reply(userText, ctx)
        ctx.say(answer)
        inner.remember("[$userText → выполнено на телефоне] $answer")
    }

    override suspend fun lateResult(name: String, result: JsonObject, ctx: ReplyContext) = inner.lateResult(name, result, ctx)
    override suspend fun notice(text: String, ctx: ReplyContext) = inner.notice(text, ctx)
    override fun remember(assistantText: String) = inner.remember(assistantText)
    override fun seed(prior: List<Turn>) = inner.seed(prior)

    companion object {
        /** Только для разговора с самим владельцем; в звонках с другими людьми команды телефона не выполняем. */
        fun wrap(context: Context, ownerTalking: Boolean, brain: DeskBrain): DeskBrain =
            if (ownerTalking) FastBrain(brain, FastCommands(context.applicationContext)) else brain
    }
}
