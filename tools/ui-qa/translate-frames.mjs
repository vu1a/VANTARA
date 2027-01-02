// ماذا تأخذ الترجمة من خيط الواجهة وأنت تلف؟ القارئ وخط الترجمة حقيقيان، والجهاز وLuna بديلان (مسرح translate-stage.mjs)، والإصبع يلف بلا
// توقف بينما يصل عربي الفصل. يُقاس من تتبّع Chromium نفسه: كل مهمة على الخيط الرئيسي وطولها. ميزانية الإطار على 120Hz ‏8.3مث.
//   VANTARA_PLAYWRIGHT_MODULE=… node tools/ui-qa/translate-frames.mjs [--cpu 4] [--count 60] [--seconds 10] [--only on|off|final] [--top] [--json]
//   QA_WEB=<شجرة أخرى>/apps/web للمقارنة. `--cpu`: إبطاء المعالج (4 ≈ جوال متوسط على هذا الحاسوب). `--top`: أكثر الدوال أخذًا للوقت.
// Chromium مكتبي: يثبت ما تأخذه الصفحة من الخيط، لا معدل إطارات جوال بعينه.
import { openTranslatedChapter } from '../apk-journeys/translate-stage.mjs';
import { openRig } from './translate-chapter.mjs';

export const BUDGET_MS = 1000 / 120;

/** المهام العليا على الخيط الرئيسي للصفحة، بزمن المعالج لا الساعة: حاسوب مشغول بغيرها لا يُحسب عليها. */
export function mainTasks(events) {
  const main = events.find((e) => e.name === 'thread_name' && e.args?.name === 'CrRendererMain' && events.some((x) => x.pid === e.pid && x.tid === e.tid && x.name === 'FunctionCall'));
  if (!main) return [];
  return events.filter((e) => e.ph === 'X' && e.pid === main.pid && e.tid === main.tid && e.name === 'RunTask').map((e) => (e.tdur ?? e.dur) / 1000);
}
/** ما داخل المهام الطويلة: أي دالة أو مرحلة أخذت الوقت، مجموعًا. */
export function inside(events) {
  const main = events.find((e) => e.name === 'thread_name' && e.args?.name === 'CrRendererMain' && events.some((x) => x.pid === e.pid && x.tid === e.tid && x.name === 'FunctionCall'));
  const own = events.filter((e) => e.ph === 'X' && e.pid === main?.pid && e.tid === main?.tid);
  const sum = new Map();
  for (const task of own.filter((e) => e.name === 'RunTask' && (e.tdur ?? e.dur) / 1000 > BUDGET_MS)) {
    const kids = own.filter((e) => e !== task && e.ts >= task.ts && e.ts + e.dur <= task.ts + task.dur && !['RunTask', 'ThreadControllerImpl::RunTask'].includes(e.name));
    for (const k of kids) { if (kids.some((o) => o !== k && o.ts <= k.ts && o.ts + o.dur >= k.ts + k.dur && o.dur > k.dur && !/^(Sequence|Simple|Blink|PageAnimator|WebFrame|LocalFrame|ProxyMain|Scheduler|v8\.run)/.test(o.name))) continue; const d = k.args?.data; const name = `${k.name} ${d?.functionName ?? ''} ${(d?.url ?? '').replace(/^https?:\/\/[^/]+/, '')}${d?.lineNumber ? `:${d.lineNumber}` : ''}`.trim(); const t = sum.get(name) ?? { ms: 0, n: 0 }; t.ms += (k.tdur ?? k.dur) / 1000; t.n += 1; t.count = (t.count ?? 0) + (k.args?.elementCount ?? 0); sum.set(name, t); }
  }
  return [...sum].sort((a, b) => b[1].ms - a[1].ms).slice(0, 18).map(([name, { ms, n, count }]) => `${Math.round(ms)}مث ×${n} ${name}${count ? ` (${Math.round(count / n)} عنصرًا في المرة)` : ''}`);
}
/** كم مرة حُسب الأسلوب والتخطيط في الثانية: عدد لا زمن، فلا يتبدل مع حاسوب مشغول. لف بلا عمل جديد يكفيه الصفر تقريبًا. */
export function passes(events, seconds) {
  const main = events.find((e) => e.name === 'thread_name' && e.args?.name === 'CrRendererMain' && events.some((x) => x.pid === e.pid && x.tid === e.tid && x.name === 'FunctionCall'));
  const count = (name) => Math.round(events.filter((e) => e.name === name && e.pid === main?.pid && e.tid === main?.tid).length / seconds * 10) / 10;
  return { styles: count('UpdateLayoutTree'), layouts: count('Layout'), paints: count('Paint') };
}
export function judge(tasks, seconds) {
  const long = tasks.filter((ms) => ms > BUDGET_MS).sort((a, b) => b - a);
  const round = (n) => Math.round(n * 10) / 10;
  // إطارات تأخرت: مهمة طولها 30مث على 120Hz تأكل ثلاثة إطارات
  const lost = long.reduce((n, ms) => n + Math.floor(ms / BUDGET_MS), 0);
  return { busyPct: round(tasks.reduce((a, b) => a + b, 0) / seconds / 10), long: long.length, max: round(long[0] ?? 0), over: round(long.reduce((n, ms) => n + ms - BUDGET_MS, 0)), lostPerSecond: round(lost / seconds), top: long.slice(0, 5).map(round) };
}

