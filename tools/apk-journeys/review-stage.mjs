// داخل WebView الحقيقي: ما أصلحته مراجعة 2 يناير 2027 في الترجمة واللقطات.

/** العربي في فقاعة يملؤها الأصل: حجمه بكتلة الأصل وبلاها، بمسطرة خطوط الجهاز نفسها. كان ينزل من 29 إلى 24. */
export async function bubbleSizes() {
  const { letterBubble } = await import('/lib/lettering.js');
  const rows = (w, h, step = 4) => { const n = Math.floor(h / step); return { cx: 400, cy: 400, top: 400 - h / 2, step, half: Array.from({ length: n }, (_, i) => Math.round((w / 2) * Math.sqrt(1 - Math.abs(((i + 0.5) / n) * 2 - 1) ** 2))) }; };
  return [[260, 180, [182, 83], 'لم أتوقع أن أراك هنا اليوم.'], [320, 240, [224, 126], 'أقسم لك، لو كانت لياقتك أفضل قليلًا لما احتجنا إلى أن نتوقف كل عشر دقائق.'], [420, 120, [294, 55], 'في تلك الليلة لم ينم أحد في المدينة.']].map(([w, h, block, text]) => {
    const size = (b) => letterBubble({ kind: 'bubble', style: { role: 'speech', size: 24, fill: '#111111', stroke: null, glow: null, slant: 0, rotate: 0, weight: 700, paper: '#ffffff', flat: true, align: 'center', rows: rows(w, h), ...(b ? { block: b } : {}) } }, text, { pageWidth: 800, mood: 'calm', kind: 'bubble' })?.size ?? 0;
    return { free: size(null), held: size(block) };
  });
}

/** ورقة «أرسل الفريم إلى» نفسها: يُلمس اسم شخص ثم «أرسل». ما يقوله التطبيق، ومن تُخفى عنه. */
export async function sendFrameTo(name) {
  const { createReaderFrame } = await import('/v35/reader/frame.js');
  const el = (t, c, v) => { const n = document.createElement(t); if (c) n.className = c; if (v != null) n.textContent = v; return n; }, sheet = el('div', 'rd-sheet'), sent = [];
  sheet.style.cssText = 'position:fixed;inset:0;z-index:2147483000;background:#111;overflow:auto;padding:24px';
  document.querySelector('.v35').append(sheet);
  const state = { frame: new Map([[0, { url: '/p0' }]]), slots: [{}], row: { sourceId: 's', manga: { url: '/m', title: 'ع' }, chapter: { url: '/c' } } }, friends = [['b', 'نواف'], ['c', 'سعد'], ['d', 'فهد']].map(([userId, displayName]) => ({ userId, displayName }));
  const touch = (n) => { n.scrollIntoView({ block: 'center' }); const r = n.getBoundingClientRect(), hit = document.elementFromPoint(r.left + r.width / 2, r.top + r.height / 2); if (!hit || !(n === hit || n.contains(hit))) throw new Error(`لا يُلمس: ${n.textContent}`); n.click(); };
  try {
    createReaderFrame({ el, closeSheet() {}, toast() {}, setChrome() {}, toggleFramePage() {}, openSheet: (paint) => paint(sheet), deps: { friends: () => friends, sendFrame: (x) => sent.push(x) }, readerTogetherSection: () => ({ state }), root: el('div'), q: (id) => (id === 'rdSheetBody' ? sheet : el('div')) }).openFrameSend();
    touch([...sheet.querySelectorAll('button')].find((b) => b.textContent.includes(name)));
    const words = sheet.innerText; touch(sheet.querySelector('.rd-send-go'));
    return { to: sent[0]?.toId ?? null, hidden: sent[0]?.hiddenFrom ?? null, promise: /لا يراها غيركما/.test(words) };
  } finally { sheet.remove(); }
}
