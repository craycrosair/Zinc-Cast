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
  { id: 'v7', t: 'Fox in the monsoon forest', s: 'forest', dur: 3120, at: 860, kind: 'MKV', folder: 'Movies' },
  { id: 'v8', t: 'The Blue Line', s: 'train', dur: 5540, at: 2130, kind: 'MP4', folder: 'Download' },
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
const SITES = [['Loftfilm', '#6b2c4f'], ['Open Reel', '#35503a'], ['Kinobox', '#1f6f78']];
const M = [['Copper Tide', 'Lina Mar', 'c1', 214], ['Slow Tram', 'The Kerbs', 'c2', 187], ['Ember Season', 'Aru', 'c3', 243], ['Fern', 'Aru', 'c4', 201], ['Blueprint', 'North Yard', 'c5', 176], ['Brass Morning', 'Lina Mar', 'c6', 229]].map(([t, a, s, dur], i) => ({ id: 'm' + i, t, a, s, dur, at: 0, music: true }));
const P = ['ridge', 'market', 'forest', 'harbour', 'kitchen', 'train', 'road', 'planet', 'pitch'].map((s, i) => ({ id: 'p' + i, t: 'Photo ' + (i + 1), s, p: 0.15 + i * 0.08, photo: true }));
const find = (id) => [...V, ...C, ...W, ...M, ...P].find((x) => x.id === id);
const TVS = [['tv1', 'Living room TV', 'LG, DLNA'], ['tv2', 'Bedroom', 'Chromecast']];
const SUBS = ['Off', 'English', 'Malayalam', 'Hindi'], AUD = ['Japanese', 'English', 'Hindi'];
const LINES = { English: ['The light is out again.', 'Then someone rowed there.', 'Nobody rows there at night.', 'Look at the water.'], Malayalam: ['വിളക്ക് വീണ്ടും അണഞ്ഞു.', 'ആരോ അവിടേക്ക് തുഴഞ്ഞു.', 'രാത്രി ആരും പോകാറില്ല.', 'വെള്ളത്തിലേക്ക് നോക്കൂ.'], Hindi: ['बत्ती फिर बुझ गई।', 'कोई वहाँ नाव से गया।', 'रात में वहाँ कोई नहीं जाता।', 'पानी को देखो।'] };

// ---------------------------------------------------------------- state
const S = { screen: 'home', tv: 'tv1', now: null, vol: 31, mute: false, sub: 'English', audio: 'Japanese', rate: 1, wait: null, note: '', lost: false, slow: false, scrub: null, sleep: '', queue: [], group: 'Favourites', folder: 'All', site: null, found: false, tapPlays: true, song: null, taps: 0, last: null, theme: 'dark', left: false, calm: matchMedia('(prefers-reduced-motion:reduce)').matches, ads: true, step: 10, sync: 0, fan: false, solid: matchMedia('(prefers-reduced-transparency: reduce)').matches };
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
const cap = (sub, pos) => { const l = sub === 'Off' ? null : LINES[sub] || LINES.English; return l && Math.floor(pos / 4) % 3 !== 2 ? l[Math.floor(pos / 4) % 4] : ''; };

// ---------------------------------------------------------------- screens
const view = $('#view'), PLACES = [['home', 'Home', 'home'], ['browser', 'Browser', 'browser'], ['videos', 'Videos', 'videos'], ['live', 'Live TV', 'live'], ['music', 'Music', 'music'], ['photos', 'Photos', 'photos']];
view.innerHTML = [...PLACES.map((p) => p[0]), 'settings', 'find'].map((n) => `<div class="screen" id="s-${n}"></div>`).join('');
const barOf = (v) => (v.at > 5 ? `<span class="bar"><i style="width:${clamp(v.at / v.dur * 100, 2, 100)}%"></i></span>` : '');
const vidCard = (v) => `<div class="vid" data-id="${v.id}"><button class="press" data-a="play:${v.id}" data-hold="more:${v.id}" aria-label="Play ${esc(v.t)}. Hold for more">${pic(v.s, 0.12 + (v.id.charCodeAt(1) % 7) * 0.11, `<span class="len num">${clock(v.dur)}</span>${barOf(v)}`)}</button><b>${esc(v.t)}</b><span class="sub st">${v.at > 5 && v.at < v.dur ? clock(v.dur - v.at) + ' left' : v.at >= v.dur ? 'Watched' : v.kind || v.q}</span><span class="sub pl">Playing on ${tvName()}</span></div>`;
const chTile = (c) => `<button class="ch press" data-a="play:${c.id}" data-id="${c.id}">${pic(c.s, c.prog, `<span>${esc(c.t)}</span>`)}<span class="sub cut">${esc(c.now)}</span></button>`;
const tiles = () => `<div class="sites">${SITES.map(siteTile).join('')}<button class="tile press" data-a="editsites"><span class="site add">${I('plus')}</span>Add</button></div>`;
const head = (t, end = '') => `<div class="top"><h1>${t}</h1>${end}</div>`;
const seek = (t, a) => `<button class="field lg press" data-a="${a}">${I('search')}<span>${t}</span></button>`;

