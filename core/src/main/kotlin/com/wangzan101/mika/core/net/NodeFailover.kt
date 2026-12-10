package com.wangzan101.mika.core.net

import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap

/**
 * Mika Plus: один логический сервис с несколькими равноправными узлами (CheapRouter: основной узел за Cloudflare,
 * CDN и прямой обратный прокси). Запрос к любому из узлов уходит на тот, что сейчас быстрее и не на штрафе;
 * не удалось соединиться или шлюз ответил 502/503/504/52x до тела — тот же запрос сразу повторяется на следующем узле.
 * Ответ, который уже начал приходить (200 и поток), не трогаем: обрывы потока ловит [com.wangzan101.mika.core.model.SseStallWatch].
 *
 * Скорость узла — скользящее среднее времени ответа на лёгкий замер ([prewarm]); узел после сбоя уходит на штраф [penaltyMs].
 * [prewarm] заранее открывает TLS-соединение к лучшему узлу (пул OkHttp его переиспользует), чтобы первый настоящий
 * запрос не платил ~0.5–1 с за рукопожатие.
 */
class NodeFailover(
    /** Узлы в порядке предпочтения по умолчанию: схема, хост, порт. */
    nodes: List<HttpUrl>,
    private val penaltyMs: Long = 60_000,
    private val now: () -> Long = System::currentTimeMillis,
) : Interceptor {
    private val nodes = nodes.map { it.newBuilder().encodedPath("/").query(null).build() }
    private val keys = this.nodes.map(::key).toSet()
    private val stats = ConcurrentHashMap<String, Stat>()

    private class Stat(@Volatile var ewmaMs: Double = Double.NaN, @Volatile var penaltyUntil: Long = 0)

    fun handles(url: HttpUrl): Boolean = key(url) in keys

    /** Состояние узлов для экрана настроек: хост, последнее время замера (мс, null — ещё не мерили), на штрафе ли. */
    data class NodeState(val host: String, val latencyMs: Long?, val penalized: Boolean)

    fun snapshot(): List<NodeState> {
        val t = now()
        return nodes.map { n ->
            val s = stats[key(n)]
            NodeState(n.host, s?.ewmaMs?.takeUnless(Double::isNaN)?.toLong(), (s?.penaltyUntil ?: 0) > t)
        }
    }

    /** Узлы в порядке, в котором их стоит пробовать сейчас: без штрафа по скорости, потом штрафованные. */
    fun order(): List<HttpUrl> {
        val t = now()
        val (ok, penalized) = nodes.withIndex().partition { (stats[key(it.value)]?.penaltyUntil ?: 0) <= t }
        val byIndexThenSpeed = compareBy<IndexedValue<HttpUrl>> { stats[key(it.value)]?.ewmaMs?.takeUnless(Double::isNaN) ?: Double.MAX_VALUE }
            .thenBy { it.index }
        return ok.sortedWith(byIndexThenSpeed).map { it.value } + penalized.sortedBy { stats[key(it.value)]?.penaltyUntil }.map { it.value }
    }

    override fun intercept(chain: Interceptor.Chain): Response {
        val original = chain.request()
        if (!handles(original.url)) return chain.proceed(original)
        if (original.tag(Pinned::class.java) != null) return pinned(chain, original)
        // тело, которое нельзя отправить второй раз, — без повторов, только выбор узла
        val canRetry = original.body?.isOneShot() != true
        val candidates = order().let { if (canRetry) it else it.take(1) }
        var last: IOException? = null
        for ((i, node) in candidates.withIndex()) {
            val request = original.newBuilder().url(onNode(original.url, node)).build()
            try {
                val response = chain.proceed(request)
                if (response.code in GATEWAY_ERRORS && i < candidates.lastIndex) {
                    response.close()
                    fail(node)
                    continue
                }
                // время настоящего запроса зависит от модели, а не от узла: скорость узла меряют только замеры [prewarm]
                stats[key(node)]?.penaltyUntil = 0
                return response
            } catch (e: IOException) {
                if (chain.call().isCanceled()) throw e
                fail(node)
                last = e
            }
        }
        throw last ?: IOException("all nodes failed")
    }

    /**
     * Открыть соединения ко всем узлам заранее и заодно замерить их: лёгкий HEAD /v1/models (ответ, обычно 401
     * без ключа, не важен). [client] должен быть тем же клиентом, что ходит к модели, — тогда соединения из его пула
     * достанутся настоящему запросу. Не чаще раза в [minGapMs].
     */
    fun prewarm(client: OkHttpClient, minGapMs: Long = 20_000) {
        val t = now()
        if (t - lastPrewarm < minGapMs) return
        lastPrewarm = t
        for (node in nodes) {
            val request = Request.Builder().url(node.newBuilder().encodedPath("/v1/models").build()).head().tag(Pinned::class.java, Pinned).build()
            client.newCall(request).enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) = Unit
                override fun onResponse(call: Call, response: Response) = response.close()
            })
        }
    }

    @Volatile private var lastPrewarm = Long.MIN_VALUE / 2

    /** Метка запроса, который должен уйти ровно на указанный в нём узел (замер, прогрев). */
    object Pinned

    private fun pinned(chain: Interceptor.Chain, request: Request): Response {
        val node = nodes.first { key(it) == key(request.url) }
        val started = now()
        return try {
            chain.proceed(request).also { if (it.code !in GATEWAY_ERRORS) record(node, now() - started) else fail(node) }
        } catch (e: IOException) {
            fail(node)
            throw e
        }
    }

    private fun onNode(url: HttpUrl, node: HttpUrl): HttpUrl =
        url.newBuilder().scheme(node.scheme).host(node.host).port(node.port).build()

    private fun key(node: HttpUrl) = "${node.host}:${node.port}"

    private fun record(node: HttpUrl, ms: Long) {
        val s = stats.getOrPut(key(node)) { Stat() }
        s.ewmaMs = if (s.ewmaMs.isNaN()) ms.toDouble() else s.ewmaMs * (1 - ALPHA) + ms * ALPHA
        s.penaltyUntil = 0
    }

    private fun fail(node: HttpUrl) {
        stats.getOrPut(key(node)) { Stat() }.penaltyUntil = now() + penaltyMs
    }

    companion object {
        private const val ALPHA = 0.3
        /** Ошибки шлюза/Cloudflare, после которых тот же запрос имеет смысл повторить на другом узле. */
        private val GATEWAY_ERRORS = setOf(502, 503, 504, 520, 521, 522, 523, 524, 525, 526, 530)

        /** CheapRouter: основной узел (Cloudflare), CDN, прямой прокси. */
        val cheapRouter = NodeFailover(
            listOf("https://cheaprouter.cc/", "https://cdn.cheaprouter.cc/", "https://direct.cheaprouter.cc/").map { it.toHttpUrl() },
        )
    }
}
