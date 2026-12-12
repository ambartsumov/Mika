package com.wangzan101.mika.plus.wake

import android.content.Context
import android.provider.Settings
import android.util.Log
import com.wangzan101.mika.MikaApp
import com.wangzan101.mika.calls.activeVoiceProfile
import com.wangzan101.mika.chat.ConversationStore
import com.wangzan101.mika.voicecall.EndReason
import com.wangzan101.mika.voicecall.VoiceCallState
import com.wangzan101.mika.voicecall.VoiceCallTurn
import com.wangzan101.mika.voicecall.ui.VoiceCallController
import com.wangzan101.mika.voicecall.ui.VoiceCallDeps
import com.wangzan101.mika.voicecall.ui.VoiceCallStage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Разговор по «Эй, Мика» без окна: тот же голосовой звонок Mika (слушать → думать → говорить), но собранный
 * вне экрана, а на экране только маленький кружок у края ([WakeBubble]). Микрофон и процесс держит уже
 * работающий [WakeWordService] (он сам отдаёт микрофон, пока идёт разговор), поэтому второй foreground-сервис
 * из фона не поднимаем — Android его бы не дал. Разговор короткий, как у колонки: после ответа Mika ждёт
 * уточнение [FOLLOW_UP_MS]; голос рядом продлевает ожидание, но не дольше [LISTEN_MAX_MS], чтобы чужой разговор
 * в комнате не держал микрофон. Не больше [MAX_REPLIES] ответов на одно «Эй, Мика» и [CALL_MAX_MS] всего;
 * дальше — снова только ключевая фраза. Нажатие на кружок кончает сразу. Звонок сохраняется в текущий диалог.
 *
 * Если голосовой звонок не настроен (нет модели распознавания/голоса) — возвращает false, и тогда открывается
 * обычное окно Mika, где видно, что настроить.
 */
object WakeCall {
    private const val TAG = "MikaWake"
    /** Столько ждём, что ты скажешь (после «Эй, Мика» или после ответа Mika), — и разговор кончается сам. */
    private const val FOLLOW_UP_MS = 8_000L
    /** Одна фаза «слушаю» не дольше этого, даже если рядом всё время говорят. */
    private const val LISTEN_MAX_MS = 25_000L
    /** Ответов на одно «Эй, Мика»: дальше снова нужна ключевая фраза. */
    private const val MAX_REPLIES = 3
    private const val CALL_MAX_MS = 180_000L
    /** Сбой связи: звонок сам повторяет попытку; не поднялся за это время — заканчиваем. */
    private const val FAILED_GRACE_MS = 10_000L
    /** Не соединился за это время (нет сети, модель не отвечает) — заканчиваем, кружок не висит. */
    private const val CONNECT_MS = 20_000L
    /** Уровень микрофона (RMS / 8000), выше которого считаем, что ты говоришь: ~500 из 32768, тише речи вблизи. */
    private const val VOICE_LEVEL = 0.06f

    @Volatile private var controller: VoiceCallController? = null
    private var bubble: WakeBubble? = null
    private var scope: CoroutineScope? = null

    val live: Boolean get() = controller != null

    /** Зовётся с главного потока. true — разговор пошёл в фоне. */
    fun start(context: Context): Boolean {
        if (controller != null) return true
        val app = context.applicationContext as? MikaApp ?: return false
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val deps = VoiceCallDeps(
            context = app,
            scope = scope,
            appScope = app.appScope,
            profile = { app.calls.activeVoiceProfile() },
            credentials = { app.calls.voiceProfiles.credentials(it) },
            foregroundResumed = MutableStateFlow(true),
            desks = app.desks,
            conversationId = { app.chat.ui.value.conversationId },
            newConversation = { app.chat.claimConversation() },
            deskParent = { ConversationStore.shared(app).deskParent(it) },
            turns = { ConversationStore.shared(app).turns(it) },
            appendTurn = { id, turn -> withContext(Dispatchers.IO) { ConversationStore.shared(app).append(id, turn) } },
            recordCall = { id, call -> withContext(Dispatchers.IO) { ConversationStore.shared(app).recordCall(id, call) } },
            // микрофон держит WakeWordService; один разговор за раз охраняет сам WakeCall
            attachService = { true },
            persona = { com.wangzan101.mika.frontdesk.deskPersona(app) },
            meter = { ConversationStore.shared(app).meter(it) },
        )
        val c = VoiceCallController(
            deps,
            micGranted = { true },
            micPermanentlyDenied = { false },
            markMicDenied = {},
        )
        runCatching { c.start() }.onFailure {
            Log.w(TAG, "background call failed to start", it)
            scope.coroutineContext[Job]?.cancel()
            return false
        }
        val call = (c.stage as? VoiceCallStage.InCall)?.call
        if (call == null) {
            Log.i(TAG, "background call unavailable: ${c.stage}")
            scope.coroutineContext[Job]?.cancel()
            return false
        }
        controller = c
        this.scope = scope
        bubble = if (Settings.canDrawOverlays(app)) WakeBubble(app) { call.session.hangup() }.also { it.show() } else null
        // фаза «слушаю» начинается на каждой смене хода; голос продлевает её, но не дальше LISTEN_MAX_MS
        val begun = android.os.SystemClock.elapsedRealtime()
        var listenFrom = begun
        var lastSound = begun
        var replies = 0
        scope.launch { call.session.micLevel.collect { if (it > VOICE_LEVEL) lastSound = android.os.SystemClock.elapsedRealtime() } }
        scope.launch {
            call.session.turn.collect {
                bubble?.turn(it)
                if (it == VoiceCallTurn.Thinking) replies++
                listenFrom = android.os.SystemClock.elapsedRealtime()
                lastSound = listenFrom
            }
        }
        scope.launch {
            delay(CONNECT_MS)
            if (call.session.state.value !is VoiceCallState.Active && call.session.state.value !is VoiceCallState.Ended) {
                call.session.end(EndReason.Hangup)
            }
        }
        scope.launch {
            while (true) {
                delay(1_000)
                val now = android.os.SystemClock.elapsedRealtime()
                if (call.busy.value || call.session.turn.value != VoiceCallTurn.Listening) {
                    listenFrom = now
                    lastSound = now
                }
                val listening = call.session.turn.value == VoiceCallTurn.Listening && !call.busy.value
                val done = listening && (now - lastSound >= FOLLOW_UP_MS || now - listenFrom >= LISTEN_MAX_MS || replies >= MAX_REPLIES)
                if (call.session.state.value is VoiceCallState.Active && (done || listening && now - begun >= CALL_MAX_MS)) {
                    call.session.end(EndReason.Idle)
                    break
                }
            }
        }
        scope.launch {
            call.session.state.collectLatest { state ->
                when (state) {
                    is VoiceCallState.Active -> {
                        call.audioRoute.begin()
                        call.transcript.onConnected(state.startedAt)
                    }
                    is VoiceCallState.Failed -> {
                        call.audioRoute.end()
                        delay(FAILED_GRACE_MS) // collectLatest отменит ожидание, если звонок поднялся
                        call.session.end(EndReason.Hangup)
                    }
                    is VoiceCallState.Ended -> {
                        call.audioRoute.end()
                        call.transcript.close(state.reason.wire)
                        finish()
                    }
                    else -> Unit
                }
            }
        }
        return true
    }

    private fun finish() {
        bubble?.hide()
        bubble = null
        controller?.teardown()
        controller = null
        scope?.coroutineContext?.get(Job)?.cancel()
        scope = null
    }
}
