package com.vantara.plugins.translation

import java.util.concurrent.Callable
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

/**
 * المرحلة السريعة: كشف RT-DETR ثم حبر وأسطر بلا نموذج ([QuickInk]) ثم قراءة PP-OCR متوازية.
 * لا CTD ولا YOLO-seg ولا LaMa. نقي (بلا أصناف أندرويد) فيُقاس على JVM كما هو.
 */
internal object QuickReader {
    /** خيط لكل سطر: جلسة القراءة خيطها واحد، فأربعة أسطر معًا أسرع من سطر واحد بأربعة خيوط. */
    val PARALLEL = maxOf(1, minOf(4, Runtime.getRuntime().availableProcessors()))
    private val pool = ThreadPoolExecutor(PARALLEL, PARALLEL, 20, TimeUnit.SECONDS, LinkedBlockingQueue()) { r -> Thread(r, "translation-quick").apply { isDaemon = true } }.apply { allowCoreThreadTimeOut(true) }

    class Draft(val det: Detection, val holder: Detection?, val ink: QuickInk.Result)

    private fun window(d: Box, holder: Box?): Box {
        if (holder != null) return holder
        val pad = maxOf(24, minOf(160, (minOf(d.w, d.h) * 0.6f).toInt()))
        return Box(d.x1 - pad, d.y1 - pad, d.x2 + pad, d.y2 + pad)
    }

    /** ما زاده الامتداد يقع خارج ورق الكلام. */
    private fun beyond(ink: QuickInk.Result, box: Box, whole: Box): Boolean {
        val m = ink.bubble ?: return true; var out = 0; var all = 0
        for (y in whole.y1 until whole.y2 step 2) for (x in whole.x1 until whole.x2 step 2) { if (x in box.x1 until box.x2 && y in box.y1 until box.y2) continue; all++; val i = x - ink.x0; val j = y - ink.y0; if (i !in 0 until m.width || j !in 0 until m.height || m[i, j].toInt() == 0) out++ }
        return all > 0 && out > all * 0.5f
    }

    /** حبر كل صندوق نص وأسطره. صندوقان لجملة واحدة في الورق نفسه يُدمجان قبل القراءة. */
    fun drafts(img: RgbImage, dets: List<Detection>, beside: List<Box> = emptyList()): List<Draft> {
        val all = joined(img, dets, beside); if (all.none { it.det.text.isNotEmpty() }) return all
        // سطران عُرفا وصارا جملة يمتدان على ما بينهما: ما أثبتته القراءة وحدها وصار داخلهما جزء منهما، لا منطقة ثانية فوقهما تُسقط الاثنتين
        val sure = all.filter { it.det.text.isEmpty() }.map { d -> d.ink.lines.fold(d.det.box) { a, b -> a.union(b) } }
        return all.filter { o -> o.det.text.isEmpty() || sure.none { it.contains(o.det.box) > 0.3f } }
    }

    /** صندوق نص إلى حبره وأسطره، في فقاعته إن كانت له. [others]: نصوص غيره. */
    private fun draft(img: RgbImage, d: Detection, holders: List<Detection>, others: List<Box>): Draft {
        val holder = holders.filter { it.box.contains(d.box) >= 0.8f }.minByOrNull { it.box.area }
        val ink = QuickInk.of(img, d.box, window(d.box, holder?.box), others, holder != null || d.label == "text_bubble")
        if (holder == null) {
            val whole = QuickInk.reach(img, d.box, ink, others)
            // فوق الورق يكفي ما فيه؛ إلا جملة تعبر إطار اللوحة إلى ما بعده: الكاشف يقصّها عنده، فيبقى آخرها بالإنجليزية
            if (whole.area > d.box.area * 1.08f && (ink.paper == null || beyond(ink, d.box, whole))) {
                val more = QuickInk.of(img, whole, window(whole, null), others, d.label == "text_bubble")
                if (more.lines.size >= ink.lines.size) return Draft(d.copy(box = if (more.tone != null) more.lines.reduce { a, b -> a.union(b) } else whole), null, more)
            }
        }
        // فوق المتدرّج لا ورق يحدّ العربي: مكانه الأسطر نفسها، لا صندوق كاشف قد يخرج عن الفقاعة
        return Draft(if (ink.tone != null) d.copy(box = ink.lines.reduce { a, b -> a.union(b) }) else d, holder, ink)
    }
    private fun holders(dets: List<Detection>) = dets.filter { it.label == "bubble" && it.score >= 0.30f }

    private fun joined(img: RgbImage, dets: List<Detection>, beside: List<Box>): List<Draft> {
        val holders = holders(dets)
        fun make(d: Detection, others: List<Box>) = draft(img, d, holders, others)
        var texts = halves(Regions.mergeTextBoxes(dets).filter { it.score >= Regions.MIN_SCORE })
        var out = texts.map { d -> make(d, texts.filter { it !== d }.map { it.box } + beside) }
        repeat(3) {
            val pair = out.indices.firstNotNullOfOrNull { i -> (i + 1 until out.size).firstOrNull { sameSentence(out[i], out[it]) }?.let { i to it } } ?: return out
            val a = out[pair.first].det; val b = out[pair.second].det
            val joined = Detection(a.box.union(b.box), maxOf(a.score, b.score), if (a.score >= b.score) a.label else b.label)
            texts = texts.filter { it !== a && it !== b } + joined
            out = out.filterIndexed { i, _ -> i != pair.first && i != pair.second } + make(joined, texts.filter { it !== joined }.map { it.box } + beside)
        }
        return out
    }

    /** صندوقان يتقاطعان على السطر نفسه نصفا نص واحد (نص عريض فوق تدرّج): كل نصف وحده كلمة مقطوعة. */
    internal fun halves(texts: List<Detection>): List<Detection> {
        val out = ArrayList<Detection>()
        for (d in texts) {
            val i = out.indexOfFirst { o ->
                val w = minOf(o.box.x2, d.box.x2) - maxOf(o.box.x1, d.box.x1); val h = minOf(o.box.y2, d.box.y2) - maxOf(o.box.y1, d.box.y1)
                w > 0 && h >= 0.7f * minOf(o.box.h, d.box.h) && w * h >= 0.08f * minOf(o.box.area, d.box.area) && w < 0.6f * minOf(o.box.w, d.box.w)
            }
            if (i < 0) out.add(d) else out[i] = Detection(out[i].box.union(d.box), maxOf(out[i].score, d.score), if (out[i].score >= d.score) out[i].label else d.label)
        }
        return out
    }

    private fun sameSentence(a: Draft, b: Draft): Boolean {
        if (a.ink.paper == null || b.ink.paper == null) return false
        val p = a.det.box; val q = b.det.box
        val gh = maxOf(a.ink.glyphHeight, b.ink.glyphHeight)
        if (minOf(a.ink.glyphHeight, b.ink.glyphHeight) < gh * 0.65f) return false
        val overlap = minOf(p.x2, q.x2) - maxOf(p.x1, q.x1)
        val gap = maxOf(p.y1, q.y1) - minOf(p.y2, q.y2)
        if (overlap < minOf(p.w, q.w) * 0.5f || gap > gh * 1.5f) return false
        // ورق واحد فعلًا: منتصف الثاني داخل فقاعة الأول
        val m = a.ink.bubble!!; val x = (q.x1 + q.x2) / 2 - a.ink.x0; val y = (q.y1 + q.y2) / 2 - a.ink.y0
        return x in 0 until m.width && y in 0 until m.height && m[x, y].toInt() != 0
    }

    /** قصاصة السطر للقراءة. فوق الورق: حبر هذا السطر وحده على لون الورق، فلا إطار ولا ذيل سطر مجاور. */
    fun lineImage(img: RgbImage, r: QuickInk.Result, line: Box, pad: Int = 4): RgbImage {
        val b = Box(maxOf(0, line.x1 - pad), maxOf(0, line.y1 - pad), minOf(img.width, line.x2 + pad), minOf(img.height, line.y2 + pad))
        val crop = img.crop(b.x1, b.y1, b.x2, b.y2)
        val paper = r.paper ?: return crop
        val near = 2
        for (y in 0 until crop.height) for (x in 0 until crop.width) {
            val ix = b.x1 + x - r.x0; val iy = b.y1 + y - r.y0
            var ours = false
            if (b.y1 + y >= line.y1 - 1 && b.y1 + y <= line.y2) {
                loop@ for (yy in maxOf(0, iy - near)..minOf(r.ink.height - 1, iy + near)) for (xx in maxOf(0, ix - near)..minOf(r.ink.width - 1, ix + near))
                    if (r.ink.data[yy * r.ink.width + xx].toInt() != 0) { ours = true; break@loop }
            }
            if (!ours) { val i = (y * crop.width + x) * 3; crop.data[i] = paper[0].toByte(); crop.data[i + 1] = paper[1].toByte(); crop.data[i + 2] = paper[2].toByte() }
        }
        return crop
    }

    class Read(val lines: List<OcrLine>, val confidence: Float, val failed: Int, val retried: Int) {
        val text get() = flow(lines.filter { it.text.isNotEmpty() }.map { it.box to it.text })
    }

    /** قارئان: [fast] صغير لكل الأسطر، و[careful] (المعتمد سابقًا) لما شُكّ فيه وحده. و[eye]: العين الثانية على الصفحة. */
    class Readers(val fast: LatinOcr, val careful: LatinOcr, val eye: LineEye? = LineEye.shared())

    /** سطر لا يُعاد: كل حرف فيه موثوق. */
    private fun sure(r: LineRead) = r.text.isNotBlank() && r.weakest >= SURE_CHAR && r.confidence >= 0.9f
    internal const val SURE_CHAR = 0.65f

