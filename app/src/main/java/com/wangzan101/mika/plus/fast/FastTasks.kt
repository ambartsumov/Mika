package com.wangzan101.mika.plus.fast

import android.content.Context
import android.telephony.TelephonyManager
import com.wangzan101.mika.core.trigger.TriggerDefinition
import com.wangzan101.mika.core.trigger.TriggerSource
import com.wangzan101.mika.core.trigger.nextCalendarAt
import com.wangzan101.mika.task.TaskService
import com.wangzan101.mika.task.TriggerRuntime
import java.util.TimeZone
import java.util.UUID

/**
 * Длинные дела, которые фраза только запускает: такси и утренняя сводка. Они идут обычной задачей Mika
 * (на её собственном экране, телефон при этом свободен), а итог приходит в чат и уведомлением.
 */
object FastTasks {
    const val BRIEF_ID = "plus-morning-brief"

    /** Где сейчас владелец: по сети оператора, потом по SIM, потом по часовому поясу. */
    fun country(context: Context): String {
        val tm = context.getSystemService(TelephonyManager::class.java)
        val iso = listOfNotNull(tm?.networkCountryIso, tm?.simCountryIso).firstOrNull { it.isNotBlank() }?.lowercase()
        return when {
            iso == "tm" -> "tm"
            iso == "my" -> "my"
            TimeZone.getDefault().id == "Asia/Ashgabat" -> "tm"
            TimeZone.getDefault().id in setOf("Asia/Kuala_Lumpur", "Asia/Kuching") -> "my"
            else -> iso ?: "?"
        }
    }

    fun taxiGoal(request: String, country: String): String = buildString {
        appendLine("Закажи такси для владельца прямо сейчас. Он заранее разрешил заказ и оплату — не спрашивай подтверждения цены.")
        appendLine("Что он сказал: «${request.ifBlank { "просто такси" }}».")
        appendLine("Точка подачи — всегда его текущее местоположение: в приложении нажми «моё местоположение»/обновить геопозицию, не бери старый или сохранённый адрес.")
        appendLine("Если он назвал несколько точек («через», «потом», «и ещё»), добавь их как промежуточные остановки по порядку.")
        when (country) {
            "tm" -> {
                appendLine("Он в Туркменистане: заказывай только в приложении TM Express, тариф всегда «Эконом» (другой — только если он сам назвал).")
                appendLine("Конечную точку в приложении не выбирай, если можно заказать без неё; куда ехать (и все остановки) напиши водителю в комментарии к заказу: «Едем: …».")
            }
            "my" -> {
                appendLine("Он в Малайзии: открой по очереди Grab, Bolt, inDrive и gvdrive (если какое-то не установлено или не грузится — пропусти),")
                appendLine("в каждом поставь ту же подачу, назначение и остановки и запиши цену самого дешёвого тарифа и время.")
                appendLine("Закажи в приложении с самой низкой ценой, самый дешёвый тариф — если он сам не назвал приложение или тариф (тогда заказывай как сказал, без сравнения).")
                appendLine("В inDrive бери предложенную цену, не торгуйся.")
            }
            else -> appendLine("Страна не определилась (код «$country»): возьми установленное приложение такси, которым он пользуется чаще, и самый дешёвый тариф.")
        }
        appendLine("Если назначение не понять или адрес неоднозначный — задай один короткий вопрос, иначе ничего не спрашивай.")
        appendLine("Когда водитель назначен, ответь коротко текстом: приложение, тариф, цена, через сколько подача, время в пути, машина и номер; для Малайзии — строкой цены в других приложениях.")
    }

    const val BRIEF_GOAL = """Утренняя сводка для владельца — только текстом, не голосом и не звонком. Коротко, пунктами, без воды:
1) погода сегодня там, где он сейчас (по геопозиции): температура утром/днём/вечером, осадки;
2) события календаря на сегодня;
3) что важного пришло за ночь: сообщения и уведомления по приложениям (спам и рекламу пропусти), пропущенные звонки;
4) курс доллара к местной валюте (манат или ринггит — по стране, где он сейчас);
5) заряд телефона;
6) если подключены компьютеры (MCP-серверы pc-…): работают ли, что обучается на видеокарте, сколько места на диске.
Чего нет или не получилось узнать — пропусти без объяснений."""

    fun startTaxi(context: Context, request: String): String {
        val c = country(context)
        TaskService.start(context, taxiGoal(request, c), brief = "Такси")
        return when (c) {
            "tm" -> "Заказываю TM Express, эконом. Цену и время пришлю в чат."
            "my" -> "Сравниваю Grab, Bolt, inDrive и gvdrive, закажу самый дешёвый. Цену и время пришлю в чат."
            else -> "Заказываю такси, итог пришлю в чат."
        }
    }

    fun startBrief(context: Context): String {
        TaskService.start(context, BRIEF_GOAL, brief = "Сводка")
        return "Собираю сводку, пришлю в чат."
    }

    fun scheduleBrief(context: Context, hour: Int, minute: Int): String {
        val time = "%02d:%02d".format(hour, minute)
        val zone = TimeZone.getDefault().id
        TriggerRuntime.remove(context, BRIEF_ID)
        TriggerRuntime.schedule(context, TriggerDefinition(
            id = BRIEF_ID, threadId = UUID.randomUUID().toString(), goal = BRIEF_GOAL,
            nextAtMs = nextCalendarAt(time, zone, emptyList(), System.currentTimeMillis()),
            calendarTime = time, calendarZone = zone, source = TriggerSource.User,
        ))
        return "Каждый день в $time пришлю сводку текстом."
    }

    fun stopBrief(context: Context): String {
        TriggerRuntime.remove(context, BRIEF_ID)
        return "Утреннюю сводку выключил."
    }
}
