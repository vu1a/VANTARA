import { describe, expect, it } from 'vitest';
import { coverCandidates, isEngineCover, pickCover } from './manga-cover.js';

const ENGINE = 'vantara-engine://suwayomi/manga/38/thumbnail';
const ANILIST = 'https://s4.anilist.co/file/anilistcdn/media/manga/cover/large/bx1.jpg';
describe('غلاف المصدر على الكمبيوتر', () => {
  it('يسبق غلاف AniList كما على الجوال: كان يُرمى لأنه ليس رابط ويب', () => {
    const work = { _metaId: 1, coverImage: { extraLarge: ANILIST }, _work: { editions: [{ sourceId: 'a', manga: { thumbnailUrl: ENGINE } }] } };
    expect(pickCover(coverCandidates(work))).toBe(ENGINE);
  });
  it('شكل الغلاف وحده يُقبل من المحرك، لا أي عنوان فيه', () => {
    expect(isEngineCover(ENGINE)).toBe(true);
    for (const bad of ['vantara-engine://suwayomi/api/graphql', 'vantara-engine://other/manga/1/thumbnail', `${ENGINE}?x=1`, 'javascript:1', null]) expect(isEngineCover(bad)).toBe(false);
  });
});
