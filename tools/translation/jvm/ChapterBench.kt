package com.vantara.plugins.translation

import java.io.File
import java.util.concurrent.Callable
import java.util.concurrent.Executors

/**
 * فصل من صفحات المجلد مكررة: ثوانٍ لكل صفحة بعدد صفحات معًا كما في الإضافة، وعمل المعالج لكل صفحة (منه الحرارة)، والذاكرة.
 * الوسائط: <repo> <models> <pages> <out> [صفحات] [معًا، مفصولة بفواصل]. وعدد الكاشفات معًا: java -Dvantara.detectors=3
 */
object ChapterBench {
    private fun rss() = File("/proc/self/status").readLines().first { it.startsWith("VmRSS") }.filter { it.isDigit() }.toLong() / 1024
    private fun cpu() = (java.lang.management.ManagementFactory.getOperatingSystemMXBean() as com.sun.management.OperatingSystemMXBean).processCpuTime
    @JvmStatic fun main(args: Array<String>) {
        val out = File(args[3]).apply { mkdirs() }; val ctx = benchContext(File(args[0]), File(args[1]), out)
        val files = File(args[2]).listFiles()!!.filter { it.extension == "jpg" }.sortedBy { it.name }
        val count = args.getOrNull(4)?.toInt() ?: 33
        for (parallel in (args.getOrNull(5) ?: "1,2").split(",").map { it.toInt() }) {
            val pl = Pipeline(ctx, ModelStore(ctx), InferenceWork.CONFIRM)
            for (f in files) pl.quick(pl.open(f, Perf()), Perf())
            val pool = Executors.newFixedThreadPool(parallel) { r -> Thread { QuietThreads.enter(); r.run() } }
            // كل كاشف يُفتح قبل القياس
            (0 until parallel).map { i -> pool.submit(Callable { val p = Perf(); val o = pl.open(files[i % files.size], p); pl.quick(Pipeline.Opened("${o.hash}-warm$i", BitmapPages.pixels(files[i % files.size]), null), p) }) }.forEach { it.get() }
            val t = System.nanoTime(); val work = cpu(); val latency = java.util.Collections.synchronizedList(ArrayList<Long>())
            val jobs = (0 until count).map { i -> pool.submit(Callable {
                val from = System.nanoTime(); val f = files[i % files.size]; val p = Perf(); val o = pl.open(f, p)
                pl.quick(Pipeline.Opened("${o.hash}-$i", BitmapPages.pixels(f), null), p, urgent = false); latency.add((System.nanoTime() - from) / 1_000_000)
            }) }
            jobs.forEach { it.get() }; pool.shutdown()
            val s = (System.nanoTime() - t) / 1e9
            println("معًا $parallel · كاشفات ${Ort.DETECTORS} · $count صفحة في ${"%.1f".format(s)}ث · ${"%.0f".format(s * 1000 / count)}مث للصفحة (وسيط الواحدة ${latency.sorted()[count / 2]}مث) · عمل المعالج ${"%.0f".format((cpu() - work) / 1e6 / count)}مث للصفحة · ذاكرة ${rss()}MB")
            pl.unload()
        }
    }
}
internal object BitmapPages {
    fun pixels(f: File): PagePixels { val img = loadRgb(f); return object : PagePixels { override val width = img.width; override val height = img.height; override fun window(b: Box) = if (b.h == img.height) img else img.crop(b.x1, b.y1, b.x2, b.y2) } }
}