    /** كل أسطر الصفحة دفعة واحدة على [PARALLEL] خيوط؛ الأعرض أولًا كي لا ينتظر الجميع آخر سطر طويل. */
    fun read(img: RgbImage, drafts: List<Draft>, ocr: Readers): List<Read> {
        class Job(val d: Int, val l: Int, val box: Box)
        val jobs = drafts.flatMapIndexed { i, d -> d.ink.lines.mapIndexed { k, b -> Job(i, k, b) } }
        val out = Array(drafts.size) { arrayOfNulls<LineRead>(drafts[it].ink.lines.size) }
        val retried = IntArray(drafts.size)
        fun run(list: List<Job>, with: LatinOcr, pad: Int, clean: Boolean, keep: (Job, LineRead) -> Unit) {
            if (list.isEmpty()) return
            val futures = list.sortedByDescending { it.box.w.toFloat() / maxOf(1, it.box.h) }.map { j ->
                j to pool.submit(Callable {
                    val r = drafts[j.d].ink
                    with.recognizeRaw(if (clean) lineImage(img, r, j.box, pad) else img.crop(maxOf(0, j.box.x1 - pad), maxOf(0, j.box.y1 - pad), minOf(img.width, j.box.x2 + pad), minOf(img.height, j.box.y2 + pad)))
                })
            }
            for ((j, f) in futures) keep(j, f.result())
        }
        run(jobs, ocr.fast, 4, true) { j, v -> out[j.d][j.l] = v }
        val doubt = jobs.filter { !sure(out[it.d][it.l]!!) }
        run(doubt, ocr.careful, 4, true) { j, v ->
            retried[j.d]++
            val first = out[j.d][j.l]!!
            // القارئ الدقيق يحكم؛ وإن لم يقرأ شيئًا فما خمّنه الصغير بلا ثقة ليس نصًا (زخرفة، كتابة غير لاتينية)
            if (v.text.isNotBlank() && (v.confidence >= 0.8f || v.confidence > first.confidence)) out[j.d][j.l] = v
            else if (first.confidence < 0.8f) out[j.d][j.l] = LineRead(first.text, minOf(first.confidence, v.confidence), 0f)
        }
        // آخر محاولة: الصورة نفسها بهامش أوسع (الحبر المعزول قد فاته جزء من حرف)
        val weak = doubt.filter { val v = out[it.d][it.l]!!; v.text.isBlank() || v.confidence < 0.8f }
        run(weak, ocr.careful, 8, false) { j, v -> if (v.text.isNotBlank() && v.confidence > out[j.d][j.l]!!.confidence) out[j.d][j.l] = v }
        return drafts.indices.map { i ->
            val ls = drafts[i].ink.lines.mapIndexed { k, b -> OcrLine(b, out[i][k]!!.text, out[i][k]!!.confidence) }
            val bad = ls.count { it.text.isBlank() || it.confidence < Regions.MIN_OCR_CONF }; val told = drafts[i].det.text
            // كلمة مائلة قُرئت حين أُثبتت ولا تُقرأ سطرًا مستويًا: قراءتها معها، فلا تُرسل صورةً ولا يشك حارس المسح أنها رسم
            if (told.isNotEmpty() && (ls.isEmpty() || bad > 0 || ls.minOf { it.confidence } < READ_FAINT || letters(ls.joinToString("") { it.text }) < letters(told))) Read(listOf(OcrLine(if (ls.isEmpty()) drafts[i].det.box else ls.map { it.box }.reduce { a, b -> a.union(b) }, told, drafts[i].det.score)), drafts[i].det.score, 0, retried[i])
            else Read(ls, if (ls.isEmpty() || bad > 0) 0f else ls.map { it.confidence }.average().toFloat(), bad, retried[i])
        }
    }

    private fun <T> java.util.concurrent.Future<T>.result(): T = try { get() } catch (e: java.util.concurrent.ExecutionException) { throw e.cause ?: e }

    /** المساحة الآمنة: جسم الفقاعة حول النص (بلا ذيلها ولا الفقاعة الملتصقة بها)، وهل هو بيضوي. */
    fun area(d: Draft, others: List<Box>): Pair<Box, Boolean> {
        val b = d.det.box; val m = d.ink.bubble ?: return b to false
        val ink = d.ink
        val cx = ((b.x1 + b.x2) / 2 - ink.x0).coerceIn(0, m.width - 1); val cy = ((b.y1 + b.y2) / 2 - ink.y0).coerceIn(0, m.height - 1)
        val wide = IntArray(m.height); val left = IntArray(m.height); val right = IntArray(m.height)
        for (y in 0 until m.height) {
            val c = m.chord(y, cx)
            if (c != null && cx in c[0]..c[1]) { left[y] = c[0]; right[y] = c[1] + 1; wide[y] = c[1] + 1 - c[0] }
        }
        val top = maxOf(1, (maxOf(0, b.y1 - ink.y0) until minOf(m.height, b.y2 - ink.y0)).maxOfOrNull { wide[it] } ?: 1)
        var y0 = cy; var y1 = cy
        while (y0 > 0 && wide[y0 - 1] >= top * 0.42f) y0--
        while (y1 < m.height - 1 && wide[y1 + 1] >= top * 0.42f) y1++
        var x0 = cx; var x1 = cx
        for (y in y0..y1) if (wide[y] > 0) { if (left[y] < x0) x0 = left[y]; if (right[y] > x1) x1 = right[y] }
        var r = Box(ink.x0 + x0, ink.y0 + y0, ink.x0 + x1, ink.y0 + y1 + 1)
        for (o in others) {
            if (minOf(r.x2, o.x2) <= maxOf(r.x1, o.x1) || minOf(r.y2, o.y2) <= maxOf(r.y1, o.y1)) continue
            // نص جار في الورق نفسه: يُقسم الفراغ بينهما
            r = when {
                o.y1 >= b.y2 -> Box(r.x1, r.y1, r.x2, minOf(r.y2, (b.y2 + o.y1) / 2))
                o.y2 <= b.y1 -> Box(r.x1, maxOf(r.y1, (o.y2 + b.y1) / 2), r.x2, r.y2)
                o.x1 >= b.x2 -> Box(r.x1, r.y1, minOf(r.x2, (b.x2 + o.x1) / 2), r.y2)
                o.x2 <= b.x1 -> Box(maxOf(r.x1, (o.x2 + b.x1) / 2), r.y1, r.x2, r.y2)
                else -> r
            }
        }
        fun paper(x: Int, y: Int) = (x - ink.x0) in 0 until m.width && (y - ink.y0) in 0 until m.height && m[x - ink.x0, y - ink.y0].toInt() != 0
        // ورق مفتوح بلا فقاعة (بياض قميص، فراغ بين اللوحات): لا دليل على حدوده، فلا نبتعد عن النص
        if (d.holder == null && open(m)) {
            val gap = (ink.glyphHeight * 0.6f).toInt()
            r = Box(maxOf(r.x1, b.x1 - gap), maxOf(r.y1, b.y1 - gap), minOf(r.x2, b.x2 + gap), minOf(r.y2, b.y2 + gap))
        }
        var oval = 0; var ovalIn = 0; var all = 0; var allIn = 0
        for (j in 0 until 24) for (i in 0 until 24) {
            val fx = (i + 0.5f) / 24; val fy = (j + 0.5f) / 24
            val ok = paper((r.x1 + r.w * fx).toInt(), (r.y1 + r.h * fy).toInt())
            all++; if (ok) allIn++
            if ((fx - 0.5f) * (fx - 0.5f) + (fy - 0.5f) * (fy - 0.5f) <= 0.25f) { oval++; if (ok) ovalIn++ }
        }
        if (allIn >= all * 0.985f) return r to false
        if (ovalIn >= oval * 0.97f) return r to true
        // شكل غير منتظم: أكبر مستطيل حول النص كل صفوفه ورق
        val top0 = maxOf(r.y1, b.y1); val end0 = minOf(r.y2, b.y2)
        var lx = r.x1; var rx = r.x2
        for (y in top0 until end0) { val k = y - ink.y0; if (k in wide.indices && wide[k] > 0) { lx = maxOf(lx, ink.x0 + left[k]); rx = minOf(rx, ink.x0 + right[k]) } }
        lx = minOf(lx, maxOf(r.x1, b.x1)); rx = maxOf(rx, minOf(r.x2, b.x2))
        fun full(y: Int): Boolean { val k = y - ink.y0; return k in wide.indices && wide[k] > 0 && ink.x0 + left[k] <= lx + 1 && ink.x0 + right[k] >= rx - 1 }
        var ty = top0; var by = end0
        while (ty > r.y1 && full(ty - 1)) ty--
        while (by < r.y2 && full(by)) by++
        return Box(lx, ty, rx, by) to false
    }

    private fun open(m: ByteMask): Boolean {
        var n = 0
        for (x in 0 until m.width) { if (m[x, 0].toInt() != 0) n++; if (m[x, m.height - 1].toInt() != 0) n++ }
        for (y in 0 until m.height) { if (m[0, y].toInt() != 0) n++; if (m[m.width - 1, y].toInt() != 0) n++ }
        return n > (m.width + m.height) * 0.1f
    }

    /** لبّ الحرف لا حافته المنعّمة: وسيط أبعد نصف بكسلاته عن الورق. */
    private fun inkColor(img: RgbImage, r: QuickInk.Result): IntArray {
        val m = r.ink; val total = m.count()
        if (total == 0) return if (r.inkLight) intArrayOf(255, 255, 255) else intArrayOf(16, 16, 16)
        val px = ArrayList<IntArray>(); val step = maxOf(1, total / 600); var k = 0
        for (y in 0 until m.height) for (x in 0 until m.width) if (m.data[y * m.width + x].toInt() != 0 && k++ % step == 0) px.add(intArrayOf(img.r(r.x0 + x, r.y0 + y), img.g(r.x0 + x, r.y0 + y), img.b(r.x0 + x, r.y0 + y)))
        fun l(c: IntArray) = 299 * c[0] + 587 * c[1] + 114 * c[2]
        px.sortBy { if (r.inkLight) -l(it) else l(it) }
        return px[px.size / 4]
    }

