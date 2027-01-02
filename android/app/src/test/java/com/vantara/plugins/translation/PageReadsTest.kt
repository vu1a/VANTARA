package com.vantara.plugins.translation

import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test

/** صفحة تُقرأ مرة، وأول شريط طويل يصل قبل أن تُقرأ بقيته. بلا نماذج: القارئ بديل يمسك الاختبار بزمامه. */
class PageReadsTest {
    private class Blank(override val width: Int, override val height: Int) : PagePixels { override fun window(b: Box) = error("no pixels here") }
    private fun region(id: String, y: Int) = Box(100, y, 300, y + 40).let { b -> QuickRegion(id, b, "text_bubble", b, null, .9f, "speech", id, .95f, 0, 0, "pending", true, b, false, intArrayOf(255, 255, 255), intArrayOf(0, 0, 0), false, 20, listOf(OcrLine(b, id, .95f)), 0, "flat", MaskBlob.of(ByteMask(b.w, b.h), b.x1, b.y1), null, null) }

    private open inner class Reader(val height: Int = 800) : PageReads.Source {
        val read = AtomicInteger()
        override fun open(file: File, perf: Perf) = Pipeline.Opened("h", Blank(400, height), null)
        override fun quick(o: Pipeline.Opened, perf: Perf, urgent: Boolean): QuickPage { read.incrementAndGet(); return QuickPage("h", 400, height, listOf(region("a", 100)), emptyList(), 0) }
        override fun part(o: Pipeline.Opened, n: Int, perf: Perf, urgent: Boolean): QuickStrip.Part { read.incrementAndGet(); return QuickStrip.Part(n, listOf(region("s$n", o.spans[n].first + 150)), emptyList()) }
        override fun joined(o: Pipeline.Opened, parts: List<QuickStrip.Part>) = QuickStrip.join("h", 400, height, o.spans, parts)
    }
    private fun reads(source: PageReads.Source, pages: Int = 3) = PageReads(CoroutineScope(SupervisorJob() + Dispatchers.IO), PriorityGate(pages), source)

    @Test fun `a page prepared before the tap and wanted after it is read once`() = runBlocking {
        val hold = CountDownLatch(1)
        val source = object : Reader() { override fun quick(o: Pipeline.Opened, perf: Perf, urgent: Boolean): QuickPage { hold.await(5, TimeUnit.SECONDS); return super.quick(o, perf, urgent) } }
        val reads = reads(source); val f = File("/p1")
        val early = reads.of(f, Perf(), null, false); val wanted = reads.of(f, Perf(), null, true)
        hold.countDown()
        withTimeout(5000) { assertSame(early.whole.await().page, wanted.whole.await().page) }
        assertEquals(1, source.read.get())
    }

    @Test fun `the first words of a long strip come while its end is still being read, and keep their names`() = runBlocking {
        val end = CountDownLatch(1); val height = 6000
        val source = object : Reader(height) { override fun part(o: Pipeline.Opened, n: Int, perf: Perf, urgent: Boolean): QuickStrip.Part { if (n == o.spans.size - 1) end.await(5, TimeUnit.SECONDS); return super.part(o, n, perf, urgent) } }
        val reading = reads(source).of(File("/strip"), Perf(), null, true)
        val first = withTimeout(5000) { reading.start.await() }
        assertFalse("its end was awaited", first.whole); assertFalse(reading.whole.isCompleted)
        assertEquals(listOf("s0"), first.page.regions.map { it.source })
        end.countDown()
        val whole = withTimeout(5000) { reading.whole.await() }
        assertTrue(whole.whole); assertEquals(QuickStrip.spans(400, height).size, source.read.get())
        assertEquals("what was sent first is still there", first.page.regions.map { it.id }, whole.page.regions.map { it.id }.take(1))
    }

    @Test fun `a sentence on the edge of a slice is not sent before the next slice is read`() {
        val spans = QuickStrip.spans(400, 2000)
        val near = region("cut", spans[1].first - 20); val sure = region("sure", 100)
        val page = QuickStrip.join("h", 400, 2000, spans, listOf(QuickStrip.Part(0, listOf(sure, near), emptyList())))
        assertEquals(listOf("sure"), page.regions.map { it.source })
    }

    @Test fun `a page that fails is read again when asked again`() = runBlocking {
        val source = object : Reader() { override fun open(file: File, perf: Perf): Pipeline.Opened { if (read.getAndIncrement() == 0) error("not an image"); return super.open(file, perf) } }
        val reads = reads(source); val f = File("/p2")
        assertTrue(runCatching { withTimeout(5000) { reads.of(f, Perf(), null, true).start.await() } }.isFailure)
        withTimeout(5000) { assertEquals(1, reads.of(f, Perf(), null, true).whole.await().page.regions.size) }
    }
}
