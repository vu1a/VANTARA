package com.vantara.plugins.translation

import android.app.Activity
import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.PowerManager
import android.view.FrameMetrics
import android.view.Window
import com.getcapacitor.JSObject

/** يعدّ إطارات نافذة التطبيق وأنت تلف (Debug وحده)، ويقول حال الشاشة والطاقة. خيطه وحده، ولا يلمس خيط الواجهة. */
internal class FrameWatch(private val activity: () -> Activity?, private val busy: () -> Boolean) {
    private val tally = FrameTally()
    private var handler: Handler? = null
    private var window: Window? = null
    private val rates = HashMap<Int, Int>()
    private var saver = 0; private var strokes = 0
    @Volatile private var period = 16_666_667L

    private val listener = Window.OnFrameMetricsAvailableListener { _, m, _ -> tally.frame(m.getMetric(FrameMetrics.VSYNC_TIMESTAMP), period, busy()) }

    /** بدء لفة وانتهاؤها. يُنادى من خيط عمل؛ والتسجيل على خيط الواجهة لأن النافذة له. */
    @Synchronized fun moving(on: Boolean) {
        val act = activity() ?: return
        if (on) {
            if (window != null) return
            val rate = rate(act); period = (1e9 / rate).toLong()
            strokes++; rates.merge(Math.round(rate), 1, Int::plus); if (power(act).isPowerSaveMode) saver++
            val to = handler ?: Handler(HandlerThread("vantara-frames").apply { start() }.looper).also { handler = it }
            window = act.window.also { w -> act.runOnUiThread { runCatching { w.addOnFrameMetricsAvailableListener(listener, to) } } }
        } else window?.let { w -> window = null; act.runOnUiThread { runCatching { w.removeOnFrameMetricsAvailableListener(listener) } }; tally.stop() }
    }

    fun json(): JSObject {
        val out = JSObject(); val act = activity()
        if (act != null) {
            val pm = power(act)
            out.put("refreshHz", Math.round(rate(act))).put("maxHz", Math.round(screen(act)?.supportedModes?.maxOfOrNull { it.refreshRate } ?: 0f)).put("powerSave", pm.isPowerSaveMode)
            if (Build.VERSION.SDK_INT >= 29) out.put("thermal", pm.currentThermalStatus)
            // 1 = الحد الذي يبدأ عنده التقييد
            if (Build.VERSION.SDK_INT >= 30) pm.getThermalHeadroom(10).takeIf { it.isFinite() }?.let { out.put("headroom", Math.round(it * 100) / 100.0) }
        }
        synchronized(this) { out.put("strokes", strokes).put("savedStrokes", saver).put("rates", JSObject().also { r -> rates.forEach { (hz, n) -> r.put("$hz", n) } }) }
        fun side(s: FrameTally.Side) = JSObject().put("frames", s.frames).put("late", s.late).put("fps", s.fps).put("movingMs", s.movingNs / 1_000_000).put("worstMs", s.worstNs / 1_000_000)
        return synchronized(tally) { out.put("translating", side(tally.translating)).put("quiet", side(tally.quiet)) }
    }

    fun close() { moving(false); handler?.looper?.quitSafely(); handler = null }

    private fun power(c: Context) = c.getSystemService(Context.POWER_SERVICE) as PowerManager
    @Suppress("DEPRECATION") private fun screen(a: Activity) = if (Build.VERSION.SDK_INT >= 30) a.display else a.windowManager.defaultDisplay
    private fun rate(a: Activity) = screen(a)?.refreshRate?.takeIf { it > 1f } ?: 60f
}
