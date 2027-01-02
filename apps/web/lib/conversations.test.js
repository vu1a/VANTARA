import { resolveObjectURL } from 'node:buffer';
import { afterEach, describe, expect, it } from 'vitest';
import { device, offline, realServer } from '../test-support/real-sync.js';
import { buildFramePayload } from './frame.js';

const open = [];
afterEach(() => { for (const p of open.splice(0)) { p.chat.stop(); p.kill(); } });

/** هاتف كامل: يدخل، ويسحب، وتعمل محادثاته. */
async function phone(server, id, name, userId, dev = null) {
  const d = dev ?? await device(server, id, [userId]);
  const app = await d.launch();
  if (app.sync.user?.userId !== userId) await app.sync.signIn(userId);
  const { chat, store } = await app.messages();
  const p = { dev: d, sync: app.sync, chat, store, me: userId, kill: app.kill };
  open.push(p);
  return p;
}
/** دورة كاملة كما تقع في التطبيق: سحب، فتح، إرسال، حتى لا يبقى ما يُعمل. */
async function round(...phones) {
  for (let i = 0; i < 4; i += 1) for (const p of phones) { await p.sync.pull(); await p.chat.settled(); await p.sync.push({ force: true }); await p.chat.settled(); }
}
const texts = async (p, conv) => { p.store.messages(conv); await p.chat.settled(); return p.store.messages(conv).filter((m) => m.type !== 'system').map((m) => m.body || m.type); };
async function pair() {
  const server = await realServer();
  const [a, b] = [await server.account('alpha'), await server.account('bravo')];
  const A = await phone(server, 'device-alpha-0001', 'alpha', a), B = await phone(server, 'device-bravo-0001', 'bravo', b);
  await round(A, B);
  return { server, A, B, a, b, conv: A.store.direct(b) };
}

