'use strict';

// YTubeLink interface. It talks to the local server's API (/api/...) and polls
// the state every second. Texts come from i18n.js (t()).

const $ = (s) => document.querySelector(s);
const native = window.YTLNative || null;
const ESC = { '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' };
const esc = (s) => String(s == null ? '' : s).replace(/[&<>"']/g, (c) => ESC[c]);
const thumb = (id) => (id ? 'https://i.ytimg.com/vi/' + encodeURIComponent(id) + '/mqdefault.jpg' : '');
const icon = (name) => '<svg class="ic"><use href="#i-' + name + '"/></svg>';
const AUTO = 'autoplay'; // videos started by the TV's autoplay (QueueItem.by)

// ----------------------------------------------------------- animations
// Restarts a CSS animation (class removed, then added again).
function replay(el, cls) {
  if (!el) return;
  el.classList.remove(cls);
  void el.offsetWidth;
  el.classList.add(cls);
}
// Button icon: only changed when needed, with a small effect.
function setIcon(el, name) {
  if (el.dataset.icon === name) return;
  const first = !el.dataset.icon;
  el.dataset.icon = name;
  el.innerHTML = icon(name);
  if (!first) el.firstElementChild.classList.add('swap');
}
// Image: the new one fades in once loaded. Returns true if it changed.
function fadeImg(img, src) {
  if (img.dataset.src === src) return false;
  img.dataset.src = src;
  if (!src) { img.removeAttribute('src'); return true; }
  img.classList.add('loading');
  img.onload = img.onerror = () => img.classList.remove('loading');
  img.src = src;
  return true;
}
// Entrance animations play only once (not every time the tab comes back).
// ("animationcancel": the tab was left during the animation.)
const ONE_SHOT = ['enter', 'swap', 'fresh'];
const endOneShot = (e) => {
  const cl = e.target.classList;
  if (cl) ONE_SHOT.forEach((c) => cl.remove(c));
};
document.addEventListener('animationend', endOneShot);
document.addEventListener('animationcancel', endOneShot);
// Makes rows come in one after the other.
function cascade(rows) {
  rows.forEach((r, i) => { r.style.setProperty('--i', Math.min(i, 8)); r.classList.add('enter'); });
}

// ------------------------------------------- colours of the current video
// Background: the blurred thumbnail. Two layers: the new image only shows up
// (fading in) once loaded, on top of the old one.
let bgSrc = null;
let bgFront = 0;
function setBackdrop(src) {
  if (src === bgSrc) return;
  bgSrc = src;
  const layers = document.querySelectorAll('#bg .bgl');
  if (!src) { layers.forEach((l) => l.classList.remove('on')); return; }
  const im = new Image();
  im.onload = () => {
    if (bgSrc !== src) return; // another video arrived in the meantime
    bgFront ^= 1;
    layers[bgFront].style.backgroundImage = 'url("' + src + '")';
    layers[bgFront].classList.add('on');
    layers[bgFront ^ 1].classList.remove('on');
  };
  im.src = src;
}

// Accent colour: the thumbnail's dominant colour (computed by the app), made
// vivid and light enough to stay readable on the dark background.
function rgbToHsl(r, g, b) {
  const max = Math.max(r, g, b);
  const min = Math.min(r, g, b);
  const l = (max + min) / 2;
  if (max === min) return [0, 0, l];
  const d = max - min;
  const s = l > 0.5 ? d / (2 - max - min) : d / (max + min);
  const h = max === r ? (g - b) / d + (g < b ? 6 : 0) : max === g ? (b - r) / d + 2 : (r - g) / d + 4;
  return [h / 6, s, l];
}
function hslToRgb(h, s, l) {
  const f = (n) => {
    const k = (n + h * 12) % 12;
    const a = s * Math.min(l, 1 - l);
    return l - a * Math.max(-1, Math.min(k - 3, 9 - k, 1));
  };
  return [f(0), f(8), f(4)];
}
// Relative luminance (WCAG) of a colour [r, g, b] in 0…1.
function luminance(rgb) {
  const lin = (c) => (c <= 0.04045 ? c / 12.92 : Math.pow((c + 0.055) / 1.055, 2.4));
  return 0.2126 * lin(rgb[0]) + 0.7152 * lin(rgb[1]) + 0.0722 * lin(rgb[2]);
}
const ACC_MIN_LUM = 0.28;
let accHex = null;
function setAccent(hex) {
  const key = hex || '';
  if (key === accHex) return;
  accHex = key;
  const root = document.documentElement.style;
  if (!/^#[0-9a-f]{6}$/i.test(key)) { // no colour: the usual red
    root.removeProperty('--acc');
    root.removeProperty('--on-acc');
    return;
  }
  const [h, s0, l0] = rgbToHsl(...[1, 3, 5].map((i) => parseInt(key.slice(i, i + 2), 16) / 255));
  const sat = Math.min(0.9, Math.max(0.5, s0));
  // HSL lightness doesn't match what the eye sees: at the same lightness a
  // purple or a blue looks much darker than a yellow. So the colour is
  // lightened until its real luminance reaches ACC_MIN_LUM (like the default
  // red): about 4.5:1 or more on the dark background, readable as text.
  let l = Math.min(0.68, Math.max(0.58, l0));
  let rgb = hslToRgb(h, sat, l);
  while (luminance(rgb) < ACC_MIN_LUM && l < 0.9) {
    l += 0.01;
    rgb = hslToRgb(h, sat, l);
  }
  root.setProperty('--acc', 'rgb(' + rgb.map((c) => Math.round(c * 255)).join(', ') + ')');
  // Text on the accent (buttons): whichever of dark or white reads better.
  const lum = luminance(rgb);
  root.setProperty('--on-acc', (lum + 0.05) / 0.056 > 1.05 / (lum + 0.05) ? '#111216' : '#fff');
}

function fmt(seconds) {
  const s = Math.max(0, Math.floor(seconds || 0));
  const h = Math.floor(s / 3600);
  const m = Math.floor((s % 3600) / 60);
  const x = String(s % 60).padStart(2, '0');
  return h ? h + ':' + String(m).padStart(2, '0') + ':' + x : m + ':' + x;
}

let S = null;          // last state received
let recvAt = 0;        // when it was received (to interpolate the position)
let pollTimer = 0;
let view = 'queue'; // start on the Queue tab, like the home of music apps
let seeking = false;
let volDragging = false;
let dragging = null;
let histOpen = false;
let qSig = '';
let tvSig = '';
let lastResults = [];
let firstState = true;

// ----------------------------------------------------------- party mode
// A guest arrives through the QR code: http://<phone ip>:8766/?k=<key>.
// The key is kept for reloads, then removed from the address.
const GUEST = !native && !/^(127\.0\.0\.1|localhost|\[::1\])$/.test(location.hostname);
let guestKey = '';
let guestName = '';
let guestId = ''; // random, kept by the browser: recognises the guest (admin, votes)
let closed = false;
if (GUEST) {
  document.body.classList.add('guest');
  const k = new URLSearchParams(location.search).get('k');
  try {
    if (k) localStorage.setItem('ytlKey', k);
    guestKey = k || localStorage.getItem('ytlKey') || '';
    guestName = localStorage.getItem('ytlName') || '';
    guestId = localStorage.getItem('ytlId') || '';
  } catch (e) { guestKey = k || ''; }
  if (!guestId) {
    guestId = Array.from(crypto.getRandomValues(new Uint8Array(12)), (b) => b.toString(16).padStart(2, '0')).join('');
    try { localStorage.setItem('ytlId', guestId); } catch (e) { /* private browsing */ }
  }
  if (k) history.replaceState(null, '', location.pathname);
}

// ------------------------------------------------------------- language

// Switches the whole interface to [lang] without reloading the page.
function setLang(lang) {
  if (lang === LANG) return;
  LANG = lang;
  applyI18n();
  qSig = ''; tvSig = ''; partySig = ''; remSig = '';
  delete $('#upnext').dataset.html;
  if (lastResults.length) setResults(lastResults.map(resultRow).join(''));
  if (S) render();
}

// Owner: the language comes from the app settings, remembered for next time.
function syncLang() {
  if (GUEST || !S.settings) return;
  const pref = S.settings.lang || 'auto';
  try { if (localStorage.getItem(LANG_KEY) !== pref) localStorage.setItem(LANG_KEY, pref); } catch (e) { /* private browsing */ }
  setLang(resolveLang(pref));
}

// ------------------------------------------------------------------ API

async function api(path, body, signal) {
  const headers = { 'X-YTL-Lang': LANG };
  if (GUEST) {
    headers['X-YTL-Key'] = guestKey;
    headers['X-YTL-Name'] = encodeURIComponent(guestName);
    headers['X-YTL-Id'] = guestId;
  }
  const opt = body === undefined
    ? { cache: 'no-store', headers, signal }
    : { method: 'POST', headers: Object.assign({ 'Content-Type': 'application/json; charset=utf-8' }, headers), body: JSON.stringify(body) };
  const r = await fetch('/api/' + path, opt);
  let j = {};
  try { j = await r.json(); } catch (e) { /* empty response */ }
  if (GUEST && r.status === 403 && path === 'state') showClosed();
  if (!r.ok || j.ok === false) throw new Error(j.error || t('error_status', { n: r.status }));
  return j;
}

// [action]: optional button in the message ({label, fn}), e.g. "Undo".
function toast(msg, isErr, action) {
  const el = $('#toast');
  el.textContent = msg;
  if (action) {
    const b = document.createElement('button');
    b.type = 'button';
    b.className = 'tact';
    b.textContent = action.label;
    b.onclick = () => { clearTimeout(toast.timer); el.className = 'toast'; action.fn(); };
    el.appendChild(b);
  }
  el.className = 'toast show' + (isErr ? ' err' : '') + (action ? ' has-act' : '');
  clearTimeout(toast.timer);
  toast.timer = setTimeout(() => { el.className = 'toast'; }, action ? 5000 : 2600);
}

async function act(path, body, okMsg) {
  try {
    const j = await api(path, body === undefined ? {} : body);
    // Changes that can be undone (remove, clear, play now…): "Undo" button.
    if (j.undo) toast(okMsg || j.message || t('done'), false, { label: t('undo'), fn: () => act('undo', { id: j.undo }) });
    else if (okMsg) toast(okMsg); else if (j.message) toast(j.message);
    schedule(120);
    return j;
  } catch (e) {
    toast(e.message, true);
    return null;
  }
}

function schedule(ms) {
  clearTimeout(pollTimer);
  pollTimer = setTimeout(poll, ms);
}

async function poll() {
  try {
    S = await api('state');
    recvAt = performance.now();
    document.body.classList.remove('offline');
    if (closed) { closed = false; $('#closedBox').classList.add('hidden'); }
    syncLang();
    render();
    if (firstState) {
      firstState = false;
      // Opened from the notification or a shortcut of the app icon: go there.
      const at = native && native.takeOpen ? native.takeOpen() : '';
      if (at) window.ytlOpen(at);
      else if (!S.tv && !GUEST) showView('tv');
    }
    poll.fails = 0;
  } catch (e) {
    document.body.classList.add('offline');
    // Guest: the party server no longer answers (mode turned off, Wi-Fi lost…).
    poll.fails = (poll.fails || 0) + 1;
    if (GUEST && poll.fails >= 4 && !closed) showClosed();
  }
  schedule(document.hidden ? 5000 : 1000);
}

// ------------------------------------------------------------- rendering

function posNow() {
  if (!S) return 0;
  const p = S.pb;
  let pos = p.pos || 0;
  if (p.state === 1) pos += (performance.now() - recvAt) / 1000 * (p.speed || 1);
  if (p.dur > 0) pos = Math.min(pos, p.dur);
  return pos;
}

function isBusy() { return !!S && (S.pb.state === 1 || S.pb.state === 3); }

function render() {
  renderTop();
  renderNow();
  renderQueue();
  renderTvs();
  renderAddTv();
  renderRemotes();
  renderAutoplay();
  renderMini();
  renderParty();
  renderSettings();
  renderRepeat();
  renderUpdate();
  renderRights();
  renderVotes();
  renderGuests();
}

// New version on GitHub: card at the top of Settings, dot on its tab, and a
// toast once per version.
function renderUpdate() {
  const u = !GUEST && S.update;
  document.body.classList.toggle('has-update', !!u);
  $('#updateCard').classList.toggle('hidden', !u);
  if (!u) return;
  $('#updateTxt').textContent = t('update_desc', { v: u.version });
  // Installing: progress on the button.
  const p = typeof u.progress === 'number' ? u.progress : -1;
  const btn = $('#updateBtn');
  btn.disabled = p >= 0 && p <= 100; // after the download, a tap shows Android's window again
  btn.textContent = p > 100 ? t('update_installing') : p >= 0 ? t('update_progress', { p }) : t('update_install');
  if (u.errorId && u.errorId !== renderUpdate.errorId) {
    if (renderUpdate.errorId !== undefined) toast(u.error, true);
    renderUpdate.errorId = u.errorId;
  }
  let seen = '';
  try { seen = localStorage.getItem('ytlUpdSeen') || ''; } catch (e) { /* private browsing */ }
  if (seen !== u.version) {
    try { localStorage.setItem('ytlUpdSeen', u.version); } catch (e) { /* private browsing */ }
    toast(t('update_toast', { v: u.version }));
  }
}
$('#updateBtn').addEventListener('click', () => {
  const u = S && S.update;
  if (!u) return;
  if (!native || !native.installUpdate) { window.open(u.url, '_blank'); return; }
  let r = '';
  try { r = native.installUpdate(); } catch (e) { /* older app */ }
  if (r === 'permission') toast(t('update_allow'));
  else if (r === 'started') { u.progress = 0; renderUpdate(); schedule(300); }
});
$('#updCheck').addEventListener('click', () => act('update/check'));

function renderTop() {
  const tv = S.tv;
  let cls = 'off';
  let label = t('tv_pair');
  if (!tv && GUEST) label = t('no_tv_short');
  if (tv) {
    label = tv.name;
    cls = !tv.connected ? 'wait' : (tv.online ? 'on' : 'warn');
  }
  $('#tvchip').className = 'chip ' + cls;
  $('#tvname').textContent = label;
  document.body.classList.toggle('notv', !tv);
}

function setBanner(text, label, fn) {
  const b = $('#banner');
  if (!text) { b.classList.add('hidden'); return; }
  b.classList.remove('hidden');
  $('#bannerText').textContent = text;
  const btn = $('#bannerBtn');
  btn.textContent = label || '';
  btn.classList.toggle('hidden', !label);
  btn.onclick = fn || null;
}

function renderNow() {
  const n = S.now;
  const p = S.pb;
  $('#title').textContent = n.videoId ? (n.title || t('youtube_video')) : t('nothing_playing');
  $('#author').textContent = n.author || '';
  $('#addedBy').textContent = !n.by ? '' : (n.by === 'Radio' ? t('from_radio')
    : n.by === AUTO ? t('from_autoplay') : t('added_by', { name: n.by }));
  const src = thumb(n.videoId);
  const img = $('#art');
  // New video: artwork fades in, title slides in gently.
  if (fadeImg(img, src)) replay($('.meta'), 'fresh');
  setBackdrop(src);
  setAccent(n.color);
  img.parentElement.classList.toggle('noimg', !src);
  setIcon($('#bPlay'), isBusy() ? 'pause' : 'play');
  const cc = $('#ccOff');
  cc.classList.toggle('on', !!p.cc);
  $('#ccTxt').textContent = p.cc ? (p.ccName || p.cc) : t('subtitles');
  cc.setAttribute('aria-label', p.cc ? t('cc_on_aria', { lang: p.ccName || p.cc }) : t('cc_off_aria'));
  const muted = !!p.muted || p.vol === 0;
  $('#bMute').classList.toggle('on', muted);
  $('#muteTxt').textContent = muted ? t('muted') : t('mute');
  $('#bMute').setAttribute('aria-label', muted ? t('unmute_aria') : t('mute_aria'));

  const seek = $('#seek');
  if (!seeking) seek.max = String(p.dur > 0 ? p.dur : 1);
  if (!volDragging && p.vol >= 0) { $('#vol').value = p.vol; paintRange($('#vol')); }

  const tv = S.tv;
  if (!tv) {
    if (GUEST) setBanner(t('banner_no_tv_guest'), '', null);
    else setBanner(t('banner_no_tv'), t('pair'), () => showView('tv'));
  } else if (!tv.connected) setBanner(t('connecting', { name: tv.name }), '', null);
  else if (!tv.online) {
    setBanner(t('banner_youtube_closed'), tv.dial && !GUEST ? t('open_youtube') : '',
      tv.dial && !GUEST ? () => act('tv/launch', { appUrl: tv.dial }) : null);
  } else if (p.ad) {
    setBanner(t('banner_ad'), p.adSkip ? t('skip_ad') : '', p.adSkip ? () => act('control', { action: 'skipad' }) : null);
  } else if (n.external) setBanner(t('banner_external'), t('resume_queue'), () => act('resume'));
  else if (S.canResume) setBanner(t('banner_stopped'), t('resume'), () => act('resume'));
  else setBanner('');

  const q = S.queue;
  const nxt = q.current >= 0 ? q.items[q.current + 1] : q.items[0];
  const radioOn = GUEST ? !!S.radio : !!(S.settings && S.settings.radio);
  let up = '';
  if (nxt) up = '<span class="lbl">' + esc(t('up_next')) + '</span>' + esc(nxt.title || t('youtube_video'));
  else if (q.items.length && p.upNext && !radioOn) {
    // End of the queue: the TV will go on by itself (autoplay).
    up = '<span class="lbl">' + esc(t('then_autoplay')) + '</span>' + esc(p.upNext.title || t('suggested_video'));
  } else if (q.items.length) up = '<span class="lbl">' + esc(t('end_of_queue')) + '</span>';
  // A tap on this line opens the queue.
  if (up) up = '<button id="goQueue" class="upnext-go" type="button" aria-label="' + esc(t('open_queue')) + '">' +
    '<span class="ut">' + up + '</span>' + icon('up') + '</button>';
  else if (!n.videoId && tv) up = '<button id="goSearch" class="link" type="button">' + esc(t('find_song')) + '</button>';
  setHtml($('#upnext'), up, 'fresh');
}

// Only writes when the content changes (otherwise a tap right during a poll
// could be lost). [anim]: animation to play on change.
function setHtml(el, html, anim) {
  if (el.dataset.html === html) return;
  const first = el.dataset.html === undefined;
  el.dataset.html = html;
  el.innerHTML = html;
  if (anim && !first) replay(el, anim);
}

// The mini player is the way to the Control screen: shown on every tab as
// soon as there is a TV (or something playing), even when nothing plays.
function renderMini() {
  const vid = S && S.now.videoId;
  const show = view !== 'now' && !!S && (!!S.tv || !!vid);
  $('#mini').classList.toggle('hidden', !show);
  document.body.classList.toggle('with-mini', show);
  if (!show) return;
  $('#mini').classList.toggle('idle', !vid);
  fadeImg($('#miniArt'), vid ? thumb(vid) : '');
  $('#miniTitle').textContent = vid ? (S.now.title || t('youtube_video')) : t('nothing_playing');
  $('#miniSub').textContent = (vid && S.now.author) || (S.tv ? S.tv.name : '');
  setIcon($('#miniPlay'), isBusy() ? 'pause' : 'play');
}

function row(item, kind) {
  const handle = kind === 'up' ? '<div class="handle" aria-label="' + esc(t('move_aria')) + '">' + icon('drag') + '</div>' : '';
  const badge = kind === 'cur' ? '<span class="badge">' + esc(t('now_playing_badge')) + '</span>' : '';
  const dur = item.dur > 0 ? ' · ' + fmt(item.dur) : '';
  const isRadio = item.by === 'Radio';
  const isAuto = item.by === AUTO;
  const label = isRadio ? '<svg class="ic sm"><use href="#i-radio"/></svg> ' + esc(t('radio'))
    : isAuto ? '<svg class="ic sm"><use href="#i-tv"/></svg> ' + esc(t('autoplay_label')) : esc(item.by);
  const who = item.by
    ? '<span class="who' + (isRadio || isAuto ? ' radio' : '') + '">' + label + '</span> · '
    : '';
  const play = kind !== 'cur' && can('jump') ? '<button class="ib" type="button" data-act="play" aria-label="' + esc(t('play_now')) + '">' + icon('play') + '</button>' : '';
  const canRemove = can('remove') || (kind === 'up' && item.by && item.by === guestName);
  // Votes: a 👍 button for guests (not on their own songs), the count for everyone.
  const likes = item.likes || 0;
  const mine = !!item.by && item.by === guestName;
  const likeBtn = kind === 'up' && GUEST && can('votes') && !mine
    ? '<button class="ib like' + (liked.has(item.uid) ? ' on' : '') + '" type="button" data-act="like" aria-label="' + esc(t('like_aria')) + '">' +
      icon('thumb') + (likes ? '<span class="lk">' + likes + '</span>' : '') + '</button>'
    : '';
  const likeTxt = likes && !likeBtn ? '<span class="likes">' + icon('thumb') + likes + '</span> · ' : '';
  const remove = canRemove ? '<button class="ib" type="button" data-act="remove" aria-label="' + esc(t('remove')) + '">' + icon('close') + '</button>' : '';
  return '<div class="row ' + kind + '" data-uid="' + esc(item.uid) + '">' + handle +
    '<img class="th" loading="lazy" alt="" src="' + thumb(item.videoId) + '">' +
    '<div class="txt"><div class="t">' + esc(item.title || t('youtube_video')) + '</div>' +
    '<div class="a">' + badge + likeTxt + who + esc(item.author) + dur + '</div></div>' +
    '<div class="acts">' + likeBtn + play + remove + '</div></div>';
}

function renderQueue() {
  const q = S.queue;
  const upCount = q.current >= 0 ? q.items.length - q.current - 1 : q.items.length;
  $('#qCount').textContent = q.items.length ? (upCount ? t('n_upcoming', { n: upCount }) : t('nothing_after_current')) : '';
  const sig = JSON.stringify([q.current, histOpen, rightsSig(), guestName, q.items.map((i) => [i.uid, i.title, i.author, i.dur, i.by, i.likes])]);
  if (dragging || sig === qSig) return;
  qSig = sig;
  const hist = q.current > 0 ? q.items.slice(0, q.current) : [];
  const cur = q.current >= 0 ? q.items[q.current] : null;
  const up = q.items.slice(q.current + 1);
  const histLabel = hist.length > 1
    ? t(histOpen ? 'hide_played' : 'show_played', { n: hist.length })
    : t(histOpen ? 'hide_played_one' : 'show_played_one');
  $('#qHistToggle').innerHTML = hist.length ? '<button class="link" type="button" id="histBtn">' + esc(histLabel) + '</button>' : '';
  $('#qHist').innerHTML = histOpen ? hist.map((i) => row(i, 'hist')).join('') : '';
  $('#qCur').innerHTML = cur ? row(cur, 'cur') : '';
  $('#qUp').innerHTML = up.length
    ? up.map((i) => row(i, 'up')).join('')
    : '<div class="empty">' + esc(q.items.length ? t('nothing_after') : t('queue_empty')) +
      '<br>' + esc(t('queue_empty_help')) + '</div>';
  // Videos that just arrived, and a new current video: small animation.
  const uids = new Set(q.items.map((i) => i.uid));
  if (seenUids) {
    const fresh = [...document.querySelectorAll('#qUp .row')].filter((r) => !seenUids.has(r.dataset.uid));
    cascade(fresh);
    if (cur && cur.uid !== lastCurUid) replay($('#qCur .row'), 'enter');
  }
  seenUids = uids;
  lastCurUid = cur ? cur.uid : null;
}
let seenUids = null; // videos already shown in the queue
let lastCurUid = null;

let partySig = '';
function renderParty() {
  const p = S.party;
  $('#partychip').classList.toggle('hidden', !(p && p.on));
  if (!p) return;
  const sig = JSON.stringify([p.on, p.url, p.error, p.wifi, !!p.wifiQr, qrTab]);
  if (sig === partySig) return;
  partySig = sig;
  const on = !!p.on;
  $('#partyOn').classList.toggle('hidden', !on || !p.url);
  // Guests' Wi-Fi saved: two QR codes, "1. Wi-Fi" then "2. Party page".
  const hasWifi = on && !!p.wifiQr;
  const tab = hasWifi ? qrTab : 'page';
  $('#qrTabs').classList.toggle('hidden', !hasWifi);
  document.querySelectorAll('#qrTabs [data-qr]').forEach((b) => b.classList.toggle('on', b.dataset.qr === tab));
  $('#wifiPane').classList.toggle('hidden', tab !== 'wifi');
  $('#pagePane').classList.toggle('hidden', tab !== 'page');
  $('#wifiQr').innerHTML = hasWifi ? p.wifiQr : '';
  $('#wifiCap').textContent = hasWifi ? t('wifi_scan', { ssid: p.wifi }) : '';
  $('#wifiSum').textContent = p.wifi || t('wifi_none');
  $('#partyQr').innerHTML = on && p.qr ? p.qr : '';
  $('#partyUrl').textContent = on && p.url ? p.url : '';
  $('#partyErr').textContent = p.error || '';
  $('#partyErr').classList.toggle('hidden', !p.error);
  const btn = $('#partyBtn');
  btn.textContent = on ? t('party_stop') : t('party_start');
  btn.classList.toggle('ghost', on);
}

let qrTab = 'wifi'; // QR code shown during the party: the Wi-Fi first
$('#qrTabs').addEventListener('click', (e) => {
  const b = e.target.closest('[data-qr]');
  if (!b) return;
  qrTab = b.dataset.qr;
  partySig = '';
  renderParty();
});

// Guests' Wi-Fi window.
$('#wifiBtn').addEventListener('click', async () => {
  let w = { ssid: '', password: '' };
  try { w = await api('wifi/get'); } catch (e) { /* new */ }
  $('#wifiSsid').value = w.ssid || '';
  $('#wifiPass').value = w.password || '';
  $('#wifiShow').checked = false;
  $('#wifiPass').type = 'password';
  $('#wifiDel').classList.toggle('hidden', !w.ssid);
  $('#wifiBox').classList.remove('hidden');
});
const closeWifi = () => $('#wifiBox').classList.add('hidden');
$('#wifiClose').addEventListener('click', closeWifi);
$('#wifiBox').addEventListener('click', (e) => { if (e.target.id === 'wifiBox') closeWifi(); });
$('#wifiShow').addEventListener('change', (e) => { $('#wifiPass').type = e.target.checked ? 'text' : 'password'; });
$('#wifiForm').addEventListener('submit', async (e) => {
  e.preventDefault();
  const j = await act('wifi/set', { ssid: $('#wifiSsid').value, password: $('#wifiPass').value });
  if (j) { closeWifi(); qrTab = 'wifi'; partySig = ''; schedule(0); }
});
$('#wifiDel').addEventListener('click', async () => {
  if (await act('wifi/clear')) { closeWifi(); partySig = ''; schedule(0); }
});

let renaming = null; // screenId of the TV being renamed
function renderTvs() {
  const sig = JSON.stringify(S.tvs);
  if (renaming || sig === tvSig) return;
  tvSig = sig;
  $('#tvList').innerHTML = S.tvs.length
    ? S.tvs.map((tv) =>
      '<div class="row tvrow" data-sid="' + esc(tv.screenId) + '">' +
      '<div class="txt"><div class="t">' + esc(tv.name) + '</div><div class="a">' + esc(tv.active ? t('tv_in_use') : t('tv_paired_label')) + '</div></div>' +
      (tv.active ? '' : '<button class="btn small" type="button" data-tv="select">' + esc(t('use')) + '</button>') +
      '<button class="ib" type="button" data-tv="rename" aria-label="' + esc(t('rename_tv_aria')) + '">' + icon('edit') + '</button>' +
      '<button class="ib" type="button" data-tv="remove" aria-label="' + esc(t('remove_tv_aria')) + '">' + icon('close') + '</button></div>').join('')
    : '<div class="hint">' + esc(t('no_tv_yet')) + '</div>';
}

// Renaming a TV: the row turns into a text field.
function startRename(rowEl) {
  const tv = S && S.tvs.find((x) => x.screenId === rowEl.dataset.sid);
  if (!tv) return;
  if (renaming) endRename();
  renaming = tv.screenId;
  const r = document.querySelector('#tvList .row[data-sid="' + CSS.escape(tv.screenId) + '"]');
  r.innerHTML = '<form class="rename" autocomplete="off">' +
    '<input maxlength="40" enterkeyhint="done" aria-label="' + esc(t('new_tv_name_aria')) + '">' +
    '<button class="btn small" type="submit">OK</button>' +
    '<button class="ib" type="button" data-tv="cancel" aria-label="' + esc(t('cancel')) + '">' + icon('close') + '</button></form>';
  const input = r.querySelector('input');
  input.value = tv.name;
  input.focus();
  input.select();
  input.addEventListener('keydown', (e) => { if (e.key === 'Escape') endRename(); });
}
function endRename() {
  renaming = null;
  tvSig = '';
  if (S) renderTvs();
}

// Other devices linked to the TV (YouTube app on a phone…): helps understand
// why the queue was replaced.
let remSig = '';
function renderRemotes() {
  const box = $('#remotes');
  const list = S.remotes;
  // Nothing to show when this phone is alone.
  const show = !GUEST && !!S.tv && S.tv.connected && Array.isArray(list) && list.length > 0;
  const sig = JSON.stringify([show, list]);
  if (sig === remSig) return;
  remSig = sig;
  box.classList.toggle('hidden', !show);
  if (!show) return;
  box.innerHTML = '<p class="rlbl">' + esc(t('also_connected')) + '</p><div class="list">' + list.map((r) =>
    '<div class="row"><svg class="ic"><use href="#i-tv"/></svg><div class="txt"><div class="t">' + esc(r.name) +
    '</div>' + (r.app ? '<div class="a">' + esc(r.app) + '</div>' : '') + '</div></div>').join('') + '</div>';
}

// TV autoplay (Queue tab, under radio mode): the switch shows what the TV says.
let autoplayHold = 0;
function renderAutoplay() {
  if (GUEST || Date.now() < autoplayHold) return;
  const el = $('#tvAutoplay');
  const mode = S.pb.autoplay || '';
  const known = mode === 'ENABLED' || mode === 'DISABLED';
  const connected = !!S.tv && S.tv.connected;
  const radioOn = !!(S.settings && S.settings.radio);
  el.disabled = !known || !connected;
  el.checked = mode === 'ENABLED';
  $('#autoplayRow').classList.toggle('dim', radioOn || !known || !connected);
  // One line: what will really happen at the end of the queue.
  const repeat = S.repeat || 'off';
  $('#autoplayHint').textContent = t(
    repeat === 'one' ? 'endq_repeat_one'
      : repeat === 'all' ? 'endq_repeat_all'
        : radioOn ? 'endq_radio'
          : !connected ? 'autoplay_hint_offline'
            : mode === 'UNSUPPORTED' ? 'autoplay_hint_unsupported'
              : !known ? 'autoplay_hint_unknown'
                : mode === 'ENABLED' ? 'endq_autoplay' : 'endq_stop');
}

// Add a TV: open by default while no TV is paired, otherwise behind a button.
let addTvOpen = false;
function renderAddTv() {
  if (GUEST) return;
  const has = S.tvs.length > 0;
  const open = !has || addTvOpen;
  $('#addTv').classList.toggle('hidden', !open);
  $('#addTvBtn').classList.toggle('hidden', open);
  $('#addTvClose').classList.toggle('hidden', !has);
  $('#remoteBtn').classList.toggle('hidden', !S.tv);
}
function closeAddTv() {
  addTvOpen = false;
  $('#discList').innerHTML = '';
  if (S) renderAddTv();
}

function paintRange(el) {
  const max = Number(el.max) || 1;
  const pct = Math.max(0, Math.min(100, (Number(el.value) / max) * 100));
  el.style.setProperty('--pct', pct + '%');
}

// Moves the progress bar between two polls: smoothly (not by whole seconds),
// and empty while the length of the video is still unknown (it looked full).
setInterval(() => {
  if (!S) return;
  const pos = posNow();
  const dur = S.pb.dur || 0;
  const seek = $('#seek');
  if (!seeking) {
    seek.value = String(dur > 0 ? pos : 0);
    $('#tpos').textContent = fmt(pos);
  }
  paintRange(seek);
  $('#tdur').textContent = fmt(dur);
  $('#miniProg').style.width = (dur > 0 ? Math.min(100, (pos / dur) * 100) : 0) + '%';
}, 250);

// ----------------------------------------------------------- navigation

// Each tab gets back where it was left (search results, for instance, when
// coming back from the queue).
const scrollMem = {};
let lastTab = 'queue'; // tab to go back to when the player is closed
function showView(name) {
  if (name === view) return;
  scrollMem[view] = window.scrollY;
  view = name;
  if (name !== 'now') lastTab = name;
  document.body.dataset.view = name; // the blurred background is only fully visible on "Control"
  document.querySelectorAll('.view').forEach((v) => v.classList.toggle('active', v.id === 'v-' + name));
  document.querySelectorAll('.tabs button').forEach((b) => b.classList.toggle('active', b.dataset.v === name));
  window.scrollTo(0, scrollMem[name] || 0);
  if (S) renderMini();
  if (name === 'tv') checkBattery();
  syncBack();
}

document.querySelectorAll('.tabs button').forEach((b) => b.addEventListener('click', () => {
  // Tapping the open tab scrolls back to the top, like in apps.
  if (b.dataset.v === view) {
    window.scrollTo({ top: 0, behavior: 'smooth' });
    // Search tapped again: straight into the search bar.
    if (view === 'search') { const q = $('#sq'); q.focus(); q.select(); }
    return;
  }
  showView(b.dataset.v);
  // Nothing searched yet: open the keyboard right away.
  if (view === 'search' && !lastResults.length) $('#sq').focus();
}));

// The search bar sticks right under the header: measure its height.
function measureTop() {
  document.documentElement.style.setProperty('--top-h', $('.top').offsetHeight + 'px');
}
measureTop();
window.addEventListener('resize', measureTop);
$('#tvchip').addEventListener('click', () => { if (!GUEST) showView('tv'); });
$('#partychip').addEventListener('click', () => {
  showView('tv');
  $('#party').scrollIntoView({ block: 'start' });
});

// ------------------------------------------------------------- controls

function togglePlay() {
  if (S) { S.pb.state = isBusy() ? 2 : 1; render(); }
  act('control', { action: 'toggle' });
}
$('#bPlay').addEventListener('click', togglePlay);
$('#miniPlay').addEventListener('click', togglePlay);
// Next: straight away with the "skip" right, otherwise a vote (party guests).
function nextSong() {
  if (can('skip')) return act('control', { action: 'next' });
  if (can('votes')) return act('vote/skip');
  return null;
}
$('#bNext').addEventListener('click', nextSong);
$('#miniNext').addEventListener('click', nextSong);
$('#bPrev').addEventListener('click', () => act('control', { action: 'prev' }));
$('#bShuffle').addEventListener('click', () => act('queue/shuffle'));
// Repeat: off, then the whole queue, then this song.
const REPEAT_NEXT = { off: 'all', all: 'one', one: 'off' };
$('#bRepeat').addEventListener('click', () => {
  const mode = REPEAT_NEXT[(S && S.repeat) || 'off'];
  if (S) { S.repeat = mode; renderRepeat(); }
  act('control', { action: 'repeat', value: mode });
});
function renderRepeat() {
  const mode = (S && S.repeat) || 'off';
  const b = $('#bRepeat');
  b.classList.toggle('on', mode !== 'off');
  b.querySelector('use').setAttribute('href', mode === 'one' ? '#i-repeat1' : '#i-repeat');
  b.setAttribute('aria-label', mode === 'one' ? t('repeat_one_aria') : mode === 'all' ? t('repeat_all_aria') : t('repeat_off_aria'));
}
let miniSwipedAt = 0;
$('#mini').addEventListener('click', (e) => {
  if (e.target.closest('button') || Date.now() - miniSwipedAt < 400) return;
  showView('now');
});

// Mini player gestures, like music apps: swipe left = next song, right =
// previous, up = open the player.
(function miniSwipe() {
  const el = $('#mini');
  const parts = () => [$('#miniArt'), el.querySelector('.mtxt')];
  const move = (x, op, tr) => parts().forEach((p) => {
    p.style.transition = tr || 'none';
    p.style.transform = x ? 'translateX(' + x + 'px)' : '';
    p.style.opacity = op === undefined ? '' : String(op);
  });
  let x0 = null;
  let y0 = 0;
  let dx = 0;
  let dy = 0;
  el.addEventListener('touchstart', (e) => {
    x0 = null;
    if (e.touches.length !== 1 || e.target.closest('button')) return;
    x0 = e.touches[0].clientX;
    y0 = e.touches[0].clientY;
    dx = dy = 0;
  }, { passive: true });
  el.addEventListener('touchmove', (e) => {
    if (x0 === null) return;
    dx = e.touches[0].clientX - x0;
    dy = e.touches[0].clientY - y0;
    if (Math.abs(dx) > Math.abs(dy)) move(dx * 0.8, Math.max(0.2, 1 - Math.abs(dx) / 220));
  }, { passive: true });
  const end = () => {
    if (x0 === null) return;
    x0 = null;
    const soft = 'transform .2s var(--ease), opacity .2s ease';
    if (Math.abs(dx) > 70 && Math.abs(dx) > Math.abs(dy)) {
      miniSwipedAt = Date.now();
      const dir = dx < 0 ? -1 : 1;
      if (dir < 0) nextSong(); else act('control', { action: 'prev' });
      // The song leaves on one side, the next one comes from the other.
      move(dir * 160, 0, soft);
      setTimeout(() => { move(-dir * 60, 0); requestAnimationFrame(() => move(0, undefined, soft)); }, 200);
    } else if (dy < -40 && Math.abs(dy) > Math.abs(dx)) {
      miniSwipedAt = Date.now();
      move(0);
      showView('now');
    } else if (dx || dy) {
      if (Math.abs(dx) > 10 || Math.abs(dy) > 10) miniSwipedAt = Date.now();
      move(0, undefined, soft);
    }
  };
  el.addEventListener('touchend', end);
  el.addEventListener('touchcancel', end);
})();
$('#playerClose').addEventListener('click', closePlayer);

// The player slides back down to the tab it was opened from.
let closing = false;
function closePlayer() {
  if (view !== 'now' || closing) return;
  const el = $('#v-now');
  const done = () => {
    closing = false;
    el.style.transition = el.style.transform = el.style.opacity = '';
    showView(lastTab);
  };
  if (matchMedia('(prefers-reduced-motion: reduce)').matches) { done(); return; }
  closing = true;
  el.style.transition = 'transform .2s var(--ease), opacity .2s ease';
  el.style.transform = 'translateY(35vh)';
  el.style.opacity = '0';
  setTimeout(done, 200);
}
// Where the app was opened from: notification ("player") or the shortcuts of
// the app icon ("remote", "search", "party"). Without a TV: Settings.
window.ytlOpen = (at) => {
  if (!S) return;
  ['#rowMenu', '#remoteBox', '#listsBox', '#recentBox'].forEach((s) => $(s).classList.add('hidden'));
  if ((at === 'player' || at === 'remote') && !S.tv) at = 'tv';
  if (at === 'player') showView('now');
  else if (at === 'remote') { showView('now'); $('#remoteBox').classList.remove('hidden'); }
  else if (at === 'search') { showView('search'); $('#sq').focus(); }
  else if (at === 'party') { showView('tv'); $('#party').scrollIntoView({ block: 'start' }); }
  else showView('tv');
};

// Swipe down on the player to close it (not on the sliders and lists).
(function swipeToClose() {
  const el = $('#v-now');
  let y0 = null;
  let dy = 0;
  el.addEventListener('touchstart', (e) => {
    y0 = null;
    if (view !== 'now' || closing || window.scrollY > 0 || e.touches.length !== 1) return;
    if (e.target.closest('input, select')) return;
    y0 = e.touches[0].clientY;
    dy = 0;
  }, { passive: true });
  el.addEventListener('touchmove', (e) => {
    if (y0 === null) return;
    dy = e.touches[0].clientY - y0;
    el.style.transition = 'none';
    el.style.transform = dy > 0 ? 'translateY(' + Math.round(dy * 0.7) + 'px)' : '';
    el.style.opacity = dy > 0 ? String(Math.max(0.35, 1 - dy / 500)) : '';
  }, { passive: true });
  const end = () => {
    if (y0 === null) return;
    y0 = null;
    if (dy > 110) { closePlayer(); return; }
    el.style.transition = 'transform .2s var(--ease), opacity .2s ease';
    el.style.transform = el.style.opacity = '';
  };
  el.addEventListener('touchend', end);
  el.addEventListener('touchcancel', end);
})();
$('#upnext').addEventListener('click', (e) => {
  if (e.target.closest('#goQueue')) {
    lastTab = 'queue';
    closePlayer();
    return;
  }
  if (!e.target.closest('#goSearch')) return;
  showView('search');
  $('#sq').focus();
});

const seekEl = $('#seek');
seekEl.addEventListener('input', () => {
  seeking = true;
  $('#tpos').textContent = fmt(Number(seekEl.value));
  paintRange(seekEl);
});
seekEl.addEventListener('change', () => {
  const value = Number(seekEl.value);
  if (S) { S.pb.pos = value; recvAt = performance.now(); }
  act('control', { action: 'seek', value });
  setTimeout(() => { seeking = false; }, 600);
});

const volEl = $('#vol');
volEl.addEventListener('input', () => { volDragging = true; paintRange(volEl); });
volEl.addEventListener('change', () => {
  act('control', { action: 'volume', value: Number(volEl.value) });
  setTimeout(() => { volDragging = false; }, 800);
});
$('#vDown').addEventListener('click', () => act('control', { action: 'voldown' }));
$('#vUp').addEventListener('click', () => act('control', { action: 'volup' }));
$('#ccOff').addEventListener('click', () => act('control', { action: 'cc' }));
$('#bMute').addEventListener('click', () => {
  const wasMuted = !!S && (S.pb.muted || S.pb.vol === 0);
  act('control', { action: 'mute' }, wasMuted ? t('sound_back') : t('sound_off'));
});
$('#tvAutoplay').addEventListener('change', (e) => {
  autoplayHold = Date.now() + 2000;
  act('tv/autoplay', { on: e.target.checked });
});

// ---------------------------------------------------------------- queue

$('#v-queue').addEventListener('click', (e) => {
  if (e.target.closest('#histBtn')) {
    histOpen = !histOpen;
    qSig = '';
    renderQueue();
    if (histOpen) cascade([...document.querySelectorAll('#qHist .row')].reverse());
    return;
  }
  const btn = e.target.closest('[data-act]');
  if (!btn) return;
  const r = btn.closest('.row');
  if (!r) return;
  if (btn.dataset.act === 'play') act('queue/play', { uid: r.dataset.uid });
  if (btn.dataset.act === 'like') likeSong(r.dataset.uid);
  if (btn.dataset.act === 'remove') {
    // The row slides away and fades, then it is really removed.
    r.classList.add('leaving');
    removeRow(r);
  }
});

function removeRow(r) {
  setTimeout(async () => {
    const j = await act('queue/remove', { uid: r.dataset.uid });
    if (!j) {
      r.classList.remove('leaving');
      r.style.transition = r.style.transform = r.style.opacity = '';
    }
  }, 170);
}

// Swipe a queue row to the left to remove it (the message offers "Undo").
(function rowSwipe() {
  const root = $('#v-queue');
  let r = null;
  let x0 = 0;
  let y0 = 0;
  let dx = 0;
  let axis = '';
  root.addEventListener('touchstart', (e) => {
    r = null;
    const row = e.target.closest('.row');
    if (!row || e.touches.length !== 1 || e.target.closest('.handle') || !row.querySelector('[data-act="remove"]')) return;
    r = row;
    x0 = e.touches[0].clientX;
    y0 = e.touches[0].clientY;
    dx = 0;
    axis = '';
  }, { passive: true });
  root.addEventListener('touchmove', (e) => {
    if (!r) return;
    const x = e.touches[0].clientX - x0;
    const y = e.touches[0].clientY - y0;
    if (!axis && (Math.abs(x) > 8 || Math.abs(y) > 8)) axis = Math.abs(x) > Math.abs(y) ? 'x' : 'y';
    if (axis !== 'x') return;
    dx = Math.min(0, x);
    r.style.transition = 'none';
    r.style.transform = 'translateX(' + dx + 'px)';
    r.style.opacity = String(Math.max(0.25, 1 + dx / 320));
  }, { passive: true });
  const end = () => {
    if (!r) return;
    const row = r;
    r = null;
    row.style.transition = 'transform .2s var(--ease), opacity .2s ease';
    if (dx < -110) {
      row.style.transform = 'translateX(-110%)';
      row.style.opacity = '0';
      removeRow(row);
    } else {
      row.style.transform = row.style.opacity = '';
    }
  };
  root.addEventListener('touchend', end);
  root.addEventListener('touchcancel', end);
})();

// No confirmation: the message offers "Undo".
$('#qClear').addEventListener('click', () => {
  if (!S || S.queue.items.length <= 1) return;
  act('queue/clear');
});

// Drag and drop with the finger (handle on the left of each upcoming video).
const upList = $('#qUp');
upList.addEventListener('pointerdown', (e) => {
  const handle = e.target.closest('.handle');
  if (!handle) return;
  const r = handle.closest('.row');
  e.preventDefault();
  dragging = { row: r, uid: r.dataset.uid, pointerId: e.pointerId };
  r.classList.add('dragging');
  try { handle.setPointerCapture(e.pointerId); } catch (err) { /* ignored */ }
});
upList.addEventListener('pointermove', (e) => {
  if (!dragging || e.pointerId !== dragging.pointerId) return;
  e.preventDefault();
  if (e.clientY < 90) window.scrollBy(0, -12);
  else if (e.clientY > window.innerHeight - 150) window.scrollBy(0, 12);
  const el = document.elementFromPoint(e.clientX, e.clientY);
  const over = el && el.closest('#qUp .row.up');
  if (!over || over === dragging.row) return;
  // Move the other rows around the one being held (it never leaves the DOM,
  // otherwise the browser would drop the finger).
  const rect = over.getBoundingClientRect();
  const mid = rect.top + rect.height / 2;
  const overIsAbove = !!(over.compareDocumentPosition(dragging.row) & Node.DOCUMENT_POSITION_FOLLOWING);
  if (overIsAbove && e.clientY < mid) upList.insertBefore(over, dragging.row.nextSibling);
  else if (!overIsAbove && e.clientY > mid) upList.insertBefore(over, dragging.row);
});
function endDrag(e) {
  if (!dragging || (e && e.pointerId !== dragging.pointerId)) return;
  const d = dragging;
  dragging = null;
  d.row.classList.remove('dragging');
  const rows = Array.from(upList.querySelectorAll('.row.up'));
  const pos = rows.indexOf(d.row);
  qSig = '';
  if (pos >= 0 && S) act('queue/move', { uid: d.uid, to: S.queue.current + 1 + pos });
}
upList.addEventListener('pointerup', endDrag);
upList.addEventListener('pointercancel', endDrag);

// --------------------------------------------------------------- search

const LINK = /(youtu\.be\/|youtube\.com\/|^[A-Za-z0-9_-]{11}$)/i;

// Channel badge: music note (official artist) or check mark (verified channel).
function chBadge(b) {
  if (b === 'artist') return '<svg class="badge-ch" aria-label="' + esc(t('badge_artist')) + '"><title>' + esc(t('badge_artist')) + '</title><use href="#i-artist"/></svg>';
  if (b === 'verified') return '<svg class="badge-ch" aria-label="' + esc(t('badge_verified')) + '"><title>' + esc(t('badge_verified')) + '</title><use href="#i-verified"/></svg>';
  return '';
}

function resultRow(r, i) {
  const big = r.videoId ? 'https://i.ytimg.com/vi/' + encodeURIComponent(r.videoId) + '/hqdefault.jpg' : '';
  const title = r.link ? t(r.list ? 'playlist_link' : 'youtube_link') : r.title;
  // The whole card adds to the queue (people tap the title or the picture,
  // not small icons); ⋮ opens the other choices, written out.
  const more = rowModes(r).some((m) => m !== 'end');
  return '<div class="row res" data-i="' + i + '">' +
    (r.videoId
      ? '<div class="thw"><img loading="lazy" alt="" src="' + big + '">' +
        (r.dur > 0 ? '<span class="dur">' + fmt(r.dur) + '</span>' : '') +
        '<span class="okb">' + icon('check') + '</span></div>'
      : '') +
    '<div class="txt"><div class="t">' + esc(title) + '</div>' +
    '<div class="a"><span class="name">' + esc(r.author) + '</span>' + chBadge(r.badge) + '</div></div>' +
    (more ? '<button class="ib more" type="button" data-more aria-label="' + esc(t('more_options')) + '">' + icon('more') + '</button>' : '') +
    '</div>';
}

// What can be done with a result, according to the guest's rights.
function rowModes(r) {
  const modes = [];
  if (can('add')) modes.push('end');
  if (can('jump')) {
    modes.push('next', 'now');
    if (r.videoId && !r.list) modes.push('radio'); // radio: this song, then similar ones
  }
  return modes;
}

const sq = $('#sq');
let searchSeq = 0;

function setResults(html, animate) {
  $('#sResults').innerHTML = html;
  $('#v-search').classList.toggle('has-res', lastResults.length > 0);
  if (animate) cascade([...document.querySelectorAll('#sResults .row')]);
}

// While searching: shimmering result outlines.
const skeleton = () => '<div role="status" aria-label="' + esc(t('searching')) + '" class="list">' +
  ('<div class="row res skel" aria-hidden="true"><div class="thw"></div><div class="txt">' +
  '<div class="sk w1"></div><div class="sk w2"></div><div class="sk w3"></div></div></div>').repeat(4) + '</div>';

async function runSearch() {
  const q = sq.value.trim();
  if (!q) return;
  sq.blur();
  renderSug();
  window.scrollTo(0, 0);
  const seq = ++searchSeq;
  if (LINK.test(q)) {
    const isList = /[?&]list=/.test(q) && !/[?&]v=|youtu\.be\//.test(q);
    lastResults = [{ input: q, link: true, author: q, dur: 0, list: isList }];
    setResults(resultRow(lastResults[0], 0), true);
    return;
  }
  pushHist(q);
  lastResults = [];
  setResults(skeleton());
  try {
    const j = await api('search?q=' + encodeURIComponent(q));
    if (seq !== searchSeq) return; // a more recent search started in the meantime
    lastResults = j.results.map((r) => Object.assign({ input: r.videoId }, r));
    setResults(lastResults.length ? lastResults.map(resultRow).join('') : '<div class="hint">' + esc(t('no_results')) + '</div>', true);
    setMore(j.next, seq);
  } catch (err) {
    if (seq === searchSeq) setResults('<div class="hint err">' + esc(err.message) + '</div>');
  }
}
$('#sForm').addEventListener('submit', (e) => { e.preventDefault(); runSearch(); });

// More results when the bottom of the list comes into view.
let moreToken = '';
let moreSeq = 0;
let moreBusy = false;
const moreObs = 'IntersectionObserver' in window
  ? new IntersectionObserver((es) => { if (es.some((e) => e.isIntersecting)) loadMore(); }, { rootMargin: '400px 0px' })
  : null;
function setMore(token, seq) {
  moreToken = token || '';
  moreSeq = seq;
  const old = $('#sMore');
  if (old) { if (moreObs) moreObs.unobserve(old); old.remove(); }
  if (!moreToken || !lastResults.length) return;
  const el = document.createElement('div');
  el.id = 'sMore';
  el.innerHTML = skeleton();
  $('#sResults').appendChild(el);
  if (moreObs) moreObs.observe(el);
  else loadMore();
}
async function loadMore() {
  if (!moreToken || moreBusy || moreSeq !== searchSeq) return;
  moreBusy = true;
  const seq = moreSeq;
  try {
    const j = await api('search?next=' + encodeURIComponent(moreToken));
    if (seq !== searchSeq) return;
    const seen = new Set(lastResults.map((r) => r.videoId));
    const fresh = j.results.filter((r) => !seen.has(r.videoId)).map((r) => Object.assign({ input: r.videoId }, r));
    const start = lastResults.length;
    lastResults = lastResults.concat(fresh);
    $('#sMore').insertAdjacentHTML('beforebegin', fresh.map((r, k) => resultRow(r, start + k)).join(''));
    cascade([...document.querySelectorAll('#sResults > .row')].slice(start));
    setMore(fresh.length ? j.next : '', seq);
  } catch (err) {
    if (seq === searchSeq) setMore('', seq);
  } finally {
    moreBusy = false;
  }
}

$('#sResults').addEventListener('click', (e) => rowClick(e, lastResults));

// A tap on a result card (search, recently played): adds the song to the
// queue; ⋮ (or a guest who may not add) opens the menu of choices.
function rowClick(e, list) {
  const row = e.target.closest('.row.res');
  const r = row && list[Number(row.dataset.i)];
  if (!r) return;
  if (e.target.closest('[data-more]') || !can('add')) {
    if (rowModes(r).length) openRowMenu(r, row);
    return;
  }
  addRow(r, 'end', row);
}

// Sends the choice (now, next, end, radio); the card shows a check mark.
async function addRow(r, mode, row) {
  if (row.dataset.busy) return;
  const radio = mode === 'radio';
  const body = radio ? { videoId: r.videoId } : { input: r.input, mode };
  if (r.videoId) { body.title = r.title; body.author = r.author; body.dur = r.dur; }
  if (r.list) toast(t('importing_playlist'));
  if (radio) toast(t('radio_loading'));
  row.dataset.busy = '1';
  row.classList.add('busy');
  const j = await act(radio ? 'radio' : 'add', body);
  delete row.dataset.busy;
  row.classList.remove('busy');
  if (!j) return;
  if (navigator.vibrate) navigator.vibrate(12);
  row.classList.add('added');
  clearTimeout(row.doneTimer);
  row.doneTimer = setTimeout(() => row.classList.remove('added'), 1600);
}

// Menu of a song: its choices written out, the main one (add) first.
const MENU = {
  end: { icon: 'plus', label: 'add_to_queue' },
  next: { icon: 'playnext', label: 'play_next', sub: 'next_sub' },
  now: { icon: 'play', label: 'play_now', sub: 'now_sub' },
  radio: { icon: 'radio', label: 'start_radio', sub: 'radio_sub' },
};
let menuFor = null;
function openRowMenu(r, row) {
  menuFor = { r, row };
  $('#rmArt').src = r.videoId ? 'https://i.ytimg.com/vi/' + encodeURIComponent(r.videoId) + '/mqdefault.jpg' : '';
  $('#rmTitle').textContent = r.link ? t(r.list ? 'playlist_link' : 'youtube_link') : r.title;
  $('#rmAuthor').textContent = r.author || '';
  $('#rmList').innerHTML = rowModes(r).map((m, i) => {
    const it = MENU[m];
    return '<button class="mi' + (i === 0 ? ' main' : '') + '" type="button" data-mode="' + m + '">' + icon(it.icon) +
      '<span>' + esc(t(it.label)) + (it.sub ? '<small>' + esc(t(it.sub)) + '</small>' : '') + '</span></button>';
  }).join('');
  $('#rowMenu').classList.remove('hidden');
}
$('#rmList').addEventListener('click', (e) => {
  const b = e.target.closest('[data-mode]');
  if (!b || !menuFor) return;
  $('#rowMenu').classList.add('hidden');
  addRow(menuFor.r, b.dataset.mode, menuFor.row);
});
$('#rowMenu').addEventListener('click', (e) => { if (e.target.id === 'rowMenu') $('#rowMenu').classList.add('hidden'); });

// ------------------------------------------------------ recently played

let recent = [];
async function openRecent() {
  $('#recentBox').classList.remove('hidden');
  $('#recentList').innerHTML = skeleton();
  try {
    const j = await api('history');
    recent = j.items.map((r) => Object.assign({ input: r.videoId }, r, { title: r.title || t('youtube_video') }));
  } catch (err) {
    recent = [];
    toast(err.message, true);
  }
  $('#recentList').innerHTML = recent.length
    ? recent.map(resultRow).join('')
    : '<p class="hint">' + esc(t('recent_empty')) + '</p>';
  $('#recentClear').classList.toggle('hidden', !recent.length);
  cascade([...document.querySelectorAll('#recentList .row')]);
}
$('#qRecent').addEventListener('click', openRecent);
$('#recentList').addEventListener('click', (e) => rowClick(e, recent));
$('#recentClose').addEventListener('click', () => $('#recentBox').classList.add('hidden'));
$('#recentBox').addEventListener('click', (e) => { if (e.target.id === 'recentBox') $('#recentBox').classList.add('hidden'); });
$('#recentClear').addEventListener('click', async () => {
  if (!confirm(t('clear_history_confirm'))) return;
  if (await act('history/clear')) openRecent();
});

// ------------------------------------------------ suggestions (autocomplete)
// While typing: recent searches starting the same way, then YouTube's
// suggestions. Empty field: recent searches.

const HIST_KEY = 'ytlHist';
function loadHist() {
  try {
    const a = JSON.parse(localStorage.getItem(HIST_KEY) || '[]');
    return Array.isArray(a) ? a.filter((x) => typeof x === 'string') : [];
  } catch (e) { return []; }
}
function saveHist(list) {
  try { localStorage.setItem(HIST_KEY, JSON.stringify(list.slice(0, 20))); } catch (e) { /* private browsing */ }
}
function pushHist(q) {
  const l = q.toLowerCase();
  saveHist([q].concat(loadHist().filter((x) => x.toLowerCase() !== l)));
}

const sugCache = new Map();          // query → YouTube suggestions
let sugLast = [];                    // latest received (kept until the next ones)
let sugItems = [];
let sugTimer = 0;
let sugCtl = null;

// The typed part stays normal, the rest is bold (like on YouTube).
function sugLabel(s, lq) {
  if (lq && s.toLowerCase().startsWith(lq) && s.length > lq.length) {
    return esc(s.slice(0, lq.length)) + '<b>' + esc(s.slice(lq.length)) + '</b>';
  }
  return esc(s);
}

function renderSug() {
  const q = sq.value;
  const lq = q.trim().toLowerCase();
  const focused = document.activeElement === sq;
  $('#sClear').classList.toggle('hidden', !q);
  let items = [];
  if (focused && !LINK.test(q.trim())) {
    const hist = loadHist();
    if (!lq) {
      items = hist.slice(0, 8).map((s) => ({ s, h: true }));
    } else {
      items = hist.filter((s) => s.toLowerCase().startsWith(lq)).slice(0, 3).map((s) => ({ s, h: true }));
      const seen = new Set(items.map((it) => it.s.toLowerCase()));
      const sug = sugCache.get(lq) || sugLast.filter((s) => s.toLowerCase().startsWith(lq));
      for (const s of sug) {
        if (items.length >= 10) break;
        if (!seen.has(s.toLowerCase())) { seen.add(s.toLowerCase()); items.push({ s, h: false }); }
      }
    }
  }
  sugItems = items;
  // While typing: suggestions take the place of the results.
  $('#v-search').classList.toggle('suggesting', focused && (items.length > 0 || lq.length > 0));
  $('#sSug').innerHTML = items.map((it, i) =>
    '<div class="sg" data-i="' + i + '" role="option">' +
    '<button class="sg-go" type="button" data-sg="go">' + icon(it.h ? 'history' : 'search') +
    '<span>' + sugLabel(it.s, lq) + '</span></button>' +
    (it.h
      ? '<button class="ib" type="button" data-sg="del" aria-label="' + esc(t('remove_recent_aria')) + '">' + icon('close') + '</button>'
      : '<button class="ib" type="button" data-sg="fill" aria-label="' + esc(t('fill_suggestion_aria')) + '">' + icon('fill') + '</button>') +
    '</div>').join('');
}

async function fetchSug(q) {
  const key = q.trim().toLowerCase();
  if (sugCtl) sugCtl.abort();
  const ctl = new AbortController();
  sugCtl = ctl;
  try {
    const j = await api('suggest?q=' + encodeURIComponent(q.trim()), undefined, ctl.signal);
    const list = Array.isArray(j.suggestions) ? j.suggestions : [];
    sugCache.set(key, list);
    if (sugCache.size > 200) sugCache.delete(sugCache.keys().next().value);
    sugLast = list;
    if (sq.value.trim().toLowerCase() === key) renderSug();
  } catch (e) { /* no suggestion, never mind */ }
}

function onSearchInput() {
  renderSug();
  clearTimeout(sugTimer);
  const q = sq.value.trim();
  if (!q || LINK.test(q) || sugCache.has(q.toLowerCase())) return;
  sugTimer = setTimeout(() => fetchSug(sq.value), 150);
}
sq.addEventListener('input', onSearchInput);
sq.addEventListener('focus', onSearchInput);
// Short delay: lets a tap on a suggestion go through before hiding them.
sq.addEventListener('blur', () => setTimeout(renderSug, 150));
sq.addEventListener('keydown', (e) => { if (e.key === 'Escape') sq.blur(); });

// Tapping a suggestion or the clear button must not close the keyboard.
$('#sSug').addEventListener('mousedown', (e) => e.preventDefault());
$('#sClear').addEventListener('mousedown', (e) => e.preventDefault());
$('#sClear').addEventListener('click', () => { sq.value = ''; sq.focus(); onSearchInput(); });

$('#sSug').addEventListener('click', (e) => {
  const btn = e.target.closest('[data-sg]');
  if (!btn) return;
  const it = sugItems[Number(btn.closest('.sg').dataset.i)];
  if (!it) return;
  if (btn.dataset.sg === 'go') {
    sq.value = it.s;
    runSearch();
  } else if (btn.dataset.sg === 'fill') {
    // Arrow: puts the suggestion in the field to keep typing.
    sq.value = it.s + ' ';
    sq.focus();
    sq.setSelectionRange(sq.value.length, sq.value.length);
    onSearchInput();
  } else if (btn.dataset.sg === 'del') {
    saveHist(loadHist().filter((x) => x !== it.s));
    renderSug();
  }
});

// ------------------------------------------------------------- keyboard
// Keyboard open (kbd class): the tabs are hidden, the mini player stays just
// above the keyboard.
// On Android, closing the keyboard with "back" keeps the field focused: this
// is detected by the screen height coming back, and the focus is removed.

function isTextField(el) {
  if (!el || el.readOnly) return false;
  if (el.tagName === 'TEXTAREA') return true;
  return el.tagName === 'INPUT' && /^(text|search|email|url|tel|number|password)$/.test(el.type);
}
document.addEventListener('focusin', (e) => { document.body.classList.toggle('kbd', isTextField(e.target)); kbLift(); });
document.addEventListener('focusout', () => { document.body.classList.remove('kbd'); kbLift(); });

// Browsers that don't shrink the page for the keyboard (Safari on iPhone):
// how far the bottom of the visible area is from the bottom of the page.
function kbLift() {
  if (!vv) return;
  const off = document.body.classList.contains('kbd')
    ? Math.max(0, Math.round(window.innerHeight - vv.height - vv.offsetTop)) : 0;
  document.documentElement.style.setProperty('--kb', off + 'px');
}

const vv = window.visualViewport;
let fullH = 0;
let fullW = 0;
let kbOpen = false;
function onViewport() {
  const h = vv ? vv.height * vv.scale : window.innerHeight; // × scale: ignore pinch zoom
  const w = window.innerWidth;
  if (w !== fullW) { fullW = w; fullH = h; kbOpen = false; return; } // screen rotation
  if (h > fullH) fullH = h;
  if (h < fullH - 120) {
    kbOpen = true;
  } else if (kbOpen && h > fullH - 60) {
    kbOpen = false;
    if (isTextField(document.activeElement)) document.activeElement.blur();
  }
}
onViewport();
(vv || window).addEventListener('resize', () => { onViewport(); kbLift(); });
if (vv) vv.addEventListener('scroll', kbLift);

// ------------------------------------------------------------------ TVs

$('#pairForm').addEventListener('submit', async (e) => {
  e.preventDefault();
  const code = $('#pairCode').value.replace(/\D/g, '');
  if (code.length < 6) { toast(t('type_tv_code'), true); return; }
  const btn = e.target.querySelector('button');
  btn.disabled = true;
  const j = await act('tv/pair', { code });
  btn.disabled = false;
  if (j) { $('#pairCode').value = ''; tvSig = ''; closeAddTv(); showView('now'); }
});
$('#addTvBtn').addEventListener('click', () => {
  addTvOpen = true;
  renderAddTv();
  $('#addTv').scrollIntoView({ behavior: 'smooth', block: 'nearest' });
});
$('#addTvClose').addEventListener('click', closeAddTv);

$('#tvList').addEventListener('click', (e) => {
  const btn = e.target.closest('[data-tv]');
  if (!btn) return;
  const sid = btn.closest('.row').dataset.sid;
  if (btn.dataset.tv === 'select') act('tv/select', { screenId: sid });
  if (btn.dataset.tv === 'rename') startRename(btn.closest('.row'));
  if (btn.dataset.tv === 'cancel') endRename();
  if (btn.dataset.tv === 'remove' && confirm(t('remove_tv_confirm'))) act('tv/remove', { screenId: sid });
});
$('#tvList').addEventListener('submit', async (e) => {
  e.preventDefault();
  const rowEl = e.target.closest('.row');
  const input = e.target.querySelector('input');
  const name = input.value.trim();
  if (!name) { toast(t('tv_name_needed'), true); input.focus(); return; }
  const ok = e.target.querySelector('button[type=submit]');
  ok.disabled = true;
  const j = await act('tv/rename', { screenId: rowEl.dataset.sid, name });
  ok.disabled = false;
  if (j) {
    // Show the new name right away, without waiting for the next state.
    const tv = S && S.tvs.find((x) => x.screenId === rowEl.dataset.sid);
    if (tv) tv.name = name;
    if (S && S.tv && S.tv.screenId === rowEl.dataset.sid) { S.tv.name = name; renderTop(); }
    endRename();
  }
});

let lastDevices = [];
async function discoverTvs() {
  const box = $('#discList');
  const btn = $('#discBtn');
  btn.disabled = true;
  box.innerHTML = '<div class="hint">' + esc(t('searching_wifi')) + '</div>';
  try {
    const j = await api('tv/discover');
    lastDevices = j.devices;
    box.innerHTML = lastDevices.length
      ? lastDevices.map((d, i) =>
        '<div class="row tvrow" data-i="' + i + '"><div class="txt"><div class="t">' + esc(d.name) + '</div>' +
        '<div class="a">' + esc(d.ip) + (d.paired ? ' · ' + esc(t('already_paired')) : (d.screenId ? '' : ' · ' + esc(t('youtube_closed')))) + '</div></div>' +
        (d.screenId
          ? (d.paired ? '' : '<button class="btn small" type="button" data-d="add">' + esc(t('add')) + '</button>')
          : '<button class="btn ghost small" type="button" data-d="launch">' + esc(t('open_youtube')) + '</button>') +
        '</div>').join('')
      : '<div class="hint">' + esc(t('no_tv_found')) + '</div>';
  } catch (err) {
    box.innerHTML = '<div class="hint err">' + esc(err.message) + '</div>';
  }
  btn.disabled = false;
}
$('#discBtn').addEventListener('click', discoverTvs);
$('#discList').addEventListener('click', async (e) => {
  const btn = e.target.closest('[data-d]');
  if (!btn) return;
  const d = lastDevices[Number(btn.closest('.row').dataset.i)];
  if (!d) return;
  if (btn.dataset.d === 'add') {
    const j = await act('tv/adddial', { screenId: d.screenId, name: d.name, appUrl: d.appUrl });
    if (j) { tvSig = ''; closeAddTv(); showView('now'); }
  } else {
    const j = await act('tv/launch', { appUrl: d.appUrl });
    if (j) setTimeout(discoverTvs, 7000);
  }
});

// ----------------------------------------------------------- party mode

$('#partyBtn').addEventListener('click', async () => {
  const btn = $('#partyBtn');
  const on = !!(S && S.party && S.party.on);
  if (on && !confirm(t('party_stop_confirm'))) return;
  btn.disabled = true;
  partySig = '';
  await act(on ? 'party/stop' : 'party/start');
  btn.disabled = false;
});

function showClosed() {
  closed = true;
  if (!guestKey) $('#closedText').textContent = t('link_incomplete');
  $('#closedBox').classList.remove('hidden');
}

function askName() {
  $('#nameInput').value = guestName;
  $('#nameBox').classList.remove('hidden');
  setTimeout(() => $('#nameInput').focus(), 50);
}
$('#nameForm').addEventListener('submit', (e) => {
  e.preventDefault();
  const name = $('#nameInput').value.replace(/\s+/g, ' ').trim().slice(0, 24);
  if (!name) { $('#nameInput').focus(); return; }
  guestName = name;
  try { localStorage.setItem('ytlName', name); } catch (err) { /* private browsing */ }
  $('#nameBox').classList.add('hidden');
  $('#nameInput').blur();
  renderMe();
});
function renderMe() {
  $('#mechip').classList.toggle('hidden', !GUEST || !guestName);
  $('#mename').textContent = guestName + (S && S.admin ? ' · ' + t('admin') : '');
}
$('#mechip').addEventListener('click', askName);

$('#partyCopy').addEventListener('click', async () => {
  const url = S && S.party && S.party.url;
  if (!url) return;
  try {
    await navigator.clipboard.writeText(url);
  } catch (e) {
    const ta = document.createElement('textarea');
    ta.value = url;
    document.body.appendChild(ta);
    ta.select();
    document.execCommand('copy');
    ta.remove();
  }
  toast(t('link_copied'));
});

// --------------------------------------------------------------- remote

// Remote: panel opened from the Control screen.
const remoteBox = $('#remoteBox');
$('#remoteBtn').addEventListener('click', () => remoteBox.classList.remove('hidden'));
$('#remoteClose').addEventListener('click', () => remoteBox.classList.add('hidden'));
remoteBox.addEventListener('click', (e) => { if (e.target === remoteBox) remoteBox.classList.add('hidden'); });

// Android "back" button (called by the app): first closes the open panel or
// window. Returns false if there was nothing to close.
const BACK_MODALS = ['#rowMenu', '#remoteBox', '#listsBox', '#recentBox', '#listEditBox', '#guestsBox', '#wifiBox'];
window.ytlBack = () => {
  const open = BACK_MODALS.map((s) => $(s)).find((m) => m && !m.classList.contains('hidden'));
  if (open) { open.classList.add('hidden'); return true; }
  // Then, like music apps: the player closes, the other tabs go back to the
  // Queue (the home tab).
  if (view === 'now') { closePlayer(); return true; }
  if (view !== 'queue') { showView('queue'); return true; }
  // On the Queue, like TikTok: a 1st "back" only warns, a 2nd one within
  // 2.5 s leaves (the app goes to the background, the guest leaves the page).
  if (exitArmed()) return false;
  backAt = Date.now();
  toast(t('back_again'));
  syncBack();
  setTimeout(syncBack, EXIT_WINDOW + 50); // the warning is over: "back" warns again
  return true;
};
const EXIT_WINDOW = 2500;
let backAt = 0;
const exitArmed = () => Date.now() - backAt < EXIT_WINDOW;

// Does "back" still have something to do in the page (a window, the player,
// a tab other than the Queue)?
// On the Queue, "back" is needed for the "press again to exit" warning,
// except right after it, so that the 2nd "back" really leaves.
function backNeeded() {
  return view !== 'queue' || !exitArmed() || BACK_MODALS.some((s) => { const m = $(s); return m && !m.classList.contains('hidden'); });
}
let backPushed = false;
let backSent = null;
function syncBack() {
  const need = backNeeded();
  if (native) {
    // Android 13+: the app handles "back" only while the page needs it, so
    // that on the Queue the system shows its "back to home" animation.
    if (need !== backSent && native.setBackHandled) {
      backSent = need;
      try { native.setBackHandled(need); } catch (e) { /* older app */ }
    }
    return;
  }
  // In a browser (party guests): an entry in the history, so that "back"
  // closes the player or goes back to the Queue instead of leaving the page.
  if (need && !backPushed) {
    history.pushState({ ytl: 1 }, '');
    backPushed = true;
  }
}
window.addEventListener('popstate', () => {
  if (native) return;
  backPushed = false;
  if (!window.ytlBack()) { history.back(); return; }
  setTimeout(syncBack, 260); // after the player has slid down
});
BACK_MODALS.forEach((s) => {
  const m = $(s);
  if (m) new MutationObserver(syncBack).observe(m, { attributes: true, attributeFilter: ['class'] });
});

$('#dpad').addEventListener('click', async (e) => {
  const btn = e.target.closest('[data-key]');
  if (!btn) return;
  if (navigator.vibrate) navigator.vibrate(15);
  try { await api('dpad', { key: btn.dataset.key }); } catch (err) { toast(err.message, true); }
});

// ------------------------------------------------------------- settings

// What this person may do: everything for the owner; for a party guest, the
// rights chosen by the host (all of them for an admin).
const RIGHTS = ['add', 'jump', 'playback', 'skip', 'volume', 'reorder', 'remove', 'votes'];
const can = (r) => !GUEST || !!(S && S.rights && S.rights[r]);
const rightsSig = () => RIGHTS.map((r) => (can(r) ? 1 : 0)).join('');

let settingsHold = 0; // during a change, don't overwrite the switch
function renderSettings() {
  const st = S.settings;
  if (!st || Date.now() < settingsHold) return;
  document.querySelectorAll('[data-set]').forEach((el) => {
    const v = st[el.dataset.set];
    if (v === undefined) return;
    if (el.type === 'checkbox') el.checked = !!v; else if (el.value !== v) el.value = v;
  });
}
document.addEventListener('change', (e) => {
  const el = e.target.closest('[data-set]');
  if (!el) return;
  settingsHold = Date.now() + 1500;
  const value = el.type === 'checkbox' ? el.checked : el.value;
  // Language: switch right away, without waiting for the next state.
  if (el.dataset.set === 'lang') {
    try { localStorage.setItem(LANG_KEY, value); } catch (err) { /* private browsing */ }
    setLang(resolveLang(value));
  }
  act('settings', { key: el.dataset.set, value });
});

function renderRights() {
  if (!GUEST) return;
  for (const r of RIGHTS) document.body.classList.toggle('no-' + r, !can(r));
  document.body.classList.toggle('no-next', !can('skip') && !can('votes'));
  $('#limitedHint').classList.toggle('hidden', can('jump') || !can('add'));
  $('#guestRadio').classList.toggle('hidden', !S.radio);
  renderMe();
  const sig = rightsSig();
  if (renderRights.sig !== sig) {
    renderRights.sig = sig;
    if (lastResults.length) { $('#sResults').innerHTML = lastResults.map(resultRow).join(''); setMore(moreToken, moreSeq); }
  }
}

// Skip votes: "2/3" on the next buttons while people vote.
function renderVotes() {
  const v = S.votes || {};
  const txt = v.skip > 0 ? v.skip + '/' + v.need : '';
  document.querySelectorAll('.vbadge').forEach((b) => { b.textContent = txt; b.classList.toggle('hidden', !txt); });
  const label = !can('skip') && can('votes') ? t('vote_skip_aria') : t('next');
  $('#bNext').setAttribute('aria-label', label);
  $('#miniNext').setAttribute('aria-label', label);
}

// Likes: remembered by the browser, to show "already liked".
const LIKED_KEY = 'ytlLiked';
const liked = new Set((() => {
  try { const a = JSON.parse(localStorage.getItem(LIKED_KEY) || '[]'); return Array.isArray(a) ? a : []; } catch (e) { return []; }
})());
async function likeSong(uid) {
  const j = await act('vote/like', { uid });
  if (!j) return;
  liked.add(uid);
  try { localStorage.setItem(LIKED_KEY, JSON.stringify([...liked].slice(-200))); } catch (e) { /* private browsing */ }
  qSig = '';
  renderQueue();
}

// --------------------------------------------- party guests (owner side)

function renderGuests() {
  if (GUEST || !S.party) return;
  const list = S.party.guests || [];
  const online = list.filter((g) => g.online).length;
  const admins = list.filter((g) => g.admin).length;
  $('#guestsSum').textContent = (S.party.on ? (online ? t('guests_sum', { n: online }) : t('guests_sum_none')) : t('guests_sum_off')) +
    (admins ? ' · ' + t('admins_sum', { n: admins }) : '');
  if ($('#guestsBox').classList.contains('hidden')) return;
  const sig = JSON.stringify(list);
  if (sig === renderGuests.sig) return;
  renderGuests.sig = sig;
  $('#guestList').innerHTML = list.length ? list.map((g) =>
    '<div class="row grow"><div class="txt"><div class="t">' + esc(g.name) + '</div>' +
    '<div class="a">' + (g.online ? '<span class="gdot"></span>' + esc(t('guest_online')) : esc(t('guest_left'))) + '</div></div>' +
    '<label class="tpill"><input type="checkbox" data-admin="' + esc(g.id) + '"' + (g.admin ? ' checked' : '') + '>' +
    icon('star') + '<span>' + esc(t('admin')) + '</span></label></div>').join('')
    : '<p class="hint">' + esc(t(S.party.on ? 'guests_none' : 'guests_party_off')) + '</p>';
}
$('#guestsBtn').addEventListener('click', () => { renderGuests.sig = ''; $('#guestsBox').classList.remove('hidden'); renderGuests(); renderSettings(); });
$('#guestsClose').addEventListener('click', () => $('#guestsBox').classList.add('hidden'));
$('#guestsBox').addEventListener('click', (e) => { if (e.target.id === 'guestsBox') $('#guestsBox').classList.add('hidden'); });
$('#guestList').addEventListener('change', async (e) => {
  const box = e.target.closest('[data-admin]');
  if (!box) return;
  e.stopPropagation();
  const j = await act('guests/admin', { id: box.dataset.admin, on: box.checked });
  if (!j) box.checked = !box.checked;
  renderGuests.sig = '';
});

if (native && native.share) $('#partyShare').classList.remove('hidden');
$('#partyShare').addEventListener('click', () => {
  const url = S && S.party && S.party.url;
  if (!url || !native) return;
  native.share(t('share_party_text', { url }));
});

// ------------------------------------------------------------ playlists

function renderLists() {
  const lists = (S && S.lists) || [];
  $('#listsList').innerHTML = lists.length
    ? lists.map((l) =>
      '<div class="row" data-id="' + esc(l.id) + '"><div class="txt"><div class="t">' + esc(l.name) + '</div>' +
      '<div class="a">' + esc(t(l.count > 1 ? 'n_videos' : 'n_videos_one', { n: l.count })) + '</div></div>' +
      '<div class="acts"><button class="btn small" type="button" data-l="add">' + esc(t('add')) + '</button>' +
      '<button class="btn ghost small" type="button" data-l="replace">' + esc(t('replace')) + '</button>' +
      '<button class="ib" type="button" data-l="edit" aria-label="' + esc(t('edit_playlist')) + '">' + icon('edit') + '</button></div></div>').join('')
    : '<div class="hint">' + esc(t('no_saved_lists')) + '</div>';
}
$('#qLists').addEventListener('click', () => { renderLists(); $('#listsBox').classList.remove('hidden'); });
$('#listsClose').addEventListener('click', () => $('#listsBox').classList.add('hidden'));
$('#listsBox').addEventListener('click', (e) => { if (e.target.id === 'listsBox') $('#listsBox').classList.add('hidden'); });
$('#listSaveForm').addEventListener('submit', async (e) => {
  e.preventDefault();
  const name = $('#listName').value.trim();
  if (!name) { toast(t('playlist_name_needed'), true); return; }
  const j = await act('lists/save', { name });
  if (j) { $('#listName').value = ''; await poll(); renderLists(); }
});
$('#listsList').addEventListener('click', async (e) => {
  const btn = e.target.closest('[data-l]');
  if (!btn) return;
  const id = btn.closest('.row').dataset.id;
  const what = btn.dataset.l;
  if (what === 'edit') { openListEdit(id); return; }
  const j = await act('lists/load', { id, replace: what === 'replace' });
  if (j) { $('#listsBox').classList.add('hidden'); showView('queue'); }
});

// ------------------------------------------------ editing a saved playlist

let leId = '';
let leVideos = []; // videos of the playlist; each row keeps its old position (data-o)
async function openListEdit(id) {
  let j;
  try { j = await api('lists/get', { id }); } catch (err) { toast(err.message, true); return; }
  leId = id;
  leVideos = j.videos;
  $('#leName').value = j.name;
  $('#leList').innerHTML = leVideos.map((v, i) =>
    '<div class="row up" data-o="' + i + '"><div class="handle" aria-label="' + esc(t('move_aria')) + '">' + icon('drag') + '</div>' +
    '<img class="th" loading="lazy" alt="" src="' + thumb(v.videoId) + '">' +
    '<div class="txt"><div class="t">' + esc(v.title || t('youtube_video')) + '</div><div class="a">' + esc(v.author || '') + '</div></div>' +
    '<button class="ib" type="button" data-le="remove" aria-label="' + esc(t('remove')) + '">' + icon('close') + '</button></div>').join('');
  $('#listEditBox').classList.remove('hidden');
}
const closeListEdit = () => $('#listEditBox').classList.add('hidden');
$('#leClose').addEventListener('click', closeListEdit);
$('#listEditBox').addEventListener('click', (e) => { if (e.target.id === 'listEditBox') closeListEdit(); });
$('#leList').addEventListener('click', (e) => {
  const b = e.target.closest('[data-le="remove"]');
  if (!b) return;
  const r = b.closest('.row');
  r.classList.add('leaving');
  setTimeout(() => r.remove(), 170);
});
$('#leSave').addEventListener('click', async () => {
  const order = [...document.querySelectorAll('#leList .row:not(.leaving)')].map((r) => Number(r.dataset.o));
  const j = await act('lists/edit', { id: leId, name: $('#leName').value.trim(), order });
  if (j) { closeListEdit(); await poll(); renderLists(); }
});
$('#leDelete').addEventListener('click', async () => {
  if (!confirm(t('delete_list_confirm'))) return;
  if (await act('lists/delete', { id: leId })) { closeListEdit(); await poll(); renderLists(); }
});
// Reorder with the handle, like the queue (the rows only move in the page).
(function sortable(list) {
  let held = null;
  list.addEventListener('pointerdown', (e) => {
    const h = e.target.closest('.handle');
    if (!h) return;
    e.preventDefault();
    held = { row: h.closest('.row'), id: e.pointerId };
    held.row.classList.add('dragging');
    try { h.setPointerCapture(e.pointerId); } catch (err) { /* ignored */ }
  });
  list.addEventListener('pointermove', (e) => {
    if (!held || e.pointerId !== held.id) return;
    e.preventDefault();
    const br = list.getBoundingClientRect();
    if (e.clientY < br.top + 50) list.scrollBy(0, -10);
    else if (e.clientY > br.bottom - 50) list.scrollBy(0, 10);
    const el = document.elementFromPoint(e.clientX, e.clientY);
    const over = el && el.closest('#leList .row');
    if (!over || over === held.row) return;
    const rect = over.getBoundingClientRect();
    const mid = rect.top + rect.height / 2;
    const overIsAbove = !!(over.compareDocumentPosition(held.row) & Node.DOCUMENT_POSITION_FOLLOWING);
    if (overIsAbove && e.clientY < mid) list.insertBefore(over, held.row.nextSibling);
    else if (!overIsAbove && e.clientY > mid) list.insertBefore(over, held.row);
  });
  const end = (e) => {
    if (!held || e.pointerId !== held.id) return;
    held.row.classList.remove('dragging');
    held = null;
  };
  list.addEventListener('pointerup', end);
  list.addEventListener('pointercancel', end);
})($('#leList'));

// -------------------------------------------------------- technical log

$('#logBtn').addEventListener('click', async () => {
  const box = $('#logBox');
  try {
    const r = await fetch('/api/log', { cache: 'no-store' });
    box.value = (await r.text()) || t('log_empty');
  } catch (e) {
    box.value = t('log_read_failed', { msg: e.message });
  }
  box.classList.remove('hidden');
  $('#logCopy').classList.remove('hidden');
  box.scrollTop = box.scrollHeight;
});
$('#logCopy').addEventListener('click', async () => {
  const box = $('#logBox');
  try {
    await navigator.clipboard.writeText(box.value);
  } catch (e) {
    box.select();
    document.execCommand('copy');
  }
  toast(t('log_copied'));
});

// ----------------------------------------------------------- app only

function checkBattery() {
  if (!native) return;
  let exempt = true;
  try { exempt = native.isBatteryExempt(); } catch (e) { /* ignored */ }
  $('#battery').classList.toggle('hidden', !!exempt);
}
$('#batteryBtn').addEventListener('click', () => { if (native) native.requestBatteryExempt(); });
if (native) {
  try { $('#ver').textContent = native.appVersion(); } catch (e) { /* ignored */ }
}

// Thumbnail not found (no Internet…): hide it cleanly.
document.addEventListener('error', (e) => {
  if (e.target && e.target.tagName === 'IMG') e.target.style.visibility = 'hidden';
}, true);
document.addEventListener('load', (e) => {
  if (e.target && e.target.tagName === 'IMG') e.target.style.visibility = '';
}, true);

window.ytlResume = () => { schedule(0); checkBattery(); };
document.addEventListener('visibilitychange', () => { if (!document.hidden) schedule(0); });

// ---------------------------------------------------------------- start

applyI18n();
syncBack();
if (GUEST) {
  renderMe();
  if (!guestKey) showClosed();
  else if (!guestName) askName();
}
poll();