    private val ENTRY = Regex("^[^:]{2,28}:\\s*\\S|[+x×]\\s?\\d[\\d.,]*%?$")
    /**
     * جملة واحدة على أسطر، أم قائمة كل سطر منها بند («الاسم: كذا» تحتها «القوة: 42»)؟ نافذة الحالة تبقى أسطرًا منفصلة كما صفّها صاحبها، فلا تصير فقرة
     * تنكسر في وسط بند. سطر يكمل بندًا ملأ سطره يلتحق به.
     */
    internal fun flow(rows: List<Pair<Box, String>>): String {
        val hits = rows.count { ENTRY.containsMatchIn(it.second) }
        if (hits < 2 || hits * 2 < rows.size) return rows.joinToString(" ") { it.second }
        val wide = rows.maxOf { it.first.w }; val out = StringBuilder(rows[0].second)
        for (k in 1 until rows.size) out.append(if (!ENTRY.containsMatchIn(rows[k].second) && rows[k - 1].first.w > wide * 0.88f && rows[k].second.first().isLowerCase()) ' ' else '\n').append(rows[k].second)
        return out.toString()
    }

    /** أتُقرأ هنا، أم تقرؤها Luna من صورتها، أم لا كلام فيها. */
    private fun verdict(img: RgbImage, d: Draft, read: Read, dy: Int, pageH: Int): QuickEyes.Verdict {
        val k = d.ink; val b = d.det.box
        return when {
            // قُرئت من أسطرها كما كُتبت، مائلة أو قائمة: لا تُعاد قراءتها سطرًا مستويًا ولا تُرسل صورتها
            d.det.text.isNotEmpty() && read.text == d.det.text -> QuickEyes.Verdict.ENGLISH
            read.lines.none { l -> l.text.any { it.isLetterOrDigit() } } && (dy == 0 && b.y1 <= 3 && QuickEyes.hollow(img, b, true) || dy + img.height >= pageH && b.y2 >= img.height - 3 && QuickEyes.hollow(img, b, false)) -> QuickEyes.Verdict.NOTHING
            k.paper == null && k.tone == null && QuickEyes.partial(k.lines, b) -> QuickEyes.Verdict.EYES
            else -> QuickEyes.judge(read.lines, k.paper != null && QuickInk.onlyDots(k.ink), d.holder != null)
        }
    }

    /**
     * ما كاد يُرسل صورةً إلى Luna يُقرأ مرة ثانية من أسطر العين الثانية: بميلها، ومن الصورة كما هي لا من الحبر المعزول، ثم تُجمع القراءتان سطرًا سطرًا
     * ([agreed]). كان ربع الكلام الإنجليزي الواضح يذهب في نداء ثانٍ بصورته لأن ظفيرة شعر أو رأس فقاعة عُدّت سطرًا لا يُقرأ، فإن تعثر ذلك النداء أو
     * سكت عنها بقيت فقاعة إنجليزية وجاراتها بالعربية (228 صفحة: 312 منطقة على 143 صفحة).
     */
    private fun reread(img: RgbImage, dets: List<Detection>, drafts: List<Draft>, reads: List<Read>, lines: List<TextLine>, ocr: Readers, dy: Int, pageH: Int): Pair<List<Draft>, List<Read>> {
        if (lines.isEmpty()) return drafts to reads
        val outD = drafts.toMutableList(); val outR = reads.toMutableList(); val split = HashSet<Int>()
        val verdicts = drafts.indices.map { verdict(img, drafts[it], reads[it], dy, pageH) }
        // صفحة أغلب كلامها إنجليزي مقروء: كلمتها القصيرة إنجليزية. وفي صفحة كورية «왜?» تُقرأ «H?» بثقة 0.99
        val latin = drafts.indices.filter { verdicts[it] == QuickEyes.Verdict.ENGLISH }.sumOf { letters(reads[it].text) } >= 16
        val asked = drafts.indices.filter { verdicts[it] == QuickEyes.Verdict.EYES }.mapNotNull { i ->
            val b = drafts[i].det.box; val pad = maxOf(4, drafts[i].ink.glyphHeight / 3); val wide = Box(b.x1 - pad, b.y1 - pad, b.x2 + pad, b.y2 + pad)
            val near = lines.filter { wide.contains(it.box) > 0.6f }
            // قطعة داخل سطر أكبر رأته العين أيضًا ليست سطرًا
            val own = near.filter { l -> near.none { o -> o !== l && within(l, o) } }
            if (own.isEmpty()) null else i to grouped(own).sortedBy { g -> g.minOf { it.box.y1 } }.map { rows(it) }
        }.map { (i, gs) -> Triple(i, gs, gs.map { g -> g.map { r -> r.map { l -> pool.submit(Callable { told(img, l, ocr) }) } } }) }
        for ((i, groups, futures) in asked) {
            val d = drafts[i]; val said = futures.map { g -> g.map { r -> r.map { it.result() } } }
            fun boxOf(g: List<List<TextLine>>) = g.flatten().map { it.box }.reduce { a, c -> a.union(c) }
            val all = agreed(reads[i].lines, groups.flatten(), said.flatten(), latin, d.holder != null)
            if (all != null) {
                val boxes = d.ink.lines.ifEmpty { listOf(boxOf(groups.flatten())) }
                outD[i] = Draft(d.det.copy(text = all.first), d.holder, d.ink); outR[i] = Read(boxes.mapIndexed { k, x -> OcrLine(x, if (k == 0) all.first else "", all.second) }, all.second, 0, reads[i].retried + 1); continue
            }
            if (groups.size < 2) continue
            // صندوق واحد ضمّ كلامين متباعدين (اسم الطلب وسعره): يُقرأ كلٌّ وحده، وما بقي منهما بلا قراءة يُرسل وحده لا هو وجاره
            val each = groups.indices.map { g -> val b = boxOf(groups[g]); agreed(reads[i].lines.filter { b.contains(it.box) > 0.5f }, groups[g], said[g], latin, d.holder != null) }
            if (each.all { it == null }) continue
            split.add(i); val boxes = groups.map(::boxOf)
            for (g in groups.indices) { if (each[g] == null && groups.indices.any { o -> o != g && each[o] != null && boxes[o].contains(boxes[g]) > 0.6f }) continue
                if (each[g] == null && groups[g].flatten().let { ls -> ls.maxOf { it.score } < 0.6f || ls.sumOf { it.w.toDouble() } < ls.maxOf { it.h } * 1.2f }) continue
                val x = draft(img, d.det.copy(box = boxes[g], text = each[g]?.first ?: ""), holders(dets), boxes.filterIndexed { k, _ -> k != g } + drafts.filterIndexed { k, _ -> k != i }.map { it.det.box })
                outD.add(x); outR.add(if (each[g] == null) Read(emptyList(), 0f, 1, 0) else read(img, listOf(x), ocr).single()) }
        }
        if (split.isNotEmpty()) return outD.filterIndexed { k, _ -> k !in split } to outR.filterIndexed { k, _ -> k !in split }
        return outD to outR
    }

    /**
     * محاسبة الصفحة قبل أن تخرج: كل سطر رأته العين الثانية قطعًا له منطقة قرأته، أو يُقرأ الآن. الكاشف يضم عنوان نافذة النظام إلى متنها في صندوق
     * واحد ثم يُعزل الحبر بلون واحد فيسقط العنوان، ويقف أحيانًا دون أول سطر من جملة مائلة: كان ذلك يضيع بعد الكشف بلا أثر في أي مكان.
     */
    private fun account(img: RgbImage, dets: List<Detection>, drafts: List<Draft>, reads: List<Read>, lines: List<TextLine>, known: List<Left>, ocr: Readers, dy: Int, pageH: Int): Triple<List<Draft>, List<Read>, List<Left>> {
        fun has(i: Int, l: TextLine): Boolean {
            val d = drafts[i]; val told = d.det.text.isNotEmpty() && reads[i].text == d.det.text
            if (told || d.ink.lines.isEmpty() || verdict(img, d, reads[i], dy, pageH) != QuickEyes.Verdict.ENGLISH) return d.det.box.contains(l.box) > 0.4f
            val g = maxOf(3, d.ink.glyphHeight / 4); val x = l.cx.toInt(); val y = l.cy.toInt()
            return d.ink.lines.any { b -> x >= b.x1 - g && x < b.x2 + g && y >= b.y1 - g && y < b.y2 + g || b.contains(l.box) > 0.4f }
        }
        // سطر ضاع من جملة قُرئت وسُلّمت يصير منطقة بجانبها، لا تغييرًا لها
        val open = lines.filter { l -> l.score >= 0.6f && l.h >= 9 && known.none { it.box.contains(l.box) > 0.5f } && drafts.indices.none { has(it, l) } }
        if (open.isEmpty()) return Triple(drafts, reads, emptyList())
        val outD = drafts.toMutableList(); val outR = reads.toMutableList(); val holders = holders(dets); val u = unseen(img, open, emptyList(), ocr)
        for (d in u.found) { val x = draft(img, d, holders, outD.map { it.det.box }); outD.add(x); outR.add(read(img, listOf(x), ocr).single()) }
        return Triple(outD, outR, u.left)
    }