describe('الخاص المشفّر بين هاتفين على الخادم الحقيقي', () => {
  it('كل صديق له سطر قبل أول كلمة، والرسالة تصل مقروءة للطرفين ولا يراها الخادم', async () => {
    const { server, A, B, a, conv } = await pair();
    expect(A.chat.status).toBe('ready');
    expect(A.store.conversations()[0].kind).toBe('server');
    expect(A.store.conversations().filter((c) => c.with === B.me)).toMatchObject([{ kind: 'direct', last: null, unread: 0 }]);
    A.store.send(conv, { type: 'text', body: 'شفت الحلقة؟' });
    expect(A.store.messages(conv)).toMatchObject([{ body: 'شفت الحلقة؟', pending: true }]); // تحت إصبعه فورًا
    await round(A, B);
    expect(await texts(B, conv)).toEqual(['شفت الحلقة؟']);
    expect(A.store.messages(conv)).toMatchObject([{ body: 'شفت الحلقة؟', pending: false }]);
    expect(B.store.conversations().find((c) => c.with === a)).toMatchObject({ unread: 1, last: { body: 'شفت الحلقة؟' } });
    B.store.markRead(conv, Date.now());
    await round(B, A);
    expect(A.store.readers(conv, A.store.messages(conv)[0])).toEqual([{ id: B.me, seen: true, seenAt: expect.any(Number) }]); // «متى شافوها بالوقت» (المالك، 2 يناير 2027)
    const stored = JSON.stringify(server.all('SELECT * FROM conversation_messages')) + JSON.stringify(server.all('SELECT * FROM notifications'));
    expect(stored).not.toContain('الحلقة');
  });

  it('محادثة تبدأ من الجهتين معًا بلا اتصال: كل رسالة تصل مرة واحدة', async () => {
    const { server, A, B, conv } = await pair();
    server.fault = offline;
    A.store.send(conv, { type: 'text', body: 'من ألف' }); B.store.send(conv, { type: 'text', body: 'من باء' });
    await A.chat.settled(); await B.chat.settled();
    server.fault = null;
    await round(A, B); await round(A, B);
    expect((await texts(A, conv)).sort()).toEqual(['من ألف', 'من باء']);
    expect((await texts(B, conv)).sort()).toEqual(['من ألف', 'من باء']);
    expect(server.one('SELECT COUNT(*) n FROM conversation_messages').n).toBe(2);
  });

  it('رسالة كُتبت وأُغلق التطبيق قبل إرسالها لا تضيع', async () => {
    const { server, A, B, a, conv } = await pair();
    server.fault = offline;
    A.store.send(conv, { type: 'text', body: 'قبل الإغلاق' });
    await A.chat.settled(); await A.sync.push({ force: true }).catch(() => {});
    A.chat.stop(); A.kill(); server.fault = null;
    const again = await phone(server, 'device-alpha-0001', 'alpha', a, A.dev);
    await round(again, B);
    expect(await texts(B, conv)).toEqual(['قبل الإغلاق']);
    expect(await texts(again, conv)).toEqual(['قبل الإغلاق']);
  });

  it('صديق لم يحدّث فانتارا: الرسالة تنتظره على جهازك، وتصله حين يحدّث', async () => {
    const server = await realServer();
    const [a, b] = [await server.account('alpha'), await server.account('bravo')];
    const A = await phone(server, 'device-alpha-0001', 'alpha', a);
    await round(A);
    const conv = A.store.direct(b);
    A.store.send(conv, { type: 'text', body: 'أول ما تحدّث' });
    await round(A);
    expect(A.store.messages(conv)).toMatchObject([{ pending: true, waiting: 'peer', failed: null }]);
    expect(server.one('SELECT COUNT(*) n FROM conversation_messages').n).toBe(0);
    const B = await phone(server, 'device-bravo-0001', 'bravo', b);
    await round(B, A, B);
    expect(await texts(B, conv)).toEqual(['أول ما تحدّث']);
  });

  it('تفاعل وحذف ورد: يراها الطرف الآخر', async () => {
    const { A, B, conv } = await pair();
    A.store.send(conv, { type: 'text', body: 'الأولى' });
    await round(A, B);
    const first = B.store.messages(conv)[0];
    await B.store.react(conv, first, '❤️');
    B.store.send(conv, { type: 'text', body: 'رد', replyTo: first.id });
    await round(B, A); await texts(A, conv);
    expect(A.store.messages(conv)).toMatchObject([{ reactions: [{ userId: B.me, emoji: '❤️' }] }, { body: 'رد', replyTo: first.id }]);
    A.store.remove(conv, A.store.messages(conv)[0], 'everyone');
    await round(A, B);
    expect(B.store.messages(conv)[0]).toMatchObject({ deleted: 1, body: '' });
  });

  it('صورة في الخاص: الخادم يحفظ بايتات لا يعرفها، والطرف الآخر يفتحها نفسها', async () => {
    const { server, A, B, conv } = await pair();
    const bytes = new TextEncoder().encode('صورة حقيقية');
    A.store.send(conv, { type: 'image', body: '', file: bytes, preview: 'blob:here', media: { width: 8, height: 8, type: 'image/png' } });
    expect(A.store.mediaUrl(A.store.messages(conv)[0].media)).toBe('blob:here');
    await round(A, B); await texts(B, conv);
    const m = B.store.messages(conv)[0];
    expect(m).toMatchObject({ type: 'image', media: { width: 8 } });
    B.store.mediaUrl(m.media);
    for (let i = 0; i < 40 && !B.store.mediaUrl(m.media); i += 1) await new Promise((r) => { setTimeout(r, 10); });
    expect(await resolveObjectURL(B.store.mediaUrl(m.media)).text()).toBe('صورة حقيقية');
    expect(server.one('SELECT data FROM conversation_media').data).not.toContain(Buffer.from(bytes).toString('base64'));
  });
});

