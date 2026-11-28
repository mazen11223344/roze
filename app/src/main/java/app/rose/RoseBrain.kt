package app.rose

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException

/** عقل روز: الاستماع -> الفهم -> الرد (صوت + تعابير + أوامر + بحث + أحداث الشحن والتذكير). */
class RoseBrain(private val act: AppCompatActivity, private val face: FaceView) {
    private val ctx: Context = act.applicationContext
    private val scope = act.lifecycleScope
    private val ears = Ears(act, face)
    private val speaker = Speaker(ctx, face)
    private val eye = CameraEye(act)
    private val history = ArrayList<Pair<String, String>>()
    private val ptt = Channel<Unit>(Channel.CONFLATED)
    private var loop: Job? = null
    private var speakJob: Job? = null
    private var announce: String? = null
    private var lastOnline = true
    @Volatile private var offlineUntil = 0L
    @Volatile private var bypassUntil = 0L

    /** true = زر الميكروفون ظاهر (ضغط للاستماع). false = استماع تلقائي. */
    var pushToTalk = Prefs.bool("ptt", false)
        private set
    var onMode: ((Boolean) -> Unit)? = null

    fun reloadSettings() { pushToTalk = Prefs.bool("ptt", false); onMode?.invoke(pushToTalk) }

    fun start() { if (loop?.isActive != true) loop = scope.launch { run() } }

    fun stop() {
        loop?.cancel(); speakJob?.cancel()
        face.setMode(Mode.IDLE); face.setEmotion(Emotion.NEUTRAL)
    }

    fun interrupt() { speakJob?.cancel() }

    /** لمسة على الوجه: إسكات + الاستماع لـ 20 ثانية دون الحاجة لكلمة التنبيه */
    fun touch() { speakJob?.cancel(); bypassUntil = System.currentTimeMillis() + 20_000 }

    fun pressTalk() { touch(); ptt.trySend(Unit) }

    fun setPushToTalk(v: Boolean, restart: Boolean) {
        pushToTalk = v
        Prefs.putBool("ptt", v)
        onMode?.invoke(v)
        announce = if (v) "[happy] تمام، الزر ظاهر. اضغطه وأنا أسمعك." else "[happy] تمام، رجعت أسمعك تلقائياً."
        if (restart) { loop?.cancel(); speakJob?.cancel(); loop = scope.launch { run() } }
    }

    private fun isOnline() = Phone.isOnline(ctx) && Prefs.chatKey().isNotBlank() &&
        System.currentTimeMillis() > offlineUntil

    private suspend fun run() {
        face.setMode(Mode.IDLE)
        while (currentCoroutineContext().isActive) {
            val online = isOnline()
            if (online != lastOnline) {
                lastOnline = online
                say(if (online) "[happy] رجع الإنترنت."
                    else "[sad] الإنترنت مقطوع. بشتغل بالوضع المحلي: الوقت والبطارية والإشعارات والملاحظات والفلاش.")
            }
            announce?.let { announce = null; say(it) }

            val pending = Events.ch.tryReceive().getOrNull()
            if (pending != null) { speakEvent(pending); continue }

            if (pushToTalk) {
                face.setMode(Mode.IDLE)
                val ev = select<Ev?> { ptt.onReceive { null }; Events.ch.onReceive { it } }
                if (ev != null) { speakEvent(ev); continue }
            }

            face.setMode(Mode.LISTENING)
            val (text, ev2) = coroutineScope {
                val h = async { hear(isOnline(), if (pushToTalk) 8000L else null) }
                val r = select<Pair<String?, Ev?>> {
                    h.onAwait { Pair(it, null) }
                    Events.ch.onReceive { Pair(null, it) }
                }
                h.cancel()
                r
            }
            face.setMode(Mode.IDLE)
            if (ev2 != null) { speakEvent(ev2); continue }
            if (text.isNullOrBlank()) { delay(250); continue }
            handle(text)
        }
    }

    private suspend fun speakEvent(ev: Ev) {
        if (System.currentTimeMillis() - ev.time > ev.ttl) return
        say(ev.text)
    }

    private val noise = listOf("اشترك في القناة", "ترجمة نانسي", "شكرا على المشاهدة", "شكراً على المشاهدة")

