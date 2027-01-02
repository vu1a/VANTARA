package com.vantara.plugins.translation

import java.io.File
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope

/**
 * صفحة واحدة تُقرأ مرة مهما طلبها معًا: المُجهَّزة قبل ضغطة الفصل والمطلوبة بعدها، وحدّها، ورسمها. كانت الثانية تبدأ القراءة من أولها بجانب الأولى.
 * والشريط الطويل تُقرأ شرائحه معًا، وأول ما فيه كلام يُسلَّم ([Reading.start]) وبقيته تُقرأ.
 */
internal class PageReads(private val scope: CoroutineScope, private val gate: PriorityGate, private val source: Source) {
    /** ما تفعله [Pipeline] بالصفحة؛ بديله في الاختبار بلا نماذج. */
    interface Source {
        fun open(file: File, perf: Perf): Pipeline.Opened
        fun quick(o: Pipeline.Opened, perf: Perf, urgent: Boolean = true): QuickPage
        fun part(o: Pipeline.Opened, n: Int, perf: Perf, urgent: Boolean): QuickStrip.Part
        fun joined(o: Pipeline.Opened, parts: List<QuickStrip.Part>): QuickPage
    }
    /** [whole]: الصفحة كلها، أو أول شريط وبقيته تُقرأ. */
    class Read(val page: QuickPage, val whole: Boolean)
    class Reading { val start = CompletableDeferred<Read>(); lateinit var whole: Deferred<Read>; @Volatile var opened: Pipeline.Opened? = null }

    private val running = HashMap<String, Reading>()

    fun of(file: File, perf: Perf, page: PriorityGate.Page?, urgent: Boolean): Reading = synchronized(running) {
        running[file.path]?.let { return it }
        val reading = Reading()
        reading.whole = scope.async(start = CoroutineStart.LAZY) { read(reading, file, perf, page, urgent) }
        running[file.path] = reading
        reading.whole.invokeOnCompletion { error ->
            synchronized(running) { if (running[file.path] === reading) running.remove(file.path) }
            if (error != null) reading.start.completeExceptionally(error)
        }
        reading.whole.start()
        reading
    }

    private suspend fun read(reading: Reading, file: File, perf: Perf, page: PriorityGate.Page?, urgent: Boolean): Read {
        val opened = source.open(file, perf).also { reading.opened = it }
        val whole = opened.cached ?: if (opened.spans.size == 1) gate.run(PriorityGate.DETECT, perf, page) { source.quick(opened, perf, urgent) }
        else coroutineScope {
            val own = List(opened.spans.size) { Perf() }
            val parts = opened.spans.indices.map { n -> async { gate.run(PriorityGate.DETECT, own[n], page) { source.part(opened, n, own[n], urgent && n == 0) } } }
            val done = ArrayList<QuickStrip.Part>()
            for (part in parts) {
                done.add(part.await())
                if (done.size < parts.size && !reading.start.isCompleted) source.joined(opened, done).takeIf { !it.textless }?.let { reading.start.complete(Read(it, false)) }
            }
            own.forEach { perf.merge(it) }
            source.joined(opened, done)
        }
        return Read(whole, true).also { reading.start.complete(it) }
    }
}