describe('الرقم السري وجهاز جديد', () => {
  it('جهاز جديد مقفل، والرقم السري يعيد رسائله كلها؛ والرقم الخطأ يقول ما بقي', async () => {
    const { server, A, B, a, conv } = await pair();
    A.store.send(conv, { type: 'text', body: 'قديمة' });
    await round(A, B);
    await expect(A.chat.setPin('123456')).rejects.toMatchObject({ code: 'weak' });
    await A.chat.setPin('٧٣٠٢٩٤');
    const fresh = await phone(server, 'device-alpha-0002', 'alpha', a);
    await round(fresh);
    expect(fresh.chat.status).toBe('locked');
    expect(await texts(fresh, conv)).toEqual([]);
    expect(fresh.store.messages(conv)).toMatchObject([{ type: 'system', event: 'locked', count: 1 }]);
    await expect(fresh.chat.unlockWithPin('999111')).rejects.toMatchObject({ code: 'bad_code', left: 9 });
    await fresh.chat.unlockWithPin('730294');
    expect(fresh.chat.status).toBe('ready');
    expect(await texts(fresh, conv)).toEqual(['قديمة']);
    B.store.send(conv, { type: 'text', body: 'جديدة' });
    await round(B, fresh, A);
    expect(await texts(fresh, conv)).toEqual(['قديمة', 'جديدة']);
    expect(await texts(A, conv)).toEqual(['قديمة', 'جديدة']);
  }, 30_000);

  it('بلا رقم: رمز من الجهاز القديم يكفي', async () => {
    const { server, A, B, a, conv } = await pair();
    A.store.send(conv, { type: 'text', body: 'قديمة' });
    await round(A, B);
    const fresh = await phone(server, 'device-alpha-0002', 'alpha', a);
    await round(fresh);
    await expect(fresh.chat.unlockWithPin('730294')).rejects.toMatchObject({ code: 'not_found' });
    await fresh.chat.unlockWithPair((await A.chat.pairCode()).toLowerCase());
    expect(await texts(fresh, conv)).toEqual(['قديمة']);
  }, 30_000);

  it('بداية جديدة: ما بعدها يعمل للطرفين، وصديقه يُقال له إن المفتاح تغيّر', async () => {
    const { server, A, B, a, conv } = await pair();
    A.store.send(conv, { type: 'text', body: 'قديمة' });
    await round(A, B);
    expect(B.chat.changedAt(a)).toBe(null);
    const fresh = await phone(server, 'device-alpha-0002', 'alpha', a);
    await round(fresh);
    await fresh.chat.startOver();
    await round(fresh, B);
    expect(B.chat.changedAt(a)).toBeGreaterThan(0);
    B.store.send(conv, { type: 'text', body: 'أهلًا من جديد' });
    fresh.store.send(conv, { type: 'text', body: 'رجعت' });
    await round(B, fresh, B);
    expect((await texts(fresh, conv)).slice(1).sort()).toEqual(['أهلًا من جديد', 'رجعت']);
    expect((await texts(B, conv)).sort()).toEqual(['أهلًا من جديد', 'رجعت', 'قديمة']);
  }, 30_000);

  it('التذكير بعد خامس رسالة، و«لاحقًا» يؤجله، والرقم ينهيه', async () => {
    const { A, B, conv } = await pair();
    await A.chat.askPin();
    for (let i = 1; i <= 4; i += 1) A.store.send(conv, { type: 'text', body: `${i}` });
    expect(A.chat.pinDue).toBe(false);
    A.store.send(conv, { type: 'text', body: '5' });
    expect(A.chat.pinDue).toBe(true);
    A.chat.pinLater(); expect(A.chat.pinDue).toBe(false);
    await round(A, B);
    expect(await texts(B, conv)).toEqual(['1', '2', '3', '4', '5']);
    await A.chat.setPin('حلقة الليلة'); expect(A.chat.pinned).toBe(true);
  }, 30_000);

  it('جهاز لا يحفظ المفاتيح لا ينشر هوية تضيع', async () => {
    const server = await realServer();
    const a = await server.account('alpha');
    const dev = await device(server, 'device-alpha-0001', [a]); dev.noIdb = true;
    const A = await phone(server, 'device-alpha-0001', 'alpha', a, dev);
    await round(A);
    expect(A.chat.status).toBe('unavailable');
    expect(server.one('SELECT COUNT(*) n FROM message_identities').n).toBe(0);
  });
});

