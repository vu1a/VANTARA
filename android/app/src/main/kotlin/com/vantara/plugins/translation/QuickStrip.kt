package com.vantara.plugins.translation

/**
 * شريط ويبتون طويل شريحةً شريحة: كل شريحة عمل وحدها، فتُقرأ معًا على أكثر من نواة، ويصل عربي أولها قبل أن تُقرأ بقيتها. كان الشريط كله يُقرأ
 * على التوالي ثم يُرسل دفعة واحدة: عشر شرائح قبل أول كلمة.
 *
 * العمل نفسه في [QuickReader.slice] و[QuickReader.whole]، وهما ما تسلكه الصفحة العادية: طريق واحد لا نسختان.
 */
internal object QuickStrip {
    class Part(val n: Int, val regions: List<QuickRegion>, val detections: List<Detection>, val slice: QuickReader.Slice? = null)

    fun spans(width: Int, height: Int) = verticalTiles(height, (width * 2.2).toInt(), (width * 0.35).toInt())

    fun part(px: PagePixels, hash: String, n: Int, span: Pair<Int, Int>, det: Detector, ocr: QuickReader.Readers, perf: Perf): Part {
        val slice = QuickReader.slice(px, hash, n, span, det, ocr, perf)
        return Part(n, slice.regions, slice.detections, slice)
    }

    /**
     * الصفحة من شرائحها. ناقصة ([parts] أقل من [spans]، وهي أولها متصلة): ما انتهى أمره وحده، أي ما لا تراه الشريحة التالية؛ وما على حدها
     * ينتظرها، فلا تُرسل جملة مقطوعة ولا يتبدل معرّف أُرسل. والكاملة تمر بالجرد الأخير ([finish])، وما سُلّم قبلها ثابت فيه.
     */
    fun join(hash: String, width: Int, height: Int, spans: List<Pair<Int, Int>>, parts: List<Part>, finish: ((List<QuickReader.Slice>) -> QuickPage)? = null): QuickPage {
        val done = parts.sortedBy { it.n }
        if (finish != null && done.size == spans.size && done.all { it.slice != null })
            return finish(done.map { p -> p.slice!!.run { QuickReader.Slice(n, regions, detections, left, written, if (p.n < spans.size - 1) regions.mapTo(HashSet(settled)) { it.id } else settled) } })
        val all = done.flatMap { p -> p.regions.map { p.n to it } }
        val edge = if (done.size < spans.size) spans[done.size].first else Int.MAX_VALUE
        val regions = (if (spans.size == 1) all.map { it.second } else QuickReader.seamless(all, spans)).filter { it.box.y2 < edge && it.detected.y2 < edge }.distinctBy { it.id }
        return QuickPage(hash, width, height, regions.sortedWith(compareBy({ it.box.y1 / 60 }, { -it.box.x1 })), done.flatMap { it.detections }, regions.sumOf { it.unclaimed })
    }
}
