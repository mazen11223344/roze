package app.rose

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.util.Locale
import kotlin.coroutines.resume
import kotlin.math.min
import kotlin.math.sqrt
import kotlin.random.Random

/** صوت روز: Orpheus العربي من Groq (مع مزامنة الفم لموجة الصوت) وبديل محلي عند انقطاع الإنترنت. */
class Speaker(ctx: Context, private val face: FaceView) {
    data class Seg(val emotion: Emotion, val text: String)

    private var tts: TextToSpeech? = null
    @Volatile private var ttsReady = false
    @Volatile private var pending: CancellableContinuation<Unit>? = null

    init {
        tts = TextToSpeech(ctx) { st ->
            if (st == TextToSpeech.SUCCESS) {
                val r = tts?.setLanguage(Locale(Prefs.str("tts_lang", "ar").ifBlank { "ar" }))
                ttsReady = r != null && r >= TextToSpeech.LANG_AVAILABLE
                tts?.setSpeechRate(0.95f)
                tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                    override fun onStart(id: String?) {}
                    override fun onDone(id: String?) { finish() }
                    @Suppress("OVERRIDE_DEPRECATION")
                    override fun onError(id: String?) { finish() }
                })
            }
        }
    }

    private fun finish() {
        val c = pending; pending = null
        if (c != null && c.isActive) c.resume(Unit)
    }

    suspend fun speak(segs: List<Seg>, cloud: Boolean) {
        val chunks = segs.flatMap { s -> split(s.text).map { s.emotion to it } }
        try {
            if (cloud && Prefs.bool("voice_cloud", true)) coroutineScope {
                val ch = Channel<Triple<Emotion, String, ByteArray?>>(1)
                launch(Dispatchers.IO) {
                    try {
                        for ((e, t) in chunks) ch.send(Triple(e, t, GroqClient.speech(t)))
                    } finally { ch.close() }
                }
                for ((e, t, wav) in ch) {
                    face.setEmotion(e)
                    if (wav == null || !playWav(wav)) speakLocal(t)
                }
            } else {
                for ((e, t) in chunks) { face.setEmotion(e); speakLocal(t) }
            }
        } finally {
            face.setMode(Mode.IDLE); face.setEmotion(Emotion.NEUTRAL)
        }
    }

    private suspend fun playWav(wav: ByteArray): Boolean = withContext(Dispatchers.IO) {
        val info = Wav.parse(wav) ?: return@withContext false
        if (info.bits != 16) return@withContext false
        val mask = if (info.ch == 1) AudioFormat.CHANNEL_OUT_MONO else AudioFormat.CHANNEL_OUT_STEREO
        val minBuf = AudioTrack.getMinBufferSize(info.rate, mask, AudioFormat.ENCODING_PCM_16BIT)
        val track = AudioTrack.Builder()
            .setAudioAttributes(AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
            .setAudioFormat(AudioFormat.Builder().setSampleRate(info.rate)
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT).setChannelMask(mask).build())
            .setBufferSizeInBytes(minBuf * 2)
            .setTransferMode(AudioTrack.MODE_STREAM).build()
        track.setVolume(Quiet.volume())
        try {
            face.setMode(Mode.SPEAKING)
            track.play()
            val step = info.rate * info.ch * 2 / 50      // 20ms
            var p = info.off
            val end = info.off + info.len
            while (p < end && isActive) {
                val n = min(step, end - p)
                track.write(wav, p, n)
                var s = 0.0; var i = p; var cnt = 0
                while (i + 1 < p + n) {
                    val v = (wav[i].toInt() and 0xFF) or (wav[i + 1].toInt() shl 8)
                    s += v.toDouble() * v; cnt++; i += 2
                }
                if (cnt > 0) face.setMouthLevel(min(1f, (sqrt(s / cnt) / 32768.0 * 6.5).toFloat()))
                p += n
            }
            val total = info.len / (info.ch * 2)
            val deadline = System.currentTimeMillis() + total * 1000L / info.rate + 1500
            while (isActive && track.playbackHeadPosition < total && System.currentTimeMillis() < deadline) delay(20)
            true
        } finally {
            try { track.pause(); track.flush() } catch (e: Exception) { }
            track.release()
        }
    }

    private suspend fun speakLocal(text: String) = coroutineScope {
        face.setMode(Mode.SPEAKING)
        val wob = launch {
            while (true) { face.setMouthLevel(.25f + Random.nextFloat() * .6f); delay(110) }
        }
        try {
            if (ttsReady) {
                suspendCancellableCoroutine<Unit> { c ->
                    pending = c
                    c.invokeOnCancellation { tts?.stop() }
                    val params = android.os.Bundle().apply { putFloat(TextToSpeech.Engine.KEY_PARAM_VOLUME, Quiet.volume()) }
                    tts?.speak(text, TextToSpeech.QUEUE_FLUSH, params, "u${System.nanoTime()}")
                }
            } else delay((text.length * 60L).coerceIn(600L, 8000L))
        } finally { wob.cancel() }
    }

    private fun split(t: String): List<String> {
        val parts = t.split(Regex("(?<=[.!?؟،,\n])")).map { it.trim() }.filter { it.isNotEmpty() }
        val out = ArrayList<String>(); var cur = ""
        for (p in parts) {
            if (cur.isNotEmpty() && cur.length + p.length > 140) { out += cur; cur = p }
            else cur = if (cur.isEmpty()) p else "$cur $p"
        }
        if (cur.isNotEmpty()) out += cur
        return out
    }

    fun shutdown() { tts?.stop(); tts?.shutdown() }
}
