package app.rose

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.GestureDetector
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageButton
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat

/** وجه روز فقط: لا إعدادات ولا نوافذ هنا. تُفتح كشاشة رئيسية وفوق القفل. */
class MainActivity : AppCompatActivity() {
    private lateinit var face: FaceView
    private lateinit var mic: ImageButton
    private lateinit var brain: RoseBrain
    private val ui = Handler(Looper.getMainLooper())
    private var boostUntil = 0L
    private val tick = object : Runnable {
        override fun run() { applyBrightness(); ui.postDelayed(this, 20_000) }
    }

    @Suppress("DEPRECATION")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON)

        face = FaceView(this)
        val root = FrameLayout(this).apply {
            setBackgroundColor(Color.BLACK)
            addView(face, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        }
        val d = resources.displayMetrics.density
        mic = ImageButton(this).apply {
            setImageResource(R.drawable.ic_mic)
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(0x2286D7FF) }
            alpha = .7f
        }
        root.addView(mic, FrameLayout.LayoutParams((64 * d).toInt(), (64 * d).toInt(), Gravity.BOTTOM or Gravity.END)
            .apply { setMargins(0, 0, (28 * d).toInt(), (28 * d).toInt()) })
        setContentView(root)

        brain = RoseBrain(this, face)
        brain.onMode = { ptt -> mic.visibility = if (ptt) View.VISIBLE else View.GONE }
        mic.setOnClickListener { boost(); brain.pressTalk() }
        mic.setOnLongClickListener { brain.setPushToTalk(!brain.pushToTalk, restart = true); true }

        // لمسة = إسكات روز + إنعاش السطوع + الاستماع دون كلمة تنبيه، ضغطة مطولة = إظهار/إخفاء الزر
        val gd = GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: MotionEvent) = true
            override fun onSingleTapUp(e: MotionEvent): Boolean { boost(); brain.touch(); return true }
            override fun onLongPress(e: MotionEvent) { brain.setPushToTalk(!brain.pushToTalk, restart = true) }
        })
        face.setOnTouchListener { _, e -> gd.onTouchEvent(e) }

        startForegroundService(Intent(this, RoseService::class.java))
    }

    override fun onResume() {
        super.onResume()
        hideUi()
        if (Prefs.bool("keep_on", true)) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        applyBrightness(); ui.postDelayed(tick, 20_000)
        brain.reloadSettings()
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) brain.start()
    }

    override fun onPause() { super.onPause(); ui.removeCallbacks(tick); brain.stop() }
    override fun onDestroy() { super.onDestroy(); brain.destroy() }

    private fun boost() {
        boostUntil = System.currentTimeMillis() + 15_000
        applyBrightness()
        ui.postDelayed({ applyBrightness() }, 15_500)
    }

    private fun applyBrightness() {
        val a = window.attributes
        a.screenBrightness = if (System.currentTimeMillis() < boostUntil) -1f else Quiet.brightness()
        window.attributes = a
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) { super.onWindowFocusChanged(hasFocus); if (hasFocus) hideUi() }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() { /* روز هي الشاشة الرئيسية */ }

    @Suppress("DEPRECATION")
    private fun hideUi() {
        window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_LAYOUT_STABLE or
            View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or
            View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_FULLSCREEN or
            View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
    }
}
