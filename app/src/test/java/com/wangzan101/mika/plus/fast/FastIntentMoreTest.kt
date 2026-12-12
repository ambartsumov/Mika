package com.wangzan101.mika.plus.fast

import com.wangzan101.mika.plus.fast.FastIntent.Calc
import com.wangzan101.mika.plus.fast.FastIntent.Camera
import com.wangzan101.mika.plus.fast.FastIntent.Capture
import com.wangzan101.mika.plus.fast.FastIntent.ClockAction
import com.wangzan101.mika.plus.fast.FastIntent.ClockCmd
import com.wangzan101.mika.plus.fast.FastIntent.Dice
import com.wangzan101.mika.plus.fast.FastIntent.Nav
import com.wangzan101.mika.plus.fast.FastIntent.Navigation
import com.wangzan101.mika.plus.fast.FastIntent.Navigate
import com.wangzan101.mika.plus.fast.FastIntent.Note
import com.wangzan101.mika.plus.fast.FastIntent.OpenUrl
import com.wangzan101.mika.plus.fast.FastIntent.Page
import com.wangzan101.mika.plus.fast.FastIntent.RemindAt
import com.wangzan101.mika.plus.fast.FastIntent.RemindIn
import com.wangzan101.mika.plus.fast.FastIntent.Ringer
import com.wangzan101.mika.plus.fast.FastIntent.RingerMode
import com.wangzan101.mika.plus.fast.FastIntent.SettingsPage
import com.wangzan101.mika.plus.fast.FastIntent.Sms
import com.wangzan101.mika.plus.fast.FastIntent.VolumeLevel
import com.wangzan101.mika.plus.fast.FastIntent.WebSearch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class FastIntentMoreTest {
    private fun p(s: String) = FastIntent.parse(s)

    @Test fun reminders() {
        assertEquals(RemindIn(600, "Позвонить маме"), p("Мика, напомни мне через 10 минут позвонить маме"))
        assertEquals(RemindIn(3600, "Выключить духовку"), p("напомни через час выключить духовку"))
        assertEquals(RemindIn(1800, "Напоминание"), p("напомни через полчаса"))
        assertEquals(RemindIn(9000, "Проверить почту"), p("напомни через 2 часа 30 минут что надо проверить почту"))
        assertEquals(RemindAt(19, 0, "Позвонить маме"), p("напомни в семь вечера позвонить маме"))
        assertEquals(RemindAt(18, 30, "Выпить таблетку"), p("напомни в 18:30 выпить таблетку"))
        assertNull(p("напомни в субботу про встречу"))
    }

    @Test fun calc() {
        assertEquals(Calc(25.0, '*', 4.0), p("сколько будет 25 на 4"))
        assertEquals(Calc(25.0, '*', 4.0), p("сколько будет двадцать пять умножить на четыре"))
        assertEquals(Calc(100.0, '/', 4.0), p("сколько будет сто разделить на четыре"))
        assertEquals(Calc(125.0, '+', 30.0), p("посчитай сто двадцать пять плюс тридцать"))
        assertEquals(Calc(15.0, '%', 200.0), p("сколько будет 15 процентов от 200"))
        assertNull(p("сколько будет стоить билет"))
    }

    @Test fun phone() {
        assertEquals(FastIntent.Screenshot, p("сделай скриншот"))
        assertEquals(FastIntent.Screenshot, p("сделай снимок экрана"))
        assertEquals(FastIntent.LockScreen, p("заблокируй телефон"))
        assertEquals(Navigation(Nav.Home), p("домой"))
        assertEquals(Navigation(Nav.Notifications), p("открой уведомления"))
        assertEquals(Navigation(Nav.PowerMenu), p("выключи телефон"))
        assertEquals(RingerMode(Ringer.Silent), p("поставь беззвучный режим"))
        assertEquals(RingerMode(Ringer.Vibrate), p("на вибрацию"))
        assertEquals(RingerMode(Ringer.Normal), p("включи звук"))
        assertEquals(VolumeLevel(50), p("громкость на 50 процентов"))
        assertEquals(VolumeLevel(30), p("сделай громкость на тридцать процентов"))
        assertEquals(FastIntent.Rotation(false), p("выключи автоповорот"))
        assertEquals(SettingsPage(Page.BatterySaver), p("включи энергосбережение"))
        assertEquals(SettingsPage(Page.Developer), p("открой настройки для разработчиков"))
        assertEquals(ClockCmd(ClockAction.DismissAlarm), p("выключи будильник"))
        assertEquals(ClockCmd(ClockAction.Stopwatch), p("запусти секундомер"))
        assertEquals(Camera(Capture.Selfie), p("сделай селфи"))
        assertEquals(Camera(Capture.Video), p("сними видео"))
    }

    @Test fun webAndMaps() {
        assertEquals(Navigate("аэропорта"), p("проложи маршрут до аэропорта"))
        assertEquals(Navigate("домой"), p("поехали домой"))
        assertEquals(WebSearch("рецепт плова"), p("загугли рецепт плова"))
        assertEquals(OpenUrl("https://youtube.com"), p("открой youtube.com"))
        assertEquals(OpenUrl("https://mail.ru"), p("зайди на mail точка ru"))
        assertEquals(FastIntent.MapSearch("аптека рядом"), p("где ближайшая аптека"))
    }

    @Test fun notesAndFun() {
        assertEquals(Note("Купить молоко и хлеб"), p("Мика, запиши заметку: купить молоко и хлеб"))
        assertEquals(Note("Код от домофона 1234"), p("запиши код от домофона 1234"))
        assertEquals(FastIntent.ReadNotes, p("прочитай мои заметки"))
        assertNull(p("запомни что я люблю кофе"))
        assertNull(p("запиши голосовое маме что я опоздаю").takeIf { it is Note })
        assertEquals(FastIntent.Coin, p("подбрось монетку"))
        assertEquals(Dice(2), p("брось два кубика"))
        assertEquals(FastIntent.RandomNumber(1, 10), p("случайное число от 1 до 10"))
        assertEquals(FastIntent.Today, p("какое сегодня число"))
        assertEquals(Sms("маме", "Я задержусь"), p("напиши смс маме что я задержусь"))
        assertEquals(FastIntent.Dial("89991234567"), p("позвони на номер 8 999 123 45 67"))
    }

    @Test fun questionsStayWithModel() {
        for (q in listOf("как сделать хорошее селфи", "у тебя есть память", "что такое энергосбережение", "расскажи про сайты",
            "почему телефон быстро разряжается", "сколько будет стоить ремонт", "открой мне секрет")) {
            val r = p(q)
            assertNull("$q → $r", r.takeUnless { it is FastIntent.OpenApp })
        }
    }
}
