package app.rose

import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit

object GroqClient {
    class HttpError(val code: Int, msg: String) : IOException("HTTP $code $msg")

    private const val BASE = "https://api.groq.com/openai/v1"
    private val JSON = "application/json".toMediaType()
    private val http = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .writeTimeout(45, TimeUnit.SECONDS)
        .build()

    private fun req(path: String, key: String) = Request.Builder()
        .url("$BASE/$path").header("Authorization", "Bearer $key")

    /** صوت (WAV) -> نص */
    fun transcribe(wav: ByteArray): String {
        val body = MultipartBody.Builder().setType(MultipartBody.FORM)
            .addFormDataPart("model", Prefs.sttModel())
            .addFormDataPart("language", Prefs.str("stt_lang", "ar").ifBlank { "ar" })
            .addFormDataPart("temperature", "0")
            .addFormDataPart("response_format", "json")
            .addFormDataPart("file", "a.wav", wav.toRequestBody("audio/wav".toMediaType()))
            .build()
        http.newCall(req("audio/transcriptions", Prefs.voiceKey()).post(body).build()).execute().use { r ->
            val s = r.body?.string() ?: ""
            if (!r.isSuccessful) throw HttpError(r.code, s.take(200))
            return JSONObject(s).optString("text")
        }
    }

    /** محادثة: vision=true يستخدم نموذج ومفتاح الكاميرا */
    fun chat(messages: JSONArray, vision: Boolean): String {
        val model = if (vision) Prefs.visionModel() else Prefs.chatModel()
        val key = if (vision) Prefs.visionKey() else Prefs.chatKey()
        val attempts = listOf(model to "none", model to null) +
            (if (vision) emptyList() else listOf(Defaults.FALLBACK_MODEL to "low"))
        var err: IOException? = null
        for ((m, effort) in attempts) {
            try { return once(m, effort, messages, key, null) }
            catch (e: HttpError) { err = e; if (e.code !in 400..404) throw e }
        }
        throw err ?: IOException("chat failed")
    }

    /** بحث في الويب: نموذج Compound (بحث مدمج) ثم gpt-oss مع browser_search كاحتياط */
    fun search(messages: JSONArray): String {
        val key = Prefs.chatKey()
        val tools = JSONArray().put(JSONObject().put("type", "browser_search"))
        var err: IOException? = null
        val attempts = listOf(Triple(Prefs.searchModel(), null as String?, null as JSONArray?),
            Triple(Defaults.FALLBACK_MODEL, "low" as String?, tools as JSONArray?))
        for ((m, effort, t) in attempts) {
            try { return once(m, effort, messages, key, t) }
            catch (e: HttpError) { err = e; if (e.code !in 400..404) throw e }
        }
        throw err ?: IOException("search failed")
    }

    private fun once(model: String, effort: String?, messages: JSONArray, key: String, tools: JSONArray?): String {
        val j = JSONObject().put("model", model).put("messages", messages)
            .put("temperature", 0.8).put("max_completion_tokens", 600)
        if (effort != null) j.put("reasoning_effort", effort)
        if (tools != null) j.put("tools", tools)
        http.newCall(req("chat/completions", key).post(j.toString().toRequestBody(JSON)).build()).execute().use { r ->
            val s = r.body?.string() ?: ""
            if (!r.isSuccessful) throw HttpError(r.code, s.take(200))
            val c = JSONObject(s).getJSONArray("choices").getJSONObject(0)
                .getJSONObject("message").optString("content")
            return c.replace(Regex("(?s)<think>.*?</think>"), "").trim()
        }
    }

    /** نص -> صوت عربي (WAV) أو null عند الفشل */
    fun speech(text: String): ByteArray? = try {
        val j = JSONObject().put("model", Prefs.ttsModel()).put("voice", Prefs.ttsVoice())
            .put("input", text).put("response_format", "wav")
        http.newCall(req("audio/speech", Prefs.voiceKey()).post(j.toString().toRequestBody(JSON)).build()).execute().use { r ->
            if (r.isSuccessful) r.body?.bytes() else null
        }
    } catch (e: Exception) { null }
}
