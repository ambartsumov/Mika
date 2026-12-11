package com.wangzan101.mika.plus.voice

import android.content.Context
import android.util.Log
import com.k2fsa.sherpa.onnx.FeatureConfig
import com.k2fsa.sherpa.onnx.OnlineModelConfig
import com.k2fsa.sherpa.onnx.OnlineRecognizer
import com.k2fsa.sherpa.onnx.OnlineRecognizerConfig
import com.k2fsa.sherpa.onnx.OnlineTransducerModelConfig
import com.wangzan101.mika.voice.SpeechEvent
import com.wangzan101.mika.voice.SpeechFailure
import com.wangzan101.mika.voice.SpeechSession
import com.wangzan101.mika.voice.cascade.FeedRecorder
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlin.concurrent.thread

/**
 * Слух голосового разговора без интернета и без ключей: русская потоковая модель (vosk small-streaming-ru,
 * zipformer, int8), та же, что перепроверяет «Эй, Мика» (assets/plus/kws/check). Разговор сам режет речь на фразы
 * (детектор пауз в [com.wangzan101.mika.voice.cascade.CascadeVoiceSession]) и кормит каждую через [FeedRecorder];
 * здесь фраза распознаётся по мере поступления звука, так что после паузы текст готов почти сразу.
 *
 * Используется в разговоре внутри Mika (и по «Эй, Мика»), когда онлайн-модель распознавания не выбрана.
 * На записях Golos: WER ≈ 9 % (int8). Звонкам по телефону не подходит (там слух выбирается отдельно).
 */
object LocalCallStt {
    private const val TAG = "MikaLocalStt"
    private const val DIR = "plus/kws"
    private const val RATE = 16_000

    @Volatile private var recognizer: OnlineRecognizer? = null
    private val lock = Any()

    /** Модель лежит в APK — доступна всегда, если ассеты на месте. */
    fun available(context: Context): Boolean =
        runCatching { context.assets.open("$DIR/check/encoder.int8.onnx").close(); true }.getOrDefault(false)

    private fun recognizer(context: Context): OnlineRecognizer = recognizer ?: synchronized(lock) {
        recognizer ?: OnlineRecognizer(
            assetManager = context.applicationContext.assets,
            config = OnlineRecognizerConfig(
                featConfig = FeatureConfig(sampleRate = RATE, featureDim = 80),
                modelConfig = OnlineModelConfig(
                    transducer = OnlineTransducerModelConfig(
                        encoder = "$DIR/check/encoder.int8.onnx",
                        decoder = "$DIR/check/decoder.int8.onnx",
                        joiner = "$DIR/check/joiner.int8.onnx",
                    ),
                    tokens = "$DIR/tokens.txt",
                    numThreads = 2,
                    provider = "cpu",
                ),
            ),
        ).also { recognizer = it }
    }

    fun start(context: Context, feed: FeedRecorder): SpeechSession = Session(context, feed)

    private class Session(context: Context, private val feed: FeedRecorder) : SpeechSession {
        private val out = Channel<SpeechEvent>(Channel.UNLIMITED)
        override val events: Flow<SpeechEvent> = out.receiveAsFlow()
        override val live = true
        override val unlimited = true

        @Volatile private var released = false
        @Volatile private var cancelled = false

        init {
            feed.start()
            thread(name = "mika-local-stt") {
                try {
                    val rec = recognizer(context)
                    // один распознаватель на процесс; фразы в разговоре идут по очереди
                    synchronized(lock) {
                        val stream = rec.createStream()
                        try {
                            var last = ""
                            while (!cancelled) {
                                val chunk = feed.chunks.tryReceive().getOrNull()
                                if (chunk == null) {
                                    if (released || feed.chunks.isClosedForReceive) break
                                    Thread.sleep(20)
                                    continue
                                }
                                stream.acceptWaveform(FloatArray(chunk.size) { chunk[it] / 32768f }, RATE)
                                while (rec.isReady(stream)) rec.decode(stream)
                                val text = rec.getResult(stream).text.trim()
                                if (text != last) {
                                    last = text
                                    out.trySend(SpeechEvent.Partial(text, ""))
                                }
                            }
                            if (!cancelled) {
                                // хвост, пришедший до release, и полсекунды тишины, чтобы модель дописала последнее слово
                                while (true) {
                                    val chunk = feed.chunks.tryReceive().getOrNull() ?: break
                                    stream.acceptWaveform(FloatArray(chunk.size) { chunk[it] / 32768f }, RATE)
                                }
                                stream.acceptWaveform(FloatArray(RATE / 2), RATE)
                                stream.inputFinished()
                                while (rec.isReady(stream)) rec.decode(stream)
                                out.trySend(SpeechEvent.Final(rec.getResult(stream).text.trim()))
                            }
                        } finally {
                            stream.release()
                        }
                    }
                } catch (e: Exception) {
                    Log.w(TAG, "local recognition failed", e)
                    if (!cancelled) out.trySend(SpeechEvent.Failed(SpeechFailure.Provider(e)))
                } finally {
                    out.close()
                }
            }
        }

        override fun release() {
            if (released) return
            released = true
            feed.stop()
        }

        override fun cancel() {
            cancelled = true
            feed.cancel()
            out.close()
        }
    }
}