    private suspend fun hear(online: Boolean, patience: Long?): String? {
        if (!online) return ears.offline()
        val pcm = ears.record(patience) ?: return null
        face.setMode(Mode.THINKING)
        return try {
            val t = withContext(Dispatchers.IO) { GroqClient.transcribe(Wav.encode(pcm)) }.trim()
            if (t.length < 2 || noise.any { t.contains(it) }) null else t
        } catch (e: IOException) {
            if (e !is GroqClient.HttpError) offlineUntil = System.currentTimeMillis() + 30_000
            null
        }
    }

    // ------------------------------------------------------------------ الأوامر
    private suspend fun handle(text: String) {
        val name = Prefs.str("wake_name", "روز").ifBlank { "روز" }
        val needWake = !pushToTalk && (Prefs.bool("wake_word", false) || Quiet.active()) &&
            System.currentTimeMillis() > bypassUntil
        if (needWake && !Cmds.norm(text).contains(Cmds.norm(name))) return

        face.setMode(Mode.THINKING)
        val online = isOnline()
        when (val c = Cmds.parse(text, name)) {
            is Cmd.Flash -> {
                val ok = Phone.torch(ctx, c.on)
                say(if (!ok) "[sad] ما قدرت أتحكم بالفلاش." else if (c.on) "[happy] تمام، شغلت الفلاش." else "[neutral] طفيته.")
            }
            Cmd.Look -> look(text, online)
            Cmd.Time -> if (online) chat(text) else say("[neutral] الساعة الآن ${Phone.timeText()}.")
            Cmd.DateQ -> if (online) chat(text) else say("[neutral] اليوم ${Phone.dateText()}.")
            Cmd.Notifs -> notifs(text, online)
            Cmd.Stop -> {}
            is Cmd.Button -> setPushToTalk(c.show, restart = false)
            Cmd.Usb -> say(if (Phone.openUsbSettings(ctx)) "[neutral] فتحت لك الإعدادات، اختر وضع USB اللي تبيه."
                           else "[sad] ما قدرت أفتح إعدادات USB.")
            Cmd.Battery -> say("[neutral] ${batteryLine()}.")
            Cmd.Brief -> brief(text, online)
            is Cmd.Search -> if (online) webSearch(c.query) else say("[sad] البحث في الإنترنت يحتاج اتصال، وما في إنترنت الحين.")
            Cmd.Senders -> senders(text, online)
            is Cmd.ReadFrom -> readFrom(c.name)
            is Cmd.NoteAdd ->
                if (c.text.isBlank()) say("[thinking] شو تبيني أكتب في الملاحظة؟")
                else { Notes.addNote(c.text); say("[happy] تمام، دونتها لك.") }
            Cmd.NotesRead -> {
                val l = Notes.notes()
                say(if (l.isEmpty()) "[neutral] ما عندك ملاحظات محفوظة."
                    else "[neutral] عندك ${Ar.num(l.size)} ملاحظات. " + l.takeLast(5).joinToString(". "))
            }
            Cmd.NotesClear -> { Notes.clearNotes(); say("[neutral] مسحت كل الملاحظات.") }
            is Cmd.Remind -> {
                val sec = c.sec
                if (sec == null) say("[thinking] متى تبيني أذكرك؟ قل لي مثلاً: ذكريني بعد عشر دقائق.")
                else { Notes.addReminder(ctx, sec, c.text.ifBlank { "تذكير" }); say("[happy] تمام، بذكرك ${Ar.duration(sec)}.") }
            }
            Cmd.Reminders -> {
                val l = Notes.reminders()
                say(if (l.isEmpty()) "[neutral] ما عندك تذكيرات قادمة."
                    else "[neutral] عندك ${Ar.num(l.size)} تذكيرات قادمة: " + l.take(4).joinToString("، ") { it.text })
            }
            Cmd.None -> if (online) chat(text)
                else say("[sad] ما أقدر أجاوب على هذا بدون إنترنت. بس أقدر أقول لك الوقت والبطارية، وأقرأ الإشعارات والملاحظات، وأشغل الفلاش.")
        }
        face.setMode(Mode.IDLE)
    }

