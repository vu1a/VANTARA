package com.vantara.plugins.translation
/** Individual heavy calls share cores fairly; detector owns its separate small session. */
enum class InferenceWork { DETECT, CONFIRM, READ, HEAVY }
/**
 * من يملك أنوية الجوال الآن. الدور بالأولوية الحية لا بالوصول: [PriorityGate.run] ينشر أولوية المنادي في [priority]، فنداء الصفحة التي أمامك
 * لا ينتظر إلا نداءً واحدًا جاريًا، لا صفحة كاملة أبعد منها.
 *
 * - DETECT: حتى [detectors] كاشفات معًا، كلٌّ بخيط واحد. الكاشف لا يتوزع على خيوط: قيس (LaneBench، أربعة أنوية) 218مث بخيط و152 بخيطين و141
 *   بأربعة، فثلاث صفحات بخيط لكلٍّ تعطي ضعف السرعة بثلاثة أرباع عمل المعالج.
 * - READ (أسطر صفحة: أربعة نداءات خيطها واحد): واحدة في الوقت نفسه، بجانب الكشف.
 * - HEAVY (قناع الحروف وLaMa بأربعة خيوط): وحدها دائمًا، ولا تبدأ وأنت تلف إلا إن طال انتظارها [HEAVY_PATIENCE_MS].
 */
class InferenceLanes internal constructor(private val detectors: Int, private val motion: Motion, private val now: () -> Long = { System.nanoTime() / 1_000_000 }) {
 constructor() : this(1, Motion())
 companion object {
  /** Lower = sooner. Read at grant time so a focus change re-orders waiting calls. */
  val priority = ThreadLocal<(() -> Long)?>()
  private const val UNRANKED = Long.MAX_VALUE / 2
  const val HEAVY_PATIENCE_MS = 4_000L
  /** ما دام أحد ينتظر يُعاد النظر بهذه المدة: لا يعلق دور على إشارة لم تصل. */
  private const val LOOK_AGAIN_MS = 250L
 }
 private class Waiter(val key:()->Long,val seq:Long,val work:InferenceWork,val since:Long) {var granted=false}
 private val monitor=Object()
 private val waiters=ArrayList<Waiter>()
 private var detecting=0
 private var heavy=false
 private var reading=false
 private var seq=0L
 init {motion.onStill {synchronized(monitor) {grantLocked()}}}

 fun <T> run(work:InferenceWork,budget:InferenceBudget?=null,block:()->T):T {
  // OCR confirmation is tiny and may run while a model owns the CPU. RT-DETR is not.
  if(work==InferenceWork.CONFIRM) {budget?.check();return block()}
  return runCompute(work,budget,block)
 }
 fun <T> run(expensive:Boolean,budget:InferenceBudget?=null,block:()->T):T =
  if(expensive) run(InferenceWork.HEAVY,budget,block) else run(InferenceWork.DETECT,budget,block)

 /** أوقفته الحركة وحدها: لا يُفرَّغ له المكان ولا يسدّ على غيره. */
 private fun paused(w:Waiter)=w.work==InferenceWork.HEAVY && motion.active && now()-w.since<HEAVY_PATIENCE_MS
 private fun free(w:Waiter):Boolean = when(w.work) {
  InferenceWork.READ -> !reading && !heavy
  InferenceWork.DETECT -> !heavy && detecting<(if(motion.active) 1 else detectors)
  else -> !heavy && detecting==0 && !reading && !paused(w)
 }
 private fun takeLocked(work:InferenceWork) {when(work) {InferenceWork.READ -> reading=true;InferenceWork.DETECT -> detecting++;else -> heavy=true}}
 private fun freeLocked(work:InferenceWork) {when(work) {InferenceWork.READ -> reading=false;InferenceWork.DETECT -> detecting--;else -> heavy=false};grantLocked()}
 /** الأعلى أولوية أولًا؛ ومن لا يستطيع البدء الآن لا يسدّ على من يستطيع إلا إن كان أسبق منه وثقيلًا ينتظر الفراغ. */
 private fun grantLocked() {
  var granted=false
  val order=waiters.map {it to runCatching {it.key()}.getOrDefault(UNRANKED)}.sortedWith(compareBy({it.second},{it.first.seq}))
  for((w,_) in order) {
   if(!free(w)) {if(w.work==InferenceWork.HEAVY && !paused(w)) break else continue}
   takeLocked(w.work);waiters.remove(w);w.granted=true;granted=true
  }
  if(granted) monitor.notifyAll()
 }
 private fun <T> runCompute(work:InferenceWork,budget:InferenceBudget?,block:()->T):T {
  synchronized(monitor) {
   val me=Waiter(priority.get() ?: {UNRANKED},seq++,work,now())
   waiters.add(me);grantLocked()
   while(!me.granted) {
    try {
     budget?.check()
     monitor.wait(if(budget==null) LOOK_AGAIN_MS else minOf(25L,maxOf(1L,budget.remainingMs())))
     if(!me.granted) grantLocked()
    } catch(e:Throwable) {
     if(me.granted) freeLocked(work) else {waiters.remove(me);grantLocked()}
     throw e
    }
   }
  }
  try {budget?.check();return block()} finally {synchronized(monitor) {freeLocked(work)}}
 }
}
