import { describe, expect, it } from 'vitest';
import { bareError, sourceWords } from './source-words.js';

const LIST = "Error invoking remote method 'vantara:manga-engine': Error: Exception while fetching data (/fetchSourceManga) : HTTP error 404 eu.kanade.tachiyomi.network.HttpException: HTTP error 404 at d2.a(Unknown Source) at d2.d(Unknown Source)";
const PAGES = "Error invoking remote method 'vantara:manga-engine': Error: Exception while fetching data (/fetchChapterPages) : Stub! java.lang.RuntimeException: Stub! at android.os.Handler.post(Unknown Source)";

describe('خطأ المصدر كما يقرؤه صاحبه', () => {
  it('لقطتا المالك من الكمبيوتر: لا كلمة إنجليزية، وفيهما ما يفعله', () => {
    for (const raw of [LIST, PAGES]) expect(sourceWords(new Error(raw))).not.toMatch(/[A-Za-z]/);
    expect(sourceWords(new Error(LIST))).toContain('حدّث الإضافة');
    expect(sourceWords(new Error(PAGES))).toContain('مصدرًا آخر');
  });
  it('كلام المحرك العربي يبقى كما كتبه، بلا غلاف القناة', () => {
    expect(sourceWords(new Error("Error invoking remote method 'vantara:manga-engine': Error: المصدر يطلب تحققًا من المتصفح"))).toBe('المصدر يطلب تحققًا من المتصفح');
  });
  it('المهلة والشبكة والموقع المتعطل والمجهول: لكل منها كلامها', () => {
    expect(sourceWords('SocketTimeoutException: timeout')).toContain('تأخّر');
    expect(sourceWords('Unable to resolve host "x.com"')).toContain('اتصال');
    expect(sourceWords('HTTP error 503')).toContain('متعطل');
    expect(sourceWords('kotlin.KotlinNullPointerException')).toBe('تعذّر الوصول إلى المصدر. أعد المحاولة بعد قليل');
    expect(sourceWords(null, 'خطأ من المصدر')).toBe('خطأ من المصدر');
  });
  it('النص الخام للتشخيص: أول سطر بلا مكدس ولا رابط', () => expect(bareError(new Error(LIST))).toBe('HTTP error 404 eu.kanade.tachiyomi.network.HttpException: HTTP error 404'));
});