export async function scrollWhile({ translate = true, cpu = 4, count = 60, seconds = 10, bubbles = 7, timing = {}, top = false, speed = 1800 } = {}) {
  const rig = await openRig({ cpu: 1, scale: 2 });
  try {
    await rig.page.evaluate(openTranslatedChapter, { count, bubbles, work: `frames-${Date.now()}`, light: true, translate, settings: { mode: 'vertical' }, timing: { quickMs: 240, lunaFirstMs: 500, lunaRegionMs: 25, renderMs: 900, analyzeMs: 900, imageMs: 20, ...timing } });
    // الصور أولًا: يُقاس ما تأخذه الترجمة، لا تنزيل الصفحات
    await rig.page.evaluate(async () => { const s = globalThis.__tl; await s.until(() => s.frames().every((f) => f.querySelector(':scope > img')), 60_000); });
    if (translate) await rig.page.evaluate(() => globalThis.__tl.until((s) => (s.watch(), s.seen[0].text != null), 30_000));
    const cdp = await rig.context.newCDPSession(rig.page);
    await cdp.send('Emulation.setCPUThrottlingRate', { rate: cpu });
    const events = [];
    cdp.on('Tracing.dataCollected', ({ value }) => events.push(...value));
    if (top) { await cdp.send('Profiler.enable'); await cdp.send('Profiler.setSamplingInterval', { interval: 500 }); await cdp.send('Profiler.start'); }
    await rig.page.evaluate(() => { const g = (globalThis.__gaps = []); let last = performance.now(); const tick = (t) => { g.push(t - last); last = t; globalThis.__gapId = requestAnimationFrame(tick); }; requestAnimationFrame(tick); });
    await cdp.send('Tracing.start', { transferMode: 'ReportEvents', categories: 'toplevel,devtools.timeline,disabled-by-default-devtools.timeline' });
    const from = Date.now();
    // لفة واحدة متصلة. إيماءة اللمس المصطنعة لا تحرّك قائمة داخلية في Chromium بلا شاشة، والعجلة تمر بممر التمرير نفسه
    await cdp.send('Input.synthesizeScrollGesture', { x: 180, y: 400, yDistance: -Math.round(speed * seconds), speed, gestureSourceType: 'mouse' });
    const took = (Date.now() - from) / 1000;
    const done = new Promise((r) => cdp.once('Tracing.tracingComplete', r));
    await cdp.send('Tracing.end');
    await done;
    const gaps = await rig.page.evaluate(() => { cancelAnimationFrame(globalThis.__gapId); return globalThis.__gaps; });
    const out = { ...judge(mainTasks(events), took), ...passes(events, took), seconds: Math.round(took * 10) / 10, arabic: await rig.page.evaluate(() => (globalThis.__tl.watch(), globalThis.__tl.seen.filter((s) => s.text != null).length)) };
    Object.assign(out, await rig.page.evaluate(() => ({ painted: document.querySelectorAll('.rd-tl-layer').length, motion: (globalThis.__tl.calls.motion ?? []).length, top: Math.round(globalThis.__tl.scroll.scrollTop) })));
    if (top) out.inside = inside(events);
    out.slowFrames = gaps.filter((g) => g > 25).length;
    if (top) {
      const { profile } = await cdp.send('Profiler.stop');
      const self = new Map();
      const by = new Map(profile.nodes.map((n) => [n.id, n]));
      profile.samples.forEach((id, i) => { const { functionName: name, url, lineNumber } = by.get(id).callFrame; const k = `${name || '(anonymous)'} ${url.replace(/^https?:\/\/[^/]+/, '')}:${lineNumber + 1}`; self.set(k, (self.get(k) ?? 0) + (profile.timeDeltas[i] ?? 0) / 1000); });
      out.functions = [...self].filter(([k]) => !/\((idle|program)\)/.test(k)).sort((a, b) => b[1] - a[1]).slice(0, 25).map(([k, ms]) => `${Math.round(ms)}ms ${k}`);
    }
    if (rig.errors.length) out.errors = rig.errors.slice(0, 3);
    return out;
  } finally { await rig.close(); }
}

if (process.argv[1] === import.meta.filename) {
  const arg = (name, fallback) => { const i = process.argv.indexOf(`--${name}`); return i < 0 ? fallback : process.argv[i + 1]; };
  const only = arg('only', null);
  const base = { cpu: Number(arg('cpu', 4)), count: Number(arg('count', 60)), seconds: Number(arg('seconds', 10)), top: process.argv.includes('--top'), speed: Number(arg('speed', 1800)) };
  const out = {};
  if (!only || only === 'off') out['بلا ترجمة'] = await scrollWhile({ ...base, translate: false });
  if (!only || only === 'on') out['والعربي يصل'] = await scrollWhile(base);
  if (process.argv.includes('--json')) console.log(JSON.stringify(out));
  else for (const [name, r] of Object.entries(out)) { console.log(`${name}: خيط الواجهة مشغول ${r.busyPct}% · مهام أطول من 8.3مث: ${r.long} (أطولها ${r.max}مث) · إطارات ضائعة ${r.lostPerSecond}/ث · حساب الأسلوب ${r.styles}/ث والتخطيط ${r.layouts}/ث · إطارات تأخرت فوق 25مث: ${r.slowFrames} · لُفّ ${r.top}px · صفحات عربية ${r.arabic} (طبقاتها المرسومة ${r.painted})`); for (const f of r.inside ?? []) console.log(`  في المهام الطويلة: ${f}`); for (const f of r.functions ?? []) console.log(`   ${f}`); if (r.errors) console.log(r.errors); }
}
