package app.rose

import android.Manifest
import android.app.TimePickerDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.provider.Settings
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.SwitchCompat
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.core.widget.doAfterTextChanged

/** لوحة الإعدادات: تُفتح فقط من أيقونة التطبيق في قائمة التطبيقات، ولا تظهر أبداً على وجه روز. */
class SettingsActivity : AppCompatActivity() {
    private lateinit var box: LinearLayout
    private val dp by lazy { resources.displayMetrics.density }
    private fun px(v: Int) = (v * dp).toInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(px(18), px(18), px(18), px(40)) }
        val sv = ScrollView(this).apply { addView(box); layoutDirection = View.LAYOUT_DIRECTION_RTL }
        setContentView(sv)
        build()
        val need = arrayOf(Manifest.permission.RECORD_AUDIO, Manifest.permission.CAMERA)
            .filter { ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED }
        if (need.isNotEmpty()) ActivityCompat.requestPermissions(this, need.toTypedArray(), 5)
        startForegroundService(Intent(this, RoseService::class.java))
    }

    private fun build() {
        box.removeAllViews()
        text("إعدادات روز", 24f, bold = true)
        button("تشغيل روز الآن") { startActivity(Intent(this, MainActivity::class.java)) }

        section("مفاتيح Groq")
        hint("المفتاح الرئيسي يُستخدم لكل المهام التي لم تحدد لها مفتاحاً خاصاً.")
        field("المفتاح الرئيسي", "key_main", "", secret = true)
        field("مفتاح الدردشة والأوامر والبحث (اختياري)", "key_chat", "", secret = true)
        field("مفتاح الكاميرا/الرؤية (اختياري)", "key_vision", "", secret = true)
        field("مفتاح الصوت STT/TTS (اختياري)", "key_voice", "", secret = true)

        section("النماذج")
        field("نموذج النص والأوامر", "model_chat", Defaults.CHAT_MODEL)
        field("نموذج الكاميرا (يجب أن يدعم الصور)", "model_vision", Defaults.VISION_MODEL)
        field("نموذج تحويل الصوت إلى نص (STT)", "model_stt", Defaults.STT_MODEL)
        field("نموذج النطق الصوتي (TTS)", "model_tts", Defaults.TTS_MODEL)
        field("اسم الصوت (noura / lulwa / fahad / abdullah)", "tts_voice", Defaults.TTS_VOICE)
        field("نموذج البحث في الإنترنت", "model_search", Defaults.SEARCH_MODEL)
        button("استعادة القيم الافتراضية للنماذج") { Prefs.remove(*Defaults.MODEL_KEYS); build() }

        section("الصوت واللغة والاستماع")
        field("لغة التعرف على الكلام (ar أو en ...)", "stt_lang", "ar")
        field("لغة صوت الهاتف المحلي (ar أو en ...)", "tts_lang", "ar")
        switch("استخدام صوت Groq الطبيعي عند وجود إنترنت", "voice_cloud", true)
        switch("تفعيل كلمة التنبيه (لا ترد إلا إذا سمعت اسمها)", "wake_word", false)
        field("كلمة التنبيه", "wake_name", "روز")
        switch("إظهار زر الميكروفون (اضغط ليبدأ الاستماع) — عند الإخفاء يكون الاستماع تلقائياً", "ptt", false)
        switch("إبقاء الشاشة مضاءة", "keep_on", true)

        section("البطارية والشحن وUSB")
        number("تنبيه أول عند نسبة %", "low1", 20)
        number("تنبيه ثانٍ (حرج) عند نسبة %", "low2", 10)
        switch("إعلان بدء الشحن وفصله", "ann_charge", true)
        switch("إعلان توصيل USB وفصله", "ann_usb", true)
        switch("إعلان اكتمال الشحن", "ann_full", true)

        section("الوضع الهادئ / الليلي")
        hint("في الوضع الهادئ يخفّ الصوت ويقل السطوع وتحتاج روز لسماع اسمها (أو لمسة على الوجه) لتجيب.")
        choice("الوضع", "quiet_mode", listOf("auto" to "تلقائي حسب الوقت", "on" to "مفعّل دائماً", "off" to "متوقف"), "auto")
        time("يبدأ عند", "quiet_start", 23 * 60)
        time("ينتهي عند", "quiet_end", 7 * 60)
        number("مستوى الصوت في الوضع الهادئ %", "quiet_volume", 30)
        number("سطوع الشاشة في الوضع الهادئ %", "quiet_brightness", 5)
        switch("السماح بإعلانات الشحن وUSB في الوضع الهادئ (البطارية الحرجة تُعلن دائماً)", "quiet_events", false)

        section("النظام")
        button("اجعل روز الشاشة الرئيسية") { startActivity(Intent(Settings.ACTION_HOME_SETTINGS)) }
        button("صلاحية قراءة الإشعارات") { startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)) }
        button("استثناء روز من توفير البطارية") { startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) }
    }

    // ---------- عناصر الواجهة ----------
    private fun text(t: String, size: Float, bold: Boolean = false) = TextView(this).apply {
        text = t; textSize = size; if (bold) setTypeface(typeface, android.graphics.Typeface.BOLD)
        setPadding(0, px(6), 0, px(6)); box.addView(this)
    }
    private fun section(t: String) {
        text(t, 18f, bold = true).apply { setTextColor(0xFF86D7FF.toInt()); setPadding(0, px(26), 0, px(6)) }
    }
    private fun hint(t: String) { text(t, 13f).apply { alpha = .7f } }
    private fun label(t: String) { text(t, 15f) }

    private fun button(t: String, onClick: () -> Unit) {
        box.addView(Button(this).apply { text = t; setOnClickListener { onClick() } },
            LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(6) })
    }

    private fun field(l: String, key: String, def: String, secret: Boolean = false) {
        label(l)
        val e = EditText(this).apply {
            setText(Prefs.str(key, def)); setSingleLine(true); gravity = Gravity.START
            inputType = if (secret) InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD else InputType.TYPE_CLASS_TEXT
            doAfterTextChanged { Prefs.putStr(key, it.toString()) }
        }
        box.addView(e, LinearLayout.LayoutParams(-1, -2))
    }

    private fun number(l: String, key: String, def: Int) {
        label(l)
        val e = EditText(this).apply {
            setText(Prefs.int(key, def).toString()); inputType = InputType.TYPE_CLASS_NUMBER; setSingleLine(true)
            doAfterTextChanged { it.toString().toIntOrNull()?.let { v -> Prefs.putInt(key, v.coerceIn(0, 100)) } }
        }
        box.addView(e, LinearLayout.LayoutParams(-1, -2))
    }

    private fun switch(l: String, key: String, def: Boolean) {
        box.addView(SwitchCompat(this).apply {
            text = l; isChecked = Prefs.bool(key, def); setPadding(0, px(8), 0, px(8))
            setOnCheckedChangeListener { _, v -> Prefs.putBool(key, v) }
        }, LinearLayout.LayoutParams(-1, -2))
    }

    private fun choice(l: String, key: String, opts: List<Pair<String, String>>, def: String) {
        label(l)
        val sp = Spinner(this)
        sp.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, opts.map { it.second })
        sp.setSelection(opts.indexOfFirst { it.first == Prefs.str(key, def) }.coerceAtLeast(0))
        sp.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(p: AdapterView<*>?, v: View?, pos: Int, id: Long) { Prefs.putStr(key, opts[pos].first) }
            override fun onNothingSelected(p: AdapterView<*>?) {}
        }
        box.addView(sp, LinearLayout.LayoutParams(-1, -2))
    }

    private fun time(l: String, key: String, def: Int) {
        fun fmt(m: Int) = "%02d:%02d".format(m / 60, m % 60)
        val b = Button(this)
        b.text = "$l: ${fmt(Prefs.int(key, def))}"
        b.setOnClickListener {
            val cur = Prefs.int(key, def)
            TimePickerDialog(this, { _, h, m -> Prefs.putInt(key, h * 60 + m); b.text = "$l: ${fmt(h * 60 + m)}" },
                cur / 60, cur % 60, true).show()
        }
        box.addView(b, LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(6) })
    }
}
