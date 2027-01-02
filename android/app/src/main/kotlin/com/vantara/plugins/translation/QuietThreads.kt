package com.vantara.plugins.translation

import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.asCoroutineDispatcher

/**
 * خيوط الترجمة كلها، وأولوية واحدة لها: أقل بوضوح من خيوط اللمس والرسم، فحين يلف الإصبع تأخذ هي المعالج أولًا ولا تنتظر دورها خلف
 * النماذج. كانت كلها بأولوية الواجهة نفسها (nice 0): أربعة خيوط ONNX على الأنوية الكبيرة تزاحم خيط الصفحة على كل إطار.
 *
 * 9 لا 10: عند 10 ينقلها أندرويد إلى مجموعة «الخلفية» المقيّدة بالأنوية الصغيرة وبتردد منخفض، فيطول الفصل أضعافًا. وخيوط ONNX نفسها ترث
 * أولوية الخيط الذي فتح جلستها، فتُفتح كل جلسة من خيط هادئ ([Ort.open]).
 */
internal object QuietThreads {
    const val NICE = 9
    private val lowered = ThreadLocal<Boolean>()

    /** الخيط الحالي يعمل للترجمة وحدها: تنزل أولويته مرة. */
    fun enter() {
        if (lowered.get() == true) return
        lowered.set(true)
        runCatching { android.os.Process.setThreadPriority(NICE) }
    }

    fun dispatcher(threads: Int, name: String): CoroutineDispatcher {
        val n = AtomicInteger()
        return Executors.newFixedThreadPool(threads) { r -> Thread({ enter(); r.run() }, "$name-${n.incrementAndGet()}").apply { isDaemon = true } }.asCoroutineDispatcher()
    }
}

/**
 * هل تلف الآن؟ يقولها القارئ عند أول لمسة أو تمرير وعند سكونه. ما دامت صحيحة: التبييض الثقيل لا يبدأ، والكشف نداء واحد ([InferenceLanes]).
 * تنتهي وحدها بعد [HOLD_MS] بلا تجديد: إشارة ضاعت لا توقف الترجمة.
 */
internal class Motion(private val now: () -> Long = { System.nanoTime() / 1_000_000 }) {
    @Volatile private var until = Long.MIN_VALUE
    private val listeners = CopyOnWriteArrayList<() -> Unit>()
    val active get() = now() < until

    fun set(moving: Boolean) {
        until = if (moving) now() + HOLD_MS else Long.MIN_VALUE
        if (!moving) listeners.forEach { it() }
    }
    fun onStill(listener: () -> Unit) { listeners.add(listener) }

    companion object { const val HOLD_MS = 1_500L }
}