    private fun batteryLine(): String {
        val b = Phone.battery(ctx)
        return "البطارية عند ${Ar.num(b.level)} بالمئة" + if (b.charging) " وتُشحن الآن" else ""
    }

    private suspend fun look(text: String, online: Boolean) {
        if (!online) { say("[sad] ما أقدر أشوف بدون إنترنت."); return }
        if (ContextCompat.checkSelfPermission(ctx, Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            say("[sad] ما عندي إذن الكاميرا. افتح إعدادات روز من قائمة التطبيقات وأعطني الإذن."); return
        }
        face.setMode(Mode.THINKING)
        val img = eye.capture()
        if (img == null) { say("[sad] ما قدرت أفتح الكاميرا."); return }
        chat(text, image = img)
    }

    private suspend fun notifs(text: String, online: Boolean) {
        if (!Phone.listenerEnabled(ctx)) {
            say("[sad] ما عندي صلاحية قراءة الإشعارات. فعّلها لي من إعدادات روز."); return
        }
        val list = NotifStore.unread(ctx)
        if (list.isEmpty()) { say("[happy] ما عندك إشعارات جديدة."); return }
        NotifStore.markAllRead(ctx)
        if (online) {
            val digest = list.takeLast(8).joinToString("\n") { "- ${it.app}: ${it.title} — ${it.text}" }
            chat(text, extra = "الإشعارات الجديدة غير المقروءة:\n$digest\nأخبريه بها بإيجاز وبشكل طبيعي")
        } else {
            say("[neutral] عندك ${Ar.num(list.size)} إشعارات. " +
                list.takeLast(5).joinToString(". ") { "${it.app}، ${it.title}، ${it.text}" })
        }
    }

    private suspend fun senders(text: String, online: Boolean) {
        if (!Phone.listenerEnabled(ctx)) { say("[sad] ما عندي صلاحية قراءة الإشعارات. فعّلها لي من إعدادات روز."); return }
        val s = NotifStore.senders(ctx)
        if (s.isEmpty()) { say("[happy] ما وصلتك رسائل جديدة."); return }
        if (online) chat(text, extra = "المرسلون وعدد رسائلهم غير المقروءة: " + s.joinToString("، ") { "${it.first} (${it.second})" } +
            "\nأخبريه من أرسل له بإيجاز وبشكل طبيعي، واسأليه إن كان يريدك أن تقرأي رسالة أحدهم")
        else say("[neutral] وصلتك رسائل من: " + s.joinToString("، ") { it.first } + ".")
    }

    private suspend fun readFrom(name: String) {
        val l = NotifStore.from(ctx, name)
        if (l.isEmpty()) { say("[sad] ما لقيت رسالة من $name."); return }
        say("[neutral] " + l.joinToString(". ") { "رسالة من ${it.title}: ${it.text}" })
    }

    private suspend fun brief(text: String, online: Boolean) {
        val unread = if (Phone.listenerEnabled(ctx)) NotifStore.unread(ctx) else emptyList()
        val rems = Notes.reminders()
        val senders = NotifStore.senders(ctx).take(3).joinToString("، ") { it.first }
        if (online) {
            chat(text, extra = "ملخص الحالة: الوقت ${Phone.timeText()}، ${batteryLine()}، " +
                "إشعارات غير مقروءة: ${unread.size}" + (if (senders.isNotEmpty()) " (أهمها من $senders)" else "") +
                "، تذكيرات قادمة: ${rems.size}" + (rems.firstOrNull()?.let { " (أقربها: ${it.text})" } ?: "") +
                "\nلخصي له الوضع كصديقة بجملتين أو ثلاث")
        } else {
            say("[happy] الساعة الآن ${Phone.timeText()}. ${batteryLine()}. " +
                (if (unread.isEmpty()) "ما عندك إشعارات جديدة." else "عندك ${Ar.num(unread.size)} إشعارات جديدة" +
                    (if (senders.isNotEmpty()) "، أهمها من $senders." else ".")) +
                (if (rems.isNotEmpty()) " وعندك ${Ar.num(rems.size)} تذكيرات قادمة." else ""))
        }
    }

    // ------------------------------------------------------------------ الذكاء الاصطناعي
    private suspend fun chat(user: String, extra: String? = null, image: String? = null) {
        face.setMode(Mode.THINKING)
        val reply = try {
            withContext(Dispatchers.IO) { GroqClient.chat(build(user, extra, image), vision = image != null) }
        } catch (e: GroqClient.HttpError) {
            say("[sad] صار عندي خطأ من الخدمة، رمزه ${e.code}. تأكد من المفتاح في إعدادات روز."); return
        } catch (e: IOException) {
            offlineUntil = System.currentTimeMillis() + 30_000
            say("[sad] يبدو أن الإنترنت انقطع."); return
        }
        val search = Parser.parse(reply).acts.firstOrNull { it.firstOrNull() == "search" }
        if (search != null) { webSearch(search.drop(1).joinToString(":").ifBlank { user }); return }
        history += "user" to user
        history += "assistant" to reply
        while (history.size > 12) history.removeAt(0)
        say(reply)
    }

    private suspend fun webSearch(query: String) {
        face.setMode(Mode.THINKING)
        val msgs = JSONArray()
            .put(JSONObject().put("role", "system").put("content", Config.searchPrompt()))
            .put(JSONObject().put("role", "user").put("content", query))
        val reply = try {
            withContext(Dispatchers.IO) { GroqClient.search(msgs) }
        } catch (e: GroqClient.HttpError) {
            say("[sad] ما قدرت أبحث، الخدمة رجعت خطأ رمزه ${e.code}."); return
        } catch (e: IOException) {
            offlineUntil = System.currentTimeMillis() + 30_000
            say("[sad] يبدو أن الإنترنت انقطع."); return
        }
        if (reply.isBlank()) { say("[sad] ما لقيت شي واضح."); return }
        history += "user" to query
        history += "assistant" to reply
        while (history.size > 12) history.removeAt(0)
        say(reply)
    }

    private fun build(user: String, extra: String?, image: String?): JSONArray {
        val a = JSONArray()
        a.put(JSONObject().put("role", "system").put("content", Config.systemPrompt()))
        for ((r, c) in history) a.put(JSONObject().put("role", r).put("content", c))
        val text = if (extra != null) "$user\n\n[$extra]" else user
        val content: Any = if (image == null) text else JSONArray()
            .put(JSONObject().put("type", "text")
                .put("text", "$text\n[هذه صورة التقطتها الآن بكاميرا الهاتف. أجيبي عن سؤاله بناءً عليها بإيجاز.]"))
            .put(JSONObject().put("type", "image_url")
                .put("image_url", JSONObject().put("url", "data:image/jpeg;base64,$image")))
        a.put(JSONObject().put("role", "user").put("content", content))
        return a
    }

    // ------------------------------------------------------------------ النطق والتنفيذ
    private suspend fun say(raw: String) {
        val out = Parser.parse(raw)
        runActs(out.acts)
        val cloud = isOnline()
        val job = scope.launch { speaker.speak(out.segs, cloud) }
        speakJob = job
        try { job.join() } finally { job.cancel() }
    }

    private fun runActs(acts: List<List<String>>) {
        for (a in acts) when (a.firstOrNull()) {
            "flash" -> Phone.torch(ctx, a.getOrNull(1) == "on")
            "timer" -> a.getOrNull(1)?.trim()?.toIntOrNull()?.let { Phone.timer(ctx, it) }
            "alarm" -> {
                val h = a.getOrNull(1)?.trim()?.toIntOrNull()
                val m = a.getOrNull(2)?.trim()?.toIntOrNull()
                if (h != null && m != null) Phone.alarm(ctx, h, m)
            }
            "note" -> a.drop(1).joinToString(":").trim().takeIf { it.isNotEmpty() }?.let { Notes.addNote(it) }
            "remind" -> {
                val s = a.getOrNull(1)?.trim()?.toLongOrNull()
                val t = a.drop(2).joinToString(":").trim().ifEmpty { "تذكير" }
                if (s != null && s > 0) Notes.addReminder(ctx, s, t)
            }
        }
    }

    fun destroy() { stop(); speaker.shutdown() }
}
