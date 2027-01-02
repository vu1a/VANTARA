import { beforeEach, describe, expect, it } from 'vitest';
import { RENEW_MS, STILL_MS, createMotionSense } from './reader-motion.js';

// ساعة بيد الاختبار: من يعمل في الخلفية يعرف أنك تلف من أول لمسة، وأنك وقفت حين تسكن الصفحة فعلًا
let t; let timers; let on; let changes; let told; let sense;
const pass = (ms) => { const end = t + ms; for (;;) { const due = [...timers].filter(([, x]) => x.at <= end).sort((a, b) => a[1].at - b[1].at)[0]; if (!due) break; timers.delete(due[0]); t = Math.max(t, due[1].at); due[1].fn(); } t = end; };
beforeEach(() => {
  t = 0; timers = new Map(); on = {}; changes = []; told = [];
  let id = 0;
  sense = createMotionSense({ scroll: { addEventListener: (type, fn, o) => { on[type] = fn; on.passive = o?.passive; }, removeEventListener: (type) => { delete on[type]; } }, onChange: (m) => changes.push(m), tell: (m) => told.push([t, m]), now: () => t, later: (fn, ms) => { timers.set(++id, { at: t + ms, fn }); return id; }, cancel: (x) => timers.delete(x) });
});

describe('the reader says when the page moves', () => {
  it('from the first touch, through the whole fling, until it stands still', () => {
    on.touchstart();
    for (let i = 0; i < 30; i++) { pass(16); on.scroll(); }
    expect([sense.moving, changes]).toEqual([true, [true]]);
    pass(STILL_MS - 20);
    expect(sense.moving).toBe(true);
    pass(40);
    expect([sense.moving, changes]).toEqual([false, [true, false]]);
    expect(on.passive).toBe(true);
  });
  it('a finger resting on the screen is not a scroll: work goes on', () => { on.touchstart(); pass(STILL_MS + 10); expect(sense.moving).toBe(false); });
  it('the phone is told again every second, so it may forget a lost end by itself; and never once per frame', () => {
    for (let i = 0; i < 200; i++) { on.scroll(); pass(16); }
    pass(500);
    expect(told.filter(([, m]) => m).length).toBe(Math.ceil((200 * 16) / RENEW_MS));
    expect(told.at(-1)[1]).toBe(false);
  });
  it('leaving the reader in the middle of a fling ends it', () => { on.scroll(); sense.stop(); expect([changes, told.at(-1)[1], timers.size, on.scroll]).toEqual([[true, false], false, 0, undefined]); });
});
