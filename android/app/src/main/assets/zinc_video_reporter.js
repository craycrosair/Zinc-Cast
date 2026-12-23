/*
 * Zinc Cast video reporter. Injected at document start into every frame of a Browser page
 * (AndroidX WebKit addDocumentStartJavaScript), including cross-origin player iframes.
 *
 * It reads the page, posts reports, and only ever pauses media in its own frame, when
 * the app asks ("zinc:pause") or when the document becomes hidden. While media plays it also sends
 * a bare "zinc:alive" heartbeat every 3 s, so the app keeps (or regains) this frame's channel and
 * can pause it. It still never starts
 * playback and never sends anything anywhere else.
 */
(function () {
  if (window.__zincVideoReporter) return;
  window.__zincVideoReporter = true;
  var port = window.zincVideo;
  if (!port || typeof port.postMessage !== 'function') return;

  function pauseAll() {
    document.querySelectorAll('video,audio').forEach(function (m) {
      try { m.pause(); } catch (e) {}
    });
  }

  port.onmessage = function (e) {
    if (e && e.data === 'zinc:pause') pauseAll();
  };

  document.addEventListener('visibilitychange', function () {
    if (document.visibilityState === 'hidden') pauseAll();
  });

  // Heartbeat while media plays: the app may drop this frame's channel (frame limit, page start)
  // and only learns it again from a message; reports are sent only on change.
  var beat = null;
  function anyPlaying() {
    var on = false;
    document.querySelectorAll('video,audio').forEach(function (m) { if (!m.paused && !m.ended) on = true; });
    return on;
  }
  // At most one heartbeat a second, so a page that restarts playback after every pause can't
  // turn the pause into a tight message loop.
  var lastAlive = 0;
  function alive() {
    var now = performance.now(); // monotonic: a wall-clock step back must not mute the heartbeat
    if (now - lastAlive < 1000) return;
    lastAlive = now;
    try { port.postMessage('zinc:alive'); } catch (e) {}
  }
  function heartbeat() {
    alive();
    if (beat) return;
    beat = setInterval(function () {
      var on = false;
      try { on = anyPlaying(); } catch (e) {}
      if (!on) { clearInterval(beat); beat = null; return; }
      alive();
    }, 3000);
  }
  document.addEventListener('play', heartbeat, true);
  document.addEventListener('playing', heartbeat, true);

  var drmSeen = false;
  document.addEventListener('encrypted', function () { drmSeen = true; soon(); }, { capture: true, passive: true });

  var isTop = window === window.top;
  var last = '';
  var MEDIA_LINK = /\.(mp4|m4v|webm|mkv|mov|m3u8|mpd)$/i;
  var MAYBE_MEDIA = /\.(mp4|m4v|webm|mkv|mov|m3u8|mpd)/i;

  function abs(u) {
    if (!u) return null;
    try { var a = new URL(u, location.href).href; return /^https?:/i.test(a) ? a : null; } catch (e) { return null; }
  }

  function geometry(el) {
    var r = el.getBoundingClientRect();
    var w = Math.round(r.width), h = Math.round(r.height);
    var shown = w > 0 && h > 0;
    if (shown) {
      if (el.checkVisibility) {
        shown = el.checkVisibility({ checkOpacity: true, checkVisibilityCSS: true, opacityProperty: true, visibilityProperty: true });
      } else {
        var s = getComputedStyle(el);
        shown = s.display !== 'none' && s.visibility !== 'hidden' && parseFloat(s.opacity || '1') > 0.05;
      }
    }
    // Ancestors faded to (almost) nothing: overlay tricks such as opacity:0 click-jacking frames.
    for (var p = el; shown && p && p.nodeType === 1; p = p.parentElement) {
      if (parseFloat(getComputedStyle(p).opacity || '1') < 0.1) shown = false;
    }
    if (shown && (r.right < 0 || r.bottom < -2000)) shown = false; // parked off-screen
    return { w: w, h: h, v: shown };
  }

  function text(el, max) {
    return el ? (el.textContent || '').replace(/\s+/g, ' ').trim().slice(0, max || 200) : null;
  }

  function attr(sel, name) {
    var e = document.querySelector(sel);
    return e ? e.getAttribute(name) : null;
  }

  function scan() {
    var media = [];
    document.querySelectorAll('video,audio').forEach(function (m) {
      var g = geometry(m);
      var src = m.currentSrc || m.src || '';
      if (/^(blob|data):/i.test(src)) src = '';
      var sources = [];
      m.querySelectorAll('source[src]').forEach(function (s) { var a = abs(s.getAttribute('src')); if (a) sources.push(a); });
      var tracks = [];
      m.querySelectorAll('track[src]').forEach(function (t) {
        var kind = (t.getAttribute('kind') || 'subtitles').toLowerCase();
        if (kind !== 'subtitles' && kind !== 'captions') return;
        var a = abs(t.getAttribute('src'));
        if (a) tracks.push({ src: a, label: (t.getAttribute('label') || '').slice(0, 80), lang: (t.getAttribute('srclang') || '').slice(0, 16) });
      });
      media.push({ src: abs(src), sources: sources.slice(0, 8), tracks: tracks.slice(0, 16), w: g.w, h: g.h, visible: g.v,
        playing: !m.paused && !m.ended && m.readyState > 2, drm: !!m.mediaKeys });
    });
    var frames = [];
    document.querySelectorAll('iframe').forEach(function (f) {
      var src = abs(f.getAttribute('src') || f.src);
      if (!src) return;
      var g = geometry(f);
      var allow = (f.getAttribute('allow') || '').toLowerCase();
      frames.push({ src: src, w: g.w, h: g.h, visible: g.v,
        fullscreen: f.hasAttribute('allowfullscreen') || f.hasAttribute('webkitallowfullscreen') || allow.indexOf('fullscreen') >= 0 });
    });
    var report = { frameUrl: location.href, media: media.slice(0, 20), frames: frames.slice(0, 30), drm: drmSeen };

    if (isTop) {
      var links = [];
      var pageIsMedia = MEDIA_LINK.test(location.pathname); // then "#part" is a media link too
      document.querySelectorAll('a[href]').forEach(function (a) {
        // Looked at as text first: resolving every address of a long page takes far longer.
        if (!pageIsMedia && !MAYBE_MEDIA.test(a.getAttribute('href'))) return;
        var h = abs(a.getAttribute('href'));
        if (h && MEDIA_LINK.test(h.split(/[?#]/)[0])) links.push({ href: h, text: text(a, 80) || a.getAttribute('aria-label') || '' });
      });
      var servers = [];
      document.querySelectorAll('select').forEach(function (s) {
        var label = ((s.name || '') + ' ' + (s.className || '') + ' ' + (s.getAttribute('aria-label') || '')).toLowerCase();
        var opts = Array.prototype.slice.call(s.options);
        var all = opts.map(function (o) { return o.text; }).join(' ').toLowerCase();
        if (!/server|mirror|source/.test(label) && !/server/.test(all)) return;
        opts.forEach(function (o) {
          var label = text(o, 80);
          // Placeholders ("Select Video Server") are not servers.
          if (!o.value || o.disabled || !label || /^(select|choose|pick)\b/i.test(label)) return;
          servers.push({ label: label, selected: s.selectedIndex === o.index });
        });
      });
      document.querySelectorAll('[class*="srv"].on,[class*="srv"].active,[class*="server"].active,[class*="server"].on,[class*="server"][aria-selected="true"]')
        .forEach(function (b) {
          var t = text(b, 80);
          if (t && !/^(select|choose|pick)\b/i.test(t)) servers.push({ label: t, selected: true });
        });
      report.page = {
        title: document.title || null,
        heading: text(document.querySelector('h1'), 200),
        videoName: attr('[itemtype*="VideoObject"] [itemprop="name"]', 'content') || attr('meta[property="og:title"]', 'content'),
        servers: servers.slice(0, 20)
      };
      report.links = links.slice(0, 20);
    }

    var json = JSON.stringify(report);
    if (json !== last) { last = json; port.postMessage(json); }
  }

  var timer = null;
  function soon() {
    if (timer) return;
    timer = setTimeout(function () { timer = null; try { scan(); } catch (e) { /* never break the page */ } }, 400);
  }
  document.addEventListener('DOMContentLoaded', soon);
  window.addEventListener('load', soon);
  ['play', 'playing', 'pause', 'loadedmetadata', 'emptied'].forEach(function (ev) { document.addEventListener(ev, soon, true); });
  window.addEventListener('scroll', soon, { passive: true });
  window.addEventListener('resize', soon);
  try {
    new MutationObserver(soon).observe(document, { subtree: true, childList: true, attributes: true,
      attributeFilter: ['src', 'style', 'class', 'hidden', 'selected'] });
  } catch (e) { /* ignore */ }
  // Players change without DOM mutations (state, size); re-check for a while, then stop.
  var ticks = 0;
  var iv = setInterval(function () { if (++ticks > 200) clearInterval(iv); soon(); }, 3000);
})();