const draw = {
  home() {
    const n = S.now, v = n ? n.it : V[1], hot = !!n, f = (v.live ? v.prog : (n ? n.pos : v.at) / v.dur) || 0;
    return `<div class="amb"></div><div class="hd">${seek('Search or type URL', 'findopen')}<button class="ib glass lg" data-a="go:settings" aria-label="Settings">${I('gear')}</button></div>
    <div class="feat ${hot ? 'hot' : ''}"><button class="band" data-a="${hot ? 'remote' : 'askfor:' + v.id}" aria-label="${hot ? 'Open remote' : 'Resume or start over'}"><canvas data-s="${v.s}" data-p="${f || 0.2}"></canvas><svg viewBox="0 0 100 100" preserveAspectRatio="none" aria-hidden="true"><path d="M84 0H100V100H70Z" fill="#08080c" opacity=".5"/><path d="M84 0L70 100" stroke="#f18250" stroke-width="1.6" vector-effect="non-scaling-stroke" opacity=".85"/></svg></button>
      <div class="info"><p class="eye"><i>/</i>${hot ? `<span id="heroeye">Playing on ${tvName()}</span>` : 'Paused 2 h ago · On this phone'}</p><h2>${esc(v.t)}</h2><div class="prog"><span class="line"><i id="heroline" style="width:${f * 100}%"></i></span><span class="sub num" id="heroleft">${v.live ? 'Live' : clock(v.dur - (n ? n.pos : v.at)) + ' left'}</span></div>
      <div class="go">${hot ? `<button class="pill press" data-a="remote">${I('remote')}Open remote</button><button class="ib ctl press" data-a="toggle" id="heropp"></button>` : `<button class="pill press" data-a="resume:${v.id}">${I('tv')}Resume on TV</button><button class="pill quiet press" data-a="resumephone:${v.id}">${I('phone')}On phone</button>`}</div></div></div>
    <div class="sec"><h2>Continue watching</h2></div><div class="row">${V.filter((x) => x !== v && x.at > 5 && x.dur - x.at > 180).map(vidCard).join('')}</div>
    <div class="sec"><h2>Shortcuts</h2><button data-a="editsites">Edit</button></div>${tiles()}
    <div class="sec"><h2>Favourite channels</h2><button data-a="go:live">All</button></div><div class="row chrow">${C.filter((c) => c.fav).map(chTile).join('')}</div>`;
  },
  browser() {
    if (!S.site) return `<div class="caps">${seek('Search or type URL', 'findopen')}<button class="ib" data-a="tabs" aria-label="Tabs, 1 open"><span class="tabn">1</span></button><button class="ib" data-a="pagemore" aria-label="Menu">${I('more')}</button></div>${head('Browser')}<p class="lead">Search the web or type an address in the bar above. Videos you find can be cast to your TV.</p><div class="sec"><h2>Shortcuts</h2></div>${tiles()}`;
    const [n, col] = SITES[S.site - 1], host = n.toLowerCase().replace(' ', '') + '.example';
    return `<div class="caps page-bar"><button class="ib" data-a="site:0" aria-label="Back">${I('back')}</button><button class="host" data-a="say:The address opens here for editing">${I('lock')}<span class="cut">${host}</span></button><span id="found"></span><button class="ib" data-a="tabs" aria-label="Tabs, 1 open"><span class="tabn">1</span></button><button class="ib" data-a="pagemenu" aria-label="Page menu">${I('more')}</button></div>
    <div class="page"><div class="mast" style="background:${col}"><span>${n}</span></div><button class="vp" data-a="pagevideo" aria-label="Play the video in the page"><canvas data-s="harbour" data-p=".55"></canvas><span class="big">${I('play')}</span></button><div class="txt"><h2>Night ferry, episode 4</h2><p>The last boat leaves without its captain. A placeholder page, drawn for this preview.</p><i class="g"></i><i class="g" style="width:88%"></i><i class="g" style="width:94%"></i><h2 style="font-size:19px;padding-top:10px">More episodes</h2>${[5, 6, 7].map((e) => `<div style="display:grid;grid-template-columns:120px 1fr;gap:12px;align-items:center"><canvas data-s="harbour" data-p=".${e}" style="aspect-ratio:16/9;border-radius:4px"></canvas><span>Episode ${e}</span></div>`).join('')}</div></div>`;
  },
  videos() {
    const f = S.folder, fs = ['All', 'Camera', 'Movies', 'Download'], cnt = (x) => V.filter((v) => x === 'All' || (v.folder || 'Movies') === x).length, l = V.filter((v) => !v.series && (f === 'All' || v.folder === f));
    return `${head('Videos', S.queue.length ? `<button class="pill quiet press" data-a="queue">${I('list')}Queue ${S.queue.length}</button>` : '')}<div class="hd">${seek('Search videos', 'findopen')}<button class="ib glass lg" data-a="sort" aria-label="Sort: newest first">${I('sort')}</button></div>
    <div class="row chips">${fs.map((x) => `<button class="chip press ${x === f ? 'on' : ''}" aria-pressed="${x === f}" data-a="folder:${x}"><span>${x} · ${cnt(x)}</span></button>`).join('')}</div>
    <div class="grid">${f === 'All' || f === 'Movies' ? `<button class="fold press" data-a="series"><span>${pic('harbour', 0.22)}</span><span><b>${series}</b><br><span class="sub">3 episodes, next is episode 2</span></span>${I('chevright')}</button>` : ''}${l.map(vidCard).join('')}</div>`;
  },
  live() {
    const groups = ['Favourites', 'All', ...new Set(C.map((c) => c.group))];
    const g = S.group, l = g === 'Favourites' ? C.filter((c) => c.fav) : g === 'All' ? C : C.filter((c) => c.group === g);
    return `${head('Live TV', `<button class="ib" data-a="playlists" aria-label="Playlists">${I('more')}</button>`)}<div class="hd">${seek('Search channels', 'findopen')}</div>
    <div class="row chips">${groups.map((x) => `<button class="chip press ${x === g ? 'on' : ''}" aria-pressed="${x === g}" data-a="group:${x}"><span>${x}</span></button>`).join('')}</div>
    ${g === 'Favourites' ? `<div class="wall">${l.map(chTile).join('')}</div><div class="sec"><h2>Recent</h2></div><div class="list">${[C[6], C[8]].map(chRow).join('')}</div>` : `<div class="list">${l.map(chRow).join('')}</div>`}`;
  },
  music() { return `${head('Music', `<button class="pill quiet press" data-a="song:m2">Shuffle</button>`)}<div class="hd">${seek('Search songs', 'findopen')}</div><div class="row chips">${['Songs', 'Albums', 'Artists', 'Playlists'].map((x, i) => `<button class="chip press ${i ? '' : 'on'}" data-a="say:${x} opens here in the app"><span>${x}</span></button>`).join('')}</div>${S.song && !S.song.playing ? `<button class="fold resume press" data-a="songplay"><span class="pic sqr"><canvas data-s="${S.song.it.s}" data-p="0"></canvas></span><span><b>Resume ${S.song.it.t}</b><br><span class="sub">${S.song.it.a} · paused at ${clock(S.song.pos)}</span></span>${I('play')}</button>` : ''}<div class="list">${M.map((m) => `<div class="li" data-id="${m.id}"><button data-a="song:${m.id}" data-hold="more:${m.id}"><span class="pic sqr"><canvas data-s="${m.s}" data-p="0"></canvas></span><span><b>${m.t}</b><span class="sub">${m.a} · ${clock(m.dur)}</span></span></button></div>`).join('')}</div>`; },
  photos() { return `${head('Photos', `<button class="pill quiet press" data-a="play:p0">${I('play')}Slideshow</button><button class="ib" data-a="say:Android’s own photo picker opens here" aria-label="Add photos">${I('plus')}</button>`)}<div class="sq">${P.map((x) => `<button class="press" data-a="play:${x.id}" aria-label="${x.t}">${pic(x.s, x.p)}</button>`).join('')}</div>`; },
  settings() {
    const sw = (t, s, k) => `<button class="opt plain" role="switch" aria-checked="${!!S[k]}" data-a="switch:${k}"><span><b>${t}</b><span class="sub">${s}</span></span><span class="sw"></span></button>`;
    return `<div class="top"><button class="ib" data-a="go:home" aria-label="Back" style="margin-left:-14px">${I('back')}</button><h1 class="sm">Settings</h1></div>
    <h3>Playing</h3><div class="group">${sw('A tap plays at once', 'On the TV when one is chosen. Off: ask every time.', 'tapPlays') + sw('Block ads', 'Ads and trackers in the Browser', 'ads')}</div>
    <h3>Appearance</h3><div class="group"><div class="opt plain" style="grid-template-columns:1fr"><span><b>Theme</b><span class="sub">Dark is designed for watching in low light.</span></span></div><div class="seg">${[['dark', 'Dark'], ['light', 'Light'], ['auto', 'System']].map(([k, t]) => `<button class="${S.theme === k ? 'on' : ''}" aria-pressed="${S.theme === k}" data-a="theme:${k}">${t}</button>`).join('')}</div>${sw('Left-handed', 'Menu button bottom left', 'left')}</div>
    <h3>Everything else</h3><div class="group"><button class="opt plain" data-a="moreset"><span><b>More settings</b><span class="sub">Skipping, subtitles, motion, backup, about</span></span>${I('chevright')}</button></div>`;
  },
  find() { return `<div class="hd"><label class="field lg">${I('search')}<input id="q" type="search" enterkeyhint="search" autocomplete="off" placeholder="Search or type URL" aria-label="Search your videos, channels or the web"></label><button class="ib glass lg" data-a="endfind" aria-label="Close search">${I('x')}</button></div><div id="hits">${hits('')}</div>`; },
};
function hits(raw) {
  const q = raw.trim().toLowerCase(), hit = (t) => !q || t.toLowerCase().includes(q);
  const vs = V.filter((v) => hit(v.t)).slice(0, q ? 4 : 2), cs = C.filter((c) => hit(c.t + ' ' + c.now)).slice(0, q ? 4 : 2), ss = SITES.filter(([n]) => q && hit(n)), ms = M.filter((m) => q && hit(m.t + m.a)).slice(0, 2);
  const li = (a, id, p, b, s) => `<button class="opt" data-a="${a}"${id ? ` data-id="${id}"` : ''}>${p}<span class="cut"><b class="cut">${esc(b)}</b><span class="sub">${esc(s)}</span></span></button>`;
  return vs.map((v) => li('play:' + v.id, v.id, pic(v.s, 0.3), v.t, 'On this phone')).join('') + ms.map((v) => li('song:' + v.id, v.id, pic(v.s, 0), v.t, v.a)).join('') + cs.map((c) => li('play:' + c.id, c.id, pic(c.s, c.prog), c.t, 'Live: ' + c.now)).join('') + ss.map(([n]) => li('site:' + (SITES.findIndex((x) => x[0] === n) + 1), '', well('globe'), n, 'Your shortcut')).join('') + (q ? li('site:1', '', well('search'), `Search the web for “${raw.trim()}”`, 'Opens in the Browser') : '');
}
function well(n) { return `<span class="well">${I(n)}</span>`; }
const initials = (n) => n.split(' ').map((w) => w[0]).join('').toUpperCase();
const siteTile = ([n], i) => `<button class="tile press" data-a="site:${i + 1}" data-hold="editsites"><span class="site">${initials(n)}</span>${n}</button>`;
const chRow = (c) => `<div class="li" data-id="${c.id}"><button data-a="play:${c.id}"><span class="logo">${c.t.split(' ').map((w) => w[0]).join('')}</span><span class="cut"><b>${esc(c.t)}</b><span class="sub cut">${esc(c.now)}</span></span></button><button class="ib" data-a="fav:${c.id}" aria-label="${c.fav ? 'Remove from' : 'Add to'} favourites" aria-pressed="${c.fav}">${I(c.fav ? 'starfill' : 'star')}</button></div>`;

const render = (n = S.screen) => { const e = $('#s-' + n), y = e.scrollTop; e.innerHTML = draw[n](); e.scrollTop = y; hydrate(e); mark(); reglass(e); };
const go = (n) => { if (S.fan) setFan(false); if (n === 'home') { S.taps = 0; S.counting = true; } const same = S.screen === n; S.screen = n; $$('.screen').forEach((e) => { const on = e.id === 's-' + n; e.classList.toggle('on', on); e.inert = !on; }); render(n); if (same) $('#s-' + n).scrollTo({ top: 0, behavior: 'smooth' }); dock(); };
const mark = () => $$('[data-id]').forEach((e) => e.classList.toggle('ontv', !!S.now && S.now.it.id === e.dataset.id));

// ---------------------------------------------------------------- liquid glass
// Each floating part gets a map of its own rim: near the edge the picture behind is pulled inwards, like through thick glass.
const BENDS = /Chrom(e|ium)\//.test(navigator.userAgent) && CSS.supports('backdrop-filter', 'url(#a)'), lenses = document.createElementNS('http://www.w3.org/2000/svg', 'svg');
lenses.setAttribute('width', 0); lenses.setAttribute('height', 0); lenses.setAttribute('aria-hidden', 'true'); lenses.style.position = 'absolute'; document.body.append(lenses); let lensN = 0; const lensOf = new Map();
const lensMap = (w, h, q, rim) => { const c = document.createElement('canvas'); c.width = w; c.height = h; const g = c.getContext('2d'), d = g.createImageData(w, h);
  for (let y = 0; y < h; y++) for (let x = 0; x < w; x++) { const px = x + 0.5 - w / 2, py = y + 0.5 - h / 2, ax = Math.abs(px) - (w / 2 - q), ay = Math.abs(py) - (h / 2 - q); let nx = 0, ny = 0, e;
    if (ax > 0 && ay > 0) { const l = Math.hypot(ax, ay) || 1; nx = ax / l * Math.sign(px); ny = ay / l * Math.sign(py); e = q - l; } else if (ax > ay) { nx = Math.sign(px); e = q - ax; } else { ny = Math.sign(py); e = q - ay; }
    const t = clamp(1 - e / rim, 0, 1), f = 1 - Math.sqrt(1 - t * t), i = (y * w + x) * 4; d.data[i] = 128 - nx * f * 127; d.data[i + 1] = 128 - ny * f * 127; d.data[i + 2] = 128; d.data[i + 3] = 255; }
  g.putImageData(d, 0, 0); return c.toDataURL(); };
