package com.vantara.plugins.translation

import org.json.JSONObject

/**
 * بث OpenAI كما وصل يعبر الجسر إلى خيط الواجهة ويُقرأ هناك: حدث لكل كلمة أو بعضها، وغلافه أضعاف نصه، وآخره يعيد الرد كله ومعه تعليماتنا. هنا
 * تُجمع قطع النص المتتالية في حدث واحد، ويسقط ما لا يقرؤه أحد، ويبقى من الختام ما يُحسب به الثمن. الشكل يبقى SSE نفسه، فقارئه في JavaScript
 * (`createSseReader`) لا يعرف الفرق. سطر لا نعرفه يمر كما هو.
 */
internal class SseSqueeze {
    private val buffer = StringBuilder()
    private val text = StringBuilder()
    private val out = StringBuilder()
    private var event: String? = null

    fun push(chunk: String) {
        buffer.append(chunk)
        var from = 0
        while (true) {
            val nl = buffer.indexOf("\n", from); if (nl < 0) break
            line(buffer.substring(from, nl).removeSuffix("\r")); from = nl + 1
        }
        if (from > 0) buffer.delete(0, from)
    }

    /** ما جُمع منذ آخر مرة. [last]: انتهى البث، فما بقي بلا سطر جديد يُسلَّم أيضًا. */
    fun take(last: Boolean = false): String {
        if (last && buffer.isNotEmpty()) { line(buffer.toString()); buffer.setLength(0) }
        flushText()
        return out.toString().also { out.setLength(0) }
    }

    private fun flushText() {
        if (text.isEmpty()) return
        out.append("event: ").append(DELTA).append("\ndata: {\"type\":\"").append(DELTA).append("\",\"delta\":\"").append(text).append("\"}\n\n")
        text.setLength(0)
    }

    private fun line(s: String) {
        if (s.startsWith("event:")) { event = s.substring(6).trim(); return }
        if (!s.startsWith("data:")) { if (s.isEmpty()) { if (event == null) plain(s); event = null } else plain(s); return }
        val name = event ?: TYPE.find(s)?.groupValues?.get(1)
        when {
            name == null -> plain(s)
            name == DELTA -> delta(s)?.let { text.append(it) } ?: pass(name, s)
            name in KEPT -> pass(name, closing(name, s))
            name.startsWith("response.") -> Unit
            else -> pass(name, s)
        }
        if (name != null && event == null) event = "" // سطر فارغ بعده يخصه
    }
    private fun plain(s: String) { flushText(); out.append(s).append('\n') }
    private fun pass(name: String, data: String) { flushText(); out.append("event: ").append(name).append('\n').append(data).append("\n\n") }

    /** نص القطعة بترميزه كما هو: يُضم إلى ما قبله بلا فك ولا إعادة. */
    private fun delta(s: String): String? {
        val at = s.indexOf("\"delta\":"); if (at < 0) return null
        val open = s.indexOf('"', at + 8); if (open < 0) return null
        var i = open + 1
        while (i < s.length) { when (s[i]) { '\\' -> i++; '"' -> return s.substring(open + 1, i) }; i++ }
        return null
    }

    private fun closing(name: String, s: String): String = if (!name.startsWith("response.")) s else runCatching {
        val whole = JSONObject(s.substring(5)); val r = whole.optJSONObject("response") ?: return s
        val kept = JSONObject(); for (k in USED) if (r.has(k) && !r.isNull(k)) kept.put(k, r.get(k))
        "data: " + JSONObject().put("type", name).put("response", kept)
    }.getOrDefault(s)

    private companion object {
        const val DELTA = "response.output_text.delta"
        val TYPE = Regex("\"type\":\\s*\"([\\w.]+)\"")
        val KEPT = setOf("response.completed", "response.incomplete", "response.failed", "response.refusal.done", "error")
        /** ما يقرؤه luna-core.js من ختام الرد. */
        val USED = listOf("status", "model", "service_tier", "usage", "incomplete_details", "error")
    }
}
