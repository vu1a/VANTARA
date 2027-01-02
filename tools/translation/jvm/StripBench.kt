package com.vantara.plugins.translation

import java.io.File

/**
 * الشريط شريحةً شريحة = الشريط دفعة واحدة؟ كل صفحة في المجلد تُقرأ بـ[QuickReader.page] ثم بـ[QuickStrip]، ويُقارن العقد كله (المعرّفات والنصوص
 * والأماكن والأسلوب). والناقصة بعد كل شريحة: كل ما أرسلته باقٍ في الكاملة كما هو. الوسائط: <repo> <models> <pages>
 */
object StripBench {
    @JvmStatic fun main(args: Array<String>) {
        val models = File(args[1]); val assets = File(args[0], "android/app/src/main/assets/translation")
        val det = Detector(File(models, "rtdetr-v4-s_int8.onnx"))
        val ocr = QuickReader.Readers(LatinOcr(File(assets, "ppocrv6-tiny-latin.onnx"), File(assets, "ppocrv6-tiny-latin.txt"), quick = true), LatinOcr(File(models, "ppocrv5-en-rec.onnx"), File(models, "ppocrv5-en-dict.txt"), quick = true))
        fun json(r: QuickRegion) = r.json(1_000_000) { it.data.copyOf(64) }.toString()
        for (f in File(args[2]).listFiles()!!.filter { it.extension in setOf("jpg", "png") }.sortedBy { it.name }) {
            val px = BitmapPages.pixels(f); var t = System.nanoTime()
            val whole = QuickReader.page(px, f.name, det, ocr, Perf()); val tw = (System.nanoTime() - t) / 1_000_000
            t = System.nanoTime(); val spans = QuickStrip.spans(px.width, px.height); val parts = ArrayList<QuickStrip.Part>(); var first = 0L; var wrong = 0; var early = 0
            val final = whole.regions.associate { it.id to json(it) }
            for (n in spans.indices) {
                parts.add(QuickStrip.part(px, f.name, n, spans[n], det, ocr, Perf())); if (n == 0) first = (System.nanoTime() - t) / 1_000_000
                val some = QuickStrip.join(f.name, px.width, px.height, spans, parts); if (n == 0) early = some.regions.size
                wrong += some.regions.count { final[it.id] != json(it) }
            }
            val joined = QuickStrip.join(f.name, px.width, px.height, spans, parts)
            val same = joined.regions.map { json(it) } == whole.regions.map { json(it) }
            println("${f.name} ${px.width}x${px.height} شرائح ${spans.size} · مناطق ${whole.regions.size} · مطابق $same · ناقصة تخالف الكاملة $wrong · الكل ${tw}ms · أول شريحة ${first}ms وفيها $early")
        }
    }
}
