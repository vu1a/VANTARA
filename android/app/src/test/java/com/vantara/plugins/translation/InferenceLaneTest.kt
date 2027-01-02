package com.vantara.plugins.translation
import org.junit.Test
import org.junit.Assert.*
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
class InferenceLaneTest {
 @Test fun `detector cannot oversubscribe CPU while heavy inference owns the compute lane`() {
  val lanes=InferenceLanes();val entered=CountDownLatch(1);val release=CountDownLatch(1);val detected=CountDownLatch(1);val other=CountDownLatch(1)
  val a=thread {lanes.run(InferenceWork.HEAVY) {entered.countDown();release.await()}}
  assertTrue(entered.await(1,TimeUnit.SECONDS))
  val b=thread {lanes.run(InferenceWork.HEAVY) {other.countDown()}}
  val c=thread {lanes.run(InferenceWork.DETECT) {detected.countDown()}}
  assertFalse(detected.await(100,TimeUnit.MILLISECONDS));assertEquals(1,other.count)
  release.countDown();a.join();b.join();c.join()
  assertEquals(0,other.count);assertEquals(0,detected.count)
 }
 @Test fun `missing text confirmation remains independent while a heavy inference is held`() {
  val lanes=InferenceLanes();val pool=java.util.concurrent.Executors.newFixedThreadPool(2)
  val held=java.util.concurrent.CountDownLatch(1);val release=java.util.concurrent.CountDownLatch(1)
  try {
   val heavy=pool.submit {lanes.run(InferenceWork.HEAVY) {held.countDown();release.await()}}
   assertTrue(held.await(1,java.util.concurrent.TimeUnit.SECONDS))
   val confirm=pool.submit<Int> {lanes.run(InferenceWork.CONFIRM) {7}}
   assertEquals(7,confirm.get(1,java.util.concurrent.TimeUnit.SECONDS))
   release.countDown();heavy.get(1,java.util.concurrent.TimeUnit.SECONDS)
  } finally {release.countDown();pool.shutdownNow()}
 }
 @Test fun `one page is read while the next is detected, and heavy work never joins them`() {
  val lanes=InferenceLanes();val pool=java.util.concurrent.Executors.newCachedThreadPool()
  val release=CountDownLatch(1);val both=CountDownLatch(2);val heavy=CountDownLatch(1)
  try {
   pool.submit {lanes.run(InferenceWork.DETECT) {both.countDown();release.await()}}
   pool.submit {lanes.run(InferenceWork.READ) {both.countDown();release.await()}}
   assertTrue("read waited for another page's detector",both.await(1,TimeUnit.SECONDS))
   pool.submit {lanes.run(InferenceWork.HEAVY) {heavy.countDown()}}
   assertFalse(heavy.await(100,TimeUnit.MILLISECONDS))
   release.countDown();assertTrue(heavy.await(1,TimeUnit.SECONDS))
  } finally {release.countDown();pool.shutdownNow()}
 }
 @Test fun `two readers or a reader beside heavy work would oversubscribe the cores`() {
  val lanes=InferenceLanes();val active=java.util.concurrent.atomic.AtomicInteger();val worst=java.util.concurrent.atomic.AtomicInteger()
  val pool=java.util.concurrent.Executors.newCachedThreadPool()
  val jobs=(0 until 60).map {i->pool.submit {lanes.run(if(i%2==0) InferenceWork.READ else InferenceWork.HEAVY) {
   worst.accumulateAndGet(active.incrementAndGet(),Math::max);Thread.sleep(1);active.decrementAndGet()
  }}}
  try {jobs.forEach {it.get(5,TimeUnit.SECONDS)};assertEquals(1,worst.get())} finally {pool.shutdownNow()}
 }
 private class Clock {@Volatile var at=0L}
 /** يبدأ العمل ويمسكه حتى يُفلت؛ [inside] كم بدأ فعلًا. */
 private class Held(val lanes:InferenceLanes) {
  val inside=java.util.concurrent.atomic.AtomicInteger();val release=CountDownLatch(1);val threads=ArrayList<Thread>()
  fun start(work:InferenceWork) {threads.add(thread {lanes.run(work) {inside.incrementAndGet();release.await(10,TimeUnit.SECONDS)}})}
  fun settled(n:Int):Int {val end=System.nanoTime()+1_000_000_000;while(inside.get()<n && System.nanoTime()<end) Thread.sleep(5);Thread.sleep(60);return inside.get()}
  fun end() {release.countDown();threads.forEach {it.join(5000)}}
 }
 @Test fun `three pages are detected at once on a big phone, one on a small one, and heavy work waits for all of them`() {
  assertEquals(listOf(3,2,1),listOf(8,6,4).map {Ort.detectorsFor(it)})
  val h=Held(InferenceLanes(3,Motion()))
  repeat(5) {h.start(InferenceWork.DETECT)}
  assertEquals(3,h.settled(3))
  val heavy=CountDownLatch(1);val t=thread {h.lanes.run(InferenceWork.HEAVY) {heavy.countDown()}}
  assertFalse(heavy.await(100,TimeUnit.MILLISECONDS));h.end()
  assertTrue(heavy.await(2,TimeUnit.SECONDS));t.join()
 }
 @Test fun `while the finger scrolls one page is detected and nothing heavy begins, and when it stops everything continues`() {
  val clock=Clock();val motion=Motion {clock.at};val h=Held(InferenceLanes(3,motion) {clock.at})
  motion.set(true)
  h.start(InferenceWork.HEAVY);assertEquals("erasing began under the finger",0,h.settled(0))
  repeat(3) {h.start(InferenceWork.DETECT)}
  assertEquals("the waiting heavy call must not hold the text back",1,h.settled(1))
  h.release.countDown();motion.set(false);h.end()
  assertEquals(4,h.inside.get())
 }
 @Test fun `a scroll whose end was never told does not stop the translation`() {
  val clock=Clock();val motion=Motion {clock.at};val h=Held(InferenceLanes(3,motion) {clock.at})
  motion.set(true);h.start(InferenceWork.HEAVY);assertEquals(0,h.settled(0))
  clock.at=Motion.HOLD_MS+1
  assertEquals(1,h.settled(1));h.end()
 }
 @Test fun `text over art is not held forever by a reader who never stops scrolling`() {
  val clock=Clock();val motion=Motion {clock.at};val h=Held(InferenceLanes(3,motion) {clock.at})
  motion.set(true);h.start(InferenceWork.HEAVY);assertEquals(0,h.settled(0))
  clock.at=InferenceLanes.HEAVY_PATIENCE_MS+1;motion.set(true)
  assertEquals(1,h.settled(1));h.end()
 }
}
