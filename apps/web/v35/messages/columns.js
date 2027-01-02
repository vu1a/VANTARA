/** أعمدة الأصدقاء على الكمبيوتر تتوسع بالسحب، ومقاسها يبقى على هذا الجهاز (المالك، 2 يناير 2027). ضغطتان تعيدان الأصل. */
import { el } from '../social-kit.js';

const KEY = 'vantara.friends.columns.v1';
export const LIMITS = Object.freeze({ side: [260, 620], info: [260, 560], chat: 380 });
export const clampColumn = (which, px, room) => Math.round(Math.max(LIMITS[which][0], Math.min(LIMITS[which][1], room, px)));
const read = () => { try { const v = JSON.parse(localStorage.getItem(KEY) ?? '{}'); return v && typeof v === 'object' ? v : {}; } catch { return {}; } };

export function createColumns({ page, side, info }) {
  const size = read();
  const save = () => { try { localStorage.setItem(KEY, JSON.stringify(size)); } catch { /* يبقى للجلسة */ } };
  const show = (which) => { if (size[which]) page.style.setProperty(`--ms-${which}-set`, `${size[which]}px`); else page.style.removeProperty(`--ms-${which}-set`); };
  function grip(which, host, label) {
    const g = el('div', `ms-grip ms-grip--${which}`);
    g.tabIndex = 0;
    g.setAttribute('role', 'separator');
    g.setAttribute('aria-orientation', 'vertical');
    g.setAttribute('aria-label', label);
    const other = () => { const n = which === 'side' ? info : side; return n.hidden ? 0 : n.offsetWidth; };
    // القائمة يمين والمعلومات يسار: السحب نحو المحادثة يوسّع كليهما
    const set = (px) => { size[which] = clampColumn(which, px, page.clientWidth - other() - LIMITS.chat); show(which); };
    g.onpointerdown = (e) => {
      if (e.button) return;
      e.preventDefault();
      g.setPointerCapture(e.pointerId);
      const from = e.clientX, was = host.offsetWidth, way = which === 'side' ? -1 : 1;
      let next = null;
      g.classList.add('is-held');
      g.onpointermove = (m) => { const first = next === null; next = was + (m.clientX - from) * way; if (first) requestAnimationFrame(() => { set(next); next = null; }); };
      g.onpointerup = g.onpointercancel = () => { g.onpointermove = null; g.classList.remove('is-held'); save(); };
    };
    g.ondblclick = () => { delete size[which]; show(which); save(); };
    g.onkeydown = (e) => { const step = { ArrowLeft: which === 'side' ? 24 : -24, ArrowRight: which === 'side' ? -24 : 24 }[e.key]; if (!step) return; e.preventDefault(); set(host.offsetWidth + step); save(); };
    show(which);
    return g;
  }
  return [grip('side', side, 'عرض قائمة المحادثات'), grip('info', info, 'عرض معلومات المحادثة')];
}
