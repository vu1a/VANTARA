// «في محادثتكما الخاصة، ولا يراها غيركما»: الوعد يُحفظ على خادم أقدم لا يعرف «بينكما» ويعرض اللقطة للكل إلا من أُخفيت عنه (مراجعة 2 يناير 2027)
import { expect, it } from 'vitest';
import { parseHTML } from 'linkedom';
import { createReaderFrame } from './frame.js';

const { document } = parseHTML('<html><body><div id="sheet"></div></body></html>');
globalThis.document = document;
const el = (tag, cls, text) => { const n = document.createElement(tag); if (cls) n.className = cls; if (text != null) n.textContent = text; return n; };

function send(to) {
  const sheet = document.getElementById('sheet'), sent = [];
  sheet.innerHTML = '';
  const state = { frame: new Map([[0, { url: '/p0' }]]), slots: [{}], row: { sourceId: 's', manga: { url: '/m', title: 'ع' }, chapter: { url: '/c' } } };
  const friends = [['b', 'نواف'], ['c', 'سعد'], ['d', 'فهد']].map(([userId, displayName]) => ({ userId, displayName }));
  const frame = createReaderFrame({ el, closeSheet() {}, toast() {}, setChrome() {}, toggleFramePage() {}, openSheet: (paint) => paint(sheet), deps: { friends: () => friends, sendFrame: (x) => sent.push(x) }, readerTogetherSection: () => ({ state }), root: el('div'), q: (id) => (id === 'rdSheetBody' ? sheet : el('div')) });
  frame.openFrameSend();
  [...sheet.querySelectorAll('button')].find((b) => b.textContent.includes(to)).click();
  const words = sheet.textContent;
  sheet.querySelector('.rd-send-go').click();
  return { ...sent[0], words };
}

it('لشخص: تُخفى عن كل من عداه، ولا مفاتيح إخفاء تُعرض', () => {
  const x = send('نواف');
  expect([x.toId, x.hiddenFrom]).toEqual(['b', ['c', 'd']]);
  expect(x.words).toContain('ولا يراها غيركما');
  expect(x.words).not.toContain('إخفاء عن');
});
it('للجميع: لا تُخفى عن أحد حتى يختار', () => {
  const x = send('الجميع');
  expect([x.toId, x.hiddenFrom]).toEqual([null, []]);
  expect(x.words).toContain('إخفاء عن سعد');
});