it('تبديل الحساب يهدم الواجهة ومحركها معها: المحرك الواقف لا يرسل شيئًا', async () => {
  const { server, A, B, conv } = await pair();
  A.store.stop();
  A.store.send(conv, { type: 'text', body: 'من محرك واقف' });
  for (let i = 0; i < 4; i += 1) { await new Promise((r) => { setTimeout(r, 60); }); await A.sync.pull(); await A.sync.push({ force: true }); }
  await round(B);
  expect(server.one('SELECT COUNT(*) n FROM conversation_messages').n).toBe(0);
});

describe('المجموعات', () => {
  it('عضو يدخل لاحقًا يقرأ ما بعد دخوله وحده، ومن خرج لا يقرأ ما بعد خروجه', async () => {
    const server = await realServer();
    const ids = [await server.account('alpha'), await server.account('bravo'), await server.account('charlie')];
    const [A, B, C] = [await phone(server, 'device-alpha-0001', 'alpha', ids[0]), await phone(server, 'device-bravo-0001', 'bravo', ids[1]), await phone(server, 'device-charlie-01', 'charlie', ids[2])];
    await round(A, B, C);
    const conv = A.store.createGroup({ name: 'الثلاثاء', memberIds: [ids[1]] });
    A.store.send(conv, { type: 'text', body: 'قبل شارلي' });
    await round(A, B, C);
    expect(C.store.joinable().map((g) => g.name)).toEqual(['الثلاثاء']);
    C.store.join(conv);
    await round(C, A, B);
    B.store.send(conv, { type: 'text', body: 'بعد شارلي' });
    await round(B, A, C);
    expect(await texts(C, conv)).toEqual(['بعد شارلي']);
    expect(await texts(A, conv)).toEqual(['قبل شارلي', 'بعد شارلي']);
    B.store.leave(conv);
    await round(B, A);
    A.store.send(conv, { type: 'text', body: 'بعد برافو' });
    await round(A, C, B);
    expect(await texts(C, conv)).toEqual(['بعد شارلي', 'بعد برافو']);
    expect(B.store.conversations().some((c) => c.id === conv)).toBe(false);
  }, 30_000);
});

describe('بلاغ المالك، 2 يناير 2027: الحساب الأساسي سليم والثاني لا', () => {
  /** حساب استعمل التطبيق قبل الخاص، ثم حُذف له صف من الخادم: نسخته على الجهاز أكبر من نسخة الخادم. */
  async function older(server) {
    const b = await server.account('bravo'), dev = await device(server, 'device-bravo-0001', [b]);
    const before = await dev.launch();
    await before.sync.signIn(b);
    before.sync.enqueue('library.add', { seriesRef: 'anime:1', seriesTitle: 'باق' });
    before.sync.enqueue('library.add', { seriesRef: 'anime:2', seriesTitle: 'حُذف من الخادم' });
    await before.sync.push({ force: true }); await before.sync.pull(); await before.idle(); before.kill();
    server.db.prepare("DELETE FROM library WHERE series_ref = 'anime:2'").run();
    for (const key of [...dev.map.keys()]) if (key.includes('sync.tables')) dev.map.delete(key); // الإصدار قبل الخاص لم يكن يعرف جداوله
    return { b, dev };
  }
  it('حساب نسخته أكبر من نسخة الخادم: محادثاته الخاصة تعمل، ومفتاحه يصل أصدقاءه، ومكتبته لا تنقص', async () => {
    const server = await realServer(), a = await server.account('alpha');
    const { b, dev } = await older(server);
    const A = await phone(server, 'device-alpha-0001', 'alpha', a), B = await phone(server, 'device-bravo-0001', 'bravo', b, dev);
    await round(B, A); await B.sync.resync?.(); await round(B, A);
    expect(B.chat.status).toBe('ready');
    expect(A.chat.hears(b)).toBe(true);
    expect(B.store.conversations().some((c) => c.with === a)).toBe(true);
    const conv = A.store.direct(b);
    A.store.send(conv, { type: 'text', body: 'هلا' });
    await round(A, B);
    expect(await texts(B, conv)).toEqual(['هلا']);
    expect(B.sync.rows('library', (r) => r.user_id === b)).toHaveLength(2);
  });
});

