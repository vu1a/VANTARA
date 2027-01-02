package com.vantara.plugins.translation

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

/** ما يعبر الجسر من بث OpenAI: النص كله بترتيبه والثمن، بلا غلاف كل كلمة ولا إعادة الرد. */
class SseSqueezeTest {
    private fun event(name: String, data: String) = "event: $name\ndata: $data\n\n"
    private val said = listOf("{\\\"lines\\\":[\\\"1|who|xx|speech|calm|", "ماذا ", "فعلت\\n", "\\ud83d", "\\ude00 أيها", " \\\"الأحمق\\\"؟\\\"]}")
    private fun stream() = buildString {
        append(event("response.created", """{"type":"response.created","response":{"status":"in_progress","instructions":"${"x".repeat(9000)}"}}"""))
        append(event("response.output_item.added", """{"type":"response.output_item.added","item":{"id":"msg_1"}}"""))
        said.forEachIndexed { i, t -> append(event("response.output_text.delta", """{"type":"response.output_text.delta","item_id":"msg_0123456789abcdef0123456789","output_index":0,"content_index":0,"delta":"$t","sequence_number":$i,"logprobs":[]}""")) }
        append(event("response.output_text.done", """{"type":"response.output_text.done","text":"${said.joinToString("")}"}"""))
        append(event("response.completed", """{"type":"response.completed","response":{"id":"r","status":"completed","model":"gpt-6-luna","service_tier":"flex","instructions":"${"x".repeat(9000)}","output":[{"type":"message"}],"usage":{"input_tokens":4700,"input_tokens_details":{"cached_tokens":3726},"output_tokens":1642}}}"""))
    }
    /** كما يقرؤه createSseReader: قيمة كل delta بفكها. */
    private fun text(sse: String) = sse.split("\n").filter { it.startsWith("data: {\"type\":\"response.output_text.delta\"") }.joinToString("") { JSONObject(it.substring(6)).getString("delta") }

    @Test fun `all of the words in their order, whatever the cuts, and the bill`() {
        val whole = stream()
        for (cut in listOf(1, 7, 64, 4096, whole.length)) {
            val s = SseSqueeze(); val got = StringBuilder()
            whole.chunked(cut).forEachIndexed { i, part -> s.push(part); if (i % 3 == 2) got.append(s.take()) }
            got.append(s.take(last = true))
            assertEquals("cut at $cut", JSONObject("{\"t\":\"${said.joinToString("")}\"}").getString("t"), text(got.toString()))
            val end = got.lines().last { it.startsWith("data:") }.let { JSONObject(it.substring(5)) }
            assertEquals("response.completed", end.getString("type"))
            val r = end.getJSONObject("response")
            assertEquals(listOf("gpt-6-luna", "flex", 1642, 3726), listOf(r.getString("model"), r.getString("service_tier"), r.getJSONObject("usage").getInt("output_tokens"), r.getJSONObject("usage").getJSONObject("input_tokens_details").getInt("cached_tokens")))
            assertTrue("${got.length} of ${whole.length}", got.length < whole.length / 4)
        }
    }

    @Test fun `a refusal and an error arrive as they are`() {
        for (name in listOf("response.refusal.done", "error")) {
            val s = SseSqueeze(); val one = event(name, """{"type":"$name","error":{"code":"rate_limit_exceeded"}}"""); s.push(one)
            val got = s.take(last = true); assertTrue(got, got.startsWith("event: $name\n"))
            if (name == "error") assertEquals(one, got)
        }
    }
}
