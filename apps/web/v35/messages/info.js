/** معلومات المحادثة: بانر الصديق ووجهه يطل منه، وما يتابعه، وما بينكما. عمود على الكمبيوتر وورقة على الجوال. */
import { prepareChatImage } from '../media-encode.js';
import { countLabel } from '../plural.js';
import { formatDuration } from '../voice.js';
import { el } from '../social-kit.js';
import { button } from './bits.js';
import { sectionOf } from './store.js';

/** ما يُعرض من المشترك، بترتيب الصفوف. */
const SHARED = [['image', 'الصور'], ['frame', 'اللقطات'], ['voice', 'الأصوات'], ['work', 'الأعمال']];
const SHARED_FIRST = 6;

export function createInfo({ ctx, store, kit, bits, person, sealed, goTo }) {
  const joined = (at) => new Date(at).toLocaleDateString('ar', { day: 'numeric', month: 'long', numberingSystem: 'latn' });
  /** المشهد أعلى المعلومات: وجهه يطل من بانره، والضغط على أي منهما (أو اسمه) يفتح ملفه. */
  function hero(c, close) {
    const direct = c.kind === 'direct';
    const box = direct ? button('ms-hero', '', `ملف ${bits.convName(c)}`, () => { close?.(); ctx.openProfile(c.with); }) : el('div', 'ms-hero');
    let art = null;
    if (direct) art = bits.banner(c.with);
    else {
      // البانر الذي اختاروه، وإلا فآخر عمل شاركه أعضاؤها هو مشهدها
      const last = c.bannerKey ? null : [...store.messages(c.id)].reverse().find((m) => m.work?.ref && !m.deleted);
      art = el('span', 'ms-banner');
      if (c.bannerKey) art.append(Object.assign(new Image(), { alt: '', src: bits.mediaUrl(c.bannerKey) })); else if (last) art.append(bits.scene(last.work)); else art.classList.add('is-plain');
    }
    const copy = el('span', 'ms-hero-copy');
    const name = el('h2', null, bits.convName(c));
    name.dir = 'auto';
    const now = direct ? bits.liveWork(c.with) : null;
    copy.append(name, el('p', 'ms-info-line', direct ? (now ? 'متصل الآن' : bits.stateLine(c.with)) : c.about || `${c.kind === 'server' ? 'مجموعة الخادم' : 'مجموعة'} · ${countLabel(c.memberIds.length, 'member')}`));
    box.append(art, bits.convFace(c, 96), copy);
    return box;
  }
  function info(c, close) {
    const box = el('div', 'ms-info-body');
    box.append(hero(c, close));
    if (c.kind === 'direct') {
      const bio = ctx.sync.rows('profiles', (p) => p.user_id === c.with)[0]?.bio;
      if (bio) { const p = el('p', 'ms-bio', bio); p.dir = 'auto'; box.append(p); }
      const now = bits.liveWork(c.with);
      if (now) box.append(section(`${bits.stateOf(c.with).verb} الآن`, bits.workCard(now)));
    }
    const works = [], shared = { image: [], frame: [], voice: [], work: [] };
    for (const m of [...store.messages(c.id)].reverse()) {
      if (m.deleted) continue;
      if (m.work?.ref && !works.some((w) => w.ref === m.work.ref)) { works.push(m.work); shared.work.push(m); }
      if (m.type !== 'work') shared[m.type]?.push(m);
    }
    for (const [type, title] of SHARED) if (shared[type].length) box.append(sharedSection(c, type, type === 'work' && c.kind === 'direct' ? 'أعمال بينكما' : title, shared[type], close));
    if (c.kind === 'direct') {
      const seen = ctx.sync.rows('work_views', (v) => v.user_id === c.with && !v.removed).sort((a, b) => (b.viewed_at ?? 0) - (a.viewed_at ?? 0)).filter((v) => !works.some((w) => w.ref === v.series_ref)).slice(0, 3);
      if (seen.length) box.append(section('آخر مشاهداته', shelf(seen.map((v) => ({ ref: v.series_ref, title: v.series_title, cover: v.cover_url })))));
    }
    if (c.kind !== 'direct') {
      const people = el('div', 'ms-people');
      for (const m of store.members(c.id)) {
        const line = [m.role === 'owner' ? 'المالك' : '', m.joinedAt && store.can.joinDates ? `انضم ${joined(m.joinedAt)}` : m.userId === kit.me() ? 'أنت' : ''].filter(Boolean).join(' · ');
        const row = person(m.userId, line);
        row.onclick = () => { close?.(); ctx.openProfile(m.userId); };
        people.append(row);
      }
      box.append(section('الأعضاء', people));
    }
    const acts = el('div', 'ms-info-acts');
    const act = (icon, label, fn, danger = false) => { const b = button(`ms-choice ms-choice--line${danger ? ' is-danger' : ''}`, bits.icon(icon, { size: 21 }), '', fn); b.append(el('span', null, label)); acts.append(b); };
    if (c.editable) act('edit', store.can.look ? 'الاسم والصورة والبانر' : 'الاسم والصورة', () => editGroup(c));
    sealed.actions(c, act);
    if (c.kind === 'group' && store.leave) act('logout', 'اخرج من المجموعة', () => confirmLeave(c), true);
    if (acts.childElementCount) box.append(acts);
    return box;
  }
  /** قسم مما شاركتموه: أوله هنا، و«الكل» ورقة. اللمسة تذهب إلى الرسالة نفسها في المحادثة، والعمل يُفتح. */
  function sharedSection(c, type, title, list, close) {
    const s = section(title, sharedGrid(c, type, list.slice(0, type === 'voice' ? 3 : SHARED_FIRST), close));
    if (list.length > (type === 'voice' ? 3 : SHARED_FIRST)) {
      const all = button('ms-shared-all', '', `كل ${title}`, () => ctx.openSheet((body) => { body.classList.add('ms-sheet'); body.append(el('h3', null, title), sharedGrid(c, type, list.slice(0, 120), () => { ctx.closeSheet(); close?.(); })); }));
      all.textContent = `الكل ${list.length}`;
      s.firstElementChild.append(all);
    }
    return s;
  }
  function sharedGrid(c, type, list, close) {
    if (type === 'work') return shelf(list.map((m) => m.work));
    const grid = el('div', type === 'voice' ? 'ms-voices' : 'ms-shared');
    for (const m of list) {
      const b = button(type === 'voice' ? 'ms-voice-row' : 'ms-shared-one', '', `من ${kit.nameOf(m.from)}`, () => { close?.(); goTo(c.id, m.id); });
      if (type === 'voice') { b.append(bits.face(m.from, 32), el('bdi', 'ms-person-name', kit.nameOf(m.from)), el('span', 'ms-person-line', formatDuration(m.media?.durationMs ?? 0))); grid.append(b); continue; }
      const cell = el('span', 'ms-work-cover');
      if (type === 'image') { const src = store.mediaUrl?.(m.media) ?? bits.mediaUrl(m.media.key); if (src) cell.append(Object.assign(new Image(), { alt: '', loading: 'lazy', src })); }
      else { cell.append(bits.cover(m.work, 'ms-shared-art')); const row = m.raw?.row; void ctx.frames?.thumb?.(row, { fetch: false }).then((t) => { if (t?.src) cell.replaceChildren(Object.assign(new Image(), { alt: '', src: t.src })); }).catch(() => {}); }
      b.append(cell);
      grid.append(b);
    }
    return grid;
  }
  function shelf(works) {
    const grid = el('div', 'ms-shared');
    for (const w of works) { const b = button(`ms-shared-one ms-work--${sectionOf(w.ref)}`, '', w.title, () => ctx.preview(bits.asWork(w))); b.append(bits.cover(w, 'ms-work-cover')); grid.append(b); }
    return grid;
  }
  function section(title, content) {
    const s = el('section', 'ms-info-sec');
    s.append(el('h3', null, title), content);
    return s;
  }
  function openInfo(c) {
    ctx.openSheet((body) => { body.classList.add('ms-sheet', 'ms-sheet--info'); body.append(info(c, ctx.closeSheet)); });
  }

  function confirmLeave(c) {
    ctx.openSheet((body) => {
      body.classList.add('ms-sheet');
      body.append(el('h3', null, `تخرج من ${bits.convName(c)}؟`), el('p', 'ms-send-note', 'إذا رجعت إليها تبدأ محادثتها عندك من جديد، بلا ما سبق.'));
      const row = el('div', 'ms-send-row');
      const stay = button('ms-second', '', '', () => ctx.closeSheet());
      stay.textContent = 'ابقَ';
      const go = button('ms-danger', '', '', () => { ctx.closeSheet(); store.leave(c.id); ctx.toast(`خرجت من ${bits.convName(c)}`); });
      go.textContent = 'اخرج';
      row.append(stay, go);
      body.append(row);
    });
  }

  function bannerPick(c) {
    const file = Object.assign(el('input'), { type: 'file', accept: 'image/*', hidden: true });
    const pic = button('ms-edit-banner', '', 'غيّر البانر', () => file.click());
    if (c.bannerKey) pic.append(Object.assign(new Image(), { alt: '', src: bits.mediaUrl(c.bannerKey) }));
    pic.append(el('span', null, c.bannerKey ? 'غيّر البانر' : 'اختر بانرًا'));
    file.onchange = async () => {
      const f = file.files?.[0];
      if (!f) return;
      ctx.toast('نرفع البانر');
      try { const up = await store.uploadMedia((await prepareChatImage(f)).blob); store.updateGroup(c.id, { bannerKey: up.hash }); ctx.closeSheet(); ctx.toast('تغيّر البانر'); } catch { ctx.toast('لم يُرفع البانر. تحقق من الاتصال وأعد المحاولة'); }
    };
    if (!c.bannerKey) return [pic, file];
    const back = button('ms-choice ms-choice--line', '', '', () => { store.updateGroup(c.id, { bannerKey: null }); ctx.closeSheet(); ctx.toast('رجع البانر إلى آخر عمل'); });
    back.append(el('span', null, 'ارجع إلى صورة آخر عمل'));
    return [pic, file, back];
  }
  /** الاسم والصورة والبانر لكل عضو، أو لمالكها وحده إن قصرها عليه. الخادم هو الحكم. */
  function editGroup(c) {
    ctx.openSheet((body) => {
      body.classList.add('ms-sheet');
      body.append(el('h3', null, store.can.look ? 'الاسم والصورة والبانر' : 'الاسم والصورة'));
      const file = el('input');
      file.type = 'file';
      file.accept = 'image/*';
      file.hidden = true;
      const pic = button('ms-edit-pic', '', 'غيّر الصورة', () => file.click());
      pic.append(bits.convFace(c, 96), el('span', null, 'غيّر الصورة'));
      file.onchange = async () => {
        const f = file.files?.[0];
        if (!f) return;
        ctx.toast('نرفع الصورة');
        try { const up = await store.uploadMedia(await ctx.encodeAvatar(f)); store.updateGroup(c.id, { avatarKey: up.hash }); ctx.closeSheet(); ctx.toast('تغيّرت الصورة'); } catch { ctx.toast('لم تُرفع الصورة. تحقق من الاتصال وأعد المحاولة'); }
      };
      const name = el('input', 'ms-name-field');
      name.maxLength = 40;
      name.value = c.name ?? '';
      name.setAttribute('aria-label', 'اسم المجموعة');
      const save = button('ms-primary ms-primary--wide', '', '', () => { const v = name.value.trim(); if (v) store.updateGroup(c.id, { name: v }); ctx.closeSheet(); });
      save.textContent = 'احفظ';
      body.append(...(store.can.look ? bannerPick(c) : []), pic, file, name);
      if (store.can.look && c.owned) {
        const who = button('ms-choice ms-choice--line', '', '', () => { only = !only; paintWho(); store.updateGroup(c.id, { editBy: only ? 'owner' : 'all' }); });
        let only = c.editBy === 'owner';
        const mark = el('span', 'ms-check');
        mark.innerHTML = bits.icon('check', { size: 17 });
        who.append(el('span', null, 'أنا وحدي من يعدّلها'), mark);
        const paintWho = () => { who.classList.toggle('is-on', only); who.setAttribute('aria-pressed', String(only)); };
        paintWho();
        body.append(who);
      }
      body.append(save);
    });
  }

  return { info, openInfo };
}
