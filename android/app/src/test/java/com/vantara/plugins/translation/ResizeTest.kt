package com.vantara.plugins.translation

import java.util.Random
import org.junit.Assert.*
import org.junit.Test

/** التصغير والمكوّنات أُعيدت كتابتهما للسرعة: النموذج يرى البايتات نفسها، والحبر يُقسم القسمة نفسها. */
class ResizeTest {
    private fun noise(w: Int, h: Int, seed: Long) = RgbImage(w, h, ByteArray(w * h * 3).also { Random(seed).nextBytes(it) })

    /** الصيغة كما كانت، بكسلًا بكسلًا. */
    private fun plain(img: RgbImage, w: Int, h: Int): ByteArray {
        val out = ByteArray(w * h * 3); val sx = img.width.toFloat() / w; val sy = img.height.toFloat() / h
        for (y in 0 until h) for (x in 0 until w) {
            val fy = (y + 0.5f) * sy - 0.5f; val y0 = fy.toInt().coerceIn(0, img.height - 1); val y1 = (y0 + 1).coerceAtMost(img.height - 1); val wy = (fy - y0).coerceIn(0f, 1f)
            val fx = (x + 0.5f) * sx - 0.5f; val x0 = fx.toInt().coerceIn(0, img.width - 1); val x1 = (x0 + 1).coerceAtMost(img.width - 1); val wx = (fx - x0).coerceIn(0f, 1f)
            for (c in 0 until 3) {
                fun at(px: Int, py: Int) = img.data[(py * img.width + px) * 3 + c].toInt() and 0xff
                val v = (at(x0, y0) * (1 - wx) + at(x1, y0) * wx) * (1 - wy) + (at(x0, y1) * (1 - wx) + at(x1, y1) * wx) * wy
                out[(y * w + x) * 3 + c] = (v + 0.5f).toInt().coerceIn(0, 255).toByte()
            }
        }
        return out
    }

    @Test fun `every byte the models see is the byte they saw before`() {
        for ((i, sizes) in listOf(listOf(1080, 2316, 640, 640), listOf(53, 31, 97, 48), listOf(7, 5, 640, 3), listOf(640, 480, 1, 1)).withIndex()) {
            val (w, h, a, b) = sizes; val img = noise(w, h, i.toLong())
            assertArrayEquals("$sizes", plain(img, a, b), img.resize(a, b).data)
        }
    }

    @Test fun `ink splits into the same pieces, numbered in the same order`() {
        val rnd = Random(3); val m = ByteMask(300, 220); for (i in m.data.indices) m.data[i] = if (rnd.nextInt(100) < 42) 1 else 0
        for (eight in listOf(true, false)) {
            val (labels, parts) = m.components(eight)
            // بالتعريف: جاران مضاءان برقم واحد، ولكل رقم صندوق ومساحة تطابق بكسلاته
            for (y in 0 until m.height) for (x in 1 until m.width) { val i = y * m.width + x; if (m.data[i].toInt() != 0 && m.data[i - 1].toInt() != 0) assertEquals(labels[i], labels[i - 1]); assertEquals(m.data[i].toInt() == 0, labels[i] == 0) }
            assertEquals(m.count(), parts.sumOf { it.area }); assertEquals(parts.indices.map { it + 1 }, parts.map { it.label })
            for (p in parts) { val at = labels.indices.filter { labels[it] == p.label }; assertEquals(p.area, at.size); assertEquals(p.x0, at.minOf { it % m.width }); assertEquals(p.x1, at.maxOf { it % m.width } + 1); assertEquals(p.y0, at.minOf { it / m.width }); assertEquals(p.y1, at.maxOf { it / m.width } + 1) }
        }
    }
}