    /**
     * قراءتان لكلام واحد: [first] من الحبر المعزول، و[again] من الصورة نفسها سطرًا سطرًا ([rows]، وقراءة قطعها [again]). لكل سطر أوثقهما، والحروف المتفقة شاهد على ضعف الثقة
     * («EH...»). سطر من الأولى لم تره العين الثانية ولم يُقرأ رسمٌ لا كلام. وسطر رأته ولم يقرأه أحد يُبطل الكل: تقرؤه Luna، ولا يُترجم كلام ناقص.
     */
    internal fun agreed(first: List<OcrLine>, rows: List<List<TextLine>>, again: List<List<LineRead>>, latin: Boolean, bubble: Boolean): Pair<String, Float>? {
        class Row(val y: Float, val text: String, val sure: Float, val box: Box)
        fun plain(s: String) = s.filter { it.isLetterOrDigit() }.uppercase()
        val whole = rows.map { r -> r.map { it.box }.reduce { a, c -> a.union(c) } }; val tall = rows.flatten().map { it.h }.sorted(); val size = tall[tall.size / 2]
        fun shared(a: Box, b: Box): Int { val w = minOf(a.x2, b.x2) - maxOf(a.x1, b.x1); val h = minOf(a.y2, b.y2) - maxOf(a.y1, b.y1); return if (w > 0 && h > 0.4f * minOf(a.h, b.h)) w * h else 0 }
        // كل سطر من القراءة الأولى لصف واحد: أكثر ما يشترك معه
        val of = first.associateWith { f -> whole.indices.maxByOrNull { shared(f.box, whole[it]) }?.takeIf { shared(f.box, whole[it]) > 0 } }
        val out = ArrayList<Row>()
        for ((k, r) in rows.withIndex()) {
            val m = first.filter { of[it] == k && it.text.isNotBlank() }.sortedBy { it.box.x1 }; val said = again[k].withIndex().filter { (j, x) -> x.text.isNotBlank() && (x.confidence >= READ_LINE || r[j].w * r[j].h > size * size * 0.8f) }.map { it.value }
            // سطران من القراءة الأولى على صف واحد: الصف نفسه قُرئ مرتين
            val twice = m.size > 1 && m.sumOf { it.box.w } > whole[k].w * 1.15f
            val a = LineRead(m.joinToString(" ") { it.text }, if (m.isEmpty() || twice) 0f else m.minOf { it.confidence }, 0f); val b = LineRead(said.joinToString(" ") { it.text }, if (said.isEmpty()) 0f else said.minOf { it.confidence }, 0f)
            val same = plain(a.text).isNotEmpty() && plain(a.text) == plain(b.text); val level = Math.abs(r.maxBy { it.w }.angle) < 3
            // سطر رأته العين قطعًا بلا أطرافه: قراءته كاملًا أولى
            val best = if (!level || b.confidence >= a.confidence && letters(b.text) >= letters(a.text) * 0.8f || a.confidence < 0.8f && b.confidence > a.confidence) b else a
            val sure = if (same) maxOf(best.confidence, 0.9f) else best.confidence
            if (best.text.isBlank() || sure < READ_LINE) { if (r.maxOf { it.score } < 0.6f || r.maxOf { it.h } < size * 0.5f || r.sumOf { it.w.toDouble() } < size * 0.8f) continue else return null }
            // حرف وحده في صفه وليس كلمة ولا اتفقت عليه القراءتان: ظل أو زاوية
            if (!same && rows.size > 1 && plain(best.text).length == 1 && !QuickEyes.said(best.text)) continue
            out.add(Row((whole[k].y1 + whole[k].y2) / 2f, best.text, sure, whole[k]))
        }
        // سطر قرأته الأولى وفات الثانية: «؟» وحدها تحت الجملة
        for (f in first) if (of[f] == null && f.confidence >= 0.85f && f.text.isNotBlank() && (letters(f.text) > 1 || f.text.any { it in "?!" } && letters(f.text) == 0)) {
            val at = (f.box.y1 + f.box.y2) / 2f; out.add(out.indexOfFirst { it.y > at + size * 0.3f }.let { if (it < 0) out.size else it }, Row(at, f.text, f.confidence, f.box)) }
        if (out.isEmpty()) return null
        val text = flow(out.map { it.box to it.text }).trim(); val sure = (out.sumOf { it.sure.toDouble() * it.text.length } / out.sumOf { it.text.length }).toFloat(); val n = text.count { it.isLetter() }
        return when {
            // رقم في فقاعة كلام يُقال، وعلامات وحدها ليست كلامًا يُرسل صورةً
            n == 0 -> if (latin && bubble && text.any { it.isDigit() } && sure >= 0.9f) text to sure else null
            !QuickEyes.worded(text) || out.any { r -> r.text.any { it.isLetter() } && !QuickEyes.fills(OcrLine(r.box, r.text, r.sure)) } -> null
            n < 6 -> if (sure >= (if (latin) READ_FAINT else 0.97f) && QuickEyes.said(text)) text to sure else null
            else -> if (sure >= READ_FAINT) text to sure else null
        }
    }

    /** [dy]: موضع الشريحة في الصفحة. المعرّف من موضع الصندوق في الصفحة كلها. */
    fun regions(img: RgbImage, pageHash: String, pageW: Int, pageH: Int, drafts: List<Draft>, reads: List<Read>, dy: Int = 0): List<QuickRegion> {
        val verdicts = drafts.indices.map { verdict(img, drafts[it], reads[it], dy, pageH) }
        val layouts = drafts.indices.map { i -> if (verdicts[i] == QuickEyes.Verdict.EYES) drafts[i].ink.let { QuickEyes.layout(it.ink, it.x0, it.y0, it.glyphHeight) } else null }
        val styles = styles(img, drafts, reads, verdicts, layouts)
        return drafts.indices.map { i ->
        val d = drafts[i]; val read = reads[i]; val ink = d.ink; val lay = layouts[i]
        val eyes = verdicts[i] == QuickEyes.Verdict.EYES; val talk = verdicts[i] != QuickEyes.Verdict.NOTHING
        val (area, ellipse) = area(d, drafts.filter { it !== d }.map { it.det.box })
        val lines = lay?.lines ?: ink.lines
        val inkBox = if (lines.isEmpty()) d.det.box else lines.reduce { a, b -> a.union(b) }
        val detected = d.det.box.down(dy)
        QuickRegion(
            id = Regions.stableId(pageHash, detected, pageW, pageH), detected = detected, label = d.det.label,
            box = d.det.box.union(inkBox).down(dy), holder = d.holder?.box?.down(dy), score = d.det.score,
            kind = kind(d),
            source = if (eyes) "" else read.text, confidence = read.confidence, failedLines = if (eyes) 0 else read.failed, retriedLines = read.retried,
            status = if (talk) "pending" else "skipped:no_text",
            flat = (ink.paper != null || ink.tone != null) && ink.unclaimed == 0 && talk, area = area.down(dy), ellipse = ellipse,
            paper = ink.paper, inkColor = inkColor(img, ink), inkLight = ink.inkLight, glyphHeight = lay?.glyph ?: ink.glyphHeight,
            lineReads = if (lay != null) lay.lines.map { OcrLine(it.down(dy), "", 0f) } else read.lines.map { OcrLine(it.box.down(dy), it.text, it.confidence) }, unclaimed = ink.unclaimed, note = ink.note,
            ink = MaskBlob.of(ink.ink, ink.x0, ink.y0 + dy), bubble = ink.bubble?.let { MaskBlob.of(it, ink.x0, ink.y0 + dy) },
            style = styles[i.toString()]?.shift(0, dy),
            cover = ink.tone, coverBox = ink.toneBox?.down(dy), coverRim = ink.rim,
            crop = if (eyes) QuickEyes.crop(img, ink, d.det.box, lay) else null,
        )
        }
    }

    /** الأسلوب زينة: خلل في قياسه لا يُسقط قراءة الصفحة. ما لا يُقرأ لا يُقاس. */
    private fun styles(img: RgbImage, drafts: List<Draft>, reads: List<Read>, verdicts: List<QuickEyes.Verdict>, layouts: List<QuickEyes.Layout?>): Map<String, BubbleStyle> = runCatching {
        PageLettering.styles(img, drafts.indices.filter { verdicts[it] == QuickEyes.Verdict.ENGLISH || layouts[it] != null }.map { i ->
            val d = drafts[i]; val k = d.ink; val lines = layouts[i]?.rows(k.lines) ?: k.lines
            // نص لم يُقرأ: طوله من مساحته. مقطع كوري أو صيني بمربعه يقابل نحو حرفين عربيين
            val text = layouts[i]?.let { l -> "ㅁ".repeat((l.lines.sumOf { b -> (if (l.vertical) b.h else b.w).toDouble() } / maxOf(1, l.glyph) * 1.8).toInt().coerceIn(2, 400)) } ?: reads[i].text
            PageLettering.Item(i.toString(), kind(d), text, d.det.box, lines, LetterStyleProbe.of(img, k.ink, k.x0, k.y0, lines, k.paper, if (layouts[i] != null) 0 else maxOf(1, text.count(Char::isLetterOrDigit))))
        })
    }.getOrDefault(emptyMap())

    private fun kind(d: Draft) = if (d.ink.paper != null && (d.holder != null || d.det.label == "text_bubble")) "speech" else if (d.holder != null) "narration" else "free"

    /** وسط [b] داخلي. */
    private fun Box.middle(b: Box): Boolean { val x = (b.x1 + b.x2) / 2; val y = (b.y1 + b.y2) / 2; return x in x1 until x2 && y in y1 until y2 }
    private fun Box.down(dy: Int) = if (dy == 0) this else Box(x1, y1 + dy, x2, y2 + dy)

