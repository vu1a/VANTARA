import { describe, expect, it } from 'vitest';
import worker from './index.ts';
import { mintToken } from './session.ts';
import { sqliteEnv } from './test-d1.ts';

// بانر المجموعة ومن يعدّلها (المالك، 2 يناير 2027). الخادم هو الحكم لا الواجهة.
const SECRET = 'group-look-secret-that-is-at-least-32-chars';
const OWNER = '9e4b51d9-4ca0-4da2-9b1f-2205e67134ed', B = 'bedcf897-a6f0-4730-b757-402b14891ca5', C = '07588797-a471-44d1-99ce-7fb4f188c196';
const testEnv = () => sqliteEnv({ VANTARA_SESSION_SECRET: SECRET, VANTARA_IDENTITY_SECRET: 'identity-secret-for-tests-only-32-chars', VANTARA_DEVICE_PEPPER: 'device-pepper-for-tests-only-32-chars-x', VANTARA_OWNERS: OWNER });
type Env = ReturnType<typeof testEnv>['env'];
let seq = 0;
async function call(env: Env, as: string, path: string, init: RequestInit = {}) {
  return worker.fetch(new Request(`https://sync.test${path}`, { ...init, headers: { authorization: `Bearer ${await mintToken(as, SECRET)}`, 'content-type': 'application/json' } }), env, { waitUntil: () => {} } as never);
}
async function op(env: Env, as: string, kind: string, payload: Record<string, unknown>) {
  const opId = `op-look-${++seq}`;
  expect((await call(env, as, '/v1/ops', { method: 'POST', body: JSON.stringify({ ops: [{ opId, kind, payload, at: Date.now() }] }) })).status).toBe(200);
  return opId;
}
const H = 'a'.repeat(64), H2 = 'b'.repeat(64);

describe('مجموعة المحادثات', () => {
  const setup = async () => {
    const made = testEnv();
    const id = `grp:${await op(made.env, B, 'conv.create', { name: 'الجمعة', memberIds: [C] })}`;
    return { ...made, id, row: () => made.db.prepare('SELECT name, banner_key, edit_by FROM conversations WHERE id = ?').get(id) };
  };
  it('أي عضو يغيّر الاسم والبانر ويعيده، ومن ليس فيها لا', async () => {
    const { env, id, row } = await setup();
    await op(env, C, 'conv.update', { convId: id, name: 'السبت', bannerKey: H });
    expect(row()).toEqual({ name: 'السبت', banner_key: H, edit_by: 'all' });
    await op(env, OWNER, 'conv.update', { convId: id, name: 'غريب', bannerKey: H2 });
    expect(row()).toMatchObject({ name: 'السبت', banner_key: H });
    await op(env, C, 'conv.update', { convId: id, name: 'الأحد' });
    expect(row()).toMatchObject({ banner_key: H }); // الاسم وحده لا يمس البانر
    await op(env, C, 'conv.update', { convId: id, bannerKey: null });
    expect(row()).toMatchObject({ name: 'الأحد', banner_key: null });
  });
  it('المالك يقصرها عليه، والعضو لا يبدّل الضبط ولا يلتف عليه', async () => {
    const { env, id, row } = await setup();
    await op(env, C, 'conv.update', { convId: id, editBy: 'owner' });
    expect(row()).toMatchObject({ edit_by: 'all' });
    await op(env, B, 'conv.update', { convId: id, editBy: 'owner' });
    await op(env, C, 'conv.update', { convId: id, name: 'لا', bannerKey: H, editBy: 'all' });
    expect(row()).toEqual({ name: 'الجمعة', banner_key: null, edit_by: 'owner' });
    await op(env, B, 'conv.update', { convId: id, name: 'نعم' });
    expect(row()).toMatchObject({ name: 'نعم' });
  });
});

describe('مجموعة الخادم', () => {
  const setup = async (profile = true) => {
    const made = testEnv();
    await call(made.env, OWNER, '/v1/sync?since=0'); // شارة المالك تُكتب أول ما يتصل
    made.db.exec('DELETE FROM server_profile');
    if (profile) made.db.exec("INSERT INTO server_profile (id, name, avatar_key, updated_at) VALUES (1, 'خادمي', NULL, 1)");
    await op(made.env, OWNER, 'majlis.meta', { name: 'العيال' });
    return { ...made, row: () => made.db.prepare("SELECT name, banner_key, edit_by FROM majlis_meta WHERE id = 'main'").get() };
  };
  it('أي عضو يعدّلها ويبقى اسم الخادم كما هو، والمالك يقفلها', async () => {
    const { env, db, row } = await setup();
    await op(env, C, 'majlis.meta', { name: 'الربع', bannerKey: H });
    expect(row()).toEqual({ name: 'الربع', banner_key: H, edit_by: 'all' });
    expect(db.prepare('SELECT name FROM server_profile WHERE id = 1').get()).toEqual({ name: 'خادمي' });
    await op(env, C, 'majlis.meta', { editBy: 'owner' });
    expect(row()).toMatchObject({ edit_by: 'all' });
    await op(env, OWNER, 'majlis.meta', { editBy: 'owner' });
    await op(env, C, 'majlis.meta', { name: 'لا', bannerKey: null });
    expect(row()).toEqual({ name: 'الربع', banner_key: H, edit_by: 'owner' });
  });
  it('خادم قديم يأخذ اسمه من المجموعة: يبقى التعديل للمالك', async () => {
    const { env, row } = await setup(false);
    await op(env, C, 'majlis.meta', { name: 'خادم العضو' });
    expect(row()).toMatchObject({ name: 'العيال' });
  });
});