describe('ما يُرسل لشخص يبقى بينكما', () => {
  const rec = (store, to, over = {}) => store.recommend({ userIds: [to] }, { work: { ref: 'anime:16498', title: 'العمالقة', cover: 'c', at: { label: 'الحلقة 5 · 14:20–14:20', number: 5, start: 860_417, end: 860_417 } }, body: 'شف', ...over });
  it('صديق لم يفتح فانتارا بعد الخاص: يصله الآن، وتراه أنت وهو في محادثتكما لا في المجلس', async () => {
    const server = await realServer(), [a, b] = [await server.account('alpha'), await server.account('bravo')];
    const A = await phone(server, 'device-alpha-0001', 'alpha', a);
    await round(A);
    await rec(A.store, b);
    await round(A);
    const conv = A.store.direct(b);
    expect(A.store.messages('server').filter((m) => m.type === 'work')).toEqual([]);
    expect(A.store.messages(conv)).toMatchObject([{ type: 'work', from: a, body: 'شف', work: { title: 'العمالقة' } }]);
    expect(A.store.conversations().find((c) => c.with === b).last).toMatchObject({ type: 'work' });
    const B = await phone(server, 'device-bravo-0001', 'bravo', b);
    await round(B, A);
    expect(B.store.messages('server').filter((m) => m.type === 'work')).toEqual([]);
    expect(B.store.messages(conv)).toMatchObject([{ type: 'work', from: a }]);
    expect(B.store.conversations().find((c) => c.with === a)).toMatchObject({ unread: 1 });
    expect(B.store.conversations()[0]).toMatchObject({ kind: 'server', unread: 0, last: null });
    expect(B.store.homeOf(B.store.messages(conv)[0].id)).toBe(conv);
  });
  it('الفريم يصل بصورته نفسها ووقته الدقيق، مشفرًا، ولا يمر بالمجلس', async () => {
    const { server, A, B, b, conv } = await pair();
    const bytes = new TextEncoder().encode('إطار رآه المرسل');
    await rec(A.store, b, { still: { bytes, type: 'image/webp', width: 1280, height: 720 } });
    await round(A, B); await texts(B, conv);
    expect(server.one('SELECT COUNT(*) n FROM recommendations').n).toBe(0);
    const m = B.store.messages(conv)[0];
    expect(m).toMatchObject({ type: 'work', media: { width: 1280, height: 720 }, work: { at: { start: 860_417 } } });
    for (let i = 0; i < 40 && !B.store.mediaUrl(m.media); i += 1) await new Promise((r) => { setTimeout(r, 10); });
    expect(await resolveObjectURL(B.store.mediaUrl(m.media)).text()).toBe('إطار رآه المرسل');
    expect(server.one('SELECT data FROM conversation_media').data).not.toContain(Buffer.from(bytes).toString('base64'));
  });
});