    /**
     * نص فات الكاشف: يُقرأ، ولا يُقبل إلا المقروء بثقة. مصدره اثنان: أسطر مرشّحة بالبكسلات (تُحسب والكاشف يعمل على نواة أخرى)، وما رآه الكاشف ولم
     * يبلغ حدّه. «NO!» و«STOP IT!» صرخة مائلة فوق الرسم أعطاها 0.28 و0.25 فبقيتا إنجليزيتين (المالك، 2 يناير 2027). على 190 صفحة: كل ما قُرئ منها فوق
     * [READ_FAINT] كلام، والرسم يُقرأ صفرًا.
     */
    fun missed(img: RgbImage, candidates: List<Box>, seen: Detector.Seen, ocr: Readers, limit: Int = 12): List<Detection> {
        val texts = seen.sure.filter { it.label.startsWith("text") && it.score >= Regions.MIN_SCORE }
        fun free(c: Box) = texts.none { it.box.contains(c) > 0.3f || c.contains(it.box) > 0.5f }
        val left = candidates.filter { c -> free(c) && c.h >= 10 && c.w >= c.h * 1.2f }.sortedByDescending { it.area }.take(limit)
        val reads = left.map { b -> pool.submit(Callable { ocr.fast.recognizeRaw(img.crop(b.x1, b.y1, b.x2, b.y2)) }) }
        val found = left.indices.mapNotNull { i -> val (t, c) = reads[i].result(); if (MissingTextSweep.confirmed(t, c)) Detection(left[i], c, "text_free") else null }
        // سطران فوق بعضهما نص واحد
        val out = ArrayList<Detection>()
        for (d in found.sortedBy { it.box.y1 }) {
            val i = out.indexOfFirst { o -> d.box.y1 - o.box.y2 < d.box.h && minOf(d.box.x2, o.box.x2) - maxOf(d.box.x1, o.box.x1) > minOf(d.box.w, o.box.w) / 2 }
            if (i < 0) out.add(d) else out[i] = Detection(out[i].box.union(d.box), minOf(out[i].score, d.score), d.label)
        }
        val dim = ArrayList<Detection>()
        for (d in seen.faint.sortedByDescending { it.score }) if (dim.size < 6 && minOf(d.box.w, d.box.h) >= 16 && free(d.box) && (dim + out).none { it.box.iou(d.box) > 0.3f || it.box.contains(d.box) > 0.5f }) dim.add(d)
        val said = dim.map { d -> pool.submit(Callable { val p = maxOf(4, minOf(d.box.w, d.box.h) / 12); val crop = img.crop(maxOf(0, d.box.x1 - p), maxOf(0, d.box.y1 - p), minOf(img.width, d.box.x2 + p), minOf(img.height, d.box.y2 + p))
            // الصرخة تُكتب مائلة: تُقرأ كما هي ثم بميلين
            TILTS.firstNotNullOfOrNull { t -> ocr.careful.recognizeRaw(if (t == 0) crop else crop.turned(t)).takeIf { it.confidence >= READ_FAINT && MissingTextSweep.confirmed(it.text, it.confidence) } } }) }
        dim.forEachIndexed { i, d -> said[i].result()?.let { out.add(Detection(d.box, maxOf(Regions.MIN_SCORE, it.confidence), "text_free", it.text)) } }
        return out
    }

    // ── العين الثانية ──

    /** ما رأته عين ولم يصر منطقة، ولماذا: لا مكتوب يُترك صامتًا. [why]: `unread` كتابة لا يقرؤها الجهاز، `mark` علامات وحدها، `number` أرقام وحدها. */
    class Left(val box: Box, val score: Float, val why: String, val text: String = "") { fun down(dy: Int) = if (dy == 0) this else Left(box.down(dy), score, why, text) }
    class Unseen(val found: List<Detection>, val left: List<Left>)

    /** أسطر متتالية من كلام واحد: بميل واحد وحجم متقارب، متلاصقة على سطرها أو تحت بعضها. */
    internal fun blocks(lines: List<TextLine>): List<List<TextLine>> = grouped(lines).map { rows(it).flatten() }

    /** سطور الكلام على محوره نفسه: سطرًا بعد سطر، وقطع كل سطر من يساره. */
    internal fun rows(lines: List<TextLine>): List<List<TextLine>> {
        val t = Math.toRadians(lines.maxBy { it.w }.angle.toDouble()); val c = Math.cos(t); val s = Math.sin(t); val out = ArrayList<MutableList<TextLine>>()
        for (l in lines.sortedBy { it.cy * c - it.cx * s }) { val row = out.lastOrNull(); if (row != null && Math.abs((l.cy - row[0].cy) * c - (l.cx - row[0].cx) * s) <= l.h * 0.45f) row.add(l) else out.add(arrayListOf(l)) }
        return out.map { r -> r.sortedBy { it.cx * c + it.cy * s } }
    }

    private fun grouped(lines: List<TextLine>): List<List<TextLine>> {
        fun tilt(a: TextLine, b: TextLine) = Math.abs(a.angle - b.angle).let { minOf(it, 180 - it) }
        fun near(a: TextLine, b: TextLine): Boolean {
            if (maxOf(a.h, b.h) > minOf(a.h, b.h) * 1.7f) return false
            val lead = if (a.w >= b.w) a else b; val short = minOf(a.w, b.w) < minOf(a.h, b.h) * 2.5f
            if (tilt(a, b) > if (short) 30 else 12) return false
            val t = Math.toRadians(lead.angle.toDouble()); val c = Math.cos(t); val s = Math.sin(t); val dx = (b.cx - a.cx).toDouble(); val dy = (b.cy - a.cy).toDouble()
            val along = Math.abs(dx * c + dy * s); val off = Math.abs(dy * c - dx * s); val h = (a.h + b.h) / 2; val gap = along - (a.w + b.w) / 2
            return off <= h * 0.45f && gap <= h * 1.1f || off <= h * 1.55f && -gap >= minOf(a.w, b.w) * 0.3f
        }
        val group = IntArray(lines.size) { it }
        fun root(i: Int): Int { var k = i; while (group[k] != k) k = group[k]; return k }
        for (i in lines.indices) for (j in i + 1 until lines.size) if (near(lines[i], lines[j])) group[root(j)] = root(i)
        return lines.indices.groupBy { root(it) }.values.map { g -> g.map { lines[it] } }
    }

    /** وسط [a] داخل مستطيل [b] بميله: قطعة منه رأتها العين مرة ثانية، لا سطر تحته. */
    private fun within(a: TextLine, b: TextLine): Boolean {
        val t = Math.toRadians(b.angle.toDouble()); val c = Math.cos(t); val s = Math.sin(t); val dx = (a.cx - b.cx).toDouble(); val dy = (a.cy - b.cy).toDouble()
        return a.w * a.h < b.w * b.h && Math.abs(dx * c + dy * s) < b.w * 0.45f && Math.abs(dy * c - dx * s) < b.h * 0.35f
    }

    /** السطر كما كُتب: مستويًا، أو مائلًا، أو على جنبه، أو حرفًا تحت حرف. */
    private fun told(img: RgbImage, l: TextLine, ocr: Readers): LineRead {
        fun both(c: RgbImage): LineRead { val a = ocr.fast.recognizeRaw(c); if (sure(a)) return a; val b = ocr.careful.recognizeRaw(c); return if (b.confidence >= a.confidence || letters(b.text) > letters(a.text) && b.confidence >= 0.8f) b else a }
        val upright = Math.abs(l.angle) < 50
        if (upright) return both(if (Math.abs(l.angle) < 2.5f) img.crop(l.box.x1, l.box.y1, l.box.x2, l.box.y2) else img.level(l))
        val side = listOf(0, 180).map { both(img.level(l, it)) }.maxBy { it.confidence }
        if (side.confidence >= 0.9f && letters(side.text) >= 2) return side
        val stacked = QuickInk.stack(img, l.box)?.let { both(it) } ?: return side
        return if (stacked.confidence > side.confidence) stacked else side
    }

    /**
     * أسطر رأتها العين الثانية ولا يغطيها نص عند الأولى ([covered]): تُجمع كلامًا وتُقرأ. المقروء بثقة يصير منطقة كغيره، فلا يحتاج أن يعرفه كاشف
     * الفقاعات: «كتابة رآها كاشف أسطر وقرأها قارئ» شاهدان. وما قُرئ بعضه يُترك لحكم [QuickEyes] كاملًا. وما لا يُقرأ يُكتب في السجل بسببه.
     */
    fun unseen(img: RgbImage, lines: List<TextLine>, covered: List<Box>, ocr: Readers, limit: Int = 48): Unseen {
        val free = lines.filter { l -> covered.none { it.contains(l.box) > 0.5f } }.sortedByDescending { it.score }.take(limit)
        val blocks = blocks(free); val reads = blocks.map { b -> b.map { l -> pool.submit(Callable { told(img, l, ocr) }) } }
        val found = ArrayList<Detection>(); val left = ArrayList<Left>()
        for ((k, b) in blocks.withIndex()) {
            val r = reads[k].map { it.result() }; val box = b.map { it.box }.reduce { a, c -> a.union(c) }; val score = b.maxOf { it.score }
            val good = r.filter { it.confidence >= READ_LINE && it.text.any(Char::isLetterOrDigit) }; val text = flow(r.indices.filter { r[it] in good }.map { b[it].box to r[it].text }).trim()
            val mean = if (good.isEmpty()) 0f else (good.sumOf { it.confidence.toDouble() * it.text.length } / good.sumOf { it.text.length }).toFloat()
            val whole = r.all { it.confidence >= READ_LINE }
            when {
                // كلمة واحدة على الأقل مقروءة، وكل السطور مفهومة
                WORD.containsMatchIn(text) && mean >= READ_FAINT && whole && QuickEyes.worded(text) -> found.add(Detection(box, maxOf(Regions.MIN_SCORE, mean), "text_free", text))
                WORD.containsMatchIn(text) && good.maxOf { it.confidence } >= READ_FAINT && letters(text) >= 4 -> found.add(Detection(box, Regions.MIN_SCORE, "text_free"))
                // كتابة لاتينية قطعًا ولم تُفهم: تقرؤها Luna
                score >= 0.85f && r.any { it.confidence >= 0.6f && letters(it.text) >= 6 && it.text.count(Char::isLetter) >= 6 && QuickEyes.worded(it.text) } -> found.add(Detection(box, Regions.MIN_SCORE, "text_free"))
                text.isNotEmpty() && whole && text.none(Char::isLetter) -> left.add(Left(box, score, "number", text))
                r.all { it.confidence >= 0.8f } && r.any { it.text.isNotEmpty() } && text.isEmpty() -> left.add(Left(box, score, "mark", r.joinToString(" ") { it.text }))
                else -> left.add(Left(box, score, "unread", r.maxBy { it.confidence }.text))
            }
        }
        return Unseen(found, left)
    }
    private const val READ_LINE = 0.72f
    private val WORD = Regex("\\p{L}{2,}")

