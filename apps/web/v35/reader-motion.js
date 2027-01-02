/**
 * هل يلف القارئ الآن؟ من أول لمسة أو حركة تمرير إلى أن تسكن الصفحة. من يعمل في الخلفية يسأل هنا قبل أن يأخذ من المعالج أو من الإطار.
 *
 * إصبع ساكن على الشاشة ليس لفًّا: اللمسة تنبّه لحظة، والتمرير نفسه هو الدليل. و`tell` (الجسر إلى الجهاز) تُجدَّد كل ثانية ما دام اللف، لأن الجهاز
 * ينساها وحده بعد ثانية ونصف: نهاية ضاعت لا توقف الترجمة.
 */
export const STILL_MS = 180;
export const RENEW_MS = 1_000;

export function createMotionSense({ scroll, onChange = () => {}, tell = () => {}, now = () => performance.now(), later = (fn, ms) => setTimeout(fn, ms), cancel = (id) => clearTimeout(id) }) {
  let moving = false;
  let last = -Infinity;
  let told = -Infinity;
  let timer = null;
  // مؤقّت واحد يُؤجَّل لا مؤقّت لكل حدث: التمرير يأتي مع كل إطار
  const settle = () => {
    const rest = last + STILL_MS - now();
    if (rest > 1) { timer = later(settle, rest); return; }
    timer = null;
    moving = false;
    told = -Infinity;
    tell(false);
    onChange(false);
  };
  const stir = () => {
    last = now();
    timer ??= later(settle, STILL_MS);
    if (last - told >= RENEW_MS) { told = last; tell(true); }
    if (!moving) { moving = true; onChange(true); }
  };
  const events = ['touchstart', 'wheel', 'scroll'];
  for (const type of events) scroll?.addEventListener?.(type, stir, { passive: true });
  return {
    get moving() { return moving; },
    stir,
    stop() {
      for (const type of events) scroll?.removeEventListener?.(type, stir);
      if (timer !== null) cancel(timer);
      timer = null;
      if (moving) { moving = false; tell(false); onChange(false); }
    },
  };
}
