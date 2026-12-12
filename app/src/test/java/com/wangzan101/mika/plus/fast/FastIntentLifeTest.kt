package com.wangzan101.mika.plus.fast

import com.wangzan101.mika.plus.fast.FastIntent.Brief
import com.wangzan101.mika.plus.fast.FastIntent.Calc
import com.wangzan101.mika.plus.fast.FastIntent.Convert
import com.wangzan101.mika.plus.fast.FastIntent.DaysUntil
import com.wangzan101.mika.plus.fast.FastIntent.InfoKind
import com.wangzan101.mika.plus.fast.FastIntent.PhoneInfo
import com.wangzan101.mika.plus.fast.FastIntent.Stream
import com.wangzan101.mika.plus.fast.FastIntent.StreamVolume
import com.wangzan101.mika.plus.fast.FastIntent.Taxi
import com.wangzan101.mika.plus.fast.FastIntent.TimeIn
import com.wangzan101.mika.plus.fast.FastIntent.TimeUntil
import com.wangzan101.mika.plus.fast.FastIntent.Timer
import com.wangzan101.mika.plus.fast.FastIntent.Translate
import com.wangzan101.mika.plus.pc.PcLink
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class FastIntentLifeTest {
    private fun p(s: String) = FastIntent.parse(s)

    @Test fun taxi() {
        assertEquals(Taxi("до аэропорта через Пасаж и потом домой"), p("Мика, закажи такси до аэропорта через Пасаж и потом домой"))
        assertEquals(Taxi(""), p("вызови такси"))
        assertEquals(Taxi("в KLCC, тариф comfort"), p("закажи мне такси в KLCC, тариф comfort"))
    }

    @Test fun brief() {
        assertEquals(Brief(), p("утренняя сводка"))
        assertEquals(Brief(), p("что я пропустил"))
        assertEquals(Brief(8, 0), p("присылай сводку каждое утро"))
        assertEquals(Brief(7, 30), p("присылай сводку каждый день в 7:30"))
        assertEquals(Brief(off = true), p("выключи утреннюю сводку"))
    }

    @Test fun phoneFacts() {
        assertEquals(PhoneInfo(InfoKind.Storage), p("сколько места на телефоне"))
        assertEquals(PhoneInfo(InfoKind.Ram), p("сколько оперативки"))
        assertEquals(PhoneInfo(InfoKind.Android), p("какая версия андроида"))
        assertEquals(PhoneInfo(InfoKind.WhereAmI), p("где я"))
        assertEquals(PhoneInfo(InfoKind.WhoCalled), p("кто мне звонил"))
        assertEquals(PhoneInfo(InfoKind.LastSms), p("прочитай последнее смс"))
        assertEquals(PhoneInfo(InfoKind.Wifi), p("к какому вайфаю подключен"))
        assertEquals(FastIntent.Redial, p("перезвони"))
        assertEquals(FastIntent.LastPhoto, p("покажи последнее фото"))
        assertEquals(FastIntent.Repeat, p("повтори"))
    }

    @Test fun clocksAndUnits() {
        assertEquals(TimeIn("москве", "Europe/Moscow"), p("который час в москве"))
        assertEquals(TimeIn("ашхабаде", "Asia/Ashgabat"), p("сколько времени в ашхабаде"))
        assertEquals(Convert(10.0, "mi", "km"), p("сколько будет 10 миль в километрах"))
        assertEquals(Convert(100.0, "f", "c"), p("100 фаренгейт в цельсиях"))
        assertEquals(Convert(5.0, "kg", "lb"), p("переведи 5 кг в фунты"))
        assertEquals(DaysUntil(1, 1, "Нового года"), p("сколько дней до нового года"))
        assertEquals(DaysUntil(3, 8, "8 марта"), p("сколько дней до 8 марта"))
        assertEquals(TimeUntil(18, 30), p("сколько осталось до 18:30"))
        assertEquals(Calc(300.0, '/', 3.0), p("раздели 300 на троих"))
        assertEquals(Calc(2.0, '^', 10.0), p("сколько будет 2 в степени 10"))
        assertEquals(Calc(144.0, 'r', 0.0), p("корень из 144"))
    }

    @Test fun misc() {
        assertEquals(Translate("Где ближайшее метро", "en"), p("переведи Где ближайшее метро на английский"))
        assertEquals(StreamVolume(Stream.Ring, 100), p("громкость звонка на максимум"))
        assertEquals(StreamVolume(Stream.Alarm, 50), p("громкость будильника на 50 процентов"))
        assertEquals(Timer(180), p("таймер для чая"))
        assertEquals(Timer(360), p("яйца всмятку"))
        assertEquals(Timer(1500), p("помидор"))
    }

    @Test fun pcTarget() {
        assertEquals("компе", PcLink.target("на компе пауза")?.word)
        assertEquals("рабочем", PcLink.target("Мика, на рабочем что обучается")?.word)
        assertEquals("маке", PcLink.target("на маке открой загрузки")?.word)
        assertNull(PcLink.target("напомни купить хлеб"))
        assertNull(PcLink.target("наконец-то"))
    }

    @Test fun stillModel() {
        for (q in listOf("переведи мне эту статью", "сколько стоит такси до аэропорта", "как дела в москве", "где мои ключи",
            "сколько людей живет в лондоне", "расскажи про погоду в токио")) {
            val r = p(q)
            assertNull("$q → $r", r.takeUnless { it is FastIntent.OpenApp })
        }
    }
}
