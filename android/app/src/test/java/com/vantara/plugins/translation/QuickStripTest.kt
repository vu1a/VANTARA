package com.vantara.plugins.translation

import java.io.File
import org.junit.Assert.*
import org.junit.Test

/**
 * [QuickStrip] يقرأ شريحة من شريط بخطوات [QuickReader.page] نفسها. خطوة أُضيفت هناك ولم تُضف هنا تعني أن الشريط الطويل وحده يفوته ما تراه بقية
 * الصفحات، ولا يظهر ذلك في أي اختبار آخر: فالخطوات تُقارن من نص الملفين.
 */
class QuickStripTest {
    private val dir = generateSequence(File("").absoluteFile) { it.parentFile }.map { File(it, "android/app/src/main/kotlin/com/vantara/plugins/translation") }.first { it.isDirectory }
    private fun body(name: String) = File(dir, "QuickStrip.kt").readText().substringAfter("fun $name(")

    /** الطريقان صارا واحدًا: الشريحة والجرد الأخير من [QuickReader] نفسه، فلا خطوة تُنسى في أحدهما. */
    @Test fun `a slice of a long strip goes through every step a page goes through`() {
        assertTrue(body("part").substringBefore("\n    }").contains("QuickReader.slice("))
        assertTrue(File(dir, "Pipeline.kt").readText().substringAfter("override fun joined(").substringBefore("\n\n").contains("QuickReader.whole("))
        val page = File(dir, "QuickReader.kt").readText().substringAfter("fun page(").substringBefore("\n    }")
        assertTrue(page.contains("slice(") && page.contains("whole("))
    }
}
