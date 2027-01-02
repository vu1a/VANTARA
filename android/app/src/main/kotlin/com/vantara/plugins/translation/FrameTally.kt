package com.vantara.plugins.translation

/**
 * الإطارات التي عرضها الجوال فعلًا وأنت تلف، مع الترجمة ومن دونها. رقم لا إحساس: الشاشة قد تكون على 60Hz أصلًا (توفير الطاقة يثبّتها)، وقد تكون على
 * 120 والإطارات تتأخر. لا شيء شخصي هنا: أعداد وأزمنة. حساب نقي يُختبر على الحاسوب، ومصدره [FrameWatch].
 */
internal class FrameTally {
    /** [late]: إطار تأخر نصف فترة أو أكثر عن موعده. */
    class Side { var frames = 0; var late = 0; var movingNs = 0L; var worstNs = 0L
        val fps get() = if (movingNs <= 0) 0.0 else Math.round(frames * 1e10 / movingNs) / 10.0 }

    val translating = Side(); val quiet = Side()
    private var last = 0L

    /** [vsync]: لحظة الإطار. [period]: فترة الشاشة الآن. صفحة ساكنة لا تُرسم: فجوة أطول من [PAUSE_NS] توقف لا تأخر. */
    @Synchronized fun frame(vsync: Long, period: Long, busy: Boolean) {
        val gap = vsync - last; val fresh = last == 0L; last = vsync
        if (fresh || gap <= 0 || gap > PAUSE_NS || period <= 0) return
        val side = if (busy) translating else quiet
        side.frames++; side.movingNs += gap; if (gap > side.worstNs) side.worstNs = gap
        if (gap > period * 3 / 2) side.late++
    }
    /** توقف اللف: أول إطار بعده لا يُقاس بآخر إطار قبله. */
    @Synchronized fun stop() { last = 0L }

    companion object { const val PAUSE_NS = 250_000_000L }
}
