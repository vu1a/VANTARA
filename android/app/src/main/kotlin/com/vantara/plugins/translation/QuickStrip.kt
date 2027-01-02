package com.vantara.plugins.translation

/**
 * شريط ويبتون طويل شريحةً شريحة: كل شريحة عمل وحدها، فتُقرأ معًا على أكثر من نواة، ويصل عربي أولها قبل أن تُقرأ بقيتها. كان الشريط كله يُقرأ
 * على التوالي ثم يُرسل دفعة واحدة: عشر شرائح قبل أول كلمة.
 *
 * العمل نفسه في [QuickReader.page] خطوة بخطوة وبالدوال نفسها، فالناتج واحد (يُثبته StripBench على أشرطة حقيقية): من غيّر خطوة هناك يغيّرها هنا.
 */
internal object QuickStrip {
    class Part(val n: Int, val regions: List<QuickRegion>, val detections: List<Detection>)

    fun spans(width: Int, height: Int) = verticalTiles(height, (width * 2.2).toInt(), (width * 0.35).toInt())

    fun part(px: PagePixels, hash: String, n: Int, span: Pair<Int, Int>, det: Detector, ocr: QuickReader.Readers, perf: Perf): Part {
        perf.count("quickSlices")
        val img = perf.time("quickPixels") { px.window(Box(0, span.first, px.width, span.second)) }
        val candidates = perf.time("missingSweep") { MissingTextSweep.candidates(img, emptyList()) }
        val seen = perf.time("detect") { det.detect(img) }
        perf.counts["detectThreads"] = det.threads
        Ort.checkBudget()
        val extra = perf.time("missingOcr") { Ort.reading { QuickReader.missed(img, candidates, seen, ocr) } }
        perf.count("missingConfirmed", extra.size)
        val sure = seen.sure + extra; val found = sure + MissingTextSweep.holderFallbacks(sure)
        val drafts = perf.time("quickInk") { QuickReader.drafts(img, found) }
        val reads = perf.time("quickOcr") { Ort.reading { QuickReader.read(img, drafts, ocr) } }
        perf.count("ocrCareful", reads.sumOf { it.retried }); perf.count("ocrLines", reads.sumOf { it.lines.size }); perf.count("ocrRetriedLines", reads.sumOf { it.retried }); perf.count("ocrFailedLines", reads.sumOf { it.failed })
        val regions = perf.time("quickPack") { QuickReader.regions(img, hash, px.width, px.height, drafts, reads, span.first) }
        return Part(n, regions, found.map { Detection(Box(it.box.x1, it.box.y1 + span.first, it.box.x2, it.box.y2 + span.first), it.score, it.label) })
    }

    /**
     * الصفحة من شرائحها. ناقصة ([parts] أقل من [spans]، وهي أولها متصلة): ما انتهى أمره وحده، أي ما لا تراه الشريحة التالية؛ وما على حدها
     * ينتظرها، فلا تُرسل جملة مقطوعة ولا يتبدل معرّف أُرسل.
     */
    fun join(hash: String, width: Int, height: Int, spans: List<Pair<Int, Int>>, parts: List<Part>): QuickPage {
        val done = parts.sortedBy { it.n }; val all = done.flatMap { p -> p.regions.map { p.n to it } }
        val edge = if (done.size < spans.size) spans[done.size].first else Int.MAX_VALUE
        val regions = (if (spans.size == 1) all.map { it.second } else QuickReader.seamless(all, spans)).filter { it.box.y2 < edge && it.detected.y2 < edge }.distinctBy { it.id }
        return QuickPage(hash, width, height, regions.sortedWith(compareBy({ it.box.y1 / 60 }, { -it.box.x1 })), done.flatMap { it.detections }, regions.sumOf { it.unclaimed })
    }
}
