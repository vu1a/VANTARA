// مراجعة النسخة 9 قبل Stable (2 يناير 2027): حدّ «فوق 60» أخفى Cardcaptor Sakura وBocchi the Rock! من مكتبة صاحبها، وكتب ذلك على الجهاز.
// القاعدة: BL وGL والمثير أحكام عرض. تُخفي من القوائم والبحث، ولا تمس ما عنده.
import { beforeEach, describe, expect, it, vi } from 'vitest';

const disk = new Map();
globalThis.localStorage = { getItem: (k) => disk.get(k) ?? null, setItem: (k, v) => disk.set(k, String(v)), removeItem: (k) => disk.delete(k) };
const P = 'eu.kanade.tachiyomi.extension', AR = `${P}.ar.teamx#1`, MX = `${P}.all.mangadex#3`, EN = `${P}.en.asurascans#2`;
const list = [['ar.teamx#1', 'ar', 'SAFE'], ['all.mangadex#3', 'ar', 'MIXED'], ['en.asurascans#2', 'en', 'SAFE']].map(([id, lang, warning]) => ({ id: `${P}.${id}`, pkg: `${P}.${id.split('#')[0]}`, label: id, lang, user: true, warning, enabled: true, filler: lang === 'en' }));
const chapters = Array.from({ length: 12 }, (_, i) => ({ url: `/c/${i + 1}`, name: `الفصل ${i + 1}`, number: i + 1, chapterNumber: i + 1, date: 1 }));
globalThis.Capacitor = { isNativePlatform: () => true, Plugins: { ExtensionEngine: { sources: async () => ({ sources: list }), prepare: async () => ({ ok: true }), search: async () => ({ mangas: [], hasNextPage: false }), series: async ({ manga }) => ({ manga: { ...manga, genre: 'Drama, Romance', description: 'x' }, chapters }), chapters: async () => ({ chapters }) } } };
globalThis.fetch = async () => new Response('{}', { status: 429 });
const { mangaContentVerdict, matchMangaRating } = await import('./manga-meta.js');
const { fromAnilist } = await import('./discover-feed.js');
const { noteVerdicts, _resetVerdicts } = await import('./manga-verdict.js');
const { noteSourceTiers } = await import('./source-policy.js');
const works = await import('../v35/works.js');
const { followWorks, groupEvents } = await import('../v35/updates-view.js');
noteSourceTiers(list); works.resetSources();

const media = (name, genres, tag, rank, extra = {}) => ({ id: 900000 + name.length, type: 'MANGA', format: 'MANGA', isAdult: false, title: { english: name, romaji: name }, synonyms: [], genres, tags: [{ name: tag, rank }], averageScore: 80, coverImage: { large: 'https://x/c.jpg', extraLarge: 'https://x/c.jpg' }, ...extra });
beforeEach(() => { _resetVerdicts(); works.keepWorks(null); followWorks(null); });

describe('BL وGL بالدرجة والتصنيف الحقيقيين من AniList', () => {
  it.each([
    ['Cardcaptor Sakura', ['Adventure', 'Comedy', 'Romance'], "Boys' Love", 62, 'clean'], ['Bocchi the Rock!', ['Comedy', 'Music'], 'Yuri', 65, 'clean'], ['Lycoris Recoil', ['Action', 'Comedy'], 'Yuri', 76, 'clean'],
    ['Given', ['Drama', 'Romance'], "Boys' Love", 91, 'ecchi'], ["King's Maker", ['Drama', 'Romance'], "Boys' Love", 79, 'ecchi'], ['Otherside Picnic', ['Horror', 'Sci-Fi'], 'Yuri', 82, 'ecchi'],
  ])('%s', (name, genres, tag, rank, want) => {
    const m = media(name, genres, tag, rank);
    expect([mangaContentVerdict(name, [m]), fromAnilist(m) === null]).toEqual([want, want === 'ecchi']);
    // حكم عرض لا «للكبار»: `adult` يُحجب بمفتاحه للأبد
    expect(matchMangaRating(name, [m])?.adult).toBeUndefined();
  });
  it('الأنمي لا يُحكم عليه بها، والإباحي يبقى «للكبار»', () => {
    expect(fromAnilist({ ...media('Evangelion: 3.0', ['Action'], "Boys' Love", 83), type: 'ANIME', format: 'MOVIE' })).not.toBeNull();
    expect(matchMangaRating('X', [media('X', ['Hentai'], 'Yuri', 90)])).toMatchObject({ adult: true });
  });
  it('اسم لأكثر من عمل أحدها GL: بلا نسخة عربية لا يُعرض ولو قالت صفحة مصدره «Drama, Romance»، والعربي الآمن يبقى', async () => {
    const two = [media('Citrus', ['Drama', 'Romance'], 'Yuri', 99), { ...media('Citrus', ['Comedy'], 'School', 50), id: 76070 }];
    expect(mangaContentVerdict('Citrus', two)).toBe('shared');
    noteVerdicts([['Citrus', 'shared']]);
    const of = (sourceId) => ({ key: 'citrus', keys: ['citrus'], title: 'Citrus', editions: [{ sourceId, manga: { title: 'Citrus', url: '/c' } }] });
    await works.vouch([of(EN)], 'citrus');
    expect([works.surfaceAllows(of(EN), { search: true, query: 'citrus' }), works.surfaceAllows(of(AR), { search: true, query: 'citrus' })]).toEqual([false, true]);
  });
});

