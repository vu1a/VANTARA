package com.vantara.plugins.translation

import org.junit.Assert.*
import org.junit.Test

/** العين الثانية: من خريطة الاحتمال إلى أسطر بميلها، ثم من قراءتين إلى كلام واحد. النماذج نفسها تُقاس في tools/translation/jvm وعلى المحاكي. */
class LineEyeTest {
    /** بقعة مضيئة مستطيلة مائلة، كما يرسم النموذج لبّ السطر. */
    private fun lit(w: Int, h: Int, cx: Double, cy: Double, long: Double, thick: Double, degrees: Double, on: FloatArray = FloatArray(w * h)): FloatArray {
        val c = Math.cos(Math.toRadians(degrees)); val s = Math.sin(Math.toRadians(degrees))
        for (y in 0 until h) for (x in 0 until w) { val dx = x - cx; val dy = y - cy; if (Math.abs(dx * c + dy * s) <= long / 2 && Math.abs(dy * c - dx * s) <= thick / 2) on[y * w + x] = 0.9f }
        return on
    }
    private fun line(x1: Int, y1: Int, x2: Int, y2: Int, score: Float = .95f, angle: Float = 0f) = TextLine(Box(x1, y1, x2, y2), (x1 + x2) / 2f, (y1 + y2) / 2f, (x2 - x1).toFloat(), (y2 - y1).toFloat(), angle, score)
    private fun said(text: String, sure: Float = .97f) = LineRead(text, sure, sure)

    @Test fun `a slanted line keeps its slant, its length and its letters`() {
        val l = LineEye.read(lit(320, 200, 160.0, 100.0, 180.0, 10.0, -20.0), 320, 200, 2f, 2f, 640, 400).single()
        assertEquals(-20f, l.angle, 2f); assertEquals(320f, l.cx, 4f); assertEquals(200f, l.cy, 4f)
        // النموذج يرسم اللب وحده: السطر أوسع منه من كل جهة
        assertTrue("${l.w}×${l.h}", l.w in 370f..410f && l.h in 44f..58f)
        assertTrue(l.box.x1 < 150 && l.box.x2 > 490 && l.box.y1 < 150 && l.box.y2 > 250)
        assertTrue("dim marks are not writing", LineEye.read(lit(320, 200, 160.0, 100.0, 180.0, 10.0, 0.0).map { it * 0.4f }.toFloatArray(), 320, 200, 2f, 2f, 640, 400).isEmpty())
    }

    @Test fun `a turned crop puts a slanted word level again`() {
        val w = 300; val h = 200; val img = RgbImage(w, h, ByteArray(w * h * 3) { -1 }); val on = lit(w, h, 150.0, 100.0, 160.0, 14.0, 25.0)
        for (i in on.indices) if (on[i] > 0) for (q in 0..2) img.data[i * 3 + q] = 0
        val flat = img.level(TextLine(Box(60, 40, 240, 160), 150f, 100f, 170f, 24f, 25f, .9f))
        assertEquals(170, flat.width); assertEquals(24, flat.height)
        for (x in 12 until 158) { assertTrue("the middle row is ink at $x", flat.r(x, 12) < 90); assertTrue("the edges are paper at $x", flat.r(x, 1) > 200 && flat.r(x, 22) > 200) }
    }

    @Test fun `lines of one remark go together in reading order, and another remark stays apart`() {
        val a = line(100, 100, 300, 130); val b = line(120, 138, 280, 168); val c = line(310, 101, 380, 131); val far = line(100, 260, 300, 290); val big = line(100, 172, 300, 260)
        assertEquals(listOf(listOf(a, c, b), listOf(far), listOf(big)), QuickReader.blocks(listOf(far, b, c, a, big)).sortedBy { g -> g.minOf { it.cy } }.let { g -> listOf(g.first { a in it }, g.first { far in it }, g.first { big in it }) })
        // ميل مختلف تمامًا ليس الجملة نفسها ولو جاورها
        assertEquals(2, QuickReader.blocks(listOf(a, line(120, 138, 280, 168, angle = 40f))).size)
    }

    // ظفيرة شعر أو رأس فقاعة عُدّت سطرًا لا يُقرأ فذهبت «THAT SCARED ME,» صورةً إلى Luna، وبقيت إنجليزية حين لم ترد
    @Test fun `a hair strand taken for a line does not send a plain sentence away as a picture`() {
        val rows = listOf(listOf(line(100, 100, 300, 130)), listOf(line(170, 140, 230, 170)))
        val first = listOf(OcrLine(Box(60, 20, 90, 60), "W", .58f), OcrLine(Box(50, 60, 340, 92), "", 0f), OcrLine(Box(102, 104, 298, 128), "THAT SCARED", 1f), OcrLine(Box(172, 144, 228, 168), "ME,", .99f))
        assertEquals(QuickEyes.Verdict.EYES, QuickEyes.judge(first, false, true))
        val (text, sure) = QuickReader.agreed(first, rows, listOf(listOf(said("THAT SCARED")), listOf(said("ME,"))), true, true)!!
        assertEquals("THAT SCARED ME,", text); assertTrue(sure > .9f)
    }

