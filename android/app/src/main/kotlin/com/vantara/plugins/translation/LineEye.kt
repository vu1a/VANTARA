package com.vantara.plugins.translation

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtSession

/**
 * سطر كما كُتب: [box] صندوقه القائم، ومركزه ([cx]، [cy]) وطوله [w] وسُمكه [h] وميله [angle] بالدرجات (موجب = ينزل إلى اليمين).
 * [score]: ثقة العين أنه كتابة.
 */
internal class TextLine(val box: Box, val cx: Float, val cy: Float, val w: Float, val h: Float, val angle: Float, val score: Float) {
    fun down(dy: Int) = TextLine(Box(box.x1, box.y1 + dy, box.x2, box.y2 + dy), cx, cy + dy, w, h, angle, score)
}

/**
 * العين الثانية: كاشف أسطر عام (PP-OCRv6 tiny det، Apache-2.0، 1.8MB) لا يعرف ما الفقاعة. كاشف الفقاعات ([Detector]) تدرّب على كلام
 * القصص ويرى الصفحة مربعًا مضغوطًا، فيسكت عن لافتة واسم على باب وشاشة جوال وضحكة مكتوبة على الجدار، والاثنان معًا يسكتان عن شيء واحد نادرًا:
 * ما أخطأه أحدهما يُمسكه الآخر. ولا يُؤخذ بقول هذه العين وحدها: ما رأته يُقرأ ([QuickReader.unseen])، والرسم لا يُقرأ.
 */
internal class LineEye private constructor(private val session: OrtSession) {
    constructor(model: ByteArray) : this(Ort.open(model, Ort.Engine("detector-eye", 1, 0, spin = false)))

    private val input = session.inputNames.first()

    /** ما في مدى رأسي بعينه ([QuickReader.doubts])، بمواضع الصورة كلها. */
    fun lines(img: RgbImage, where: List<IntRange>): List<TextLine> = where.flatMap { r -> if (r.first == 0 && r.last >= img.height - 1) lines(img) else lines(img.crop(0, r.first, img.width, r.last + 1)).map { it.down(r.first) } }

    /**
     * دور كشف بأولوية صفحته في [InferenceLanes]، وبخيط واحد: صفحتان بخيط لكل منهما أوفر من صفحة بخيطين (260مث معالج للصفحة بدل 339)، ولا قفل يجعل
     * الصفحات كلها صفًا واحدًا.
     */
    fun lines(img: RgbImage): List<TextLine> {
        val s = minOf(1f, maxOf(SIDE, minOf(WIDE, img.width * 4 / 5)).toFloat() / img.width)
        val w = maxOf(1, Math.round(img.width * s / 32)) * 32; val h = maxOf(1, Math.round(img.height * s / 32)) * 32
        val small = if (w < img.width) QuickEyes.shrink(img, w, h) else img.resize(w, h)
        val plane = w * h; val x = FloatArray(3 * plane)
        // ترتيب القنوات والمتوسطات كما دُرّب النموذج: BGR
        for (i in 0 until plane) for (c in 0..2) x[c * plane + i] = ((small.data[i * 3 + 2 - c].toInt() and 0xff) / 255f - MEAN[c]) / STD[c]
        val map = Ort.run(session, mapOf(input to Ort.tensor(x, 1, 3, h.toLong(), w.toLong())), heavy = false).use { r -> FloatArray(plane).also { (r[0] as OnnxTensor).floatBuffer.get(it) } }
        return read(map, w, h, img.width.toFloat() / w, img.height.toFloat() / h, img.width, img.height)
    }

    fun close() = session.close()

