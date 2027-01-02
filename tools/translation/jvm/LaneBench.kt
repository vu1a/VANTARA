package com.vantara.plugins.translation

import java.io.File
import java.util.concurrent.Callable
import java.util.concurrent.Executors

/**
 * كم مربع كشف في الثانية بكل تقسيم للأنوية: جلسات × خيوط. يجيب: خيط أكثر للجلسة أم صفحتان معًا؟
 * الوسائط: <models> <page.jpg> [مربعات=24] [تقسيمات=1x1,1x2,1x3,1x4,2x1,2x2,3x1,4x1]
 */
object LaneBench {
    @JvmStatic fun main(args: Array<String>) {
        val img = loadRgb(File(args[1])).resize(640, 640); val chw = img.toChw()
        val count = args.getOrNull(2)?.toInt() ?: 24
        for (split in (args.getOrNull(3) ?: "1x1,1x2,1x3,1x4,2x1,2x2,3x1,4x1").split(",")) {
            val (sessions, threads) = split.split("x").map { it.toInt() }
            val open = List(sessions) { Ort.open(File(args[0], "rtdetr-v4-s_int8.onnx"), engine = Ort.Engine("bench", threads, 0, spin = false)) }
            fun run(s: ai.onnxruntime.OrtSession) = mapOf("images" to Ort.tensor(chw, 1, 3, 640, 640), "orig_target_sizes" to Ort.tensor(longArrayOf(640, 640), 1, 2)).let { inputs -> s.run(inputs).close(); inputs.values.forEach { it.close() } }
            val pool = Executors.newFixedThreadPool(sessions)
            open.map { s -> pool.submit(Callable { repeat(2) { run(s) } }) }.forEach { it.get() }
            val t = System.nanoTime()
            open.map { s -> pool.submit(Callable { repeat(count / sessions) { run(s) } }) }.forEach { it.get() }
            val ms = (System.nanoTime() - t) / 1e6; val done = count / sessions * sessions
            val mb = File("/proc/self/status").readLines().first { it.startsWith("VmRSS") }.filter { it.isDigit() }.toLong() / 1024
            println("ذاكرة ${mb}MB · ${sessions} جلسة × ${threads} خيط: ${"%.0f".format(ms / done)}ms للمربع · ${"%.0f".format(ms * sessions / done)}ms لكل نداء · ${"%.0f".format(ms * sessions * threads / done)} خيط·ms")
            pool.shutdown(); open.forEach { it.close() }
        }
    }
}
