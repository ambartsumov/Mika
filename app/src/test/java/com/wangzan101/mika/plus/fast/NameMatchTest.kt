package com.wangzan101.mika.plus.fast

import com.wangzan101.mika.plus.fast.FastIntent.OpenApp
import com.wangzan101.mika.plus.fast.FastIntent.Setting
import com.wangzan101.mika.plus.fast.FastIntent.SettingKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class NameMatchTest {
    private val contacts = listOf("Мама", "Папа", "Артём Петров", "Артём Сидоров", "Дмитрий Ковалёв", "Саша Работа", "Alexey Smirnov", "Пиццерия Додо")

    private fun pick(s: String) = NameMatch.pick(s, contacts, { it })

    private fun one(s: String) = (pick(s) as? NameMatch.Pick.One)?.hit?.item

    @Test fun casesAndNicknames() {
        assertEquals("Мама", one("маме"))
        assertEquals("Папа", one("папе"))
        assertEquals("Дмитрий Ковалёв", one("диме"))
        assertEquals("Дмитрий Ковалёв", one("ковалеву"))
        assertEquals("Саша Работа", one("саше"))
        assertEquals("Alexey Smirnov", one("алексею смирнову"))
        assertEquals("Alexey Smirnov", one("лёше"))
        assertEquals("Артём Петров", one("артёму петрову"))
        assertEquals("Пиццерия Додо", one("в додо"))
    }

    @Test fun ambiguousAsksAndUnknownIsNone() {
        val p = pick("артёму")
        assertTrue(p.toString(), p is NameMatch.Pick.Ask)
        assertEquals(setOf("Артём Петров", "Артём Сидоров"), (p as NameMatch.Pick.Ask).options.map { it.item }.toSet())
        assertEquals(NameMatch.Pick.None, pick("зинаиде"))
    }

    @Test fun followUpChoice() {
        val opts = listOf("Артём Петров", "Артём Сидоров")
        assertEquals(0, NameMatch.choose("первому", opts))
        assertEquals(1, NameMatch.choose("второму", opts))
        assertEquals(1, NameMatch.choose("Сидорову", opts))
        assertEquals(0, NameMatch.choose("Петрову звони", opts))
        assertEquals(NameMatch.CANCEL, NameMatch.choose("никому, отмена", opts))
        assertEquals(null, NameMatch.choose("какая погода завтра", opts))
    }

    @Test fun appsAndSettingsParse() {
        assertEquals(OpenApp("телеграм"), FastIntent.parse("открой телеграм"))
        assertEquals(OpenApp("ютуб"), FastIntent.parse("Эй Мика, запусти ютуб"))
        assertEquals(Setting(SettingKind.Wifi, true), FastIntent.parse("включи вайфай"))
        assertEquals(Setting(SettingKind.Bluetooth, false), FastIntent.parse("выключи блютуз"))
        assertEquals(Setting(SettingKind.DoNotDisturb, true), FastIntent.parse("включи режим не беспокоить"))
        assertEquals(Setting(SettingKind.Camera, null), FastIntent.parse("открой камеру"))
        assertEquals(Setting(SettingKind.BrightnessUp, null), FastIntent.parse("сделай ярче"))
        assertEquals(FastIntent.PlayMusic("скриптонит"), FastIntent.parse("включи скриптонит"))
    }

    @Test fun appLabels() {
        val apps = listOf("Telegram", "Telegram X", "YouTube", "YouTube Music", "Instagram", "Камера")
        assertEquals("YouTube", (NameMatch.pick("YouTube", apps, { it }) as NameMatch.Pick.One).hit.item)
        assertEquals("Instagram", (NameMatch.pick("инстаграм", apps, { it }) as NameMatch.Pick.One).hit.item)
    }

    @Test fun voiceNotes() {
        assertEquals(FastIntent.VoiceNote("маме", "Буду через десять минут, не волнуйся."), FastIntent.parse("Эй, Мика, отправь голосовое маме, что буду через десять минут, не волнуйся."))
        assertEquals(FastIntent.VoiceNote(null, "Всем привет! Это Джарвис."), FastIntent.parse("запиши голосовое: всем привет! Это Джарвис."))
    }
}
