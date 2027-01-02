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
    /** أسماء ما يُنادى داخل الدالة [name]. */
    private fun calls(file: String, name: String): Set<String> {
        val text = File(dir, file).readText().lines().joinToString("\n") { it.substringBefore(" // ") }; val from = text.indexOf("fun $name("); assertTrue("$name not in $file", from >= 0)
        var at = text.indexOf('{', from); var depth = 0; val start = at
        do { if (text[at] == '{') depth++ else if (text[at] == '}') depth--; at++ } while (depth > 0)
        return Regex("([A-Za-z]+)\\s*[({]").findAll(text.substring(start, at)).map { it.groupValues[1] }.toSet()
    }

    @Test fun `a slice of a long strip goes through every step a page goes through`() {
        val plumbing = setOf("for", "if", "else", "withIndex", "add", "addAll", "forEach", "submit", "Callable", "result", "seamless", "distinctBy", "sortedWith", "compareBy", "sumOf", "map", "verticalTiles", "count", "QuickPage", "time", "window", "Box", "Pair", "down", "toInt")
        val missing = calls("QuickReader.kt", "page") - calls("QuickStrip.kt", "part") - calls("QuickStrip.kt", "join") - plumbing
        assertEquals("خطوات في QuickReader.page ليست في QuickStrip.part: أضفها هناك أيضًا", emptySet<String>(), missing)
    }
}