    @Test fun `two weak readings that agree are one sure reading`() {
        val rows = listOf(listOf(line(100, 100, 160, 130))); val first = listOf(OcrLine(Box(102, 104, 158, 128), "EH...", .8f))
        assertEquals("EH...", QuickReader.agreed(first, rows, listOf(listOf(said("EH..", .78f))), true, true)?.first)
        // في صفحة أجنبية القارئ اللاتيني يتفق مع نفسه على هراء
        assertNull(QuickReader.agreed(listOf(OcrLine(Box(102, 104, 158, 128), "H?", .97f)), rows, listOf(listOf(said("H?", .96f))), false, true))
    }

    @Test fun `a line the eye saw and nobody could read keeps the whole sentence for Luna`() {
        val rows = listOf(listOf(line(100, 100, 300, 130)), listOf(line(100, 140, 300, 170)))
        assertNull("half a sentence is never translated alone", QuickReader.agreed(listOf(OcrLine(Box(102, 104, 298, 128), "I SWEAR", 1f)), rows, listOf(listOf(said("I SWEAR")), listOf(said("XK1I", .41f))), true, true))
    }

    @Test fun `a question mark alone under the sentence is not lost`() {
        val rows = listOf(listOf(line(100, 100, 300, 130)))
        assertEquals("WHY ARE YOU SO PROUD ?", QuickReader.agreed(listOf(OcrLine(Box(102, 104, 298, 128), "WHY ARE YOU SO PROUD", .98f), OcrLine(Box(190, 140, 204, 166), "?", .99f)), rows, listOf(listOf(said("WHY ARE YOU SO PROUD"))), true, true)?.first)
    }

    @Test fun `letters written one under the other are laid side by side`() {
        val w = 40; val h = 200; val img = RgbImage(w, h, ByteArray(w * h * 3) { -1 })
        for (k in 0 until 4) for (y in 10 + k * 46 until 42 + k * 46) for (x in 8 + k until 30 + k) for (q in 0..2) img.data[(y * w + x) * 3 + q] = 0
        val row = QuickInk.stack(img, Box(0, 0, w, h))!!
        assertTrue("${row.width}×${row.height}", row.width > row.height * 2)
        var runs = 0; var on = false; for (x in 0 until row.width) { val ink = row.r(x, row.height / 2) < 100; if (ink && !on) runs++; on = ink }; assertEquals(4, runs)
        assertNull("a line lying down is not a column", QuickInk.stack(img, Box(0, 10, 40, 42)))
    }

    @Test fun `a status window stays a list and a sentence stays a sentence`() {
        fun rows(vararg t: String) = t.mapIndexed { i, x -> Box(100, i * 30, 100 + x.length * 10, i * 30 + 24) to x }
        assertEquals("Name: Yuta Han\nStrength: 42\nAgility: 37\nRemaining points: 5", QuickReader.flow(rows("Name: Yuta Han", "Strength: 42", "Agility: 37", "Remaining points: 5")))
        assertEquals("Reward: 500 gold\nExperience +1200\nLevel up!", QuickReader.flow(rows("Reward: 500 gold", "Experience +1200", "Level up!")))
        assertEquals("an entry that ran out of room goes on", "Cost: 5\nSkill: moves behind the target once per day", QuickReader.flow(rows("Cost: 5", "Skill: moves behind the target", "once per day")))
        assertEquals("HE SAID: RUN AND NEVER LOOK BACK", QuickReader.flow(rows("HE SAID: RUN AND", "NEVER LOOK", "BACK")))
    }

    // «THAT'S.. NOT..» خرجت ثلاث مناطق، وقطعة لم تُقرأ فوق «LEAVE BEFORE» حمت حروفها من المسح فبقيت إنجليزية تحت العربي
    @Test fun `one sentence is one region and a stain over a read line is not another`() {
        fun said(x1: Int, y1: Int, x2: Int, y2: Int, t: String, vararg l: Box) = QuickReader.Said(Box(x1, y1, x2, y2), t, l.toList())
        assertEquals(setOf(1, 2), QuickReader.echoes(listOf(said(560, 1038, 774, 1116, "THAT'S. NOT.."), said(569, 1058, 679, 1092, "THAT'S.."), said(686, 1081, 763, 1116, "NOT.."))))
        assertEquals(setOf(0), QuickReader.echoes(listOf(said(296, 211, 405, 244, ""), said(213, 180, 439, 336, "WE HAVE TO LEAVE", Box(240, 189, 429, 242), Box(225, 240, 439, 297)))))
        assertEquals("an unread word between the lines still goes to Luna", emptySet<Int>(), QuickReader.echoes(listOf(said(230, 245, 300, 270, ""), said(213, 180, 439, 336, "WE HAVE TO LEAVE", Box(240, 189, 429, 240), Box(225, 280, 439, 330)))))
        assertEquals("a title over its body is its own text", emptySet<Int>(), QuickReader.echoes(listOf(said(439, 1405, 597, 1446, "STATUS"), said(400, 1400, 700, 1700, "Name: Yuta Han"))))
    }
}
