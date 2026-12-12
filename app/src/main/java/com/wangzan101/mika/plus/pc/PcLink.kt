package com.wangzan101.mika.plus.pc

import android.content.Context
import android.util.Log
import com.wangzan101.mika.MikaApp
import com.wangzan101.mika.plus.fast.uRegex
import com.wangzan101.mika.settings.McpServerConfig
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.concurrent.TimeUnit

/**
 * Мгновенные команды компьютерам: «на компе пауза», «на ноуте статус», «на рабочем что обучается».
 * Компьютеры — это MCP-серверы моста Mika PC (tools/plus/pc-bridge) из списка «MCP серверы»: адрес …:8765/mcp и токен там же.
 * Фразу разбирает сам компьютер (POST /cmd); не понял — null, и фраза идёт модели, у которой те же компьютеры есть как инструменты.
 */
object PcLink {
    private const val TAG = "MikaPc"

    /** «на компе …», «на ноутбуке …», «на маке …», «на рабочем …» — и к какому компьютеру. */
    private val prefix = uRegex("""^\s*(?:(?:эй[,\s]+)?(?:мика|mika)[,\s!.]*)?(на|в)\s+(компе|компьютере|ноуте|ноутбуке|маке|макбуке|рабочем|работе|пк|десктопе|домашнем)\b""")

    data class Target(val word: String, val phrase: String)

    fun target(text: String): Target? {
        val m = prefix.find(text.lowercase().replace('ё', 'е')) ?: return null
        return Target(m.groupValues[2], text)
    }

    private val http by lazy {
        OkHttpClient.Builder().connectTimeout(3, TimeUnit.SECONDS).readTimeout(20, TimeUnit.SECONDS).build()
    }

    /** Компьютеры с мостом: адрес оканчивается на :8765/mcp (так их ставит install.sh). */
    fun bridges(context: Context): List<McpServerConfig> =
        (context.applicationContext as MikaApp).mcpServers.servers.value
            .filter { it.enabled && it.url.contains(":8765/mcp") }

    /** Какой из компьютеров имел в виду: по имени в списке («Ноутбук», «Рабочий ПК», «Мак»); один — значит он. */
    fun pick(word: String, all: List<McpServerConfig>): McpServerConfig? {
        if (all.size <= 1) return all.firstOrNull()
        val stem = when {
            word.startsWith("ноут") -> listOf("ноут", "laptop", "notebook")
            word.startsWith("мак") -> listOf("мак", "mac")
            word.startsWith("рабоч") || word.startsWith("работ") -> listOf("рабоч", "work", "office", "gpu")
            word.startsWith("домашн") || word.startsWith("десктоп") -> listOf("домаш", "home", "desktop")
            else -> listOf("комп", "пк", "pc", "рабоч", "desktop")
        }
        return all.firstOrNull { c -> stem.any { c.name.lowercase().contains(it) } } ?: all.first()
    }

    sealed interface Result {
        data class Done(val say: String) : Result
        /** Компьютер не знает такой команды: пусть решает модель. */
        data object NotACommand : Result
        data class Failed(val say: String) : Result
    }

    /** Блокирует поток (до ~20 с): звать не с главного. */
    fun send(context: Context, target: Target): Result {
        val all = bridges(context)
        val pc = pick(target.word, all) ?: return Result.Failed("Компьютеры ещё не подключены: добавь мост в «MCP серверы».")
        val token = (context.applicationContext as MikaApp).mcpServers.token(pc.id)
            ?: return Result.Failed("Нет токена для «${pc.name}».")
        val url = pc.url.substringBeforeLast("/mcp") + "/cmd"
        val body = buildJsonObject { put("text", target.phrase) }.toString().toRequestBody("application/json".toMediaType())
        return runCatching {
            http.newCall(Request.Builder().url(url).header("Authorization", "Bearer $token").post(body).build()).execute().use { r ->
                if (!r.isSuccessful) return Result.Failed("${pc.name} ответил ошибкой ${r.code}.")
                val o = Json.parseToJsonElement(r.body?.string().orEmpty()) as JsonObject
                if (o["ok"]?.jsonPrimitive?.boolean != true) Result.NotACommand
                else Result.Done(o["say"]?.jsonPrimitive?.content ?: "Готово.")
            }
        }.getOrElse {
            Log.w(TAG, "pc ${pc.name} unreachable", it)
            Result.Failed("${pc.name} не отвечает: он выключен или Tailscale не подключён.")
        }
    }
}