const glass = (e) => { if (!BENDS || !e) return; const w = e.offsetWidth, h = e.offsetHeight; if (!w || w > 460) return; const q = Math.min(parseFloat(getComputedStyle(e).borderTopLeftRadius) || 0, w / 2, h / 2), key = [w, h, q].join(); let id = lensOf.get(key);
  if (!id) { id = 'lens' + ++lensN; lensOf.set(key, id); lenses.insertAdjacentHTML('beforeend', `<filter id="${id}" x="0" y="0" width="${w}" height="${h}" filterUnits="userSpaceOnUse" color-interpolation-filters="sRGB"><feImage href="${lensMap(w, h, q, Math.min(20, h / 2.4))}" x="0" y="0" width="${w}" height="${h}" preserveAspectRatio="none" result="m"/><feDisplacementMap in="SourceGraphic" in2="m" scale="46" xChannelSelector="R" yChannelSelector="G"/></filter>`); }
  e.style.setProperty('--bend', `url(#${id})`); };
const reglass = (q = app) => requestAnimationFrame(() => $$('.lg', q).forEach(glass));
document.addEventListener('pointerdown', (e) => { const g = e.target.closest('.lg, #dial'); if (!g) return; const b = g.getBoundingClientRect(); g.style.setProperty('--px', e.clientX - b.left + 'px'); g.style.setProperty('--py', e.clientY - b.top + 'px'); }, true); // the glass lights up under the finger

// ---------------------------------------------------------------- the glass wedge, the app's own shape (RadialGeometry, QuarterDonutNavView)
const rad = (d) => d * Math.PI / 180, pt = (q, a) => `${(q * Math.cos(rad(a))).toFixed(2)} ${(q * Math.sin(rad(a))).toFixed(2)}`;
const wedge = (r1, r2, a0, a1, gap = 2.4, fo = 12, fi = 8, at = 0) => { const pt = (q, a) => `${(at + q * Math.cos(rad(a))).toFixed(2)} ${(at + q * Math.sin(rad(a))).toFixed(2)}`; a0 += gap / 2; a1 -= gap / 2; r1 += 2.5; r2 -= 2.5; const o = fo / r2 * 180 / Math.PI, n = fi / r1 * 180 / Math.PI;
  return { body: `M${pt(r2, a0 + o)}A${r2} ${r2} 0 0 1 ${pt(r2, a1 - o)}Q${pt(r2, a1)} ${pt(r2 - fo, a1)}L${pt(r1 + fi, a1)}Q${pt(r1, a1)} ${pt(r1, a1 - n)}A${r1} ${r1} 0 0 0 ${pt(r1, a0 + n)}Q${pt(r1, a0)} ${pt(r1 + fi, a0)}L${pt(r2 - fo, a0)}Q${pt(r2, a0)} ${pt(r2, a0 + o)}Z`, arc: `M${pt(r2, a0 + o + 1.5)}A${r2} ${r2} 0 0 1 ${pt(r2, a1 - o - 1.5)}` }; };
const Ig = (n, x, y, z) => `<svg class="gi" x="${x - z / 2}" y="${y - z / 2}" width="${z}" height="${z}" viewBox="0 0 24 24">${ICONS[n].map(([d, k]) => `<path d="${d}"${k === 'fill' ? ' fill="currentColor" stroke="none"' : ''}/>`).join('')}</svg>`;

// ---------------------------------------------------------------- the round menu
const fan = $('#fan'); let hot = -1, slid = false, fx = 0, fy = 0, fk = 1;
const span = (k) => (k < 2 ? 45 : 22.5), from = (k) => { const i = k < 2 ? k : k - 2; return S.left ? 360 - span(k) * (i + 1) : 180 + span(k) * i; }, tier = (k) => (k < 2 ? [52, 128] : [136, 220]);
fan.innerHTML = `<div class="veil" data-a="fan"></div><div id="pane"></div><svg id="ringsvg" aria-hidden="true"></svg><button id="trig" class="lg" data-a="fan" aria-expanded="false"><svg viewBox="-32 -32 64 64" aria-hidden="true"></svg><span class="ic"></span></button>`;
const drawFan = () => {
  const w = app.clientWidth, h = app.clientHeight; fx = S.left ? 48 : w - 48; fy = h - 50; fk = clamp((Math.min(S.left ? w - fx : fx, fy) - 8) / 220, 0.85, 1);
  Object.assign($('#trig').style, { left: fx - 28 + 'px', top: fy - 28 + 'px' }); const g = $('#ringsvg'); g.setAttribute('viewBox', `0 0 ${w} ${h}`);
  g.innerHTML = `<g transform="translate(${fx} ${fy}) scale(${fk})"><path class="track" d="M${pt(47, S.left ? 270 : 180)}A47 47 0 0 1 ${pt(47, S.left ? 360 : 270)}"/><path class="bead" d="M${pt(47, -6)}A47 47 0 0 1 ${pt(47, 6)}"/>${PLACES.map(([id, t, ic], k) => { const [r1, r2] = tier(k), a = from(k), s = wedge(r1, r2, a, a + span(k)), m = a + span(k) / 2, cr = r1 + 0.57 * (r2 - r1), x = cr * Math.cos(rad(m)), y = cr * Math.sin(rad(m)); return `<g class="w" style="--i:${k};--f:${(S.left ? 1 : -1) * span(k) * (k < 2 ? k : k - 2) * 0.45}deg"><g class="lift" role="button" aria-label="${t}" data-go="${id}" data-a="go:${id}" style="--lx:${(6 * Math.cos(rad(m))).toFixed(1)}px;--ly:${(6 * Math.sin(rad(m))).toFixed(1)}px"><path class="gl" d="${s.body}"/><path class="hi" d="${s.arc}"/><circle class="lens" cx="${x}" cy="${y - 7.5}" r="14"/>${Ig(ic, x, y - 7.5, 18)}<text x="${x}" y="${y + 18}">${t}</text></g></g>`; }).join('')}</g>`;
  $('#pane').style.clipPath = `path('${PLACES.map((_, k) => { const [r1, r2] = tier(k), a = from(k); return wedge(r1 * fk, r2 * fk, a, a + span(k), 2.4, 12, 8, 230).body; }).join('')}')`; Object.assign($('#pane').style, { left: fx - 230 + 'px', top: fy - 230 + 'px' });
  markFan(); glass($('#trig'));
};
const markFan = () => { const k = PLACES.findIndex((p) => p[0] === S.screen), f = hot >= 0 ? hot : Math.max(k, 0);
  $$('.lift', fan).forEach((e, i) => { e.classList.toggle('cur', i === k); e.classList.toggle('hot', i === hot); S.fan ? e.setAttribute('tabindex', 0) : e.removeAttribute('tabindex'); });
  const b = $('.bead', fan); if (b) b.style.transform = `rotate(${from(f) + span(f) / 2}deg)`;
  $('#trig svg').innerHTML = PLACES.map((_, i) => { const a = S.left ? 360 - 15 * (i + 1) : 180 + 15 * i; return `<path class="${i === k ? 'on' : ''}" d="M${pt(29, a + 2.5)}A29 29 0 0 1 ${pt(29, a + 12.5)}"/>`; }).join('');
  swap($('#trig .ic'), S.fan ? 'x' : 'k' + k, I(S.fan ? 'x' : PLACES[Math.max(k, 0)][2])); $('#trig').setAttribute('aria-label', S.fan ? 'Close menu' : 'Menu: ' + PLACES[Math.max(k, 0)][1]); $('#trig').setAttribute('aria-expanded', S.fan);
};
const setFan = (on) => { S.fan = on; hot = -1; app.classList.toggle('fanned', on); buzz(on ? 8 : 4); markFan(); };
const sector = (e) => { const b = app.getBoundingClientRect(); let x = (e.clientX - b.left - fx) / fk, y = (e.clientY - b.top - fy) / fk; if (S.left) x = -x; const q = Math.hypot(x, y); if (q < 52 || q > 226) return -1; let a = Math.atan2(y, x) * 180 / Math.PI; if (a < 0) a += 360; const t = (a - 180) / (q <= 132 ? 45 : 22.5), n = q <= 132 ? 2 : 4; return t < -0.3 || t > n + 0.3 ? -1 : (q <= 132 ? 0 : 2) + clamp(Math.floor(t), 0, n - 1); };
{ const t = $('#trig'); let x0 = null, y0; // tap, or press and slide to a place
  t.addEventListener('pointerdown', (e) => { x0 = e.clientX; y0 = e.clientY; slid = false; t.setPointerCapture(e.pointerId); });
  t.addEventListener('pointermove', (e) => { if (x0 == null) return; if (!slid && Math.hypot(e.clientX - x0, e.clientY - y0) > 8) { slid = true; if (!S.fan) setFan(true); } if (slid) { const k = sector(e); if (k !== hot) { hot = k; if (k >= 0) buzz(5); markFan(); } } });
  t.addEventListener('pointerup', () => { x0 = null; if (slid) { const k = hot; setFan(false); if (k >= 0) go(PLACES[k][0]); } }); t.addEventListener('pointercancel', () => { x0 = null; if (slid) setFan(false); });
  fan.addEventListener('keydown', (e) => { const g = e.target.closest('.lift'); if (g && (e.key === 'Enter' || e.key === ' ')) { e.preventDefault(); act(g.dataset.a); } }); }
$('#rail').innerHTML = PLACES.map(([id, t, ic]) => `<button class="press" data-a="go:${id}" data-go="${id}">${I(ic)}<span>${t}</span></button>`).join('');