/** ما تفعله الواجهة حين تفتح غرفة: صف الدعوة في الخادم (lib/together)، ومن ورقة الغرفة في المحادثات رسالة في المحادثة أيضًا. */
describe('دعوة «معًا» في مكان من دُعي (المالك، 2 يناير 2027: «أرسل دعوة في الخاص لشخص تروح للجروب»)', () => {
  const media = { kind: 'anime', title: 'العمالقة', seriesRef: 'anime:16498', cover: 'c' };
  const invite = (p, code, invitees) => p.sync.enqueue('together.invite', { code, invitees, mode: 'sync', media });
  const roomsIn = (p, conv) => p.store.messages(conv).filter((m) => m.type === 'together');
  it('من المشغّل أو صفحة العمل لشخص: في محادثتكما عند الاثنين، ولا أثر لها في المجموعة ولا في سطرها', async () => {
    const { A, B, a, b, conv } = await pair();
    invite(A, 'AB2CD3', [b]);
    await round(A, B);
    for (const [p, other] of [[A, b], [B, a]]) {
      expect(roomsIn(p, 'server')).toEqual([]);
      expect(roomsIn(p, conv)).toMatchObject([{ from: a, conv, work: { title: 'العمالقة' }, invite: { code: 'AB2CD3' } }]);
      expect(p.store.conversations()[0]).toMatchObject({ kind: 'server', unread: 0, last: null });
      expect(p.store.conversations().find((c) => c.with === other).last).toMatchObject({ type: 'together' });
      expect(p.store.rooms().map((m) => m.conv)).toEqual([conv]);
      expect(p.store.homeOf(roomsIn(p, conv)[0].id)).toBe(conv);
    }
  });
  it('من المحادثة نفسها: مرة واحدة، وعدد غير المقروء يُصفَّر حين يفتحها', async () => {
    const { A, B, a, b, conv } = await pair();
    A.store.postRoom([conv], { code: 'AB2CD4', media, mode: 'sync' }); invite(A, 'AB2CD4', [b]);
    await round(A, B); await texts(B, conv); await texts(A, conv);
    for (const p of [A, B]) { expect(roomsIn(p, conv)).toHaveLength(1); expect(roomsIn(p, 'server')).toEqual([]); expect(p.store.rooms()).toHaveLength(1); }
    expect(B.store.conversations().find((c) => c.with === a).unread).toBe(1);
    B.store.markRead(conv, Date.now()); await round(B);
    expect(B.store.conversations().find((c) => c.with === a).unread).toBe(0);
  });
  it('للجميع: في المجموعة كما كانت', async () => {
    const { A, B, conv } = await pair();
    invite(A, 'AB2CD5', '*');
    await round(A, B);
    for (const p of [A, B]) { expect(roomsIn(p, 'server')).toHaveLength(1); expect(roomsIn(p, conv)).toEqual([]); }
  });
});

describe('بانر المجموعة ومن يعدّلها', () => {
  const H = 'c'.repeat(64), bar = (p, id) => p.store.conversations().find((c) => c.id === id);
  it('عضو يضع البانر فيظهر تحت إصبعه فورًا وعند الآخر، والمالك يقفل التعديل ويفتحه', async () => {
    const { A, B, b } = await pair();
    const id = A.store.createGroup({ name: 'الجمعة', memberIds: [b] });
    await round(A, B);
    expect(bar(B, id)).toMatchObject({ bannerKey: null, editable: true, owned: false });
    B.store.updateGroup(id, { bannerKey: H });
    expect(bar(B, id).bannerKey).toBe(H);
    await round(B, A);
    expect(bar(A, id)).toMatchObject({ bannerKey: H, owned: true });
    A.store.updateGroup(id, { editBy: 'owner' });
    await round(A, B);
    expect([bar(A, id).editable, bar(B, id).editable]).toEqual([true, false]);
    A.store.updateGroup(id, { bannerKey: null });
    await round(A, B);
    expect(bar(B, id).bannerKey).toBeNull();
  });
});

