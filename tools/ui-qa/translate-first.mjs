// من ضغطة الفصل إلى أول فقاعة عربية على الشاشة: القارئ وخط الترجمة ومخزن الجهاز حقيقيون في Chromium، والمصدر والجهاز وLuna بأزمنة تُفرض.
//   VANTARA_PLAYWRIGHT_MODULE=… node tools/ui-qa/translate-first.mjs [--runs 5]      QA_WEB=<شجرة أخرى>/apps/web للمقارنة
// الأزمنة: قراءة صفحة على S23 ثانية (تقريره، 30 ديسمبر 2026)، وأول سطر من Luna 0.75 ث ثم 0.165 للفقاعة (المرجع نفسه)، والصورة 0.6 ث (فرض).
// «باردة»: لم تمر بصفحة العمل. «مجهَّزة»: وقفت في صفحة العمل ثلاث ثوانٍ قبل الضغطة، بلا أي نداء مدفوع.
import { openTranslatedChapter } from '../apk-journeys/translate-stage.mjs';
import { openRig } from './translate-chapter.mjs';

const S23 = { quickMs: 1000, lunaFirstMs: 750, lunaRegionMs: 165, imageMs: 600, renderMs: 800, analyzeMs: 900, slice: 250 };
const arg = (name, fallback) => { const i = process.argv.indexOf(`--${name}`); return i < 0 ? fallback : process.argv[i + 1]; };
const med = (xs) => [...xs].sort((a, b) => a - b)[Math.floor(xs.length / 2)];
const rig = await openRig({});
const out = {};
for (const [name, prepared] of [['باردة', false], ['مجهَّزة', 3000]]) {
  const firsts = []; const pages = []; let paid = 0;
  for (let n = 0; n < Number(arg('runs', 5)); n++) {
    await rig.page.goto(rig.url);
    await rig.page.evaluate(openTranslatedChapter, { count: 12, work: `first-${name}-${n}-${Date.now()}`, timing: S23, prepared, settings: { mode: 'vertical' } });
    const at = await rig.page.evaluate(async () => { const s = globalThis.__tl; const image = s.until(() => s.frames()[0]?.querySelector(':scope > img'), 30_000).then(() => s.t()); await s.until((x) => x.seen[0].text != null, 60_000); const o = { image: await image, first: s.seen[0].first, text: s.seen[0].text, luna: s.calls.luna }; s.close(); return o; });
    firsts.push(at.first); pages.push(at.text); paid = Math.max(paid, at.luna);
  }
  out[name] = { first: med(firsts), page: med(pages), runs: firsts };
}
console.log(JSON.stringify(out));
if (rig.errors.length) console.log('errors:', rig.errors.slice(0, 4));
await rig.close();