// ---------------------------------------------------------------- the TV pill, and the bar while something plays
let ctxKey = '';
const dock = () => {
  const n = S.now, D = $('#dock'), sc = S.screen; markFan(); $$('#rail [data-go]').forEach((e) => (e.dataset.go === sc ? e.setAttribute('aria-current', 'page') : e.removeAttribute('aria-current')));
  app.classList.toggle('nonav', sc === 'settings' || sc === 'find'); app.classList.toggle('onpage', sc === 'browser' && !!S.site); D.classList.toggle('casting', !!n);
  const f = $('#found'); if (f) swap(f, String(S.found), S.found ? `<span class="split"><button data-a="play:w1">${I('cast')}Cast<em> video</em></button><button data-a="foundlist" aria-label="2 videos found. Show the list">2</button></span>` : '');
  const m = S.song?.playing ? S.song.it : null, key = (n ? 's' + n.it.id : 'p' + S.tv) + (m ? m.id : ''); app.classList.toggle('singing', !!m); if (key !== ctxKey) { ctxKey = key;
    D.innerHTML = (m ? `<div class="mini lg song"><span class="pic"><canvas data-s="${m.s}" data-p="0"></canvas></span><button class="t" data-a="go:music" aria-label="${m.t}, ${m.a}. Open Music"><b class="cut">${m.t}</b><span class="sub cut">${m.a}</span></button><button class="ib" data-a="songpause" aria-label="Pause">${I('pause')}</button><button class="ib" data-a="songnext" aria-label="Next song">${I('next')}</button><span class="under"><i></i></span></div>` : '') + (n ? `<div class="mini lg"><button class="pic" data-a="remote" aria-label="Open remote"><canvas id="mini"></canvas></button><button class="t" data-a="remote"><b class="cut">${esc(epName(n.it))}</b><span class="state cut"></span></button>${n.it.live ? `<button class="ib" data-a="chan:-1" aria-label="Previous channel">${I('prev')}</button><button class="ib" data-a="chan:1" aria-label="Next channel">${I('next')}</button>` : `<button class="ib" data-a="toggle" id="spp"></button><button class="ib" data-a="stop" aria-label="Stop casting">${I('stop')}</button>`}<span class="under"><i></i></span></div>` : `<button class="cpill lg press ${S.tv ? 'on' : ''}" data-a="where">${I('tv')}<span class="cut">${S.tv ? tvName() : 'Choose a TV'}</span>${I('chevup')}</button>`); hydrate(D); }
  reglass($('#dock')); sync();
};

// ---------------------------------------------------------------- the remote: the round menu, closed into a full circle
const ZN = [['up', -90, 0, 'vol:2'], ['rg', 0, 0, 'skip:1'], ['dn', 90, 0, 'vol:-2'], ['lf', 180, 0, 'skip:-1'], ['tl', -135, 1, 'subs', 'b-sub'], ['tr', -45, 1, 'audio', 'b-aud'], ['br', 45, 1, 'stop', 'b-stop'], ['bl', 135, 1, 'rmore', 'b-more']];
$('#remote').innerHTML = `<div class="sheetbg"><canvas id="rbg" width="48" height="27"></canvas><i></i></div><div class="grab"></div><div class="rt"><button class="name" data-a="where"><b class="cut" id="rtv"></b><small id="rst" role="status"></small></button><button class="ib" data-a="close" aria-label="Close the remote">${I('x')}</button></div>
<div class="shot"><div class="set"><canvas id="rc"></canvas><span class="cap"></span><span class="big num"></span><span class="lvl"><i></i><b class="num"></b></span><div class="off" hidden></div></div></div>
<div class="rn"><div><h2 id="rti" class="cut"></h2><p class="sub cut" id="rsu"></p></div><button class="pill quiet press" data-a="nextitem" id="b-next"></button></div>
<div class="time" id="rtime" tabindex="0" role="slider" aria-label="Place in the video"><span class="tr"><i></i></span><span class="th"></span></div><div class="tt num"><span id="ta"></span><span id="hint">Turn the circle to move</span><span id="tb"></span></div>
<div class="deck"><div id="dial" role="group" aria-label="Remote. Turn the ring to move through the video"><svg viewBox="-200 -200 400 400" aria-hidden="true"><defs><linearGradient id="gfill" gradientUnits="userSpaceOnUse" x1="-120" y1="-200" x2="120" y2="200"><stop offset="0" stop-color="#fff" stop-opacity=".2"/><stop offset=".5" stop-color="#fff" stop-opacity=".08"/><stop offset="1" stop-color="#fff" stop-opacity=".13"/></linearGradient></defs>${ZN.map(([z, a, o], i) => { const s = wedge(o ? 129 : 58, o ? 199 : 124, a - 45, a + 45, o ? 2 : 3.4, 14, 9); return `<g class="wz" data-w="${z}" style="--i:${i}"><path class="gl" d="${s.body}"/><path class="hi" d="${s.arc}"/></g>`; }).join('')}<circle class="trk" r="126.5"/><path class="bead" d="M${pt(126.5, -7)}A126.5 126.5 0 0 1 ${pt(126.5, 7)}"/><circle class="pbg" r="53"/><circle class="pfg" r="53" pathLength="100" stroke-dasharray="100 100" stroke-dashoffset="100"/></svg>
${ZN.map(([z, a, o, act, id]) => { const q = (o ? 164 : 92) / 4; return `<button class="z ${o ? 'out' : 'in'}" data-z="${z}" data-a="${act}"${id ? ` id="${id}"` : ''} style="left:${(50 + q * Math.cos(rad(a))).toFixed(2)}%;top:${(50 + q * Math.sin(rad(a))).toFixed(2)}%"></button>`; }).join('')}
<button id="core" data-a="toggle"><span class="face"></span></button></div></div>`;
$('[data-z=up]').innerHTML = I('plus') + '<small>Volume</small>'; $('[data-z=up]').setAttribute('aria-label', 'Volume up'); $('[data-z=dn]').innerHTML = I('minus'); $('[data-z=dn]').setAttribute('aria-label', 'Volume down');
$('#b-stop').innerHTML = I('stop') + '<span>Stop</span>'; $('#b-more').innerHTML = I('more') + '<span>More</span>';
const R = $('#remote'), set = (e, t) => { if (e && e.textContent !== t) e.textContent = t; };
const swap = (e, k, h) => { if (e && e.dataset.k !== k) { e.dataset.k = k; e.innerHTML = h; } };

const stateText = () => { const n = S.now; if (!n) return ''; if (S.lost) return 'Connection lost'; if (n.starting) return `Starting on ${tvName()}`; if (S.wait) return S.wait; if (S.note) return S.note; return n.playing ? (n.it.live ? 'Live' : 'Playing') : 'Paused'; };
const sync = () => {
  const n = S.now, pos = n ? S.scrub ?? n.pos : 0, f = n ? (n.it.live ? n.it.prog : n.it.photo ? 1 : pos / n.it.dur) : 0, busy = !!(S.wait || (n && n.starting));
  root.style.setProperty('--glow', T.it && T.playing ? { harbour: '#2f6ea8', road: '#d9703a', ridge: '#c98a62', market: '#c2405a', forest: '#6f9a70', train: '#3f8f96', news: '#2a6ba6', pitch: '#3c9a52', planet: '#a84a34', kitchen: '#c99a55' }[T.it.s] || '#a8562f' : 'transparent');
  if (S.song?.playing && $('.song .under i')) $('.song .under i').style.width = S.song.pos / S.song.it.dur * 100 + '%';
  if (!n) return;
  const line = `${stateText()}${S.note || S.lost || n.starting ? '' : ' on ' + tvName()}`;
  set($('.mini:not(.song) .state'), S.wait ? S.wait + '…' : app.clientWidth < 400 && !S.note ? stateText() : line); set($('#heroeye'), line); const u = $('.mini:not(.song) .under'); if (u) { u.classList.toggle('wait', busy); $('i', u).style.width = f * 100 + '%'; }
  for (const e of [$('#spp'), $('#heropp')]) if (e) { swap(e, n.playing ? 'p' : 'r', I(n.playing ? 'pause' : 'play')); e.setAttribute('aria-label', n.playing ? 'Pause' : 'Play'); }
  if ($('#heroline')) $('#heroline').style.width = f * 100 + '%'; if (n.it.dur) set($('#heroleft'), clock(n.it.dur - pos) + ' left');
  const live = n.it.live, still = live || n.it.photo;
  set($('#rtv'), tvName()); set($('#rst'), stateText() + (S.wait ? '…' : '')); $('#rst').className = S.lost ? 'bad' : 'hot';
  set($('#rti'), n.it.series ? epName(n.it) : n.it.t); set($('#rsu'), live ? n.it.now : n.it.web ? 'From ' + n.it.web : n.it.a || 'From this phone' + (n.it.kind ? ' · ' + n.it.kind : ''));
  set($('#ta'), live ? '19:30' : n.it.photo ? '' : clock(pos)); set($('#tb'), live ? 'Next: ' + n.it.next : n.it.photo ? '' : '−' + clock(n.it.dur - pos));
  $('#rtime .tr i').style.width = f * 100 + '%'; $('#rtime .th').style.left = f * 100 + '%'; $('#rtime .th').style.display = still ? 'none' : '';
  const sl = $('#rtime'); sl.setAttribute('aria-valuemin', 0); sl.setAttribute('aria-valuemax', n.it.dur || 100); sl.setAttribute('aria-valuenow', Math.round(pos)); sl.setAttribute('aria-valuetext', live ? n.it.now : `${clock(pos)} of ${clock(n.it.dur || 0)}`);
  set($('.shot .big'), clock(pos)); set($('.shot .cap'), still || n.it.music || n.starting ? '' : cap(S.sub, n.pos));
  swap($('#core .face'), n.playing ? 'p' : 'r', I(n.playing ? 'pause' : 'play')); $('#core').setAttribute('aria-label', n.playing ? 'Pause' : 'Play'); $('#dial').classList.toggle('wait', busy); $('.pfg').style.strokeDashoffset = busy ? '' : 100 - f * 100;
  const zl = $('[data-z=lf]'), zr = $('[data-z=rg]'); swap(zl, still ? 'c' : 's', I(still ? 'prev' : 'back10')); swap(zr, still ? 'c' : 's', I(still ? 'next' : 'fwd10')); zl.setAttribute('aria-label', live ? 'Previous channel' : still ? 'Previous photo' : 'Back 10 seconds'); zr.setAttribute('aria-label', live ? 'Next channel' : still ? 'Next photo' : 'Forward 10 seconds');
  const bs = $('#b-sub'), ba = $('#b-aud'), nx = nextUp(), on = S.sub !== 'Off' && !live;
  swap(bs, live ? 'live' : S.sub, live ? I('list') + '<span>Channels</span>' : I('subs') + `<span>${S.sub === 'Off' ? 'Subtitles' : S.sub.split(',')[0]}</span>`); bs.dataset.a = live ? 'channels' : 'subs'; bs.classList.toggle('on', on); $('[data-w=tl]').classList.toggle('cur', on); bs.setAttribute('aria-label', live ? 'Channels' : 'Subtitles: ' + S.sub);
  swap(ba, live ? 'live' : S.audio, live ? I('refresh') + '<span>Last</span>' : I('audio') + `<span>${S.audio}</span>`); ba.dataset.a = live ? 'lastch' : 'audio'; ba.setAttribute('aria-label', live ? 'Last channel' : 'Audio: ' + S.audio);
  $('#b-next').hidden = !nx; if (nx) swap($('#b-next'), nx.id, I('next') + 'Next'); $('#b-next').setAttribute('aria-label', nx ? 'Next: ' + nx.t : '');
  $('#hint').hidden = still; $('.deck').classList.toggle('away', S.lost); const off = $('.shot .off'); const want = S.lost ? 'lost' : n.starting ? 'start' : ''; if (off.dataset.k !== want) { off.dataset.k = want; off.hidden = !want; off.innerHTML = want === 'lost' ? `<b>${tvName()} stopped answering</b><span style="font-size:13px">Trying again for ten minutes</span><span class="two"><button class="pill quiet" data-a="labfix">Try now</button><button class="pill" data-a="here">Play here</button></span>` : want ? '<span class="spin"></span>' : ''; }
};