describe('ما عند صاحبه يبقى له', () => {
  it('«آخر التحديثات»: عمل حُكم عليه لا يظهر، إلا جديد ما في مكتبته', () => {
    const now = Date.now(), e = (title, n) => ({ id: title, section: 'manga', work: `ext:${title.toLowerCase()}`, title, unit: 1, at: now - n, observedAt: now - n, publishedAt: now - n, sources: [{ s: AR, u: '/x' }] });
    noteVerdicts([['Given', 'ecchi'], ['Solo Leveling', 'clean']]);
    const names = () => groupEvents([e('Given', 1), e('Solo Leveling', 2)]).map((g) => g.title);
    expect(names()).toEqual(['Solo Leveling']);
    followWorks((ref) => ref === 'ext:given');
    expect(names()).toEqual(['Given', 'Solo Leveling']);
  });
  it('عمل لا يملكه إلا مصدر مختلط: لا يُفتح لمن لم يعرفه، ويُفتح بفصوله لمن أضافه أو بدأه', async () => {
    const open = () => works.loadWork({ id: 'ext:lone swordsman', title: { english: 'Lone Swordsman' }, coverImage: { large: 'https://x/c.jpg' }, synonyms: ['Lone Swordsman'], _work: { key: 'lone swordsman', title: 'Lone Swordsman', editions: [{ sourceId: MX, label: 'MangaDex', manga: { url: '/m/1', title: 'Lone Swordsman' } }] } }, { fresh: true });
    expect((await open())._chapters?.length ?? 0).toBe(0);
    works.keepWorks((w) => w.id === 'ext:lone swordsman');
    expect((await open())._chapters).toHaveLength(12);
  });
  it('بطاقة تُمرَّر كما هي (البنر، الأصدقاء): المحجوب بمفتاحه يُعرف منها', async () => {
    const { blockKey } = await import('./adult-filter.js');
    blockKey('dirty one');
    expect([works.isAdult({ id: 'ext:dirty one', _work: { key: 'dirty one', keys: ['dirty one'], editions: [] } }), works.isAdult({ key: 'dirty one', editions: [] }), works.isAdult({ id: 'ext:fine', _work: { key: 'fine', editions: [] } })]).toEqual([true, true, false]);
  });
});

it('مفاتيح سجّلتها نسخة تجريبية خطأً تُنسى مرة، ومفاتيح Stable تبقى', async () => {
  const boot = async (init) => { disk.clear(); for (const [k, v] of Object.entries(init)) disk.set(k, v); vi.resetModules(); return import('./adult-filter.js'); };
  const keys = JSON.stringify(['cardcaptor sakura']);
  expect((await boot({ 'vantara.manga.adult.v1': keys, 'vantara.manga.verdict.v2': '{}' })).isBlockedKey('cardcaptor sakura')).toBe(false);
  expect(disk.has('vantara.manga.verdict.v2')).toBe(false);
  expect((await boot({ 'vantara.manga.adult.v1': keys })).isBlockedKey('cardcaptor sakura')).toBe(true);
});