    internal const val READ_FAINT = 0.84f
    private val TILTS = listOf(0, -8, 8)

    /**
     * ما خرج من شريحة. [settled]: معرّفات ما قرأه الكاشف الأول وحده بلا شك: لا تغيّرها العين الثانية ولا الجرد، فقد تكون أُرسلت قبلهما.
     */
    class Slice(val n: Int, val regions: List<QuickRegion>, val detections: List<Detection>, val left: List<Left>, val written: List<Left>, val settled: Set<String>)

    /**
     * شريحة بمقاس الملف. الكاشف والقراءة أولًا، وما لا شك فيه يُسلَّم فورًا ([first]) فلا تنتظر أول فقاعة العين الثانية. ثم تنظر العين حيث يُشك
     * ([doubts])، وما تجده منطقة جديدة أو قراءة لما لم يُقرأ، لا تغيير لما سُلّم.
     */
    fun slice(px: PagePixels, hash: String, n: Int, span: Pair<Int, Int>, det: Detector, ocr: Readers, perf: Perf, sweep: Boolean = true, first: ((List<QuickRegion>) -> Unit)? = null): Slice {
        val dy = span.first; val img = perf.time("quickPixels") { px.window(Box(0, span.first, px.width, span.second)) }
        perf.count("quickSlices")
        val eye = if (sweep) ocr.eye else null
        // حبر يشبه الحروف، بالبكسلات وحدها، بجانب الكشف: يدل العين أين تنظر. وبلا ملف العين يُقرأ هو نفسه كما كان
        val early = if (sweep) pool.submit(Callable { MissingTextSweep.candidates(img, emptyList()) }) else null
        val seen = perf.time("detect") { det.detect(img) }
        perf.counts["detectThreads"] = det.threads
        Ort.checkBudget()
        val inked = early?.let { perf.time("missingSweep") { it.result() } } ?: emptyList()
        var found = seen.sure
        if (sweep && eye == null) found = found + perf.time("missingOcr") { Ort.reading { missed(img, inked, seen, ocr) } }.also { perf.count("missingConfirmed", it.size) }
        if (eye == null) found = found + MissingTextSweep.holderFallbacks(found)
        var drafts = perf.time("quickInk") { drafts(img, found) }; var reads = perf.time("quickOcr") { Ort.reading { read(img, drafts, ocr) } }
        fun pack() = perf.time("quickPack") { regions(img, hash, px.width, px.height, drafts, reads, dy) }
        val left = ArrayList<Left>(); var written = emptyList<Left>(); var settled = emptySet<String>()
        if (eye != null) {
            // كلام واحد رآه الكاشف بصندوقين: واحد، قبل أن يُسلَّم
            echoes(drafts.indices.map { i -> Said(drafts[i].ink.lines.fold(drafts[i].det.box) { a, b -> a.union(b) }, reads[i].text, drafts[i].ink.lines) }).takeIf { it.isNotEmpty() }?.let { twice -> drafts = drafts.filterIndexed { i, _ -> i !in twice }; reads = reads.filterIndexed { i, _ -> i !in twice } }
            settled = drafts.indices.filter { verdict(img, drafts[it], reads[it], dy, px.height) == QuickEyes.Verdict.ENGLISH }.mapTo(HashSet()) { Regions.stableId(hash, drafts[it].det.box.down(dy), px.width, px.height) }
            first?.invoke(pack().filter { it.id in settled })
            val where = doubts(img, seen, inked, drafts, reads, dy, px.height); perf.count("eyeArea", where.sumOf { it.last - it.first + 1 } * 100 / img.height)
            val lines = if (where.isEmpty()) emptyList() else perf.time("eye") { eye.lines(img, where) }
            Ort.checkBudget()
            written = lines.filter { it.score >= 0.6f && it.h >= 9 }.map { Left(it.box.down(dy), it.score, "lost") }
            val texts = seen.sure.filter { it.label.startsWith("text") && it.score >= Regions.MIN_SCORE }.map { it.box }
            val extra = perf.time("missingOcr") { Ort.reading { val u = unseen(img, lines, texts, ocr); left.addAll(u.left); u.found + missed(img, emptyList(), Detector.Seen(seen.sure + u.found, seen.faint), ocr) } }
            perf.count("missingConfirmed", extra.size)
            val more = extra + MissingTextSweep.holderFallbacks(found + extra); val before = drafts.size
            if (more.isNotEmpty()) {
                // ما أثبتته القراءة وحدها وصار داخل جملة قُرئت كاملة جزء منها، لا منطقة فوقها
                val sure = drafts.map { d -> d.ink.lines.fold(d.det.box) { a, b -> a.union(b) } }
                val fresh = perf.time("quickInk") { drafts(img, holders(found) + more, sure) }.filter { o -> o.det.text.isEmpty() || sure.none { it.contains(o.det.box) > 0.3f } }
                reads = reads + perf.time("quickOcr") { Ort.reading { read(img, fresh, ocr) } }; drafts = drafts + fresh; found = found + more
            }
            if (lines.isNotEmpty()) {
                val (d, r, lost) = perf.time("quickOcr") { Ort.reading { reread(img, found, drafts, reads, lines, ocr, dy, px.height).let { (d, r) -> account(img, found, d, r, lines, left, ocr, dy, px.height) } } }
                left.addAll(lost); drafts = d; reads = r
            }
            perf.count("recovered", drafts.size - before)
        }
        perf.count("ocrCareful", reads.sumOf { it.retried }); perf.count("ocrLines", reads.sumOf { it.lines.size }); perf.count("ocrRetriedLines", reads.sumOf { it.retried }); perf.count("ocrFailedLines", reads.sumOf { it.failed })
        return Slice(n, pack(), found.map { Detection(it.box.down(dy), it.score, it.label) }, left.map { it.down(dy) }, written, settled)
    }

    /**
     * أين يُشك أن مكتوبًا بقي، مدى رأسيًا لكل موضع: منطقة لم تُقرأ على الجهاز، وما تردد فيه الكاشف، وحبر يشبه الحروف خارج ما كشفه. صفحة لا شك فيها لا تمر
     * بها العين.
     */
    private fun doubts(img: RgbImage, seen: Detector.Seen, inked: List<Box>, drafts: List<Draft>, reads: List<Read>, dy: Int, pageH: Int): List<IntRange> {
        val mode = System.getProperty("eye.mode") ?: "doubt" // DEBUG
        if (mode == "all") return listOf(0 until img.height) // DEBUG
        val read = drafts.indices.associateWith { verdict(img, drafts[it], reads[it], dy, pageH) }
        // ما قُرئ: أسطره وحدها، فعنوان سقط من داخل صندوقه يُشك فيه
        val known = drafts.indices.flatMap { i -> val d = drafts[i]; if (read[i] != QuickEyes.Verdict.ENGLISH || d.ink.lines.isEmpty() || mode == "doubt") listOf(d.ink.lines.fold(d.det.box) { a, b -> a.union(b) }) else d.ink.lines.map { l -> val g = maxOf(4, l.h / 3); Box(l.x1 - g, l.y1 - g, l.x2 + g, l.y2 + g) } }
        fun free(b: Box) = known.none { it.contains(b) > 0.5f }
        val boxes = drafts.indices.filter { read[it] == QuickEyes.Verdict.EYES }.map { drafts[it].det.box } + seen.faint.map { it.box }.filter(::free) +
            (if (mode == "lite") emptyList() else inked.filter { it.h >= 9 && it.w >= it.h * (if (mode == "tight") 1.6f else 1f) && free(it) }) // DEBUG
        val out = ArrayList<IntRange>()
        for (b in boxes.sortedBy { it.y1 }) { val a = maxOf(0, b.y1 - AROUND); val z = minOf(img.height, b.y2 + AROUND) - 1; if (z <= a) continue
            if (out.isNotEmpty() && a - out.last().last < AROUND) out[out.lastIndex] = out.last().first..maxOf(out.last().last, z) else out.add(a..z) }
        return if (out.sumOf { it.last - it.first + 1 } > img.height * 0.7f) listOf(0 until img.height) else out
    }
    /** ما يُرى حول موضع الشك: سطر يقطعه طرف القصاصة يُقرأ نصفه. */
    private const val AROUND = 56

    fun spans(width: Int, height: Int) = verticalTiles(height, (width * 2.2).toInt(), (width * 0.35).toInt())

    /** الصفحة كلها. [first]: ما لا شك فيه من أول شريحة، قبل أن تنظر العين الثانية، بمعرّفاته التي تبقى في الصفحة الكاملة. */
    fun page(px: PagePixels, hash: String, det: Detector, ocr: Readers, perf: Perf, sweep: Boolean = true, first: ((QuickPage) -> Unit)? = null): QuickPage {
        val spans = spans(px.width, px.height); val edge = spans.getOrNull(1)?.first ?: Int.MAX_VALUE
        val slices = spans.mapIndexed { n, span -> slice(px, hash, n, span, det, ocr, perf, sweep, if (n > 0) null else first?.let { tell -> { rs -> rs.filter { it.box.y2 < edge && it.detected.y2 < edge }.takeIf { it.isNotEmpty() }?.let { tell(QuickPage(hash, px.width, px.height, it, emptyList(), 0)) } } }) }
        return whole(px, hash, spans, slices, ocr, perf)
    }