    companion object {
        /** عرض ما تراه: شريط الويبتون (690 إلى 900) يكفيه 736، وصفحة المانجا الواسعة تبقى أربعة أخماسها، وإلا اختفت لافتة حرفها 12 بكسلًا. */
        const val SIDE = 736
        const val WIDE = 1080
        private const val LIT = 0.2f
        private const val SURE = 0.45f
        private val MEAN = floatArrayOf(0.485f, 0.456f, 0.406f)
        private val STD = floatArrayOf(0.229f, 0.224f, 0.225f)

        /** من خريطة الاحتمال إلى أسطر: كل بقعة مضيئة سطر، بمحورها الأطول. النموذج يرسم لبّ السطر وحده، فيُوسَّع إلى حروفه. */
        internal fun read(map: FloatArray, w: Int, h: Int, sx: Float, sy: Float, width: Int, height: Int): List<TextLine> {
            val lit = ByteMask(w, h); for (i in map.indices) if (map[i] > LIT) lit.data[i] = 1
            val (labels, comps) = QuickInk.components(lit, true); if (comps.isEmpty()) return emptyList()
            val n = comps.size + 1; val sum = FloatArray(n); val mx = DoubleArray(n); val my = DoubleArray(n); val xx = DoubleArray(n); val yy = DoubleArray(n); val xy = DoubleArray(n)
            for (i in labels.indices) { val k = labels[i]; if (k == 0) continue; val x = (i % w) * sx.toDouble(); val y = (i / w) * sy.toDouble(); sum[k] += map[i]; mx[k] += x; my[k] += y; xx[k] += x * x; yy[k] += y * y; xy[k] += x * y }
            val low = DoubleArray(n) { 1e9 }; val high = DoubleArray(n) { -1e9 }; val left = DoubleArray(n) { 1e9 }; val right = DoubleArray(n) { -1e9 }; val turn = DoubleArray(n)
            for (c in comps) { val k = c.label; val a = c.area.toDouble(); mx[k] /= a; my[k] /= a
                val u = xx[k] / a - mx[k] * mx[k]; val v = yy[k] / a - my[k] * my[k]; val q = xy[k] / a - mx[k] * my[k]
                val gap = Math.sqrt((u - v) * (u - v) + 4 * q * q); val long = (u + v + gap) / 2; val short = (u + v - gap) / 2
                // بقعة قريبة من المربع لا محور لها: كلمة من حرفين تُقرأ مستوية
                turn[k] = if (long > short * 5) 0.5 * Math.atan2(2 * q, u - v) else 0.0 }
            for (i in labels.indices) { val k = labels[i]; if (k == 0) continue; val x = (i % w) * sx - mx[k]; val y = (i / w) * sy - my[k]; val c = Math.cos(turn[k]); val s = Math.sin(turn[k]); val along = x * c + y * s; val off = y * c - x * s
                if (along < left[k]) left[k] = along; if (along > right[k]) right[k] = along; if (off < low[k]) low[k] = off; if (off > high[k]) high[k] = off }
            return comps.mapNotNull { c -> val k = c.label; val score = sum[k] / c.area; if (score < SURE || c.w < 3 || c.h < 2) return@mapNotNull null
                val lw = right[k] - left[k] + sx; val lh = high[k] - low[k] + sy; val grow = lw * lh * 0.72 / (lw + lh); val fw = lw + 2 * grow; val fh = lh + 2 * grow
                val cs = Math.cos(turn[k]); val sn = Math.sin(turn[k]); val ma = (left[k] + right[k]) / 2; val mo = (low[k] + high[k]) / 2; val cx = mx[k] + ma * cs - mo * sn; val cy = my[k] + ma * sn + mo * cs
                val hw = (Math.abs(cs) * fw + Math.abs(sn) * fh) / 2; val hh = (Math.abs(sn) * fw + Math.abs(cs) * fh) / 2
                val b = Box(Math.floor(cx - hw).toInt().coerceIn(0, width), Math.floor(cy - hh).toInt().coerceIn(0, height), Math.ceil(cx + hw).toInt().coerceIn(0, width), Math.ceil(cy + hh).toInt().coerceIn(0, height))
                if (b.w < 6 || b.h < 6) null else TextLine(b, cx.toFloat(), cy.toFloat(), fw.toFloat(), fh.toFloat(), Math.toDegrees(turn[k]).toFloat(), score) }
        }

        /** أين ملف النموذج: يضعه من يملك موارد التطبيق مرة ([TranslationPlugin])، ويُفتح عند أول صفحة ويبقى. */
        @Volatile var model: (() -> ByteArray)? = null
        private var opened: LineEye? = null
        /** null = لا ملف (بناء بلا موارد): تبقى العين الأولى وحدها كما كانت. */
        @Synchronized fun shared(): LineEye? = opened ?: model?.let { m -> runCatching { LineEye(m()) }.getOrNull() }?.also { opened = it }
    }
}

/** سطر مائل أو قائم مستويًا كما يُقرأ: مستطيله من الصورة مُدارًا. [more]: زيادة دوران (90 لسطر مكتوب على جنبه). */
internal fun RgbImage.level(l: TextLine, more: Int = 0): RgbImage {
    val a = Math.toRadians(l.angle.toDouble() + more); val c = Math.cos(a); val s = Math.sin(a); val side = more % 180 != 0
    val w = Math.ceil((if (side) l.h else l.w).toDouble()).toInt().coerceIn(4, 4096); val h = Math.ceil((if (side) l.w else l.h).toDouble()).toInt().coerceIn(4, 2048); val out = ByteArray(w * h * 3)
    for (y in 0 until h) for (x in 0 until w) {
        val dx = x + 0.5 - w / 2.0; val dy = y + 0.5 - h / 2.0; val fx = (l.cx + dx * c - dy * s - 0.5).coerceIn(0.0, width - 1.0); val fy = (l.cy + dx * s + dy * c - 0.5).coerceIn(0.0, height - 1.0)
        val x0 = fx.toInt(); val y0 = fy.toInt(); val x1 = minOf(width - 1, x0 + 1); val y1 = minOf(height - 1, y0 + 1); val tx = fx - x0; val ty = fy - y0
        for (q in 0..2) { fun v(xx: Int, yy: Int) = data[(yy * width + xx) * 3 + q].toInt() and 0xff
            out[(y * w + x) * 3 + q] = ((v(x0, y0) * (1 - tx) + v(x1, y0) * tx) * (1 - ty) + (v(x0, y1) * (1 - tx) + v(x1, y1) * tx) * ty + 0.5).toInt().toByte() }
    }
    return RgbImage(w, h, out)
}