const openRemote = () => { if (!S.now) return; if (S.fan) setFan(false); app.classList.add('remoting'); $('#rc').width = 0; R.classList.add('on'); dock(); };
// What lies underneath can't be reached, by a finger, a key or TalkBack
const shade = () => { const sh = $('#sheet').classList.contains('on'), rem = app.classList.contains('remoting'), pl = app.classList.contains('playing'); view.inert = $('#dock').inert = $('#rail').inert = $('#fan').inert = sh || rem || pl; R.inert = sh || !rem; $('#player').inert = sh || !pl; $('#sheet').inert = !sh; };
new MutationObserver(shade).observe(app, { attributes: true, attributeFilter: ['class'] });
const closeRemote = () => { R.classList.remove('on'); app.classList.remove('remoting'); dock(); if (S.screen === 'home') render(); };

// ---------------------------------------------------------------- telling the TV, and hearing from it
const buzz = (n = 8) => { try { navigator.vibrate?.(n); } catch {} };
let waitT, noteT, seq = 0;
const tell = (label, apply, land) => { // the phone shows the change at once, the TV confirms a moment later
  if (S.lost) { say('The TV isn’t answering. Nothing was changed.'); return; }
  const before = { ...S, now: S.now && { ...S.now } }, id = ++seq; apply(); S.wait = label; S.note = ''; buzz(); dock();
  clearTimeout(waitT); waitT = setTimeout(() => { if (S.lost) { Object.assign(S, { vol: before.vol, mute: before.mute, sub: before.sub, audio: before.audio, now: before.now, wait: null }); say('The TV didn’t answer, so it’s back as it was.'); dock(); return; } if (id !== seq) return; land?.(); mirror(); S.wait = null;  dock(); }, S.slow ? 2600 : 320);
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
const ask = (it) => sheet(epName(it), `<p class="sub">${S.tv ? 'On ' + tvName() : 'On this phone'}</p><div class="two" style="gap:12px"><button class="press" data-a="from:${it.id}:${it.at}">${pic(it.s, it.at / it.dur, '<span class="bar"><i style="width:' + it.at / it.dur * 100 + '%"></i></span>')}<span class="pill" style="width:100%;margin-top:10px">Resume from ${clock(it.at)}</span></button><button class="press" data-a="from:${it.id}:0">${pic(it.s, 0.01)}<span class="pill quiet" style="width:100%;margin-top:10px">Start over</span></button></div><p class="sub" style="padding-top:10px">Subtitles and audio stay as you left them: ${S.sub}, ${S.audio}.</p>`);
const choose = (it) => sheet(it.t, `<div class="two"><button class="pill" data-a="ontv:${it.id}">${I('tv')}${S.tv ? tvName() : 'Choose a TV'}</button><button class="pill quiet" data-a="onphone:${it.id}">${I('phone')}This phone</button></div>`);

// Taps from Home, beside what the app needs today (counted in its code)
const TODAY = { v: 4, w: 3, k: 6, m: 4, p: 4 }; let cT;
const goal = (it) => { if (S.screen === 'home' && !it.live) S.counting = false; const t = TODAY[it.id[0]]; if (!t || !S.taps || !S.counting || S.taps > t) return; S.counting = false; const e = $('#count'); e.textContent = `${S.taps} ${S.taps === 1 ? 'tap' : 'taps'} from Home. Today: ${t}.`; e.classList.add('on'); clearTimeout(cT); cT = setTimeout(() => e.classList.remove('on'), 4200); S.taps = 0; };

// ---------------------------------------------------------------- player on this phone
const PL = $('#player');
const watch = (it, at) => { if (S.song) S.song.playing = false; phone = { it, pos: at || 0, playing: true, scrub: null }; app.classList.add('playing'); PL.classList.remove('bare');
  PL.innerHTML = `<div class="film"><canvas></canvas><span class="shot" style="position:absolute;inset:0;display:block;pointer-events:none"><span class="cap"></span></span></div><div class="ui"><div class="rt" style="padding:8px"><button class="ib" data-a="pclose" aria-label="Close">${I('down')}</button><b class="cut" style="flex:1">${esc(it.t)}</b><button class="pill press" data-a="totv">${I('tv')}TV</button></div>
  <div class="ctl"><div class="mid"><button class="ib" data-a="pskip:-10" aria-label="Back 10 seconds">${I('back10')}</button><button data-a="ptoggle" id="pcore"><span class="face"></span></button><button class="ib" data-a="pskip:10" aria-label="Forward 10 seconds">${I('fwd10')}</button></div>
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
let dialAt = -1e4; document.addEventListener('click', (e) => { if (e.timeStamp - dialAt < 450 && !e.target.closest('#core')) { e.stopPropagation(); e.preventDefault(); } }, true); // a tap on the circle must not also press what it just opened
{
  const d = $('#dial'); let a0, sum, mode, z, rep, tick;
  const ang = (e) => { const b = d.getBoundingClientRect(); return Math.atan2(e.clientY - b.top - b.height / 2, e.clientX - b.left - b.width / 2) * 180 / Math.PI; };
  const far = (e) => { const b = d.getBoundingClientRect(); return Math.hypot(e.clientX - b.left - b.width / 2, e.clientY - b.top - b.height / 2) / b.width; };
  const zone = (a, q) => q < 0.316 ? (a > -135 && a <= -45 ? 'up' : a > -45 && a <= 45 ? 'rg' : a > 45 && a <= 135 ? 'dn' : 'lf') : a < -90 ? 'tl' : a < 0 ? 'tr' : a < 90 ? 'br' : 'bl', lit = (on) => { z?.classList.toggle('hit', on); if (z) $(`[data-w=${z.dataset.z}]`).classList.toggle('hot', on); }, turn = (a) => { $('.bead', d).style.transform = `rotate(${a}deg)`; };
  d.addEventListener('pointerdown', (e) => { const q = far(e); if (!S.now || q > 0.51) return; if (q < 0.142) { mode = 'core'; return; } d.setPointerCapture(e.pointerId); a0 = ang(e); sum = 0; mode = 'press'; z = $(`[data-z=${zone(a0, q)}]`, d); lit(true); if (z.matches('[data-z=up],[data-z=dn]')) rep = setTimeout(function again() { act(z.dataset.a); rep = setTimeout(again, 130); mode = 'held'; }, 380); });
  d.addEventListener('pointermove', (e) => { if (mode !== 'press' && mode !== 'jog') return; const a = ang(e); let k = a - a0; if (k > 180) k -= 360; if (k < -180) k += 360; a0 = a; sum += k; const n = S.now;
    if (mode === 'press' && Math.abs(sum) > 9 && n && n.it.dur) { mode = 'jog'; R.classList.add('turned'); clearTimeout(rep); lit(false); S.scrub = n.pos; tick = 0; R.classList.add('scrub'); }
    if (mode === 'jog') { S.scrub = clamp(S.scrub + k * Math.max(60, n.it.dur / 12) / 360, 0, n.it.dur); if (Math.floor(sum / 15) !== tick) { tick = Math.floor(sum / 15); buzz(3); } turn(a); sync(); } });
  const end = (e) => { clearTimeout(rep); lit(false); if (mode === 'jog') { const to = S.scrub; S.scrub = null; R.classList.remove('scrub');  seekTv(to); } else if (mode === 'press' && e.type === 'pointerup') { lit(true); const y = z; dialAt = e.timeStamp; setTimeout(() => { y.classList.remove('hit'); $(`[data-w=${y.dataset.z}]`).classList.remove('hot'); }, 170); act(z.dataset.a); } mode = null; };
  d.addEventListener('pointerup', end); d.addEventListener('pointercancel', end);
  let y0 = null; const zones = $$('.rt,.shot,.rn', R);
  zones.forEach((t) => { t.addEventListener('pointerdown', (e) => { if (e.target.closest('.off')) return; y0 = e.clientY; }); }); 
  R.addEventListener('pointermove', (e) => { if (y0 == null) return; const y = Math.max(0, e.clientY - y0); if (y > 6) { R.classList.add('drag'); R.style.transform = `translateY(${y}px)`; } });
  const drop = (e) => { if (y0 == null) return; const y = e.clientY - y0; y0 = null; R.classList.remove('drag'); R.style.transform = ''; if (y > 90) closeRemote(); };
  R.addEventListener('pointerup', drop); R.addEventListener('pointercancel', drop); R.addEventListener('pointerleave', drop);
}

// ---------------------------------------------------------------- sheets
const SH = $('#sheet'); let back;
const sheet = (t, html) => { $('#toast').classList.remove('on'); if (!SH.classList.contains('on')) back = document.activeElement; SH.classList.remove('tall'); SH.innerHTML = `<div class="grab"></div><div class="sh"><h2>${esc(t)}</h2><button class="ib" data-a="shut" aria-label="Close">${I('x')}</button></div>${html}`; SH.setAttribute('aria-label', t); SH.scrollTop = 0; SH.classList.add('on'); shade(); $('#scrim').classList.add('on'); hydrate(SH); };
const shut = () => { if (!SH.classList.contains('on')) return; SH.classList.remove('on'); shade(); $('#scrim').classList.remove('on'); back?.focus?.({ preventScroll: true }); if (phone) wake(); };
$('#scrim').addEventListener('click', shut);
{ let y0 = null; SH.addEventListener('pointerdown', (e) => { y0 = SH.scrollTop < 2 && e.clientY - SH.getBoundingClientRect().top < 74 ? e.clientY : null; }); SH.addEventListener('pointermove', (e) => { if (y0 != null && e.clientY > y0) { SH.style.transition = 'none'; SH.style.transform = `translateY(${e.clientY - y0}px)`; } }); const up = (e) => { if (y0 == null) return; const y = e.clientY - y0; y0 = null; SH.style.transition = SH.style.transform = ''; if (y > 70) shut(); }; SH.addEventListener('pointerup', up); SH.addEventListener('pointercancel', up); }
const opt = (a, ic, t, s = '', cls = '', end = '') => `<button class="opt ${cls}${ic ? '' : ' plain'}" data-a="${a}">${ic ? well(ic) : ''}<span><b>${esc(t)}</b>${s ? `<span class="sub">${esc(s)}</span>` : ''}</span>${end}</button>`;
let undoFn, toT; const say = (t, u) => { undoFn = u; const e = $('#toast'); e.innerHTML = `<span>${esc(t)}</span>${u ? '<button data-a="undo">Undo</button>' : ''}`; e.classList.add('on'); clearTimeout(toT); toT = setTimeout(() => e.classList.remove('on'), u ? 5000 : 2600); };

const where = () => sheet('Where should it play?', opt('tv:', 'phone', 'This phone', '', S.tv ? '' : 'on', S.tv ? '' : I('check')) + TVS.map(([id, n, k]) => opt('tv:' + id, id === 'tv2' ? 'cast' : 'tv', n, S.busy === id ? 'Connecting' : k, id === S.tv ? 'on' : '', S.busy === id ? '<span class="spin"></span>' : id === S.tv ? I('check') : '')).join('') + opt('say:The address opens here, as today', 'plus', 'TV not listed?', 'Add it by address') + `<p class="sub" style="padding-top:8px">Everything you tap plays there until you change it.</p>`);
// A few tracks: a plain list. Many: yours on top, then all by language, with a search box.
const FEW = { subs: [['English', 'In the video'], ['Malayalam', 'Your file'], ['Hindi', 'Your file']], audio: [['Japanese', 'Original, 5.1'], ['English', 'Stereo'], ['Hindi', 'Stereo']] };
const MANY = { v4: { audio: [['Japanese', 'Original, 5.1'], ['English', '5.1'], ['Hindi', 'Stereo'], ['Tamil', 'Stereo']],
  subs: [['Arabic', 'Full'], ['Chinese', 'Simplified'], ['Chinese, traditional', 'Traditional'], ['English', 'Full'], ['English, hard of hearing', 'With sounds described'], ['English, signs', 'Only signs and songs'], ['French', 'Full'], ['German', 'Full'], ['Hindi', 'Full'], ['Indonesian', 'Full'], ['Malayalam', 'Your file'], ['Spanish', 'Spain'], ['Spanish, Latin America', 'Latin America'], ['Tamil', 'Full'], ['Telugu', 'Full']] } };
const YOURS = ['English', 'Malayalam', 'Hindi'], listOf = (kind) => (MANY[(phone?.it || S.now?.it)?.id] || FEW)[kind];
const tracks = (kind) => { const s = kind === 'subs', l = listOf(kind), cur = s ? S.sub : S.audio, big = l.length > 7;
  const row = ([n, d]) => opt(`${kind}:${n}`, null, n.split(',')[0], d, n === cur ? 'on' : '', n === cur ? I('check') : ''), off = s ? opt('subs:Off', null, 'Off', '', cur === 'Off' ? 'on' : '', cur === 'Off' ? I('check') : '') : '', help = s ? opt('subhelp', 'info', 'Missing, or not in time?', 'Add a file, search online, move the timing') : '', kept = '<p class="sub" style="padding-top:8px">Kept for this video, also after you close the app.</p>';
  const top = l.filter(([n]) => n === cur || YOURS.includes(n)).sort((a, b) => (b[0] === cur) - (a[0] === cur));
  sheet(s ? 'Subtitles' : 'Audio', big ? `<label class="field tf">${I('search')}<input id="tf" type="search" autocomplete="off" placeholder="Find a language" aria-label="Find a language"></label><div id="tl">${off}<h3>Yours</h3>${top.map(row).join('')}<h3>All ${l.length}</h3><div class="tight">${l.map(row).join('')}</div>${help}${kept}</div>` : off + l.map(row).join('') + help + kept); if (big) { SH.classList.add('tall'); trackRow = row; trackHome = $('#tl').innerHTML; } };
let trackRow, trackHome; const findTrack = (q) => { q = q.trim().toLowerCase(); const l = listOf('subs').filter((t) => t.join(' ').toLowerCase().includes(q)); $('#tl').innerHTML = q ? (l.map(trackRow).join('') || '<p class="sub" style="padding:14px 6px">Not in this film.</p>' + opt('subhelp', 'search', 'Search online', 'Or add a file')) : trackHome; };
const subHelp = () => sheet('Fix the subtitles', `<h3>Timing</h3><div class="step"><button class="ib" data-a="sync:-0.5" aria-label="Earlier">${I('minus')}</button><b class="num" id="syncv">${syncT()}</b><button class="ib" data-a="sync:0.5" aria-label="Later">${I('plus')}</button></div><div class="two"><button class="pill quiet" data-a="say:Your files open here">${I('folder')}Add a file</button><button class="pill quiet" data-a="say:OpenSubtitles search opens here">${I('search')}Search online</button></div>`);
const asToday = (t, s, v = '') => `<button class="opt" style="grid-template-columns:1fr auto;padding-left:14px" data-a="say:${t} works as it does today"><span><b>${t}</b><span class="sub">${s}</span></span><span class="sub">${v}</span></button>`;
const syncT = () => (S.sync ? `${Math.abs(S.sync).toFixed(1)} s ${S.sync < 0 ? 'earlier' : 'later'}` : 'In time');
const more = (it) => sheet(it.t, `<div class="two"><button class="pill" data-a="ontv:${it.id}">${I('tv')}Cast to TV</button><button class="pill quiet" data-a="onphone:${it.id}">${I('phone')}On this phone</button></div>` + opt('queueadd:' + it.id, 'list', 'Add to queue') + (it.music ? '' : opt('say:The folder plays on from here', 'folder', 'Play the folder from here')) + opt('say:Android’s share menu opens here', 'share', 'Share') + opt('say:Name, folder, size and format', 'info', 'Details'));

// ---------------------------------------------------------------- the preview's own tools
const lab = () => `<h2>Try it like your own phone</h2><p class="sub" style="margin:6px 0 4px;font-size:15px">Your app’s own look, now in liquid glass, with the improvements in it. Videos and channels are made up. Nothing here is connected to a real TV.</p>
<h3 style="padding-top:16px">On the TV’s own remote</h3><div class="two"><button class="pill quiet" data-a="labpause">${I('pause')}Play or pause</button><button class="pill quiet" data-a="labvol">${I('volume')}Louder</button><button class="pill quiet" data-a="labaud">${I('audio')}Change audio</button><button class="pill quiet" data-a="labskip">${I('fwd10')}Skip ahead</button></div>
<h3 style="padding-top:12px">What if</h3>${[['slow', 'The TV answers slowly', 'See what shows while it waits'], ['lost', 'The TV drops out', 'Start a video first'], ['left', 'Left hand', 'Moves the round menu']].map(([k, t, s]) => `<button class="opt" style="grid-template-columns:1fr auto;padding-left:14px" role="switch" aria-checked="${!!S[k]}" data-a="switch:${k}"><span><b>${t}</b><span class="sub">${s}</span></span><span class="sw"></span></button>`).join('')}
<div class="two"><button class="pill quiet" data-a="theme:${document.body.classList.contains('light') ? 'dark' : 'light'}">${document.body.classList.contains('light') ? 'Dark look' : 'Light look'}</button><button class="pill quiet" data-a="labreset">Begin again</button></div>`;
const drawLab = () => { $('#lab').innerHTML = lab(); if (SH.classList.contains('on') && SH.dataset.lab) { SH.innerHTML = '<div class="grab"></div>' + lab(); } };
$('#labbtn').addEventListener('click', () => { sheet('Preview', ''); SH.dataset.lab = 1; SH.innerHTML = '<div class="grab"></div>' + lab(); });

const theme = () => { const v = root.dataset.theme, sys = matchMedia('(prefers-color-scheme:light)').matches; const light = S.theme === 'light' || (S.theme === 'auto' && (v ? v === 'light' : sys)); document.body.classList.toggle('light', light); document.body.style.colorScheme = light ? 'light' : 'dark'; };
new MutationObserver(theme).observe(root, { attributes: true, attributeFilter: ['data-theme'] }); matchMedia('(prefers-color-scheme:light)').addEventListener('change', theme);
const modes = () => { document.body.classList.toggle('calm', S.calm); document.body.classList.toggle('solid', S.solid); app.classList.toggle('left', S.left); drawFan(); };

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
  queue: () => { sheet('Queue', S.queue.map((id) => { const v = find(id); return `<button class="opt" data-a="play:${id}">${pic(v.s, 0.3)}<span><b>${v.t}</b><span class="sub">${clock(v.dur)}</span></span></button>`; }).join('') || '<p class="sub">Nothing is queued. Hold a video to add it.</p>'); },
  queueadd: (id) => { S.queue.push(id); shut(); render(); say('Added to the queue', () => { S.queue.pop(); render(); }); },
  sleep: () => sheet('Sleep timer', ['Off', '15 min', '30 min', '1 hour', 'After this'].map((x) => opt('setsleep:' + x, 'clock', x, '', (S.sleep || 'Off') === x ? 'on' : '')).join('')), setsleep: (x) => { S.sleep = x === 'Off' ? '' : x; shut(); sync(); },
  rmore: () => sheet('More', `<h3>TV volume</h3><label class="volrow">${I(S.mute ? 'mute' : 'volume')}<input type="range" id="vol" min="0" max="100" value="${S.vol}" aria-label="TV volume" style="--v:${S.vol}%"><b class="num">${S.vol}</b></label>` + opt('here', 'phone', 'Continue on this phone', 'From the same second') + opt('where', 'tv', 'Switch TV', tvName()) + opt('mutes', S.mute ? 'mute' : 'volume', S.mute ? 'Sound on' : 'Mute') + opt('sleep', 'clock', 'Sleep timer', S.sleep || 'Off') + (S.now?.it.dur ? opt('queue', 'list', 'Queue', S.queue.length ? S.queue.length + ' waiting' : 'Empty') : '') + opt('rmore2', 'gear', 'Picture and sound', 'Quality, sound the TV can’t play, details')), mutes: () => { shut(); A.mute(); }, shut: () => shut(), fan: () => { if (slid) { slid = false; return; } setFan(!S.fan); }, askfor: (id) => ask(find(id)), resumephone: (id) => { S.counting = false; watch(find(id), find(id).at); }, endfind: () => go(S.prev || 'home'),
  rmore2: () => sheet('Picture and sound', opt('say:Language and quality of a website’s video', 'list', 'Picture quality', 'Best for this TV') + opt('say:Converts sound that the TV can’t play', 'music', 'Sound the TV can’t play', 'Converted when needed') + opt('report', 'info', 'How this cast is going', 'Start, skips and stops')),
  moreset: () => sheet('More settings', asToday('Double-tap skip', 'How far a skip goes', '10 s') + asToday('Online subtitles', 'Your OpenSubtitles key', 'Not set') + `<button class="opt" style="grid-template-columns:1fr auto;padding-left:14px" role="switch" aria-checked="${S.calm}" data-a="switch:calm"><span><b>Less motion</b><span class="sub">Simple fades</span></span><span class="sw"></span></button>` + `<button class="opt plain" role="switch" aria-checked="${!!S.solid}" data-a="switch:solid"><span><b>Reduce transparency</b><span class="sub">Solid backgrounds instead of glass</span></span><span class="sw"></span></button>` + asToday('Clear browsing data', 'History, cookies and cache') + asToday('Save a backup', 'Playlists, favourites, places and settings') + asToday('Restore a backup', 'Adds to what is here') + asToday('About Zinc Cast', 'TVs and compatibility, licences')),
  report: () => sheet('This cast', '<p class="sub">Sample numbers</p>' + [['First picture', '1.8 s'], ['Last skip', '0.9 s'], ['Stops to load', 'None'], ['TV answers in', '0.3 s']].map(([a, b]) => `<div class="opt" style="grid-template-columns:1fr auto;padding-left:14px"><b>${a}</b><b class="num">${b}</b></div>`).join('')),
  song: (id) => { S.song = { it: find(id), pos: 0, playing: true }; buzz(); if (S.screen === 'music') render(); dock(); }, songplay: () => { S.song.playing = true; if (S.screen === 'music') render(); dock(); }, songnext: () => A.song(M[(M.indexOf(S.song.it) + 1) % M.length].id),
  songpause: () => { S.song.playing = false; if (S.screen === 'music') render(); dock(); say('Paused. Resume it in Music.'); },
  stop: () => { const k = S.now; if (!k) return; if (k.it.dur) k.it.at = k.pos; S.now = null; mirror(); closeRemote(); dock(); mark(); render(); say('Stopped. Your place is kept.', () => { S.now = k; mirror(); dock(); mark(); render(); }); },
  here: () => { const n = S.now; if (!n) return; shut(); S.now = null; S.lost = false; mirror(); closeRemote(); drawLab(); dock(); watch(n.it, n.pos); }, totv: () => { const p = phone; if (!S.tv) { S.tv = 'tv1'; } p.it.at = p.pos; phone = null; PL.classList.remove('on'); app.classList.remove('playing'); cast(p.it, p.pos); },
  pclose: unwatch, ptoggle: () => { phone.playing = !phone.playing; wake(); }, pskip: (d) => { phone.pos = clamp(phone.pos + +d, 0, phone.it.dur || 1e9); buzz(); },
  speed: () => sheet('Speed', [0.5, 1, 1.25, 1.5, 2].map((x) => opt('setspeed:' + x, 'speed', x + '×', x === 1 ? 'Normal' : '', S.rate === x ? 'on' : '')).join('')), setspeed: (x) => { S.rate = +x; shut(); },
  pmore: () => sheet('More', opt('speed', 'speed', 'Speed', S.rate === 1 ? 'Normal' : S.rate + '×') + opt('say:Fit, fill or stretch', 'fit', 'Picture size', 'Fit') + opt('say:Locks the screen against touches', 'lock', 'Lock the screen') + opt('say:Set point A, then point B', 'refresh', 'Repeat a part') + opt('say:Swipe the left edge to change it', 'brightness', 'Brightness') + opt('sleep', 'clock', 'Sleep timer') + opt('say:Automatic or one you pick', 'gear', 'Decoder', 'Automatic')),
 group: (x) => { S.group = x; render(); }, folder: (x) => { S.folder = x; render(); }, sort: () => sheet('Sort by', ['Newest', 'Name', 'Longest', 'Largest'].map((x, i) => opt('say:Sorted', 'sort', x, '', i ? '' : 'on')).join('')),
  series: () => sheet(series, inSeries(V[0]).map((v) => `<button class="opt" data-a="ep:${v.id}">${pic(v.s, 0.2 + 0.2 * +v.id[1])}<span><b>Episode ${v.id[1]}</b><span class="sub">${v.at >= v.dur ? 'Watched' : v.at > 5 ? clock(v.dur - v.at) + ' left' : clock(v.dur)}</span></span></button>`).join('') + `<div class="two"><button class="pill" data-a="ep:v2">${I('play')}Play episode 2</button><button class="pill quiet" data-a="say:All three play in order">Play all</button></div>`), ep: (id) => { shut(); play(find(id)); },
  fav: (id) => { const c = find(id); c.fav = !c.fav; render(); buzz(); }, playlists: () => sheet('Playlists', opt('say:Opens this playlist', 'tv', 'My channels', '11,487 channels, updated today', 'on', I('check')) + opt('say:Opens this playlist', 'file', 'Malayalam', '38 channels, from a file') + opt('say:Paste a link or pick a file', 'plus', 'Add a playlist', 'A link or a file') + opt('say:A link to a TV guide', 'list', 'TV guide', 'From the playlist')),
  site: (n) => { S.site = +n || null; S.found = false; if (S.screen !== 'browser') go('browser'); else { render(); dock(); } $('#s-browser').scrollTop = 0; if (S.site) setTimeout(() => { if (S.site) { S.found = true; buzz(10); dock(); } }, 900); },
  pagevideo: () => play(W[0]), foundlist: () => sheet('Videos on this page', W.map((w) => `<button class="opt" data-a="ep:${w.id}">${pic(w.s, 0.55)}<span><b>${w.t}</b><span class="sub">${w.q}, works on your TV</span></span>${I('play')}</button>`).join('') + opt('subs', 'subs', 'Subtitles from this page', S.sub) + opt('say:The site’s languages and qualities', 'list', 'Language and quality', 'Hindi, 1080p') + '<p class="sub" style="padding-top:8px">3 ads or hidden players were left out.</p>'),
  tabs: () => sheet('Tabs', opt('say:You’re on this page', 'globe', 'Loftfilm', 'Night ferry, episode 4', 'on') + opt('say:Switches to this tab', 'globe', 'Kinobox', 'Start page') + opt('site:0', 'plus', 'New tab')), pagemenu: () => sheet('This page', opt('say:Loads the page again', 'refresh', 'Reload') + opt('tabs', 'tabs', 'Tabs', '2 open') + opt('say:Added to your sites', 'star', 'Add to your sites') + opt('pagemore', 'more', 'More', 'Share, history, ads, desktop site')),
  pagemore: () => sheet('More for this page', opt('say:Android’s share menu opens here', 'share', 'Share') + opt('history', 'clock', 'History') + opt('switch:ads', 'block', 'Block ads on this site', S.ads ? 'On' : 'Off') + opt('say:Shows the computer version', 'globe', 'Desktop site', 'Off') + opt('say:Goes to the page you came back from', 'chevright', 'Forward')), history: () => sheet('History', opt('say:Opens the page', 'globe', 'Night ferry, episode 4', 'Today, 19:02') + opt('say:Opens the page', 'globe', 'Kinobox', 'Yesterday')), editsites: () => sheet('Your sites', SITES.map(([n]) => opt('say:Rename, move or remove it', 'globe', n)).join('') + opt('say:Type an address', 'plus', 'Add a site')),
  findopen: () => { shut(); S.prev = S.screen; go('find'); $('#q').focus(); }, say: (t) => say(t), undo: () => { $('#toast').classList.remove('on'); undoFn?.(); }, theme: (x) => { S.theme = x; theme(); render(); drawLab(); },
  switch: (k) => { if (k === 'lost' && !S.now && !S.lost) { say('Start something on the TV first'); return; } S[k] = !S[k]; modes(); if (S.screen === 'settings') render(); drawLab(); if (k === 'lost') { T.playing = !S.lost && !!S.now?.playing; if (S.lost) { S.wait = null; if (SH.dataset.lab) shut(); openRemote(); } } dock(); }, labfix: () => { S.lost = false; mirror(); drawLab(); dock(); say(`${tvName()} is back`); },
  labpause: () => S.now ? (heard(S.now.playing ? 'Paused on the TV itself' : 'Started on the TV itself', () => { S.now.playing = !S.now.playing; }), shutLab()) : say('Start something on the TV first'), labvol: () => S.now ? (heard('Volume changed on the TV', () => { S.vol = clamp(S.vol + 5, 0, 100); S.mute = false; }), shutLab(), level()) : say('Start something on the TV first'), labaud: () => S.now ? (heard('Audio changed on the TV', () => { S.audio = AUD[(AUD.indexOf(S.audio) + 1) % 3]; }), shutLab()) : say('Start something on the TV first'), labskip: () => S.now?.it.dur ? (heard('Skipped on the TV itself', () => { S.now.pos = Math.min(S.now.it.dur - 5, S.now.pos + 60); }), shutLab()) : say('Start a video on the TV first'), labreset: () => location.reload(),
};
const shutLab = () => { if (SH.classList.contains('on')) { shut(); openRemote(); } };
const act = (s) => { const [k, ...r] = s.split(':'); if (k === 'say') return A.say(r.join(':')); A[k]?.(...r); };
document.addEventListener('click', (e) => {
  const b = e.target.closest('[data-a]'); if (!b) return; if (!b.closest('#lab, #labbtn') && !(SH.dataset.lab && b.closest('#sheet, #scrim'))) S.taps++; else if (b.closest('#sheet') && b.dataset.a.startsWith('theme')) S.theme = '';
  const inSheet = b.closest('#sheet') && !SH.dataset.lab, a = b.dataset.a; if (!SH.classList.contains('on')) delete SH.dataset.lab;
  if (inSheet && a.startsWith('say:')) shut(); if (inSheet && a.startsWith('play:')) shut(); if (b.id === 'core' && e.detail === 0) return act(a); act(a);
});
{ let h, held = false; document.addEventListener('pointerdown', (e) => { const b = e.target.closest('[data-hold]'); held = false; clearTimeout(h); if (b) { const x = e.clientX, y = e.clientY; h = setTimeout(() => { held = true; buzz(16); act(b.dataset.hold); }, 480); const mv = (m) => { if (Math.hypot(m.clientX - x, m.clientY - y) > 10) off(); }, off = () => { clearTimeout(h); removeEventListener('pointermove', mv); removeEventListener('pointerup', off); removeEventListener('pointercancel', off); }; addEventListener('pointermove', mv); addEventListener('pointerup', off); addEventListener('pointercancel', off); } }); document.addEventListener('click', (e) => { if (held) { held = false; e.stopPropagation(); e.preventDefault(); } }, true); document.addEventListener('contextmenu', (e) => { if (e.target.closest('[data-hold]')) e.preventDefault(); }); }
document.addEventListener('keydown', (e) => { if (e.key === 'Escape') { if (S.fan) setFan(false); else if (SH.classList.contains('on')) shut(); else if (phone) unwatch(); else if (R.classList.contains('on')) closeRemote(); } });
$('#labbtn').addEventListener('pointerdown', () => { SH.dataset.lab = 1; });
view.addEventListener('input', (e) => { if (e.target.id === 'q') { $('#hits').innerHTML = hits(e.target.value); hydrate($('#hits')); } });
view.addEventListener('keydown', (e) => { if (e.key === 'Enter' && e.target.id === 'q') { e.target.blur(); act('site:1'); } });
SH.addEventListener('input', (e) => { if (e.target.id === 'tf') findTrack(e.target.value); if (e.target.id === 'vol') { const v = +e.target.value; e.target.style.setProperty('--v', v + '%'); set($('.volrow b'), String(v)); tell('Volume', () => { S.vol = v; S.mute = false; }); } });

// ---------------------------------------------------------------- the clock
let t0 = 0, tDraw = 0, tSlow = 0, tBg = 0;
const canvasFor = (c, max = 900) => { const w = c.clientWidth, k = Math.min(devicePixelRatio || 1, 2); if (!w) return null; const W0 = Math.min(max, Math.round(w * k)); if (c.width !== W0) { c.width = W0; c.height = Math.round(W0 * c.clientHeight / w); } return c.getContext('2d'); };
const frame = (t) => {
  const dt = Math.min(0.25, (t - t0) / 1000); t0 = t; const n = S.now;
  if (n && n.playing && !n.starting && !S.lost) { if (n.it.dur) { n.pos += dt; if (n.pos >= n.it.dur) { n.pos = n.it.dur; n.playing = false; } } else n.pos += dt; }
  if (T.it && T.playing) T.pos += dt; if (S.song?.playing) { S.song.pos += dt; if (S.song.pos >= S.song.it.dur) A.songnext(); } if (phone && phone.playing) phone.pos = Math.min(phone.it.dur || 1e9, phone.pos + dt * S.rate);
  if (t - tDraw > (S.calm ? 300 : 33)) { tDraw = t; const p = (x, pos) => (x.live ? x.prog + pos / 5000 : x.photo ? x.p : pos / x.dur);
    if (n && R.classList.contains('on')) { const g = canvasFor($('#rc')); if (g) { const pos = S.scrub ?? n.pos; SCENES.draw(g, n.it.s, g.canvas.width, g.canvas.height, p(n.it, pos), S.scrub != null ? pos : n.pos); if (t - tBg > 160) { tBg = t; $('#rbg').getContext('2d').drawImage(g.canvas, 0, 0, 48, 27); } } }
    if ($('#room').offsetParent !== null) { const g = $('#roomtv').getContext('2d'); if (T.it) { SCENES.draw(g, T.it.s, 960, 540, p(T.it, T.pos), T.pos); if (!T.playing) { g.fillStyle = 'rgba(0,0,0,.4)'; g.fillRect(0, 0, 960, 540); g.fillStyle = '#fff'; g.fillRect(452, 230, 18, 80); g.fillRect(490, 230, 18, 80); } } $('#roomidle').hidden = !!T.it; $('#roomidle').style.display = T.it ? 'none' : ''; $('#roomtv').style.visibility = T.it ? '' : 'hidden'; set($('#roomcap'), T.it && !T.it.live && !T.it.photo && !T.it.music ? cap(T.sub, T.pos) : ''); set($('#roomidle b'), tvName() || 'TV'); }
    if (phone) { const c = $('.film canvas', PL), g = canvasFor(c); const pos = phone.pos, d = phone.it.dur; if (g) SCENES.draw(g, phone.it.s, g.canvas.width, g.canvas.height, p(phone.it, pos), pos); const sc = phone.scrub, q = sc ?? pos, f = d ? q / d : 0; if ($('#ptime')) { $('#ptime .tr i').style.width = f * 100 + '%'; $('#ptime .th').style.left = f * 100 + '%'; const pv = $('.pv', PL), w = $('#ptime').clientWidth; pv.style.left = clamp(f * w, 88, Math.max(88, w - 88)) + 'px'; if (sc != null) { SCENES.draw($('canvas', pv).getContext('2d'), phone.it.s, 352, 198, f, sc); set($('b', pv), clock(sc)); } set($('#pa'), d ? clock(q) : 'Live'); set($('#pb'), d ? '−' + clock(d - q) : ''); swap($('#pcore .face'), phone.playing ? 'p' : 'r', I(phone.playing ? 'pause' : 'play')); $('#pcore').setAttribute('aria-label', phone.playing ? 'Pause' : 'Play'); set($('.film .cap', PL), phone.it.live || phone.it.music || phone.it.photo ? '' : cap(S.sub, pos)); } }
  }
  if (t - tSlow > 250) { tSlow = t; if (n || S.song) sync(); if (n) { const m = $('#mini'); if (m) { const g = canvasFor(m); if (g) SCENES.draw(g, n.it.s, g.canvas.width, g.canvas.height, n.it.live ? n.it.prog : n.pos / (n.it.dur || 1), n.pos); } } }
  requestAnimationFrame(frame);
};
let rz; addEventListener('resize', () => { clearTimeout(rz); rz = setTimeout(() => { hydrate(app); drawFan(); }, 120); });
theme(); modes(); drawLab(); go('home'); requestAnimationFrame(frame);
}
