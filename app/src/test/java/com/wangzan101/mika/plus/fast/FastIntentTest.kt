package com.wangzan101.mika.plus.fast

import com.wangzan101.mika.plus.fast.FastIntent.Alarm
import com.wangzan101.mika.plus.fast.FastIntent.Call
import com.wangzan101.mika.plus.fast.FastIntent.Media
import com.wangzan101.mika.plus.fast.FastIntent.MediaKey
import com.wangzan101.mika.plus.fast.FastIntent.PlayMusic
import com.wangzan101.mika.plus.fast.FastIntent.Timer
import com.wangzan101.mika.plus.fast.FastIntent.Torch
import com.wangzan101.mika.plus.fast.FastIntent.Volume
import com.wangzan101.mika.plus.fast.FastIntent.VolumeStep
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class FastIntentTest {
    private fun p(s: String) = FastIntent.parse(s)

    @Test fun alarms() {
        assertEquals(Alarm(7, 30), p("Поставь будильник на 7:30"))
        assertEquals(Alarm(7, 30), p("Эй, Мика, поставь будильник на семь тридцать"))
        assertEquals(Alarm(7, 0), p("будильник на семь утра"))
        assertEquals(Alarm(19, 15), p("заведи будильник на семь пятнадцать вечера"))
        assertEquals(Alarm(7, 30), p("разбуди меня в половину восьмого"))
        assertEquals(Alarm(7, 45), p("будильник на без пятнадцати восемь"))
        assertEquals(Alarm(23, 5), p("будильник на 23 05"))
        assertEquals(Alarm(6, 45), p("set an alarm for 6:45"))
        assertNull(p("будильник"))
    }

    @Test fun timers() {
        assertEquals(Timer(300), p("таймер на 5 минут"))
        assertEquals(Timer(300), p("поставь таймер на пять минут"))
        assertEquals(Timer(1500), p("таймер на двадцать пять минут"))
        assertEquals(Timer(1800), p("таймер на полчаса"))
        assertEquals(Timer(5400), p("таймер на полтора часа"))
        assertEquals(Timer(3690), p("таймер на час одну минуту тридцать секунд"))
        assertEquals(Timer(60), p("засеки минуту"))
        assertEquals(Timer(600), p("set a timer for ten minutes"))
        assertNull(p("таймер"))
    }

    @Test fun torchVolumeMedia() {
        assertEquals(Torch(true), p("включи фонарик"))
        assertEquals(Torch(false), p("выключи фонарик"))
        assertEquals(Torch(true), p("фонарик"))
        assertEquals(Volume(VolumeStep.Up), p("сделай громче"))
        assertEquals(Volume(VolumeStep.Down), p("тише"))
        assertEquals(Volume(VolumeStep.Max), p("громкость на максимум"))
        assertEquals(Volume(VolumeStep.Mute), p("выключи звук"))
        assertEquals(Media(MediaKey.Next), p("следующий трек"))
        assertEquals(Media(MediaKey.Previous), p("предыдущая песня"))
        assertEquals(Media(MediaKey.Pause), p("пауза"))
        assertEquals(Media(MediaKey.Play), p("включи музыку"))
    }

    @Test fun musicAndCalls() {
        assertEquals(PlayMusic("скриптонит"), p("включи скриптонита".replace("скриптонита", "скриптонит")))
        assertEquals(PlayMusic("linkin park"), p("включи музыку linkin park"))
        assertEquals(PlayMusic("numb by linkin park"), p("play numb by linkin park"))
        assertEquals(Call("маме"), p("позвони маме"))
        assertEquals(Call("диме"), p("Мика, набери Диме"))
        assertEquals(Call("mom"), p("call mom"))
    }

    @Test fun timeAndBattery() {
        assertEquals(FastIntent.Time, p("сколько времени"))
        assertEquals(FastIntent.Time, p("который час?"))
        assertEquals(FastIntent.Battery, p("сколько заряда"))
        assertEquals(FastIntent.Battery, p("заряд батареи"))
    }

    /** Всё, что похоже на команду, но требует думать, уходит модели. */
    @Test fun leavesTheRestToTheModel() {
        assertNull(p("напиши Диме что я опоздаю на десять минут"))
        assertNull(p("какая погода завтра"))
        assertNull(p("включи режим полёта"))
        assertNull(p("включи вайфай"))
        assertNull(p("расскажи что нового в телеграме и поставь будильник если завтра пара в восемь утра"))
        assertNull(p("позвони в пиццерию рядом с домом и закажи пиццу"))
        assertNull(p(""))
    }
}
