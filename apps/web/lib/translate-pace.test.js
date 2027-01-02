import { afterEach, describe, expect, it, vi } from 'vitest';
import { S23_LANES, simulate, virtualClock } from '../../../tools/ui-qa/translate-sim.mjs';

// فصل كامل بأزمنة جوال المالك وبساعة وهمية: خط الصفحة والطابور حقيقيان. الأرقام لأزمنة مفروضة، والمُثبت هو الترتيب والوتيرة.
let clock;
const chapter = (options) => simulate({ ...options, clock: (clock = virtualClock()) });
vi.stubGlobal('localStorage', { getItem: () => null, setItem() {}, removeItem() {} });
afterEach(() => clock.restore());

// قرار المالك، 2 يناير 2027: «الصفحة كلها 20 إلى 40 ثانية، 60 كحد أقصى». كان ما بعد عشرين صفحة يُقرأ بوتيرة هادئة ولو كان الجوال باردًا، فلا يكتمل
// فصل من 45 صفحة قبل 72 ثانية. التمهل (D12: جواله يسخن) صار بحرارة الجوال كما يقولها أندرويد، لا بعدد الصفحات.
const starts = (run, from = 0, to = Infinity) => run.events.filter(([kind, , at]) => kind === 'quick' && at >= from && at < to).map(([, page, at]) => ({ page, at }));
const gaps = (list) => list.slice(1).map((x, i) => x.at - list[i].at);
describe('the phone slows down by its own heat, step by step, and not by the number of pages', () => {
  it('a cool phone never rests: two hundred pages are read one after another without a pause', async () => {
    const cool = await chapter({ pages: 200 });
    expect(Math.max(...gaps(starts(cool)))).toBeLessThan(1.5); // كان يقف 12 ثانية بعد كل ست صفحات
    expect(cool.quick).toBe(200);
  });

  it('a warm phone reads half as many at a time; a hot one reads one, rests as long as it worked, and never more than twenty pages ahead', async () => {
    const pace = async (heat) => { const run = await chapter({ pages: 100, heat, copy: 120, engineTimes: S23_LANES }); clock.restore(); const list = starts(run).filter((x) => x.page > 7 && x.page <= 20); return { every: (list.at(-1).at - list[0].at) / (list.length - 1), quick: run.quick }; };
    const [cool, warm, hot] = [await pace(0), await pace(1), await pace(2)];
    expect(warm.every / cool.every).toBeGreaterThan(1.6);
    expect(hot.every / warm.every).toBeGreaterThan(3); // نصف الصفحات معًا، ونصف الوقت راحة
    expect(hot.quick).toBeLessThanOrEqual(21);
  });

  it('it slows when Android says it is hot, and runs again when it has cooled, in the same chapter', async () => {
    const run = await chapter({ pages: 120, thermal: [[8, 3], [28, 0]] });
    const rate = (from, to) => starts(run, from, to).length / (to - from);
    expect(rate(1, 8)).toBeGreaterThan(1.5);
    expect(rate(12, 28)).toBeLessThan(0.8);
    expect(rate(31, 45)).toBeGreaterThan(1.5);
  });

  it('the page in front of you does not wait for a rest', async () => {
    const hot = await chapter({ pages: 60, heat: 2, read: 2.5, art: 0 });
    expect(hot.stalls.every(([page]) => page === 0)).toBe(true);
  });
});

describe('an ordinary chapter is Arabic at once', () => {
  it('45 pages are readable well within a minute on the phone as it was measured, and with a detector for each page within forty seconds', async () => {
    expect((await chapter({ pages: 45 })).readable).toBeLessThan(40); // كان 72
    clock.restore();
    expect((await chapter({ pages: 45, engineTimes: S23_LANES })).readable).toBeLessThan(25);
    clock.restore();
    expect((await chapter({ pages: 100, engineTimes: S23_LANES })).readable).toBeLessThan(50);
  });

  it('on a warm phone, leaving a long chapter early does not cost the rest of the book', async () => {
    const left = await chapter({ pages: 200, read: 6, leave: 30, heat: 1 });
    expect(left.quick).toBeLessThan(160); // من 200
    expect(left.stalls.every(([page]) => page === 0)).toBe(true);
  });

  it('a fast reader never catches up with the text, cool or warm', async () => {
    for (const heat of [0, 1]) {
      const read = await chapter({ pages: 100, read: 1.6, art: 0, heat });
      expect(read.stalls.every(([page]) => page === 0)).toBe(true);
      clock.restore();
    }
  });

  it('on a warm phone the open chapter still ends within a minute, with half the work at a time', async () => {
    const warm = await chapter({ pages: 45, heat: 1, engineTimes: S23_LANES });
    expect(warm.readable).toBeLessThan(40);
    clock.restore();
    const still = await chapter({ pages: 74, heat: 1, engineTimes: S23_LANES }); // واقف على أول صفحة: لا يقف الفصل عند آخر الدفعة
    expect(still.readable).toBeLessThan(60);
  });

  it('a chapter you asked to prepare still runs at full speed, and on a hot phone it creeps instead of stopping for good', async () => {
    expect((await chapter({ pages: 100, via: 'job' })).chapter).toBeLessThan(75);
    clock.restore();
    const hot = await chapter({ pages: 6, via: 'job', heat: 2 });
    expect(hot.quick).toBe(6);
  });
});

it('warmth does not slow Luna: as many requests are on their way at thermal 2 as on a cool phone', async () => {
  const cool = await chapter({ pages: 20 });
  clock.restore();
  const warm = await chapter({ pages: 20, heat: 1 });
  expect(warm.most).toBe(cool.most);
  expect(warm.chapter).toBeLessThan(cool.chapter + 1);
});

describe('the review of what was missed never slows a page', () => {
  it('first Arabic, last Arabic, readable page and finished picture come at the same moment with it and without it, on any reader', async () => {
    for (const drops of [0.2, 1]) for (const read of [null, 1.6, 4]) {
      const runs = [];
      for (const review of [false, true]) { runs.push(await chapter({ pages: 60, drops, read, review })); clock.restore(); }
      const [without, withIt] = runs;
      const moments = (run) => run.seen.map(({ first, text, ready, final, fail }) => ({ first, text, ready, final, fail }));
      expect(moments(withIt)).toEqual(moments(without));
      expect(withIt.stalls).toEqual(without.stalls);
      // النداءات نفسها بترتيبها ووقتها؛ وما زاد كله من المراجعة: مقصوصات، ورسم ثانٍ لصفحة رُسمت
      const drawn = new Set();
      const own = ({ events }) => events.filter(([kind, page]) => kind !== 'review' && !(kind === 'render' && (drawn.has(page) || !drawn.add(page))));
      const before = own(without);
      drawn.clear();
      expect(own(withIt)).toEqual(before);
      expect(without.reviewCalls).toBe(0);
      if (read) expect([withIt.reviewCalls > 0, withIt.stillForeign]).toEqual([true, 0]);
    }
  });
});