// مراجعة قبل Stable (2 يناير 2027)
describe('ما يُرسل لشخص: ما لا يجوز أن يقع', () => {
  const work = { ref: 'anime:16498', title: 'العمالقة', cover: 'c', at: { label: 'الحلقة 5', number: 5 } };
  it('مساحة المرسل على الخادم ممتلئة: البطاقة وكلامها يصلان بلا صورة، والصورة وحدها تقول له لماذا وقفت', async () => {
    const { server, A, B, a, b, conv } = await pair();
    server.db.prepare('INSERT INTO conversation_media (id, conv_id, owner_id, size, data, created_at) VALUES (?, ?, ?, ?, ?, ?)').run('full', conv, a, 25 * 1024 * 1024, 'x', Date.now());
    const still = { bytes: new TextEncoder().encode('إطار'), type: 'image/webp', width: 1280, height: 720 };
    await A.store.recommend({ userIds: [b] }, { work, body: 'شف هذا', still });
    A.store.send(conv, { type: 'image', file: still.bytes, media: { type: 'image/webp', width: 1, height: 1 } });
    await round(A, B); await texts(B, conv);
    const got = B.store.messages(conv).filter((m) => m.type !== 'system');
    expect(got).toHaveLength(1);
    expect(got[0]).toMatchObject({ type: 'work', from: a, body: 'شف هذا', work: { title: 'العمالقة' } });
    expect(got[0].media).toBeUndefined();
    expect(A.store.messages(conv).find((m) => m.type === 'image')).toMatchObject({ failed: 'too_large' });
  });
  it('لقطة مانجا لشخص: لا تظهر في مجلس مرسلها ولو قبل أن تصل الخادم، ولا عند ثالث', async () => {
    const { server, A, B, a, b, conv } = await pair(), c = await server.account('charlie'), C = await phone(server, 'device-charlie-01', 'charlie', c);
    await round(C, A);
    A.sync.enqueue('frame.send', buildFramePayload({ toId: b, sourceId: 's', manga: { url: '/m', title: 'الجدار' }, chapter: { url: '/c', name: 'الفصل 3', chapterNumber: 3 }, pages: [{ index: 0, url: '/p' }], message: 'شف', hiddenFrom: [c] }));
    const frames = (p, where) => p.store.messages(where).filter((m) => m.type === 'frame').length;
    expect([frames(A, 'server'), frames(A, conv)]).toEqual([0, 1]);
    await round(A, B, C);
    expect([frames(A, 'server'), frames(A, conv), frames(B, 'server'), frames(B, conv), frames(C, 'server')]).toEqual([0, 1, 0, 1, 0]);
    expect(server.one('SELECT hidden_json h, from_id f FROM frames')).toMatchObject({ h: JSON.stringify([c]), f: a });
  });
});

describe('متى شافها', () => {
  it('وقت القراءة لكل رسالة بوقتها لا بآخر قراءة، ولا يراه الخادم، وتفاعل القارئ لا يمحوه', async () => {
    const { server, A, B, b, conv } = await pair();
    const seen = (i) => A.store.readers(conv, A.store.messages(conv)[i])[0];
    A.store.send(conv, { type: 'text', body: 'ألو' });
    await round(A, B); await texts(B, conv);
    expect(seen(0)).toEqual({ id: b, seen: false, seenAt: null });
    const first = B.store.messages(conv)[0];
    B.store.markRead(conv, first.at);
    await round(B, A); await texts(A, conv);
    const at = seen(0);
    expect(at).toMatchObject({ seen: true }); expect(Math.abs(at.seenAt - Date.now())).toBeLessThan(20_000);
    await new Promise((r) => { setTimeout(r, 30); });
    A.store.send(conv, { type: 'text', body: 'وينك' });
    await round(A, B); await texts(B, conv);
    await B.store.react(conv, first, '❤️');
    B.store.markRead(conv, B.store.messages(conv)[1].at);
    await round(B, A); await texts(A, conv);
    expect(seen(0).seenAt).toBe(at.seenAt);
    expect(seen(1).seenAt).toBeGreaterThan(at.seenAt);
    expect(A.store.messages(conv)[0].reactions).toEqual([{ userId: b, emoji: '❤️' }]);
    expect(A.store.messages(conv)[1].reactions).toEqual([]);
    expect(JSON.stringify(server.all('SELECT * FROM conversation_reactions'))).not.toContain(String(at.seenAt));
  });
});
