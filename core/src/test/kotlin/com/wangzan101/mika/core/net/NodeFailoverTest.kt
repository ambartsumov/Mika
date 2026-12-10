package com.wangzan101.mika.core.net

import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import java.util.concurrent.TimeUnit

class NodeFailoverTest {
    private val a = MockWebServer()
    private val b = MockWebServer()
    private var clock = 1_000_000L
    private lateinit var failover: NodeFailover
    private lateinit var client: OkHttpClient

    @Before
    fun setUp() {
        a.start(); b.start()
        failover = NodeFailover(listOf(a.url("/"), b.url("/")), penaltyMs = 60_000, now = { clock })
        client = OkHttpClient.Builder().addInterceptor(failover).readTimeout(5, TimeUnit.SECONDS).build()
    }

    @After
    fun tearDown() {
        a.shutdown(); b.shutdown()
    }

    private fun post(): Pair<Int, String> {
        val body = """{"model":"m"}""".toRequestBody("application/json".toMediaType())
        val req = Request.Builder().url(a.url("/v1/chat/completions")).post(body).build()
        return client.newCall(req).execute().use { it.code to it.body!!.string() }
    }

    @Test
    fun `healthy first node serves the request unchanged`() {
        a.enqueue(MockResponse().setBody("A"))
        assertEquals(200 to "A", post())
        assertEquals("/v1/chat/completions", a.takeRequest().path)
        assertEquals(0, b.requestCount)
    }

    @Test
    fun `gateway error moves the same request to the next node`() {
        a.enqueue(MockResponse().setResponseCode(524))
        b.enqueue(MockResponse().setBody("B"))
        assertEquals(200 to "B", post())
        assertEquals("""{"model":"m"}""", b.takeRequest().body.readUtf8())
    }

    @Test
    fun `connection failure moves to the next node and penalizes the failed one`() {
        a.enqueue(MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AT_START))
        b.enqueue(MockResponse().setBody("B1"))
        b.enqueue(MockResponse().setBody("B2"))
        assertEquals(200 to "B1", post())
        // a на штрафе: следующий запрос сразу идёт на b
        assertEquals(200 to "B2", post())
        assertEquals(1, a.requestCount)
    }

    @Test
    fun `penalty expires`() {
        a.enqueue(MockResponse().setResponseCode(502))
        b.enqueue(MockResponse().setBody("B"))
        post()
        clock += 61_000
        a.enqueue(MockResponse().setBody("A"))
        assertEquals(200 to "A", post())
    }

    @Test
    fun `client errors are returned as is without failover`() {
        a.enqueue(MockResponse().setResponseCode(429).setBody("slow down"))
        assertEquals(429 to "slow down", post())
        assertEquals(0, b.requestCount)
    }

    @Test
    fun `last node gateway error is returned to the caller`() {
        a.enqueue(MockResponse().setResponseCode(503))
        b.enqueue(MockResponse().setResponseCode(503).setBody("down"))
        assertEquals(503 to "down", post())
    }

    @Test
    fun `faster probed node is preferred`() {
        // замер: a отвечает медленнее b
        a.enqueue(MockResponse().setResponseCode(401).setHeadersDelay(300, TimeUnit.MILLISECONDS))
        b.enqueue(MockResponse().setResponseCode(401))
        val real = OkHttpClient.Builder().addInterceptor(failover).build()
        val probing = NodeFailover(listOf(a.url("/"), b.url("/")))
        val probeClient = OkHttpClient.Builder().addInterceptor(probing).build()
        probing.prewarm(probeClient, minGapMs = 0)
        a.takeRequest(2, TimeUnit.SECONDS); b.takeRequest(2, TimeUnit.SECONDS)
        Thread.sleep(500)
        assertEquals(b.url("/").port, probing.order().first().port)
        real.dispatcher.executorService.shutdown()
    }

    @Test
    fun `other hosts pass through`() {
        val other = MockWebServer().apply { start() }
        other.enqueue(MockResponse().setBody("X"))
        val code = client.newCall(Request.Builder().url(other.url("/x")).build()).execute().use { it.body!!.string() }
        assertEquals("X", code)
        other.shutdown()
    }
}
