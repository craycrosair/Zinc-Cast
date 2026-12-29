{
const $ = (q, r = document) => r.querySelector(q), $$ = (q, r = document) => [...r.querySelectorAll(q)];
const app = $('#app'), root = document.documentElement;
const I = (n) => `<svg class="i i-${n}" viewBox="0 0 24 24" aria-hidden="true">${ICONS[n].map(([d, k]) => `<path d="${d}"${k === 'fill' ? ' fill="currentColor" stroke="none"' : ''}/>`).join('')}</svg>`;
const esc = (s) => String(s).replace(/[&<>"']/g, (c) => `&#${c.charCodeAt(0)};`);
const clock = (s) => { s = Math.max(0, Math.round(s)); const h = Math.floor(s / 3600), m = Math.floor(s / 60) % 60, x = String(s % 60).padStart(2, '0'); return h ? `${h}:${String(m).padStart(2, '0')}:${x}` : `${m}:${x}`; };
const pic = (s, p = 0.3, inner = '') => `<span class="pic"><canvas data-s="${s}" data-p="${p}"></canvas>${inner}</span>`;
const clamp = (v, a, b) => Math.min(b, Math.max(a, v));

// ---------------------------------------------------------------- placeholder content
const series = 'Harbour Lights';
const V = [
  { id: 'v1', t: 'Harbour Lights S1 E1', s: 'harbour', dur: 1321, at: 1321, kind: 'MKV', series, ep: 'Season 1, episode 1' },
  { id: 'v2', t: 'Harbour Lights S1 E2', s: 'harbour', dur: 1334, at: 299, kind: 'MKV', series, ep: 'Season 1, episode 2' },
  { id: 'v3', t: 'Harbour Lights S1 E3', s: 'harbour', dur: 1298, at: 0, kind: 'MKV', series, ep: 'Season 1, episode 3' },
  { id: 'v4', t: 'The Long Road South', s: 'road', dur: 6480, at: 2710, kind: 'MP4', folder: 'Movies' },
  { id: 'v5', t: 'Ridge walk at sunrise', s: 'ridge', dur: 492, at: 0, kind: 'MP4', folder: 'Camera' },
  { id: 'v6', t: 'Night market', s: 'market', dur: 247, at: 0, kind: 'MP4', folder: 'Camera' },
  { id: 'v7', t: 'Fox in the monsoon forest', s: 'forest', dur: 3120, at: 0, kind: 'MKV', folder: 'Movies' },
  { id: 'v8', t: 'The Blue Line', s: 'train', dur: 5540, at: 0, kind: 'MP4', folder: 'Download' },
  { id: 'v9', t: 'Grandmother’s sambar', s: 'kitchen', dur: 731, at: 0, kind: 'MP4', folder: 'Camera' },
  { id: 'v10', t: 'Red Orbit', s: 'planet', dur: 7020, at: 0, kind: 'MKV', folder: 'Movies' },
];
const C = [
  ['k1', 'Coast News', 'news', 'Evening bulletin', 'Weather and tides', 0.62, 'News', '#1f5c93', 1], ['k2', 'Arena One', 'pitch', 'Red against White', 'After the match', 0.4, 'Sports', '#2c7a40', 1],
  ['k3', 'Cine Reel', 'road', 'The Long Road South', 'Red Orbit', 0.25, 'Movies', '#b1431f', 1], ['k4', 'Wild Planet', 'forest', 'Fox families', 'Deep water', 0.8, 'Documentary', '#3d6b4d', 1],
  ['k5', 'Tasty TV', 'kitchen', 'One pot, ten ways', 'Street food', 0.1, 'Lifestyle', '#a77722', 1], ['k6', 'Night Line', 'market', 'City after dark', 'Late talk', 0.55, 'Entertainment', '#7b2f56', 1],
  ['k7', 'Space Now', 'planet', 'Landing day', 'Star maps', 0.33, 'Documentary', '#3b3a78', 0], ['k8', 'Rail & Road', 'train', 'Bridges of the north', 'Mountain lines', 0.7, 'Documentary', '#1d5fa8', 0],
  ['k9', 'Harbour 24', 'harbour', 'Live from the pier', 'Live from the pier', 0.5, 'News', '#27456b', 0], ['k10', 'Summit', 'ridge', 'High paths', 'Snow school', 0.15, 'Sports', '#71607f', 0],
].map(([id, t, s, now, next, prog, group, col, fav]) => ({ id, t, s, now, next, prog, group, col, fav: !!fav, live: true }));
const W = [{ id: 'w1', t: 'Night ferry, episode 4', s: 'harbour', dur: 2655, at: 0, web: 'loftfilm.example', q: '1080p' }, { id: 'w2', t: 'Trailer', s: 'planet', dur: 94, at: 0, web: 'loftfilm.example', q: '720p' }];
const SITES = [['Loftfilm', '#6b2c4f'], ['Kinobox', '#1f6f78'], ['Playhouse', '#b1431f'], ['Open Reel', '#35503a'], ['Lecture hall', '#2d4a86'], ['Short cuts', '#8a6418']];
const M = [['Copper Tide', 'Lina Mar', 'c1', 214], ['Slow Tram', 'The Kerbs', 'c2', 187], ['Ember Season', 'Aru', 'c3', 243], ['Fern', 'Aru', 'c4', 201], ['Blueprint', 'North Yard', 'c5', 176], ['Brass Morning', 'Lina Mar', 'c6', 229]].map(([t, a, s, dur], i) => ({ id: 'm' + i, t, a, s, dur, at: 0, music: true }));
const P = ['ridge', 'market', 'forest', 'harbour', 'kitchen', 'train', 'road', 'planet', 'pitch'].map((s, i) => ({ id: 'p' + i, t: 'Photo ' + (i + 1), s, p: 0.15 + i * 0.08, photo: true }));
const find = (id) => [...V, ...C, ...W, ...M, ...P].find((x) => x.id === id);
const TVS = [['tv1', 'Living room TV', 'LG, DLNA'], ['tv2', 'Bedroom', 'Chromecast']];
const SUBS = ['Off', 'English', 'Malayalam', 'Hindi'], AUD = ['Japanese', 'English', 'Hindi'];
const LINES = { English: ['The light is out again.', 'Then someone rowed there.', 'Nobody rows there at night.', 'Look at the water.'], Malayalam: ['വിളക്ക് വീണ്ടും അണഞ്ഞു.', 'ആരോ അവിടേക്ക് തുഴഞ്ഞു.', 'രാത്രി ആരും പോകാറില്ല.', 'വെള്ളത്തിലേക്ക് നോക്കൂ.'], Hindi: ['बत्ती फिर बुझ गई।', 'कोई वहाँ नाव से गया।', 'रात में वहाँ कोई नहीं जाता।', 'पानी को देखो।'] };

// ---------------------------------------------------------------- state
const S = { screen: 'home', tv: 'tv1', now: null, vol: 31, mute: false, sub: 'English', audio: 'Japanese', rate: 1, wait: null, note: '', lost: false, slow: false, scrub: null, sleep: '', queue: ['v3'], pivot: 'Videos', group: 'Favourites', folder: 'All', site: null, found: false, tapPlays: true, taps: 0, last: null, theme: 'auto', left: false, calm: matchMedia('(prefers-reduced-motion:reduce)').matches, ads: true, step: 10, sync: 0 };
// What the made-up TV really shows. The phone changes S at once; the TV follows and answers.
const T = { it: null, pos: 0, playing: false, vol: 31, mute: false, sub: 'English', audio: 'Japanese' };
let phone = null; // the film in the player on this phone
const tvName = () => TVS.find((t) => t[0] === S.tv)?.[1] || '';
const nextUp = () => { const n = S.now; if (!n || !n.it.dur) return null; const s = n.it.series && inSeries(n.it), i = s ? s.indexOf(n.it) : -1; return (s && s[i + 1]) || (S.queue.length && find(S.queue[0]) !== n.it ? find(S.queue[0]) : null); };
const epName = (v) => (v.series ? `${v.series}, ${v.ep.split(', ')[1]}` : v.t);
const inSeries = (v) => V.filter((x) => x.series === v.series);

// ---------------------------------------------------------------- pictures
const paintPic = (c) => { const w = c.clientWidth, h = c.clientHeight; if (!w) return; const k = Math.min(devicePixelRatio || 1, 2); c.width = w * k; c.height = h * k; SCENES.draw(c.getContext('2d'), c.dataset.s, c.width, c.height, +c.dataset.p, 3); };
const hydrate = (r) => requestAnimationFrame(() => $$('canvas[data-s]', r).forEach(paintPic));
const cap = (sub, pos) => (LINES[sub] && Math.floor(pos / 4) % 3 !== 2 ? LINES[sub][Math.floor(pos / 4) % 4] : '');

// ---------------------------------------------------------------- screens
const view = $('#view');
view.innerHTML = ['home', 'browser', 'live', 'library', 'settings', 'find'].map((n) => `<div class="screen" id="s-${n}"></div>`).join('');
const barOf = (v) => (v.at > 5 ? `<span class="bar"><i style="width:${clamp(v.at / v.dur * 100, 2, 100)}%"></i></span>` : '');
const vidCard = (v, cls = 'vid') => `<div class="${cls}" data-id="${v.id}"><button class="press" data-a="play:${v.id}" data-hold="more:${v.id}" aria-label="Play ${esc(v.t)}. Hold for more">${pic(v.s, 0.12 + (v.id.charCodeAt(1) % 7) * 0.11, `<span class="len num">${clock(v.dur)}</span>${barOf(v)}`)}</button><div class="meta"><div><b>${esc(v.t)}</b><span class="sub">${v.at > 5 && v.at < v.dur ? clock(v.dur - v.at) + ' left' : v.at >= v.dur ? 'Watched' : v.kind || v.q}</span></div></div></div>`;
const chTile = (c) => `<button class="ch press" data-a="play:${c.id}" data-id="${c.id}">${pic(c.s, c.prog, `<span>${esc(c.t)}</span>`)}<span class="sub cut">${esc(c.now)}</span></button>`;

const draw = {
  home() {
    const n = S.now, v = n ? n.it : V[1], hot = !!n;
    return `<button class="ib" id="gear" data-a="go:settings" aria-label="Settings">${I('gear')}</button>
    <div id="hero" class="${hot ? 'hot' : ''}"><canvas data-s="${v.s}" data-p="${v.live ? v.prog : (n ? n.pos : v.at) / v.dur || 0.2}"></canvas><div class="shade"></div>
      <div class="words"><h1>${esc(v.series || v.t)}</h1><p>${hot ? `On ${tvName()} now` : `${v.ep}, ${clock(v.dur - v.at)} left`}</p><div class="line"><i id="heroline" style="width:${(v.live ? v.prog : (n ? n.pos : v.at) / v.dur) * 100}%"></i></div>
      <div class="go">${hot ? `<button class="pill tv press" data-a="remote">${I('remote')}Open remote</button><button class="pill quiet press" data-a="toggle" id="heropp"></button>` : `<button class="pill ${S.tv ? 'tv' : ''} press" data-a="resume:${v.id}">${I('play')}Resume${S.tv ? ' on TV' : ''}</button><button class="pill quiet press" data-a="over:${v.id}">Start over</button>`}</div></div></div>
    <div class="sec"><h2>Your channels</h2></div><div class="row wall chrow">${C.filter((c) => c.fav).map(chTile).join('')}</div>
    <div class="sec"><h2>Carry on watching</h2></div><div class="row">${[V[3], V[2], V[4], V[5]].map((x) => vidCard(x, 'vid card')).join('')}</div>
    <div class="sec"><h2>Your sites</h2></div><div class="row">${SITES.map(siteTile).join('')}</div>`;
  },
  browser() {
    if (!S.site) return `<div class="top"><h1>Browser</h1><button class="ib" data-a="history" aria-label="History">${I('clock')}</button></div><div class="sites">${SITES.map(siteTile).join('')}<button class="tile press" data-a="editsites"><span class="logo site" style="background:var(--plate2);color:var(--ink)">${I('plus')}</span>Add</button></div><p class="sub pad" style="padding-top:22px">Open a site and play its video. Zinc Cast finds the film behind it and leaves the ads out.</p>`;
    const [n, col] = SITES[S.site - 1];
    return `<div class="page"><div class="mast" style="background:${col};padding-top:66px"><span>${n}</span></div><button class="vp" data-a="pagevideo" aria-label="Play the video in the page"><canvas data-s="harbour" data-p=".55"></canvas><span class="big">${I('play')}</span></button><div class="txt"><h2>Night ferry, episode 4</h2><p>The last boat leaves without its captain. A placeholder page, drawn for this preview.</p><i class="g"></i><i class="g" style="width:88%"></i><i class="g" style="width:94%"></i><h2 style="font-size:20px;padding-top:10px">More episodes</h2>${[5, 6, 7].map((e) => `<div style="display:grid;grid-template-columns:120px 1fr;gap:12px;align-items:center"><canvas data-s="harbour" data-p=".${e}" style="aspect-ratio:16/9;border-radius:4px"></canvas><span>Episode ${e}</span></div>`).join('')}</div></div>`;
  },
  live() {
    const groups = ['Favourites', 'All', ...new Set(C.map((c) => c.group))];
    const g = S.group, l = g === 'Favourites' ? C.filter((c) => c.fav) : g === 'All' ? C : C.filter((c) => c.group === g);
    return `<div class="top"><h1>Live TV</h1><button class="ib" data-a="findopen:channels" aria-label="Search channels">${I('search')}</button><button class="ib" data-a="playlists" aria-label="Playlists">${I('more')}</button></div>
    <div class="row chips" role="tablist">${groups.map((x) => `<button class="chip press ${x === g ? 'on' : ''}" role="tab" aria-selected="${x === g}" data-a="group:${x}">${x}</button>`).join('')}</div>
    ${g === 'Favourites' ? `<div class="wall">${l.map(chTile).join('')}</div><div class="sec"><h2>Watched lately</h2></div><div class="list">${[C[6], C[8]].map(chRow).join('')}</div>` : `<div class="list">${l.map(chRow).join('') || ''}</div>`}`;
  },
  library() {
    const p = S.pivot, head = `<div class="top"><div class="pivot" role="tablist">${['Videos', 'Music', 'Photos'].map((x) => `<button role="tab" aria-selected="${x === p}" data-a="pivot:${x}">${x}</button>`).join('')}</div><button class="ib" data-a="libmore" aria-label="Sort, queue and search">${I('more')}</button></div>`;
    if (p === 'Music') return `${head}<div class="row chips">${['Songs', 'Albums', 'Artists', 'Playlists'].map((x, i) => `<button class="chip press ${i ? '' : 'on'}" data-a="say:${x} opens here in the app">${x}</button>`).join('')}</div><div class="pad" style="display:flex;gap:10px;padding-bottom:8px"><button class="pill press" data-a="play:m0">${I('play')}Play all</button><button class="pill quiet press" data-a="play:m2">Shuffle</button></div><div class="list">${M.map((m) => `<div class="li" data-id="${m.id}"><button data-a="play:${m.id}" data-hold="more:${m.id}"><span class="pic" style="width:52px;aspect-ratio:1;border-radius:12px"><canvas data-s="${m.s}" data-p="0"></canvas></span><span><b>${m.t}</b><br><span class="sub">${m.a}, ${clock(m.dur)}</span></span></button></div>`).join('')}</div>`;
    if (p === 'Photos') return `${head}<div class="pad" style="display:flex;gap:10px;padding-bottom:14px"><button class="pill ${S.tv ? 'tv' : ''} press" data-a="play:p0">${I('play')}Slideshow${S.tv ? ' on TV' : ''}</button><button class="pill quiet press" data-a="say:Android’s own photo picker opens here">${I('plus')}Add</button></div><div class="sq">${P.map((x) => `<button class="press" data-a="play:${x.id}" aria-label="${x.t}">${pic(x.s, x.p)}</button>`).join('')}</div>`;
    const f = S.folder, l = V.filter((v) => !v.series && (f === 'All' || v.folder === f));
    return `${head}<div class="row chips">${['All', 'Camera', 'Movies', 'Download'].map((x) => `<button class="chip press ${x === f ? 'on' : ''}" data-a="folder:${x}">${x}</button>`).join('')}</div>
    <div class="grid">${f === 'All' || f === 'Movies' ? `<button class="fold press" data-a="series"><span>${pic('harbour', 0.22)}</span><span><b>${series}</b><br><span class="sub">3 episodes, next is episode 2</span></span>${I('chevright')}</button>` : ''}${l.map((v) => vidCard(v)).join('')}</div>`;
  },
  settings() {
    const sw = (t, s, k) => `<button class="opt" style="grid-template-columns:1fr auto;padding-left:14px" role="switch" aria-checked="${!!S[k]}" data-a="switch:${k}"><span><b>${t}</b><span class="sub">${s}</span></span><span class="sw"></span></button>`;
    const sec = (t, x) => `<div class="sec" style="padding-left:14px"><h2>${t}</h2></div><div style="background:var(--plate);border-radius:22px;padding:4px">${x}</div>`;
    return `<div class="top"><button class="ib" data-a="go:home" aria-label="Back" style="margin-left:-12px">${I('back')}</button><h1>Settings</h1></div><div style="padding:0 12px">
    <div style="background:var(--plate);border-radius:22px;padding:4px">${sw('A tap plays at once', 'On the TV when one is chosen. Off: ask every time.', 'tapPlays') + sw('Block ads', 'Ads and trackers in the browser', 'ads') + sw('Left-handed', 'Mirrors the remote', 'left')}</div>
    ${sec('Look', `<div class="row" style="padding:10px;gap:8px">${[['auto', 'System'], ['dark', 'Dark'], ['light', 'Light']].map(([k, t]) => `<button class="chip press ${S.theme === k ? 'on' : ''}" data-a="theme:${k}">${t}</button>`).join('')}</div>`)}
    <button class="opt" style="margin-top:22px;background:var(--plate);grid-template-columns:1fr auto;padding-left:18px" data-a="moreset"><span><b>More settings</b><span class="sub">Skipping, subtitles, motion, backup, about</span></span>${I('chevright')}</button></div>`;
  },
  find() {
    const q = ($('#q')?.value || '').trim().toLowerCase(), hit = (t) => !q || t.toLowerCase().includes(q);
    const vs = V.filter((v) => hit(v.t)).slice(0, q ? 4 : 2), cs = C.filter((c) => hit(c.t + ' ' + c.now)).slice(0, q ? 4 : 2), ss = SITES.filter(([n]) => q && hit(n)), ms = M.filter((m) => q && hit(m.t + m.a)).slice(0, 2);
    const li = (a, id, p, b, s) => `<button class="opt" data-a="${a}"${id ? ` data-id="${id}"` : ''}>${p}<span class="cut"><b class="cut">${esc(b)}</b><span class="sub">${esc(s)}</span></span></button>`;
    return `<div class="top"><h1>Search</h1><button class="ib" data-a="go:home" aria-label="Close search">${I('x')}</button></div><div style="padding:0 10px">${vs.map((v) => li('play:' + v.id, v.id, pic(v.s, 0.3), v.t, 'On this phone')).join('')}${ms.map((v) => li('play:' + v.id, v.id, pic(v.s, 0), v.t, v.a)).join('')}${cs.map((c) => li('play:' + c.id, c.id, pic(c.s, c.prog), c.t, 'Live: ' + c.now)).join('')}${ss.map(([n]) => li('site:' + (SITES.findIndex((x) => x[0] === n) + 1), '', I('globe'), n, 'Your site')).join('')}${q ? li('site:1', '', I('search'), `Search the web for “${q}”`, 'Opens in the browser') : ''}</div>`;
  },
};
const siteTile = ([n, col], i) => `<button class="tile press" data-a="site:${i + 1}" data-hold="editsites"><span class="logo site" style="background:${col}">${n[0]}</span><span>${n}</span></button>`;
const chRow = (c) => `<div class="li" data-id="${c.id}"><button data-a="play:${c.id}"><span class="logo" style="background:${c.col}">${c.t.split(' ').map((w) => w[0]).join('')}</span><span class="cut"><b>${esc(c.t)}</b><br><span class="sub">${esc(c.now)}</span><span class="line" style="display:block"><i style="width:${c.prog * 100}%"></i></span></span></button><button class="ib" data-a="fav:${c.id}" aria-label="${c.fav ? 'Remove from' : 'Add to'} favourites" aria-pressed="${c.fav}">${I(c.fav ? 'starfill' : 'star')}</button></div>`;

const render = (n = S.screen) => { const e = $('#s-' + n), y = e.scrollTop; e.innerHTML = draw[n](); e.scrollTop = y; hydrate(e); mark(); };
const go = (n) => { if (n === 'home') { S.taps = 0; S.counting = true; } const same = S.screen === n; S.screen = n; $$('.screen').forEach((e) => { const on = e.id === 's-' + n; e.classList.toggle('on', on); e.inert = !on; }); render(n); if (same) $('#s-' + n).scrollTo({ top: 0, behavior: 'smooth' }); dock(); };
const mark = () => $$('[data-id]').forEach((e) => e.classList.toggle('ontv', !!S.now && S.now.it.id === e.dataset.id));

// ---------------------------------------------------------------- dock
const RING = `<svg class="ring" viewBox="0 0 72 72" aria-hidden="true"><defs><linearGradient id="heat" x1="1" x2="0"><stop offset="0" stop-color="#ffd98a"/><stop offset=".35" stop-color="#f9a04b"/><stop offset=".7" stop-color="#e4572b"/><stop offset="1" stop-color="#8e2f5c"/></linearGradient></defs><circle class="bg" cx="36" cy="36" r="33" pathLength="100"/><circle class="fg" cx="36" cy="36" r="33" pathLength="100" stroke-dasharray="100 100" stroke-dashoffset="100"/></svg>`;
$('#dock').innerHTML = `<div id="ctx"></div><nav id="bar" aria-label="Main">${tab('home', 'Home', 'home')}${tab('browser', 'Browser', 'browser')}<button id="knob" data-a="knob">${RING}<span class="metal">${I('tv')}</span></button>${tab('live', 'Live TV', 'live')}${tab('library', 'Library', 'library')}<span id="where"></span></nav>`;
function tab(k, t, i) { return `<button class="tab press" data-a="go:${k}" data-tab="${k}">${I(i)}<span>${t}</span></button>`; }
let ctxKey = '';
const dock = () => {
  $$('.tab').forEach((e) => { const on = e.dataset.tab === S.screen; on ? e.setAttribute('aria-current', 'page') : e.removeAttribute('aria-current'); });
  const b = $('[data-tab=browser]'); b.querySelector('.dot')?.remove(); if (S.site && S.screen !== 'browser') b.insertAdjacentHTML('beforeend', '<i class="dot"></i>');
  const k = $('#knob'); k.classList.toggle('on', !!S.tv); k.classList.toggle('wait', !!S.wait);
  k.setAttribute('aria-label', S.now ? `Open the remote for ${tvName()}` : S.tv ? `${tvName()} is ready. Change where things play` : 'Choose a TV');
  $('#where').textContent = S.tv ? tvName().replace(' TV', '') : 'This phone'; $('#where').classList.toggle('on', !!S.now);
  // One row above the bar. The browser may add the video it found.
  const n = S.now, sc = S.screen; let key, html = '';
  const field = `<label class="field">${I('search')}<input id="q" type="search" enterkeyhint="search" autocomplete="off" placeholder="Search your things or the web" aria-label="Search your videos, channels or the web"></label>`;
  if (sc === 'home' || sc === 'find') { key = 'field'; html = field; }
  else if (sc === 'browser') {
    key = 'b' + S.site + S.found + (n ? n.it.id : '');
    if (S.site && S.found && !(n && n.it.web)) html += `<div class="strip"><button data-a="foundlist" aria-label="All videos found">${pic('harbour', 0.55)}</button><button class="t" data-a="foundlist"><b class="cut">Night ferry, episode 4</b><span class="sub cut">1080p, 1 more, 3 ads left out</span></button><button class="pill ${S.tv ? 'tv' : ''} press" data-a="play:w1">${I('play')}${S.tv ? 'TV' : 'Play'}</button></div>`;
    html += S.site ? `<div class="field addr"><button class="ib" data-a="site:0" aria-label="Back">${I('back')}</button><button class="host cut" data-a="say:The address opens here for editing">${SITES[S.site - 1][0].toLowerCase().replace(' ', '')}.example</button><button class="ib" data-a="pagemenu" aria-label="Page menu">${I('more')}</button></div>` : field.replace('Search your things or the web', 'Search or type an address');
  } else if (n) { key = 's' + n.it.id; html = `<div class="strip"><button data-a="remote" aria-label="Open remote"><span class="pic"><canvas id="mini"></canvas></span></button><button class="t" data-a="remote"><b class="cut">${esc(epName(n.it))}</b><span class="state cut"></span></button>${n.it.live ? `<button class="ib" data-a="chan:-1" aria-label="Previous channel">${I('prev')}</button><button class="ib" data-a="chan:1" aria-label="Next channel">${I('next')}</button>` : `<button class="ib" data-a="toggle" id="spp"></button>`}</div>`; }
  else key = 'none';
  if (key !== ctxKey) { ctxKey = key; const val = $('#q')?.value; $('#ctx').innerHTML = html; if (val && $('#q')) $('#q').value = val; hydrate($('#ctx')); }
  sync();
};

// ---------------------------------------------------------------- remote
$('#remote').innerHTML = `<div class="rt"><button class="ib" data-a="close" aria-label="Close the remote">${I('down')}</button><button class="name" data-a="where"><span class="cut" id="rtv"></span><small id="rst" role="status"></small></button><span style="width:48px"></span></div>
<div class="shot"><div class="set"><canvas id="rc"></canvas><span class="cap"></span><span class="big num"></span><span class="lvl"><i></i><b class="num"></b></span><div class="off" hidden></div></div></div>
<div class="rn"><div><h2 id="rti"></h2><p class="sub cut" id="rsu"></p></div><button class="pill quiet press" data-a="nextitem" id="b-next"></button></div>
<div class="time" id="rtime" tabindex="0" role="slider" aria-label="Place in the video"><span class="tr"><i></i></span><span class="th"></span></div><div class="tt num"><span id="ta"></span><span id="tb"></span></div>
<div class="deck"><div class="side"><button class="cb press" data-a="subs" id="b-sub">${I('subs')}<span>Subtitles</span></button><button class="cb press" data-a="rmore" id="b-more">${I('more')}<span>More</span></button></div>
<div id="dial" role="group" aria-label="Remote. Turn the ring to scrub"><span class="tick"></span><button class="z up" data-a="vol:2" aria-label="Volume up">${I('plus')}<small>Volume</small></button><button class="z lf" data-a="skip:-1" id="zl"></button><button class="z rg" data-a="skip:1" id="zr"></button><button class="z dn" data-a="vol:-2" aria-label="Volume down">${I('minus')}</button><button id="core" data-a="toggle"><svg class="ring" viewBox="0 0 72 72" aria-hidden="true"><circle class="fg" cx="36" cy="36" r="33" pathLength="100"/></svg><span class="metal"></span></button></div>
<div class="side"><button class="cb press" data-a="audio" id="b-aud">${I('audio')}<span>Audio</span></button><button class="cb press stop" data-a="stop">${I('stop')}<span>Stop</span></button></div></div>`;
const R = $('#remote'), set = (e, t) => { if (e && e.textContent !== t) e.textContent = t; };
const swap = (e, k, h) => { if (e && e.dataset.k !== k) { e.dataset.k = k; e.innerHTML = h; } };

const stateText = () => { const n = S.now; if (!n) return ''; if (S.lost) return 'Connection lost'; if (n.starting) return `Starting on ${tvName()}`; if (S.wait) return S.wait; if (S.note) return S.note; return n.playing ? (n.it.live ? 'Live' : 'Playing') : 'Paused'; };
const sync = () => {
  const n = S.now, k = $('#knob'); const pos = n ? S.scrub ?? n.pos : 0, f = n ? (n.it.live ? n.it.prog : n.it.photo ? 1 : pos / n.it.dur) : 0;
  $('.fg', k).style.strokeDashoffset = S.wait || (n && n.starting) ? '' : 100 - f * 100; k.classList.toggle('wait', !!(S.wait || (n && n.starting)));
  set($('.strip .state'), n ? `${stateText()}${S.note || S.wait || S.lost ? '' : ' on ' + tvName()}` : '');
  for (const e of [$('#spp'), $('#heropp')]) if (e && n) { swap(e, n.playing ? 'p' : 'r', I(n.playing ? 'pause' : 'play') + (e.id === 'heropp' ? (n.playing ? 'Pause' : 'Play') : '')); e.setAttribute('aria-label', n.playing ? 'Pause' : 'Play'); }
  if ($('#heroline') && n) $('#heroline').style.width = f * 100 + '%';
  root.style.setProperty('--glow', T.it && T.playing ? { harbour: '#2f6ea8', road: '#d9703a', ridge: '#c98a62', market: '#c2405a', forest: '#6f9a70', train: '#3f8f96', news: '#2a6ba6', pitch: '#3c9a52', planet: '#a84a34', kitchen: '#c99a55' }[T.it.s] || '#a8562f' : 'transparent');
  if (!n) return;
  const live = n.it.live, still = live || n.it.photo;
  set($('#rtv'), tvName()); set($('#rst'), stateText()); $('#rst').className = S.lost ? '' : 'hot';
  set($('#rti'), n.it.series || n.it.t); set($('#rsu'), live ? n.it.now : n.it.ep || (n.it.web ? 'From ' + n.it.web : n.it.a || 'From this phone' + (n.it.kind ? ', ' + n.it.kind : '')));
  set($('#ta'), live ? '19:30' : n.it.photo ? '' : clock(pos)); set($('#tb'), live ? 'Next: ' + n.it.next : n.it.photo ? '' : '−' + clock(n.it.dur - pos));
  $('#rtime .tr i').style.width = f * 100 + '%'; $('#rtime .th').style.left = f * 100 + '%'; $('#rtime .th').style.display = still ? 'none' : '';
  const sl = $('#rtime'); sl.setAttribute('aria-valuemin', 0); sl.setAttribute('aria-valuemax', n.it.dur || 100); sl.setAttribute('aria-valuenow', Math.round(pos)); sl.setAttribute('aria-valuetext', live ? n.it.now : `${clock(pos)} of ${clock(n.it.dur || 0)}`);
  set($('.shot .big'), clock(pos)); set($('.shot .cap'), still || n.it.music || n.starting ? '' : cap(S.sub, n.pos));
  swap($('#core .metal'), n.playing ? 'p' : 'r', I(n.playing ? 'pause' : 'play')); $('#core').setAttribute('aria-label', n.playing ? 'Pause' : 'Play'); $('#core').classList.toggle('wait', !!(S.wait || n.starting));
  swap($('#zl'), still ? 'c' : 's', I(still ? 'prev' : 'back10')); swap($('#zr'), still ? 'c' : 's', I(still ? 'next' : 'fwd10')); $('#zl').setAttribute('aria-label', live ? 'Previous channel' : still ? 'Previous photo' : 'Back 10 seconds'); $('#zr').setAttribute('aria-label', live ? 'Next channel' : still ? 'Next photo' : 'Forward 10 seconds');
  const bs = $('#b-sub'), ba = $('#b-aud'), nx = nextUp();
  swap(bs, live ? 'live' : S.sub, live ? I('list') + '<span>Channels</span>' : I('subs') + `<span>${S.sub === 'Off' ? 'Subtitles' : S.sub}</span>`); bs.dataset.a = live ? 'channels' : 'subs'; bs.classList.toggle('on', S.sub !== 'Off' && !live);
  swap(ba, live ? 'live' : S.audio, live ? I('refresh') + '<span>Last</span>' : I('audio') + `<span>${S.audio}</span>`); ba.dataset.a = live ? 'lastch' : 'audio';
  $('#b-next').hidden = !nx; $('#b-next').style.display = nx ? '' : 'none'; if (nx) swap($('#b-next'), nx.id, I('next') + 'Next'); $('#b-next').setAttribute('aria-label', nx ? 'Next: ' + nx.t : '');
  $('.deck').classList.toggle('away', S.lost); const off = $('.shot .off'); const want = S.lost ? 'lost' : n.starting ? 'start' : ''; if (off.dataset.k !== want) { off.dataset.k = want; off.hidden = !want; off.innerHTML = want === 'lost' ? `<b>${tvName()} stopped answering</b><span style="font-size:13px">Trying again for ten minutes</span><span class="two"><button class="pill quiet" data-a="labfix">Try now</button><button class="pill" data-a="here">Go on here</button></span>` : want ? '<span class="spin"></span>' : ''; }
};

const openRemote = () => {
  if (!S.now) return; dock(); const was = app.classList.contains('remoting'); app.classList.add('remoting'); $('#rc').width = 0;
  if (!was && !S.calm) { const a = app.getBoundingClientRect(), k = $('#knob .metal').getBoundingClientRect(); R.style.transition = 'none'; R.style.transform = 'none'; const c = $('#core .metal').getBoundingClientRect(); R.style.transform = ''; void R.offsetHeight; R.style.transition = '';
    const g = document.createElement('span'); g.className = 'metal'; Object.assign(g.style, { position: 'absolute', zIndex: 15, left: c.left - a.left + 'px', top: c.top - a.top + 'px', width: c.width + 'px', height: c.height + 'px' }); app.append(g); $('#core .metal').style.opacity = 0;
    const s = k.width / c.width; g.animate([{ transform: `translate(${k.left + k.width / 2 - c.left - c.width / 2}px,${k.top + k.height / 2 - c.top - c.height / 2}px) scale(${s})` }, { transform: 'none' }], { duration: 430, easing: 'cubic-bezier(.2,.85,.25,1)' }).onfinish = () => { g.remove(); $('#core .metal').style.opacity = ''; }; }
  R.classList.add('on'); sync();
};
// What lies underneath can't be reached, by a finger, a key or TalkBack
const shade = () => { const sh = $('#sheet').classList.contains('on'), rem = app.classList.contains('remoting'), pl = app.classList.contains('playing'); view.inert = $('#dock').inert = sh || rem || pl; R.inert = sh || !rem; $('#player').inert = sh || !pl; $('#sheet').inert = !sh; };
new MutationObserver(shade).observe(app, { attributes: true, attributeFilter: ['class'] });
const closeRemote = () => { R.classList.remove('on'); app.classList.remove('remoting'); dock(); if (S.screen === 'home') render(); };

// ---------------------------------------------------------------- telling the TV, and hearing from it
const buzz = (n = 8) => { try { navigator.vibrate?.(n); } catch {} };
let waitT, noteT, seq = 0;
const tell = (label, apply, land) => { // the phone shows the change at once, the TV confirms a moment later
  if (S.lost) { say('The TV isn’t answering. Nothing was changed.'); return; }
  const before = { ...S, now: S.now && { ...S.now } }, id = ++seq; apply(); S.wait = label; S.note = ''; buzz(); dock();
  clearTimeout(waitT); waitT = setTimeout(() => { if (S.lost) { Object.assign(S, { vol: before.vol, mute: before.mute, sub: before.sub, audio: before.audio, now: before.now, wait: null }); say('The TV didn’t answer, so it’s back as it was.'); dock(); return; } if (id !== seq) return; land?.(); mirror(); S.wait = null; $('#core').classList.remove('done'); void $('#core').offsetWidth; $('#core').classList.add('done'); dock(); }, S.slow ? 2600 : 320);
};
const mirror = () => { const n = S.now; Object.assign(T, { it: n?.it || null, pos: n?.pos || 0, playing: !!n?.playing, vol: S.vol, mute: S.mute, sub: S.sub, audio: S.audio }); };
const heard = (note, fn) => { fn(); mirror(); S.note = note; buzz(12); clearTimeout(noteT); noteT = setTimeout(() => { S.note = ''; dock(); }, 3600); dock(); };
let lvlT; const level = () => { const l = $('.shot .lvl'); $('i', l).style.height = (S.mute ? 0 : S.vol) + '%'; set($('b', l), S.mute ? 'Off' : String(S.vol)); l.classList.add('on'); clearTimeout(lvlT); lvlT = setTimeout(() => l.classList.remove('on'), 1200); };

const cast = (it, at) => {
  const first = !S.now; if (S.now && S.now.it.live) S.last = S.now.it.id; if (S.now && !S.now.it.live) S.now.it.at = S.now.pos;
  S.now = { it, pos: at || 0, playing: true, starting: true }; S.note = ''; S.scrub = null; buzz(14); goal(it);
  if (it.live) { dock(); mark(); if (S.screen === 'home') { openRemote(); render(); } } else { openRemote(); }
  mark(); setTimeout(() => { if (S.now?.it !== it) return; S.now.starting = false; mirror(); dock(); if (S.screen === 'home') render(); }, S.slow ? 2600 : 1100);
};
const start = (it, at) => (S.tv ? cast(it, at) : watch(it, at));
const play = (it) => {
  if (S.now && S.now.it === it) return openRemote();
  if (!S.tapPlays) return choose(it);
  if (it.at > 20 && it.at < it.dur - 20) return ask(it);
  start(it, 0);
};
const ask = (it) => sheet(epName(it), `<p class="sub">${S.tv ? 'On ' + tvName() : 'On this phone'}</p><div class="two" style="gap:12px"><button class="press" data-a="from:${it.id}:${it.at}">${pic(it.s, it.at / it.dur, '<span class="bar"><i style="width:' + it.at / it.dur * 100 + '%"></i></span>')}<span class="pill ${S.tv ? 'tv' : ''}" style="width:100%;margin-top:10px">Resume from ${clock(it.at)}</span></button><button class="press" data-a="from:${it.id}:0">${pic(it.s, 0.01)}<span class="pill quiet" style="width:100%;margin-top:10px">Start over</span></button></div><p class="sub" style="padding-top:10px">Subtitles and audio stay as you left them: ${S.sub}, ${S.audio}.</p>`);
const choose = (it) => sheet(it.t, `<div class="two"><button class="pill tv" data-a="ontv:${it.id}">${I('tv')}${S.tv ? tvName() : 'Choose a TV'}</button><button class="pill" data-a="onphone:${it.id}">${I('phone')}This phone</button></div>`);

// Taps from Home, beside what the app needs today (counted in its code)
const TODAY = { v: 4, w: 3, k: 6, m: 4, p: 4 }; let cT;
const goal = (it) => { if (S.screen === 'home' && !it.live) S.counting = false; const t = TODAY[it.id[0]]; if (!t || !S.taps || !S.counting) return; S.counting = false; const e = $('#count'); e.textContent = `${S.taps} ${S.taps === 1 ? 'tap' : 'taps'} from Home. Today: ${t}.`; e.classList.add('on'); clearTimeout(cT); cT = setTimeout(() => e.classList.remove('on'), 4200); S.taps = 0; };

// ---------------------------------------------------------------- player on this phone
const PL = $('#player');
const watch = (it, at) => { phone = { it, pos: at || 0, playing: true, scrub: null }; app.classList.add('playing'); PL.classList.remove('bare');
  PL.innerHTML = `<div class="film"><canvas></canvas><span class="shot" style="position:absolute;inset:0;display:block;pointer-events:none"><span class="cap"></span></span></div><div class="ui zinc"><div class="rt" style="padding:8px"><button class="ib" data-a="pclose" aria-label="Close">${I('down')}</button><b class="cut" style="flex:1">${esc(it.t)}</b><button class="pill tv press" data-a="totv">${I('tv')}TV</button></div>
  <div class="ctl"><div class="mid"><button class="ib" data-a="pskip:-10" aria-label="Back 10 seconds">${I('back10')}</button><button data-a="ptoggle" id="pcore"><span class="metal"></span></button><button class="ib" data-a="pskip:10" aria-label="Forward 10 seconds">${I('fwd10')}</button></div>
  <div class="time" id="ptime" role="slider" tabindex="0" aria-label="Place in the video"><span class="tr"><i></i></span><span class="th"></span><span class="pv"><canvas width="352" height="198"></canvas><b class="num"></b></span></div><div class="tt num"><span id="pa"></span><span id="pb"></span></div>
  <div class="foot" style="grid-template-columns:repeat(4,1fr);margin-top:6px"><button data-a="subs">${I('subs')}Subtitles</button><button data-a="audio">${I('audio')}Audio</button><button data-a="say:Turns the picture">${I('rotate')}Turn</button><button data-a="pmore">${I('more')}More</button></div></div></div>`;
  PL.classList.add('on'); goal(it); bindTime($('#ptime'), () => phone, (v) => { phone.pos = v; }); wake(); };
const unwatch = () => { if (phone && phone.it.dur) phone.it.at = phone.pos; phone = null; PL.classList.remove('on'); app.classList.remove('playing'); render(); };
let bareT; const wake = () => { PL.classList.remove('bare'); clearTimeout(bareT); bareT = setTimeout(() => phone?.playing && phone.scrub == null && !$('#sheet').classList.contains('on') && PL.classList.add('bare'), 3800); };
let tapT = 0; PL.addEventListener('pointerup', (e) => { if (e.target.closest('button,.time')) return wake(); const now = e.timeStamp, b = PL.getBoundingClientRect(), x = (e.clientX - b.left) / b.width; if (now - tapT < 300 && phone) { phone.pos = clamp(phone.pos + (x < 0.4 ? -S.step : x > 0.6 ? S.step : 0), 0, phone.it.dur || 1e9); buzz(); tapT = 0; } else { tapT = now; PL.classList.contains('bare') ? wake() : PL.classList.add('bare'); } });

// ---------------------------------------------------------------- scrubbing: the bar, and the ring
function bindTime(e, get, seek) {
  let x0, v, w; const box = e.id === 'ptime' ? PL : R;
  const putS = (val) => { if (e.id === 'ptime') phone.scrub = val; else { S.scrub = val; sync(); } };
  e.addEventListener('pointerdown', (ev) => { const n = get(); if (!n || n.it.live || n.it.photo) return; e.setPointerCapture(ev.pointerId); const b = e.getBoundingClientRect(); w = b.width; x0 = ev.clientX; v = clamp((ev.clientX - b.left) / w, 0, 1) * n.it.dur; e._y = ev.clientY; putS(v); box.classList.add('scrub'); buzz(5); });
  e.addEventListener('pointermove', (ev) => { const n = get(); if (v == null || !n) return; const up = e._y - ev.clientY, k = up > 130 ? 0.12 : up > 60 ? 0.4 : 1; v = clamp(v + ((ev.clientX - x0) / w) * n.it.dur * k, 0, n.it.dur); x0 = ev.clientX; putS(v); }); // finger further up: finer
  const end = () => { if (v == null) return; const to = v; v = null; putS(null); box.classList.remove('scrub'); seek(to); };
  e.addEventListener('pointerup', end); e.addEventListener('pointercancel', end);
  e.addEventListener('keydown', (ev) => { const n = get(), d = { ArrowLeft: -10, ArrowRight: 10 }[ev.key]; if (d && n && n.it.dur) { ev.preventDefault(); seek(clamp(n.pos + d, 0, n.it.dur)); } });
}
const seekTv = (to) => tell('Telling the TV', () => { S.now.pos = to; S.scrub = null; });
bindTime($('#rtime'), () => S.now, seekTv);
{
  const d = $('#dial'); let a0, sum, mode, z, rep, tick;
  const ang = (e) => { const b = d.getBoundingClientRect(); return Math.atan2(e.clientY - b.top - b.height / 2, e.clientX - b.left - b.width / 2) * 180 / Math.PI; };
  const far = (e) => { const b = d.getBoundingClientRect(); return Math.hypot(e.clientX - b.left - b.width / 2, e.clientY - b.top - b.height / 2) / b.width; };
  const zone = (a) => (a > -135 && a <= -45 ? '.up' : a > -45 && a <= 45 ? '.rg' : a > 45 && a <= 135 ? '.dn' : '.lf');
  d.addEventListener('pointerdown', (e) => { if (!S.now) return; if (far(e) < 0.24) { mode = 'core'; return; } d.setPointerCapture(e.pointerId); a0 = ang(e); sum = 0; mode = 'press'; z = $(zone(a0), d); z.classList.add('hit'); if (z.matches('.up,.dn')) rep = setTimeout(function again() { act(z.dataset.a); rep = setTimeout(again, 130); mode = 'held'; }, 380); });
  d.addEventListener('pointermove', (e) => { if (mode !== 'press' && mode !== 'jog') return; const a = ang(e); let k = a - a0; if (k > 180) k -= 360; if (k < -180) k += 360; a0 = a; sum += k; const n = S.now;
    if (mode === 'press' && Math.abs(sum) > 9 && n && n.it.dur) { mode = 'jog'; clearTimeout(rep); z.classList.remove('hit'); S.scrub = n.pos; tick = 0; R.classList.add('scrub'); }
    if (mode === 'jog') { S.scrub = clamp(S.scrub + k * Math.max(60, n.it.dur / 12) / 360, 0, n.it.dur); if (Math.floor(sum / 15) !== tick) { tick = Math.floor(sum / 15); buzz(3); } $('.tick', d).style.transform = `rotate(${sum}deg)`; sync(); } });
  const end = (e) => { clearTimeout(rep); z?.classList.remove('hit'); if (mode === 'jog') { const to = S.scrub; S.scrub = null; R.classList.remove('scrub'); $('.tick', d).style.transform = ''; seekTv(to); } else if (mode === 'press' && e.type === 'pointerup') { z.classList.add('hit'); const y = z; setTimeout(() => y.classList.remove('hit'), 160); act(z.dataset.a); } mode = null; };
  d.addEventListener('pointerup', end); d.addEventListener('pointercancel', end);
  let y0 = null; const zones = $$('.rt,.shot,.rn', R);
  zones.forEach((t) => { t.addEventListener('pointerdown', (e) => { if (e.target.closest('.off')) return; y0 = e.clientY; }); }); 
  R.addEventListener('pointermove', (e) => { if (y0 == null) return; const y = Math.max(0, e.clientY - y0); if (y > 6) { R.classList.add('drag'); R.style.transform = `translateY(${y}px)`; } });
  const drop = (e) => { if (y0 == null) return; const y = e.clientY - y0; y0 = null; R.classList.remove('drag'); R.style.transform = ''; if (y > 90) closeRemote(); };
  R.addEventListener('pointerup', drop); R.addEventListener('pointercancel', drop); R.addEventListener('pointerleave', drop);
}

// ---------------------------------------------------------------- sheets
const SH = $('#sheet'); let back;
const sheet = (t, html) => { $('#toast').classList.remove('on'); if (!SH.classList.contains('on')) back = document.activeElement; SH.innerHTML = `<div class="grab"></div><h2>${esc(t)}</h2>${html}`; SH.setAttribute('aria-label', t); SH.scrollTop = 0; SH.classList.add('on'); shade(); $('#scrim').classList.add('on'); hydrate(SH); };
const shut = () => { if (!SH.classList.contains('on')) return; SH.classList.remove('on'); shade(); $('#scrim').classList.remove('on'); back?.focus?.({ preventScroll: true }); if (phone) wake(); };
$('#scrim').addEventListener('click', shut);
{ let y0 = null; SH.addEventListener('pointerdown', (e) => { y0 = SH.scrollTop < 2 && e.clientY - SH.getBoundingClientRect().top < 74 ? e.clientY : null; }); SH.addEventListener('pointermove', (e) => { if (y0 != null && e.clientY > y0) { SH.style.transition = 'none'; SH.style.transform = `translateY(${e.clientY - y0}px)`; } }); const up = (e) => { if (y0 == null) return; const y = e.clientY - y0; y0 = null; SH.style.transition = SH.style.transform = ''; if (y > 70) shut(); }; SH.addEventListener('pointerup', up); SH.addEventListener('pointercancel', up); }
const opt = (a, ic, t, s = '', cls = '', end = '') => `<button class="opt ${cls}${ic ? '' : ' plain'}" data-a="${a}">${ic ? I(ic) : ''}<span><b>${esc(t)}</b>${s ? `<span class="sub">${esc(s)}</span>` : ''}</span>${end}</button>`;
let undoFn, toT; const say = (t, u) => { undoFn = u; const e = $('#toast'); e.innerHTML = `<span>${esc(t)}</span>${u ? '<button data-a="undo">Undo</button>' : ''}`; e.classList.add('on'); clearTimeout(toT); toT = setTimeout(() => e.classList.remove('on'), u ? 5000 : 2600); };

const where = () => sheet('Where should it play?', opt('tv:', 'phone', 'This phone', '', S.tv ? '' : 'zon', S.tv ? '' : I('check')) + TVS.map(([id, n, k]) => opt('tv:' + id, id === 'tv2' ? 'cast' : 'tv', n, S.busy === id ? 'Connecting' : k, id === S.tv ? 'on' : '', S.busy === id ? '<span class="spin"></span>' : id === S.tv ? I('check') : '')).join('') + opt('say:Type only the TV’s number, like 192.168.1.20', 'plus', 'TV not listed?', 'Add it by its number') + `<p class="sub" style="padding-top:8px">Everything you tap plays there until you change it.</p>`);
const tracks = (kind) => { const s = kind === 'subs', l = s ? SUBS : AUD, cur = s ? S.sub : S.audio;
  sheet(s ? 'Subtitles' : 'Audio', l.map((x) => opt(`${kind}:${x}`, null, x, s ? (x === 'Off' ? '' : x === 'English' ? 'In the video' : 'Your file') : x === 'Japanese' ? 'Original, 5.1' : 'Stereo', x === cur ? (phone ? 'zon' : 'on') : '', x === cur ? I('check') : '')).join('') + (s ? opt('subhelp', 'info', 'Missing, or not in time?', 'Add a file, search online, move the timing') : '') + `<p class="sub" style="padding-top:8px">Kept for this video, also after you close the app.</p>`); };
const subHelp = () => sheet('Fix the subtitles', `<h3>Timing</h3><div class="step"><button class="ib" data-a="sync:-0.5" aria-label="Earlier">${I('minus')}</button><b class="num" id="syncv">${syncT()}</b><button class="ib" data-a="sync:0.5" aria-label="Later">${I('plus')}</button></div><div class="two"><button class="pill quiet" data-a="say:Your files open here">${I('folder')}Add a file</button><button class="pill quiet" data-a="say:OpenSubtitles search opens here">${I('search')}Search online</button></div>`);
const asToday = (t, s, v = '') => `<button class="opt" style="grid-template-columns:1fr auto;padding-left:14px" data-a="say:${t} works as it does today"><span><b>${t}</b><span class="sub">${s}</span></span><span class="sub">${v}</span></button>`;
const syncT = () => (S.sync ? `${Math.abs(S.sync).toFixed(1)} s ${S.sync < 0 ? 'earlier' : 'later'}` : 'In time');
const more = (it) => sheet(it.t, `<div class="two"><button class="pill tv" data-a="ontv:${it.id}">${I('tv')}On the TV</button><button class="pill" data-a="onphone:${it.id}">${I('phone')}On this phone</button></div>` + opt('queueadd:' + it.id, 'list', 'Add to queue') + (it.music ? '' : opt('say:The folder plays on from here', 'folder', 'Play the folder from here')) + opt('say:Android’s share menu opens here', 'share', 'Share') + opt('say:Name, folder, size and format', 'info', 'Details'));

// ---------------------------------------------------------------- the preview's own tools
const lab = () => `<h2>Try it like your own phone</h2><p class="sub" style="margin:6px 0 4px;font-size:15px">A drawing of the new app with made-up videos and channels. Nothing here is connected to a real TV.</p>
<h3 style="padding-top:16px">On the TV’s own remote</h3><div class="two"><button class="pill quiet" data-a="labpause">${I('pause')}Play or pause</button><button class="pill quiet" data-a="labvol">${I('volume')}Louder</button><button class="pill quiet" data-a="labaud">${I('audio')}Change audio</button><button class="pill quiet" data-a="labskip">${I('fwd10')}Skip ahead</button></div>
<h3 style="padding-top:12px">What if</h3>${[['slow', 'The TV answers slowly', 'See what shows while it waits'], ['lost', 'The TV drops out', 'Start a video first'], ['left', 'Left hand', 'Mirrors the remote']].map(([k, t, s]) => `<button class="opt" style="grid-template-columns:1fr auto;padding-left:14px" role="switch" aria-checked="${!!S[k]}" data-a="switch:${k}"><span><b>${t}</b><span class="sub">${s}</span></span><span class="sw"></span></button>`).join('')}
<div class="two"><button class="pill quiet" data-a="theme:${document.body.classList.contains('light') ? 'dark' : 'light'}">${document.body.classList.contains('light') ? 'Dark look' : 'Light look'}</button><button class="pill quiet" data-a="labreset">Begin again</button></div>`;
const drawLab = () => { $('#lab').innerHTML = lab(); if (SH.classList.contains('on') && SH.dataset.lab) { SH.innerHTML = '<div class="grab"></div>' + lab(); } };
$('#labbtn').addEventListener('click', () => { sheet('Preview', ''); SH.dataset.lab = 1; SH.innerHTML = '<div class="grab"></div>' + lab(); });

const theme = () => { const v = root.dataset.theme, sys = matchMedia('(prefers-color-scheme:light)').matches; const light = S.theme === 'light' || (S.theme === 'auto' && (v ? v === 'light' : sys)); document.body.classList.toggle('light', light); document.body.style.colorScheme = light ? 'light' : 'dark'; };
new MutationObserver(theme).observe(root, { attributes: true, attributeFilter: ['data-theme'] }); matchMedia('(prefers-color-scheme:light)').addEventListener('change', theme);
const modes = () => { document.body.classList.toggle('calm', S.calm); app.classList.toggle('left', S.left); };

// ---------------------------------------------------------------- everything you can press
const A = {
  go: (n) => { if (app.classList.contains('remoting')) closeRemote(); go(n); }, knob: () => (S.now ? openRemote() : where()), where, remote: openRemote, close: closeRemote,
  play: (id) => play(find(id)), more: (id) => more(find(id)), resume: (id) => { S.counting = false; start(find(id), find(id).at); }, over: (id) => { S.counting = false; start(find(id), 0); },
  from: (id, at) => { shut(); start(find(id), +at); }, ontv: (id) => { shut(); if (!S.tv) return where(); const it = find(id); it.at > 20 && it.at < it.dur - 20 && S.tapPlays ? ask(it) : cast(it, 0); }, onphone: (id) => { shut(); const it = find(id); watch(it, it.at < it.dur - 20 ? it.at : 0); },
  tv: (id) => { if (!id) { if (S.now) { A.here(); return; } S.tv = null; shut(); dock(); render(); say('Plays on this phone now'); return; } if (id === S.tv) return shut(); S.busy = id; where(); setTimeout(() => { S.busy = null; S.tv = id; buzz(14); shut(); dock(); render(); mirror(); say(`${tvName()} is ready. A tap plays there.`); }, S.slow ? 2400 : 800); },
  toggle: () => S.now && tell(S.now.playing ? 'Pausing' : 'Starting', () => { S.now.playing = !S.now.playing; }),
  skip: (d) => { const n = S.now; if (!n) return; if (n.it.live) return A.chan(d); if (n.it.photo) return cast(P[(P.indexOf(n.it) + +d + P.length) % P.length], 0); seekTv(clamp(n.pos + d * S.step, 0, n.it.dur)); },
  chan: (d) => { const l = C.filter((c) => c.fav), i = l.indexOf(S.now.it); const c = l[(i + +d + l.length) % l.length]; S.last = S.now.it.id; S.now = { it: c, pos: 0, playing: true, starting: true }; buzz(); dock(); mark(); setTimeout(() => { if (S.now?.it === c) { S.now.starting = false; mirror(); dock(); } }, S.slow ? 2600 : 700); },
  vol: (d) => { tell('Volume', () => { S.vol = clamp(S.vol + +d, 0, 100); S.mute = false; }); level(); }, mute: () => { tell(S.mute ? 'Sound on' : 'Muting', () => { S.mute = !S.mute; }); level(); },
  subs: (x) => { if (!x) return S.now?.it.live && !phone ? say('This channel has no subtitles') : tracks('subs'); if (phone) { S.sub = x; tracks('subs'); setTimeout(shut, 220); return; } tell(x === 'Off' ? 'Subtitles off' : x + ' subtitles', () => { S.sub = x; }); tracks('subs'); setTimeout(shut, 260); },
  audio: (x) => { if (!x) return S.now?.it.live && !phone ? say('This channel has one sound track') : tracks('audio'); if (phone) { S.audio = x; tracks('audio'); setTimeout(shut, 220); return; } tell(x + ' audio', () => { S.audio = x; }); tracks('audio'); setTimeout(shut, 260); },
  subhelp: () => subHelp(), sync: (d) => { S.sync += +d; set($('#syncv'), syncT()); buzz(5); },
  nextitem: () => { const x = nextUp(); if (!x) return; S.queue = S.queue.filter((q) => q !== x.id); cast(x, 0); },
  channels: () => sheet('Channels', C.filter((c) => c.fav).map((c) => `<button class="opt ${c === S.now?.it ? 'on' : ''}" data-a="surf:${c.id}">${pic(c.s, c.prog)}<span><b>${c.t}</b><span class="sub">${c.now}</span></span></button>`).join('')), lastch: () => (S.last ? A.surf(S.last) : say('No channel before this one yet')),
  surf: (id) => { shut(); const c = find(id); S.last = S.now.it.id; S.now = { it: c, pos: 0, playing: true, starting: true }; dock(); mark(); setTimeout(() => { if (S.now?.it === c) { S.now.starting = false; mirror(); dock(); } }, 700); },
  queue: () => { sheet('Queue', S.queue.map((id) => { const v = find(id); return `<button class="opt" data-a="play:${id}">${pic(v.s, 0.3)}<span><b>${v.t}</b><span class="sub">${clock(v.dur)}</span></span></button>`; }).join('') || '<p class="sub">Nothing is queued. Add videos with the three dots beside them.</p>'); },
  queueadd: (id) => { S.queue.push(id); shut(); render(); say('Added to the queue', () => { S.queue.pop(); render(); }); },
  sleep: () => sheet('Sleep timer', ['Off', '15 min', '30 min', '1 hour', 'After this'].map((x) => opt('setsleep:' + x, 'clock', x, '', (S.sleep || 'Off') === x ? 'on' : '')).join('')), setsleep: (x) => { S.sleep = x === 'Off' ? '' : x; shut(); sync(); },
  rmore: () => sheet('More', opt('here', 'phone', 'Continue on this phone', 'From the same second') + opt('where', 'tv', 'Switch TV', tvName()) + opt('mutes', S.mute ? 'mute' : 'volume', S.mute ? 'Sound on' : 'Mute') + opt('sleep', 'clock', 'Sleep timer', S.sleep || 'Off') + (S.now?.it.dur ? opt('queue', 'list', 'Queue', S.queue.length ? S.queue.length + ' waiting' : 'Empty') : '') + opt('rmore2', 'gear', 'Picture and sound', 'Quality, sound the TV can’t play, details')), mutes: () => { shut(); A.mute(); },
  rmore2: () => sheet('Picture and sound', opt('say:Language and quality of a website’s video', 'list', 'Picture quality', 'Best for this TV') + opt('say:Converts sound that the TV can’t play', 'music', 'Sound the TV can’t play', 'Converted when needed') + opt('report', 'info', 'How this cast is going', 'Start, skips and stops')),
  moreset: () => sheet('More settings', asToday('Double-tap skip', 'How far a skip goes', '10 s') + asToday('Online subtitles', 'Your OpenSubtitles key', 'Not set') + `<button class="opt" style="grid-template-columns:1fr auto;padding-left:14px" role="switch" aria-checked="${S.calm}" data-a="switch:calm"><span><b>Less motion</b><span class="sub">Simple fades</span></span><span class="sw"></span></button>` + asToday('Clear browsing data', 'History, cookies and cache') + asToday('Save a backup', 'Playlists, favourites, places and settings') + asToday('Restore a backup', 'Adds to what is here') + asToday('About Zinc Cast', 'TVs and compatibility, licences')),
  libmore: () => sheet('Videos', opt('findopen', 'search', 'Search') + opt('sort', 'sort', 'Sort by', 'Newest') + opt('queue', 'list', 'Queue', S.queue.length ? S.queue.length + ' waiting' : 'Empty')),
  report: () => sheet('This cast', '<p class="sub">Sample numbers</p>' + [['First picture', '1.8 s'], ['Last skip', '0.9 s'], ['Stops to load', 'None'], ['TV answers in', '0.3 s']].map(([a, b]) => `<div class="opt" style="grid-template-columns:1fr auto;padding-left:14px"><b>${a}</b><b class="num">${b}</b></div>`).join('')),
  stop: () => { const k = S.now; if (!k) return; if (k.it.dur) k.it.at = k.pos; S.now = null; mirror(); closeRemote(); dock(); mark(); render(); say('Stopped. Your place is kept.', () => { S.now = k; mirror(); dock(); mark(); render(); }); },
  here: () => { const n = S.now; if (!n) return; shut(); S.now = null; S.lost = false; mirror(); closeRemote(); drawLab(); dock(); watch(n.it, n.pos); }, totv: () => { const p = phone; if (!S.tv) { S.tv = 'tv1'; } p.it.at = p.pos; phone = null; PL.classList.remove('on'); app.classList.remove('playing'); cast(p.it, p.pos); },
  pclose: unwatch, ptoggle: () => { phone.playing = !phone.playing; wake(); }, pskip: (d) => { phone.pos = clamp(phone.pos + +d, 0, phone.it.dur || 1e9); buzz(); },
  speed: () => sheet('Speed', [0.5, 1, 1.25, 1.5, 2].map((x) => opt('setspeed:' + x, 'speed', x + '×', x === 1 ? 'Normal' : '', S.rate === x ? 'zon' : '')).join('')), setspeed: (x) => { S.rate = +x; shut(); },
  pmore: () => sheet('More', opt('speed', 'speed', 'Speed', S.rate === 1 ? 'Normal' : S.rate + '×') + opt('say:Fit, fill or stretch', 'fit', 'Picture size', 'Fit') + opt('say:Locks the screen against touches', 'lock', 'Lock the screen') + opt('say:Set point A, then point B', 'refresh', 'Repeat a part') + opt('say:Swipe the left edge to change it', 'brightness', 'Brightness') + opt('sleep', 'clock', 'Sleep timer') + opt('say:Automatic or one you pick', 'gear', 'Decoder', 'Automatic')),
  pivot: (x) => { S.pivot = x; render(); }, group: (x) => { S.group = x; render(); }, folder: (x) => { S.folder = x; render(); }, sort: () => sheet('Sort by', ['Newest', 'Name', 'Longest', 'Largest'].map((x, i) => opt('say:Sorted', 'sort', x, '', i ? '' : 'zon')).join('')),
  series: () => sheet(series, inSeries(V[0]).map((v) => `<button class="opt" data-a="ep:${v.id}">${pic(v.s, 0.2 + 0.2 * +v.id[1])}<span><b>Episode ${v.id[1]}</b><span class="sub">${v.at >= v.dur ? 'Watched' : v.at > 5 ? clock(v.dur - v.at) + ' left' : clock(v.dur)}</span></span></button>`).join('') + `<div class="two"><button class="pill ${S.tv ? 'tv' : ''}" data-a="ep:v2">${I('play')}Go on</button><button class="pill quiet" data-a="say:All three play in order">Play all</button></div>`), ep: (id) => { shut(); play(find(id)); },
  fav: (id) => { const c = find(id); c.fav = !c.fav; render(); buzz(); }, playlists: () => sheet('Playlists', opt('say:Opens this playlist', 'tv', 'My channels', '11,487 channels, updated today', 'zon', I('check')) + opt('say:Opens this playlist', 'file', 'Malayalam', '38 channels, from a file') + opt('say:Paste a link or pick a file', 'plus', 'Add a playlist', 'A link or a file') + opt('say:A link to a TV guide', 'list', 'TV guide', 'From the playlist')),
  site: (n) => { S.site = +n || null; S.found = false; if (S.screen !== 'browser') go('browser'); else { render(); dock(); } $('#s-browser').scrollTop = 0; if (S.site) setTimeout(() => { if (S.site) { S.found = true; buzz(10); dock(); } }, 900); },
  pagevideo: () => play(W[0]), foundlist: () => sheet('Videos on this page', W.map((w) => `<button class="opt" data-a="ep:${w.id}">${pic(w.s, 0.55)}<span><b>${w.t}</b><span class="sub">${w.q}, works on your TV</span></span>${I('play')}</button>`).join('') + opt('subs', 'subs', 'Subtitles from this page', S.sub) + opt('say:The site’s languages and qualities', 'list', 'Language and quality', 'Hindi, 1080p') + '<p class="sub" style="padding-top:8px">3 ads or hidden players were left out.</p>'),
  tabs: () => sheet('Tabs', opt('say:You’re on this page', 'globe', 'Loftfilm', 'Night ferry, episode 4', 'zon') + opt('say:Switches to this tab', 'globe', 'Kinobox', 'Start page') + opt('site:0', 'plus', 'New tab')), pagemenu: () => sheet('This page', opt('say:Loads the page again', 'refresh', 'Reload') + opt('tabs', 'tabs', 'Tabs', '2 open') + opt('say:Added to your sites', 'star', 'Add to your sites') + opt('pagemore', 'more', 'More', 'Share, history, ads, desktop site')),
  pagemore: () => sheet('More for this page', opt('say:Android’s share menu opens here', 'share', 'Share') + opt('history', 'clock', 'History') + opt('switch:ads', 'block', 'Block ads on this site', S.ads ? 'On' : 'Off') + opt('say:Shows the computer version', 'globe', 'Desktop site', 'Off') + opt('say:Goes to the page you came back from', 'chevright', 'Forward')), history: () => sheet('History', opt('say:Opens the page', 'globe', 'Night ferry, episode 4', 'Today, 19:02') + opt('say:Opens the page', 'globe', 'Kinobox', 'Yesterday')), editsites: () => sheet('Your sites', SITES.map(([n]) => opt('say:Rename, move or remove it', 'globe', n)).join('') + opt('say:Type an address', 'plus', 'Add a site')),
  findopen: () => { shut(); go('find'); $('#q')?.focus(); }, say: (t) => say(t), undo: () => { $('#toast').classList.remove('on'); undoFn?.(); }, theme: (x) => { S.theme = x; theme(); render(); drawLab(); },
  switch: (k) => { if (k === 'lost' && !S.now && !S.lost) { say('Start something on the TV first'); return; } S[k] = !S[k]; modes(); if (S.screen === 'settings') render(); drawLab(); if (k === 'lost') { T.playing = !S.lost && !!S.now?.playing; if (S.lost) { S.wait = null; if (SH.dataset.lab) shut(); openRemote(); } } dock(); }, labfix: () => { S.lost = false; mirror(); drawLab(); dock(); say(`${tvName()} is back`); },
  labpause: () => S.now ? (heard(S.now.playing ? 'Paused on the TV itself' : 'Started on the TV itself', () => { S.now.playing = !S.now.playing; }), shutLab()) : say('Start something on the TV first'), labvol: () => S.now ? (heard('Volume changed on the TV', () => { S.vol = clamp(S.vol + 5, 0, 100); S.mute = false; }), shutLab(), level()) : say('Start something on the TV first'), labaud: () => S.now ? (heard('Audio changed on the TV', () => { S.audio = AUD[(AUD.indexOf(S.audio) + 1) % 3]; }), shutLab()) : say('Start something on the TV first'), labskip: () => S.now?.it.dur ? (heard('Skipped on the TV itself', () => { S.now.pos = Math.min(S.now.it.dur - 5, S.now.pos + 60); }), shutLab()) : say('Start a video on the TV first'), labreset: () => location.reload(),
};
const shutLab = () => { if (SH.classList.contains('on')) { shut(); openRemote(); } };
const act = (s) => { const [k, ...r] = s.split(':'); if (k === 'say') return A.say(r.join(':')); A[k]?.(...r); };
document.addEventListener('click', (e) => {
  const b = e.target.closest('[data-a]'); if (!b) return; if (!b.closest('#lab') && !(SH.dataset.lab && b.closest('#sheet'))) S.taps++; else if (b.closest('#sheet') && b.dataset.a.startsWith('theme')) S.theme = '';
  const inSheet = b.closest('#sheet') && !SH.dataset.lab, a = b.dataset.a; if (!SH.classList.contains('on')) delete SH.dataset.lab;
  if (inSheet && a.startsWith('say:')) shut(); if (inSheet && a.startsWith('play:')) shut(); if (b.id === 'core' && e.detail === 0) return act(a); act(a);
});
{ let h, held = false; document.addEventListener('pointerdown', (e) => { const b = e.target.closest('[data-hold]'); held = false; clearTimeout(h); if (b) { const x = e.clientX, y = e.clientY; h = setTimeout(() => { held = true; buzz(16); act(b.dataset.hold); }, 480); const mv = (m) => { if (Math.hypot(m.clientX - x, m.clientY - y) > 10) off(); }, off = () => { clearTimeout(h); removeEventListener('pointermove', mv); removeEventListener('pointerup', off); removeEventListener('pointercancel', off); }; addEventListener('pointermove', mv); addEventListener('pointerup', off); addEventListener('pointercancel', off); } }); document.addEventListener('click', (e) => { if (held) { held = false; e.stopPropagation(); e.preventDefault(); } }, true); document.addEventListener('contextmenu', (e) => { if (e.target.closest('[data-hold]')) e.preventDefault(); }); }
document.addEventListener('keydown', (e) => { if (e.key === 'Escape') { if (SH.classList.contains('on')) shut(); else if (phone) unwatch(); else if (R.classList.contains('on')) closeRemote(); } });
$('#labbtn').addEventListener('pointerdown', () => { SH.dataset.lab = 1; });
$('#ctx').addEventListener('focusin', (e) => { if (e.target.id === 'q' && S.screen === 'home') { const v = $('#q'); S.screen = 'find'; $$('.screen').forEach((x) => { const on = x.id === 's-find'; x.classList.toggle('on', on); x.inert = !on; }); render('find'); dock(); v.focus(); S.taps++; } });
$('#ctx').addEventListener('input', () => { if (S.screen === 'find') render('find'); });
$('#ctx').addEventListener('keydown', (e) => { if (e.key === 'Enter' && e.target.id === 'q') { e.target.value = ''; e.target.blur(); act('site:1'); } });

// ---------------------------------------------------------------- the clock
let t0 = 0, tDraw = 0, tSlow = 0;
const canvasFor = (c, max = 900) => { const w = c.clientWidth, k = Math.min(devicePixelRatio || 1, 2); if (!w) return null; const W0 = Math.min(max, Math.round(w * k)); if (c.width !== W0) { c.width = W0; c.height = Math.round(W0 * c.clientHeight / w); } return c.getContext('2d'); };
const frame = (t) => {
  const dt = Math.min(0.25, (t - t0) / 1000); t0 = t; const n = S.now;
  if (n && n.playing && !n.starting && !S.lost) { if (n.it.dur) { n.pos += dt; if (n.pos >= n.it.dur) { n.pos = n.it.dur; n.playing = false; } } else n.pos += dt; }
  if (T.it && T.playing) T.pos += dt; if (phone && phone.playing) phone.pos = Math.min(phone.it.dur || 1e9, phone.pos + dt * S.rate);
  if (t - tDraw > (S.calm ? 300 : 33)) { tDraw = t; const p = (x, pos) => (x.live ? x.prog + pos / 5000 : x.photo ? x.p : pos / x.dur);
    if (n && R.classList.contains('on')) { const g = canvasFor($('#rc')); if (g) { const pos = S.scrub ?? n.pos; SCENES.draw(g, n.it.s, g.canvas.width, g.canvas.height, p(n.it, pos), S.scrub != null ? pos : n.pos); } }
    if ($('#room').offsetParent !== null) { const g = $('#roomtv').getContext('2d'); if (T.it) { SCENES.draw(g, T.it.s, 960, 540, p(T.it, T.pos), T.pos); if (!T.playing) { g.fillStyle = 'rgba(0,0,0,.4)'; g.fillRect(0, 0, 960, 540); g.fillStyle = '#fff'; g.fillRect(452, 230, 18, 80); g.fillRect(490, 230, 18, 80); } } $('#roomidle').hidden = !!T.it; $('#roomidle').style.display = T.it ? 'none' : ''; $('#roomtv').style.visibility = T.it ? '' : 'hidden'; set($('#roomcap'), T.it && !T.it.live && !T.it.photo && !T.it.music ? cap(T.sub, T.pos) : ''); set($('#roomidle b'), tvName() || 'TV'); }
    if (phone) { const c = $('.film canvas', PL), g = canvasFor(c); const pos = phone.pos, d = phone.it.dur; if (g) SCENES.draw(g, phone.it.s, g.canvas.width, g.canvas.height, p(phone.it, pos), pos); const sc = phone.scrub, q = sc ?? pos, f = d ? q / d : 0; if ($('#ptime')) { $('#ptime .tr i').style.width = f * 100 + '%'; $('#ptime .th').style.left = f * 100 + '%'; const pv = $('.pv', PL), w = $('#ptime').clientWidth; pv.style.left = clamp(f * w, 88, Math.max(88, w - 88)) + 'px'; if (sc != null) { SCENES.draw($('canvas', pv).getContext('2d'), phone.it.s, 352, 198, f, sc); set($('b', pv), clock(sc)); } set($('#pa'), d ? clock(q) : 'Live'); set($('#pb'), d ? '−' + clock(d - q) : ''); swap($('#pcore .metal'), phone.playing ? 'p' : 'r', I(phone.playing ? 'pause' : 'play')); $('#pcore').setAttribute('aria-label', phone.playing ? 'Pause' : 'Play'); set($('.film .cap', PL), phone.it.live || phone.it.music || phone.it.photo ? '' : cap(S.sub, pos)); } }
  }
  if (t - tSlow > 250) { tSlow = t; if (n) { sync(); const m = $('#mini'); if (m) { const g = canvasFor(m); if (g) SCENES.draw(g, n.it.s, g.canvas.width, g.canvas.height, n.it.live ? n.it.prog : n.pos / (n.it.dur || 1), n.pos); } } }
  requestAnimationFrame(frame);
};
let rz; addEventListener('resize', () => { clearTimeout(rz); rz = setTimeout(() => { hydrate(app); }, 120); });
theme(); modes(); drawLab(); go('home'); requestAnimationFrame(frame);
}
