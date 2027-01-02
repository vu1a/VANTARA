/**
 * خطأ المصدر بكلام الناس، في القارئ وصفحة المصدر معًا. نص المحرك الإنجليزي وأسماء دوال Java لا يراها أحد: كانت تظهر كما هي على الكمبيوتر
 * (لقطتا المالك، 2 يناير 2027). والنص الكامل يبقى في تشخيص المصدر (lib/source-report.js).
 */
const ARABIC = /[\u0621-\u064a]{2}/;
const HTTP = Object.freeze({
  401: 'الموقع يطلب تسجيل دخول', 403: 'الموقع رفض الطلب', 404: 'الموقع غيّر عناوين صفحاته. حدّث الإضافة أو جرّب مصدرًا آخر', 410: 'الموقع حذف هذه الصفحة. جرّب مصدرًا آخر',
  429: 'الموقع يطلب التمهّل. جرّب بعد قليل',
});

/** نص الخطأ بلا غلافه: اسم قناة Electron، وأسماء الاستثناءات، والروابط، وما بعد أول سطر من مكدس Java. */
export const bareError = (error) => String(error?.message ?? error ?? '').replace(/^(?:Uncaught )?Error invoking remote method '[^']*':\s*/i, '').replace(/^(?:[\w.$]*(?:Error|Exception):\s*)+/, '')
  .replace(/\bException while fetching data \([^)]*\)\s*:\s*/i, '').replace(/https?:\/\/\S+/gi, '[رابط]').split(/\s+at\s+[\w$.]+\(|\n/)[0].trim();

/** @param {string} fallback ما يُقال حين لا يُعرف السبب. */
export function sourceWords(error, fallback = 'تعذّر الوصول إلى المصدر. أعد المحاولة بعد قليل') {
  const text = bareError(error);
  const status = Number(/\bHTTP(?: error)?[ :]*(\d{3})\b/i.exec(text)?.[1]);
  if (status) return HTTP[status] ?? (status >= 500 ? 'الموقع متعطل الآن. جرّب بعد قليل' : `الموقع ردّ بخطأ ${status}`);
  if (/\bStub!|NoClassDefFoundError|NoSuchMethodError|VerifyError|AbstractMethodError|IncompatibleClassChange/i.test(String(error?.message ?? error ?? ''))) return 'هذا المصدر يحتاج شيئًا لا يملكه محرك الكمبيوتر. جرّب مصدرًا آخر، أو افتحه من الجوال';
  if (/timed? ?out|timeout/i.test(text)) return 'المصدر تأخّر في الرد';
  if (/Unable to resolve|UnknownHost|Failed to (?:connect|fetch)|network|Connection (?:reset|refused)|ERR_/i.test(text)) return 'لا اتصال بالإنترنت، أو المصدر لا يستجيب';
  return ARABIC.test(text) ? text.slice(0, 180) : fallback;
}