    /** مناطق الشرائح بلا تكرار عند حدودها، ثم الجرد الأخير. */
    fun whole(px: PagePixels, hash: String, spans: List<Pair<Int, Int>>, slices: List<Slice>, ocr: Readers, perf: Perf): QuickPage {
        val all = slices.flatMap { s -> s.regions.map { s.n to it } }; val left = slices.flatMapTo(ArrayList()) { it.left }; val written = slices.flatMap { it.written }; val settled = slices.flatMapTo(HashSet()) { it.settled }
        val regions = (if (spans.size == 1) all.map { it.second } else seamless(all, spans)).distinctBy { it.id }
        // الجرد الأخير على الصفحة كلها: سطر رأته العين وليس في منطقة ولا في السجل ضاع في قاعدة ما (شريحتان قرأتاه قراءتين مختلفتين): يُقرأ الآن وحده،
        // وما لم يُقرأ يُكتب باسمه فلا يُنسى
        fun missing(rs: List<QuickRegion>) = written.filter { l -> rs.none { it.box.middle(l.box) } && left.none { it.box.middle(l.box) } }
        val extra = ArrayList<QuickRegion>()
        for (band in bands(missing(regions).map { it.box }).take(6)) {
            val y0 = maxOf(0, band.first - 160); val img = px.window(Box(0, y0, px.width, minOf(px.height, band.last + 160)))
            val near = missing(regions).filter { it.box.y1 >= band.first && it.box.y2 <= band.last + 1 }.map { it.down(-y0).box }
            val lines = (ocr.eye ?: break).lines(img).filter { l -> near.any { it.middle(l.box) || l.box.middle(it) } }
            val u = Ort.reading { unseen(img, lines, emptyList(), ocr) }; left += u.left.map { it.down(y0) }
            val ds = u.found.map { draft(img, it, emptyList(), regions.map { r -> r.box.down(-y0) }.filter { b -> b.y2 > 0 && b.y1 < img.height }) }
            extra += regions(img, hash, px.width, px.height, ds, Ort.reading { read(img, ds, ocr) }, y0)
        }
        val every = (regions + extra.filter { e -> regions.none { it.box.contains(e.box) > 0.5f || it.id == e.id } }).distinctBy { it.id }
            .let { rs -> val again = echoes(rs.map { Said(it.box, it.source, it.lineReads.map { l -> l.box }, it.id in settled) }); rs.filterIndexed { i, _ -> i !in again } }
        left += missing(every)
        // ما صار منطقة في شريحة مجاورة ليس متروكًا
        val open = left.toList().filter { l -> every.none { it.box.contains(l.box) > 0.4f } }.let { ls -> ls.filterIndexed { i, l -> ls.take(i).none { it.box.iou(l.box) > 0.3f } } }
        for ((why, ls) in open.groupBy { it.why }) perf.count("left:$why", ls.size)
        perf.count("recovered", extra.size)
        return QuickPage(hash, px.width, px.height, every.sortedWith(compareBy({ it.box.y1 / 60 }, { -it.box.x1 })), slices.flatMap { it.detections }, every.sumOf { it.unclaimed }, open)
    }

    internal class Said(val box: Box, val text: String, val lines: List<Box>, val settled: Boolean = false)
    /**
     * كلام واحد في منطقتين: قطعة من جملة قُرئت كاملة في المنطقة التي حولها («NOT..» داخل «THAT'S. NOT..»)، أو لطخة لم تُقرأ فوق سطر قُرئ. تُترجم مرتين
     * فوق بعضها، ويحمي حبرُ الصغيرة حروفَ الكبيرة من المسح فتبقى إنجليزية. الكبيرة وحدها تبقى.
     */
    internal fun echoes(all: List<Said>): Set<Int> {
        fun plain(s: String) = s.filter { it.isLetterOrDigit() }.uppercase()
        val out = HashSet<Int>()
        fun same(a: Said, b: Said): Boolean { val small = plain(a.text); val big = plain(b.text); return big.isNotEmpty() && b.box.contains(a.box) > 0.6f && if (small.isEmpty()) b.lines.any { it.contains(a.box) > 0.5f } else small in big }
        for (i in all.indices.sortedBy { all[it].box.area }) for (k in all.indices) {
            if (k == i || i in out || k in out || !same(all[i], all[k])) continue
            // ما سُلّم للقارئ يبقى، وتذهب نسخته الأكبر التي جاءت بعده
            out.add(if (all[i].settled && !all[k].settled) k else i)
        }
        return out
    }

    /** مدى رأسي لكل مجموعة متقاربة. */
    private fun bands(boxes: List<Box>): List<IntRange> {
        val out = ArrayList<IntRange>()
        for (b in boxes.sortedBy { it.y1 }) { val last = out.lastOrNull(); if (last != null && b.y1 - last.last < 200) out[out.size - 1] = last.first..maxOf(last.last, b.y2) else out.add(b.y1..b.y2) }
        return out
    }

    /** حد صورتين متتاليتين ([QuickSeam]): كشف واحد على شريط منهما. null = ليستا متصلتين، أو لا نص يعبر بينهما. */
    fun seam(abovePx: PagePixels, above: QuickPage, belowPx: PagePixels, below: QuickPage, det: Detector, ocr: Readers, perf: Perf, apart: Boolean = false): QuickSeam.Joined? {
        val w = abovePx.width
        if (w != belowPx.width || !QuickSeam.edges(above).bottom && !QuickSeam.edges(below).top) return null
        val up = perf.time("quickPixels") { abovePx.window(Box(0, abovePx.height - QuickSeam.reach(w, abovePx.height), w, abovePx.height)) }
        val down = perf.time("quickPixels") { belowPx.window(Box(0, 0, w, QuickSeam.reach(w, belowPx.height))) }
        if (!QuickSeam.continues(up, down) && !QuickSeam.sameBubble(up, down, above.detections.map { it.box }.filter { it.y2 >= above.height - 3 }, below.detections.map { it.box }.filter { it.y1 <= 3 })) { perf.count("seamApart"); return null }
        perf.count("seams")
        val img = QuickSeam.strip(up, down)
        val seen = perf.time("detect") { det.detect(img).sure }
        val near = up.height - (w * 0.7f).toInt()..up.height + (w * 0.7f).toInt()
        val lines = ocr.eye?.let { perf.time("eye") { it.lines(img) } }?.filter { it.box.y2 >= near.first && it.box.y1 <= near.last } ?: emptyList()
        // كلام على الحد لا يعرفه كاشف الفقاعات (تعليق بخط يد، لافتة): تراه العين الثانية هنا أيضًا
        val texts = seen.filter { it.label.startsWith("text") && it.score >= Regions.MIN_SCORE }.map { it.box }
        val crossed = lines.filter { l -> l.box.y1 < up.height + l.h * 2 && l.box.y2 > up.height - l.h * 2 }
        val found = seen + if (crossed.isEmpty()) emptyList() else perf.time("missingOcr") { Ort.reading { unseen(img, crossed, texts, ocr).found } }
        // ما يلامس الحد أو يجاوره وحده: بقية الشريط قُرئت في صفحتها
        val drafts = perf.time("quickInk") { drafts(img, found.filter { it.box.y2 >= near.first && it.box.y1 <= near.last }) }
        val (over, beside) = drafts.partition { d -> val ls = d.ink.lines; d.det.box.y1 < up.height && d.det.box.y2 > up.height || ls.any { it.y1 < up.height } && ls.any { it.y2 > up.height } }
        val (crossing, reads) = perf.time("quickOcr") { Ort.reading { reread(img, found, over, read(img, over, ocr), lines, ocr, 0, img.height) } }
        return QuickSeam.join(above, below, regions(img, above.pageHash, w, img.height, crossing, reads), up.height, apart,
            QuickSeam.Seen(found.filter { it.label == "bubble" }.map { it.box }, beside.map { it.det.box }))
    }

    /**
     * مناطق تُعرض على Luna بطلب القارئ: [ids] من الصفحة بأي حالة، و[at] ما تحت الإصبع. لا كشف ولا نموذج هنا. الضغطة على
     * نص لم يُكشف تُنشئ منطقته من البكسلات بمعرّف من موضع النص، فالضغط عليه ثانية هو هو. يرجع الصفحة بمناطقها والمطلوب منها.
     */
    fun eyes(px: PagePixels, page: QuickPage, ids: Set<String>, at: Pair<Int, Int>?): Pair<QuickPage, List<QuickRegion>> {
        val wanted = page.regions.filter { it.id in ids }.toMutableList()
        var found: QuickRegion? = null
        if (at != null) {
            val (x, y) = at
            fun has(b: Box?) = b != null && x >= b.x1 && x < b.x2 && y >= b.y1 && y < b.y2
            // أضيق ما يحوي الإصبع: النص، ثم فقاعته
            val known = page.regions.filter { has(it.box) }.minByOrNull { it.box.area } ?: page.regions.filter { it.paper != null && has(it.holder) }.minByOrNull { it.holder!!.area }
            if (known != null) { if (known !in wanted) wanted.add(known) } else found = touch(px, page, x, y)
        }
        val seen = wanted.associate { r -> r.id to (if (r.needsEyes) r else r.eyed(px)) }
        val regions = page.regions.map { seen[it.id] ?: it } + listOfNotNull(found?.takeIf { f -> page.regions.none { it.id == f.id } })
        return QuickPage(page.pageHash, page.width, page.height, regions.sortedWith(compareBy({ it.box.y1 / 60 }, { -it.box.x1 })), page.detections, regions.sumOf { it.unclaimed }, page.left) to (seen.values + listOfNotNull(found))
    }

    /** منطقة محفوظة ومعها مقصوصتها من بكسلات الصفحة. */
    private fun QuickRegion.eyed(px: PagePixels): QuickRegion {
        val pad = 32 + glyphHeight
        val w = Box(maxOf(0, box.x1 - pad), maxOf(0, box.y1 - pad), minOf(px.width, box.x2 + pad), minOf(px.height, box.y2 + pad))
        val img = px.window(w); val mask = ink.into(ByteMask(w.w, w.h), w.x1, w.y1)
        val lay = QuickEyes.layout(mask, 0, 0, glyphHeight)
        val local = QuickInk.Result(0, 0, mask, null, paper, lines.map { QuickRegions.local(it, w) }, glyphHeight, 0, inkLight)
        return QuickRegion(id, detected, label, box, holder, score, kind, "", confidence, 0, retriedLines, "pending", (paper != null || cover != null) && unclaimed == 0, area, ellipse, paper, inkColor, inkLight, glyphHeight,
            lineReads.map { OcrLine(it.box, "", 0f) }, unclaimed, note, ink, bubble, style, shared, QuickEyes.crop(img, local, QuickRegions.local(box, w), lay), cover, coverBox, coverRim)
    }

