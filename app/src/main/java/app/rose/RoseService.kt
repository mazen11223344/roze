package app.rose

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.Handler
import android.os.IBinder
import android.os.Looper

/** خدمة أمامية: تبقي روز حية وتراقب الشحن والبطارية وUSB وتعيد الوجه عند إيقاظ الشاشة. */
class RoseService : Service() {
    private val h = Handler(Looper.getMainLooper())
    private var lastPowerMsg = 0L
    private val fired = mutableSetOf<Int>()
    private var wasFull = false
    private var firstBattery = true
    private var usbConnected: Boolean? = null

    private val rx = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            when (i.action) {
                Intent.ACTION_SCREEN_ON -> Events.showFace(c)
                Intent.ACTION_POWER_CONNECTED -> onPower(true)
                Intent.ACTION_POWER_DISCONNECTED -> onPower(false)
                Intent.ACTION_BATTERY_CHANGED -> onBattery(i)
                "android.hardware.usb.action.USB_STATE" -> onUsb(i)
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel("rose", "Rose", NotificationManager.IMPORTANCE_LOW))
        startForeground(1, Notification.Builder(this, "rose")
            .setContentTitle("روز تعمل").setSmallIcon(android.R.drawable.ic_btn_speak_now).setOngoing(true).build())
        val f = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_ON); addAction(Intent.ACTION_POWER_CONNECTED)
            addAction(Intent.ACTION_POWER_DISCONNECTED); addAction(Intent.ACTION_BATTERY_CHANGED)
            addAction("android.hardware.usb.action.USB_STATE")
        }
        registerReceiver(rx, f)
        Notes.rescheduleAll(this)
    }

    private fun batt(level: Int) = "البطارية عند ${Ar.num(level)} بالمئة"

    /** الوضع الهادئ يكتم الإعلانات العادية، أما الحرجة فتُعلن دائماً */
    private fun announce(msg: String, critical: Boolean = false) {
        if (Quiet.active() && !critical && !Prefs.bool("quiet_events", false)) return
        Events.post(msg)
        Events.wake(this)
    }

    private fun onPower(connected: Boolean) {
        lastPowerMsg = System.currentTimeMillis()
        h.postDelayed({
            if (!Prefs.bool("ann_charge", true)) return@postDelayed
            val b = Phone.battery(this)
            announce(when {
                connected && b.plugged == BatteryManager.BATTERY_PLUGGED_USB -> "[happy] وصلت كابل USB وبدأ الشحن. ${batt(b.level)}."
                connected -> "[happy] بدأ الشحن، شكراً! ${batt(b.level)}."
                else -> "[neutral] فصلت الشاحن. ${batt(b.level)}."
            })
        }, 1200)
    }

    private fun onUsb(i: Intent) {
        val connected = i.getBooleanExtra("connected", false)
        if (usbConnected == null) { usbConnected = connected; return }
        if (connected == usbConnected) return
        usbConnected = connected
        if (!Prefs.bool("ann_usb", true)) return
        h.postDelayed({
            if (System.currentTimeMillis() - lastPowerMsg < 3000) return@postDelayed   // رسالة الشحن تكفي
            announce(if (connected) "[neutral] تم توصيل كابل USB. إذا تبيني أفتح لك إعدادات USB قل: غيري وضع USB."
                     else "[neutral] انفصل كابل USB.")
        }, 1500)
    }

    private fun onBattery(i: Intent) {
        val lv = i.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
        val sc = i.getIntExtra(BatteryManager.EXTRA_SCALE, 100)
        if (lv < 0) return
        val pct = lv * 100 / sc
        val st = i.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
        val charging = st == BatteryManager.BATTERY_STATUS_CHARGING || st == BatteryManager.BATTERY_STATUS_FULL
        val first = firstBattery; firstBattery = false

        val l1 = Prefs.int("low1", 20); val l2 = Prefs.int("low2", 10)
        val th = listOf(l1, l2).filter { it in 1..99 }.distinct()
        if (charging) fired.clear() else fired.removeAll { pct > it }
        if (!charging && !first) {
            val hit = th.filter { pct <= it }.minOrNull()
            if (hit != null && hit !in fired) {
                fired.addAll(th.filter { it >= hit })
                if (hit <= l2) announce("[surprised] البطارية ضعيفة جداً، ${batt(pct)}! وصّليني بالشاحن بسرعة.", critical = true)
                else announce("[sad] البطارية بدأت تخلص، ${batt(pct)}. وصّليني بالشاحن إذا تقدر.")
            }
        } else if (first) fired.addAll(th.filter { pct <= it })
        if (charging && pct >= 100) {
            if (!wasFull && !first && Prefs.bool("ann_full", true)) announce("[happy] اكتمل الشحن! تقدر تفصل الشاحن.")
            wasFull = true
        } else if (pct < 100) wasFull = false
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int) = START_STICKY
    override fun onBind(intent: Intent?): IBinder? = null
    override fun onDestroy() { unregisterReceiver(rx); super.onDestroy() }
}
