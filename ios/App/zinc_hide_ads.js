/*
 * Zinc Cast ad hiding. Injected at document start into every frame of a Browser page. It tells the
 * app this frame's address and the class names and ids in it; the app answers with the selectors
 * its filter lists hide there. It adds one style sheet and nothing else: no list can run code here.
 *
 * An element that is or holds a video (or a frame that can go full screen, which is what players
 * are) is never hidden: it gets the data-zinc-show mark, and every rule leaves marked elements alone.
 */
(function () {
  if (window.__zincHideAds) return;
  window.__zincHideAds = true;
  var port = window.zincHide;
  if (!port || typeof port.postMessage !== 'function' || !/^https?:$/.test(location.protocol)) return;

  var SHOW = 'data-zinc-show';
  var MAX_NAMES = 20000, PER_MESSAGE = 500;
  var sheet = null, exceptions = [], seen = {}, count = 0, classes = [], ids = [], timer = null;

  function send(m) { try { port.postMessage(JSON.stringify(m)); } catch (e) { /* the app is gone */ } }

  function hide(selectors) {
    if (!selectors.length) return;
    try {
      // A sheet made this way isn't subject to the page's rules on inline styles.
      if (!sheet) sheet = new CSSStyleSheet();
      selectors.forEach(function (s) {
        var rule = (s.indexOf(',') < 0 ? s : ':is(' + s + ')') + ':not([' + SHOW + ']){display:none!important}';
        try { sheet.insertRule(rule, sheet.cssRules.length); } catch (e) { /* a selector this WebView doesn't know */ }
      });
      var all = Array.from(document.adoptedStyleSheets);
      if (all.indexOf(sheet) < 0) document.adoptedStyleSheets = all.concat([sheet]);
    } catch (e) { /* an old WebView: requests are still blocked */ }
  }

  function keep(player) {
    for (var p = player; p && p.nodeType === 1 && !p.hasAttribute(SHOW); p = p.parentElement) p.setAttribute(SHOW, '');
  }
  function keepPlayers(root) {
    var found = 'video,iframe[allowfullscreen],iframe[webkitallowfullscreen],iframe[allow*="fullscreen"]';
    if (root.matches && root.matches(found)) keep(root);
    root.querySelectorAll(found).forEach(keep);
  }

  function name(list, prefix, n) {
    if (!n || n.length > 200 || seen[prefix + n] || count >= MAX_NAMES) return;
    seen[prefix + n] = 1; count++;
    list.push(n);
  }
  function names(el) {
    if (typeof el.id === 'string') name(ids, '#', el.id);
    if (el.classList) for (var i = 0; i < el.classList.length; i++) name(classes, '.', el.classList[i]);
  }
  function look(root) {
    if (root.nodeType === 1) names(root);
    root.querySelectorAll('[id],[class]').forEach(names);
    later();
  }
  function later() {
    if (timer || !(classes.length || ids.length)) return;
    timer = setTimeout(function () {
      timer = null;
      send({ c: classes.splice(0, PER_MESSAGE), i: ids.splice(0, PER_MESSAGE), e: exceptions });
      later();
    }, 50);
  }

  function watch(lookUp) {
    keepPlayers(document);
    if (lookUp) look(document);
    new MutationObserver(function (changes) {
      changes.forEach(function (c) {
        if (c.type === 'attributes') { if (lookUp) { names(c.target); later(); } return; }
        c.addedNodes.forEach(function (n) {
          if (n.nodeType !== 1) return;
          keepPlayers(n);
          if (lookUp) look(n);
        });
      });
    }).observe(document, { subtree: true, childList: true, attributes: lookUp, attributeFilter: lookUp ? ['class', 'id'] : undefined });
  }

  port.onmessage = function (e) {
    var m;
    try { m = JSON.parse(e.data); } catch (x) { return; }
    if (m.page) { exceptions = m.e || []; watch(!!m.look); }
    hide(m.hide || []);
  };
  send({ u: location.href });
})();