    /** نص تحت الإصبع لم يُكشف: الحبر حوله بأسطره. null = لا حبر منتظم هناك. */
    private fun touch(px: PagePixels, page: QuickPage, x: Int, y: Int): QuickRegion? {
        val w = px.width; val y0 = maxOf(0, y - w * 2 / 5); val y1 = minOf(px.height, y + w * 2 / 5)
        val img = px.window(Box(0, y0, w, y1)); val fy = y - y0
        val others = page.regions.map { QuickRegions.local(it.box, Box(0, y0, w, y1)) }.filter { it.y2 > 0 && it.y1 < img.height }
        for (part in intArrayOf(22, 12, 7)) {
            val rx = w / part; val ry = rx * 2 / 3
            var t = Box(maxOf(0, x - rx), maxOf(0, fy - ry), minOf(w, x + rx), minOf(img.height, fy + ry)); var ink: QuickInk.Result? = null
            for (pass in 0 until 14) {
                val r = QuickInk.of(img, t, window(t, null), others, true)
                if (r.lines.isEmpty() || !r.ink.any()) { ink = null; break }
                val all = r.lines.reduce { a, b -> a.union(b) }
                val next = if (r.paper != null) all else QuickInk.reach(img, all, r, others)
                ink = r
                if (next == t) break
                t = next
            }
            val r = ink ?: continue; val gh = r.glyphHeight
            // الإصبع على النص نفسه، وأكثر من قطعة حبر واحدة: خط في الرسم ليس كلامًا
            if (gh !in 6..w / 4 || r.lines.none { l -> x >= l.x1 - gh && x < l.x2 + gh && fy >= l.y1 - gh && fy < l.y2 + gh } || QuickInk.components(r.ink, true).second.count { it.h >= gh / 3 } < 2) continue
            val box = r.lines.reduce { a, b -> a.union(b) }
            val draft = Draft(Detection(box, Regions.MIN_SCORE, if (r.paper != null) "text_bubble" else "text_free"), null, r)
            return regions(img, page.pageHash, w, px.height, listOf(draft), listOf(Read(emptyList(), 0f, 0, 0)), y0).single().takeIf { it.needsEyes }
        }
        return null
    }

    /** النص الواقع في تداخل شريحتين يُرى مرتين: تبقى الرؤية الكاملة، وتسقط المقطوعة عند حد شريحتها. */
    fun seamless(all: List<Pair<Int, QuickRegion>>, spans: List<Pair<Int, Int>>): List<QuickRegion> {
        fun cut(n: Int, b: Box) = (n > 0 && b.y1 - spans[n].first < 4) || (n < spans.size - 1 && spans[n].second - b.y2 < 4)
        val order = all.sortedWith(compareBy({ cut(it.first, it.second.box) }, { it.second.status != "pending" }, { -it.second.source.length }))
        val keep = ArrayList<QuickRegion>()
        for ((_, r) in order) if (keep.none { it.box.contains(r.box) > 0.5f || r.box.contains(it.box) > 0.5f }) keep.add(r)
        return keep
    }

    /** يستحق قراءة ثانية: لم يُقرأ كله، أو في فقاعته حبر لم يُنسب، أو مُسح وبقي أثره. */
    fun doubtful(r: QuickRegion, failed: Map<String, String>) = if (r.needsEyes) failed[r.id] in STAINED else
        r.status == "skipped:unreadable" || r.failedLines > 0 || r.unclaimed > 0 || failed[r.id] in STAINED
    private val STAINED = setOf("skipped:residual", "skipped:no_erase")

    /**
     * القراءة الثانية لما شُكّ فيه ([doubtful]) وحده. [reader]: القارئ الدقيق، و[glyphs]: حبر كل صندوق كما يراه CTD، بحجم النافذة. المعرّف يبقى ما
     * دام النص هو نفسه تقريبًا؛ نص اختلف حقًا (سطر ناقص ظهر) يأخذ معرّفًا جديدًا فيُترجم من جديد، ولا يُرسم عربي نصف جملة.
     */
    fun deepen(px: PagePixels, page: QuickPage, failed: Map<String, String>, reader: (RgbImage, List<Box>) -> OcrResult, glyphs: (RgbImage, List<Detection>) -> List<ByteMask>, perf: Perf): QuickPage {
        val out = page.regions.map { r ->
            if (!doubtful(r, failed)) return@map r
            perf.count("deepRegions")
            val scope = (if (r.unclaimed > 0) r.holder else null)?.union(r.box) ?: r.box
            val pad = 64
            val w = Box(maxOf(0, scope.x1 - pad), maxOf(0, scope.y1 - pad), minOf(px.width, scope.x2 + pad), minOf(px.height, scope.y2 + pad))
            val img = px.window(w)
            val local = QuickRegions.local(scope, w)
            val ink = glyphs(img, listOf(Detection(local, r.score, r.label))).single()
            // نص منطقة أخرى في الفقاعة نفسها ليس لنا
            for (o in page.regions) if (o !== r) QuickRegions.local(o.box, w).let { ink.fillRect(it.x1, it.y1, it.x2, it.y2, 0) }
            // فقاعة نعرف داخلها: ما التقطه CTD من إطارها ليس حبرًا، وإلا امتد السطر إليه وقطعته التغطية
            val inside = r.bubble?.into(ByteMask(img.width, img.height), w.x1, w.y1)
            if (inside != null) for (i in ink.data.indices) if (inside.data[i].toInt() == 0) ink.data[i] = 0
            val comps = QuickInk.components(ink, true).second
            val gh = QuickInk.glyphHeight(comps) ?: return@map r.settled(ink = null, w, failed)
            val all = Box(0, 0, img.width, img.height)
            val lines = if (inside != null) QuickInk.lines(comps, gh, all) else QuickInk.cornerLines(comps, gh, all, local)
            val read = perf.time("deepOcr") { reader(img, lines) }
            val readable = read.text.any { it.isLetter() } && read.confidence >= Regions.MIN_OCR_CONF
            // قراءة ناقصة لا تحل محل قراءة أتم منها
            val better = !r.needsEyes && readable && (r.status != "pending" || r.failedLines > 0 || letters(read.text) > letters(r.source))
            if (!better) return@map r.settled(ink, w, failed, open = !readable && r.unclaimed > 0)
            perf.count("deepRead")
            val box = lines.reduce { a, b -> a.union(b) }.let { Box(it.x1 + w.x1, it.y1 + w.y1, it.x2 + w.x1, it.y2 + w.y1) }
            val whole = r.detected.union(box)
            val id = if (r.status != "pending" || alike(r.source, read.text)) r.id else Regions.stableId(page.pageHash, whole, page.width, page.height).let { n -> if (n == r.id) Regions.stableId(page.pageHash + ":deep", whole, page.width, page.height) else n }
            r.settled(ink, w, failed, id, r.box.union(box), read.lines.map { OcrLine(Box(it.box.x1 + w.x1, it.box.y1 + w.y1, it.box.x2 + w.x1, it.box.y2 + w.y1), it.text, it.confidence) }, read, gh)
        }
        return QuickPage(page.pageHash, page.width, page.height, out, page.detections, out.sumOf { it.unclaimed }, page.left)
    }

    private fun letters(s: String) = s.count { it.isLetterOrDigit() }

    /** النص نفسه بخطأ قراءة أو اثنين، لا جملة أطول. */
    internal fun alike(a: String, b: String): Boolean {
        val x = a.filter { it.isLetterOrDigit() }.uppercase(); val y = b.filter { it.isLetterOrDigit() }.uppercase()
        var row = IntArray(y.length + 1) { it }
        for (i in 1..x.length) { val next = IntArray(y.length + 1); next[0] = i; for (j in 1..y.length) next[j] = minOf(row[j] + 1, next[j - 1] + 1, row[j - 1] + if (x[i - 1] == y[j - 1]) 0 else 1); row = next }
        return row[y.length] <= maxOf(2, maxOf(x.length, y.length) / 6)
    }

    /**
     * المنطقة بعد القراءة الثانية. فوق الورق يُضم حبر CTD إلى المعزول فيُمسح الاثنان؛ وما بقي أثره بعد مسح الورق يُعامل
     * كنص فوق رسم (قناع CTD ثم التعبئة أو LaMa).
     */
    private fun QuickRegion.settled(ink: ByteMask?, w: Box, failed: Map<String, String>, id: String = this.id, box: Box = this.box, reads: List<OcrLine> = lineReads, read: OcrResult? = null, gh: Int = glyphHeight, open: Boolean = false): QuickRegion {
        val stained = failed[this.id] in STAINED
        val base = if (ink == null || read == null && status != "pending") this.ink else MaskBlob.of(this.ink.into(ink.copy(), w.x1, w.y1), w.x1, w.y1)
        val onPaper = paper != null && !stained
        return QuickRegion(id, detected, label, box, holder, score, kind, read?.text ?: source, read?.confidence ?: confidence, if (read != null) 0 else failedLines, read?.retriedLines ?: retriedLines,
            if (read != null) "pending" else status, (onPaper || cover != null && read == null && !stained) && !open && (read != null || status == "pending"), area, ellipse, if (onPaper) paper else null, inkColor, inkLight, gh, reads, if (open) unclaimed else 0, if (stained) "stained" else note,
            // نص تغيّر: مساحته وأسلوبه يُقاسان من جديد عند الرسم
            base, if (onPaper) bubble else null, if (read == null) style else null, shared, crop, if (open || read != null) null else cover, coverBox, coverRim)
    }
}
