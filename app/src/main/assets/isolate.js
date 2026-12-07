(function () {
  if (window.__frostInstalled) return;
  if (!document.documentElement) return;
  window.__frostInstalled = true;

  var started = Date.now();
  var cached = null;
  var reported = false;
  var errorReported = false;
  var readySent = false;
  var lastDeep = 0;
  var lastStats = { shadow: 0, iframes: [] };
  var observer = null;
  var scheduled = false;
  var SKIP = /^(SCRIPT|STYLE|LINK|META|TITLE|HEAD|NOSCRIPT)$/;

  function report(msg) {
    try {
      if (window.FrostBridge) window.FrostBridge.report(String(msg));
    } catch (e) {}
  }

  function imp(el, css) {
    for (var k in css) el.style.setProperty(k, css[k], 'important');
  }

  // Ищем все <video>: в обычном DOM, в открытых shadow root и в iframe того же origin.
  function collect(root, out, depth, stats) {
    if (!root || depth > 8 || !root.querySelectorAll) return;
    var vids = root.querySelectorAll('video');
    for (var i = 0; i < vids.length; i++) out.push(vids[i]);
    var all = root.querySelectorAll('*');
    for (var j = 0; j < all.length; j++) {
      var e = all[j];
      if (e.shadowRoot) {
        stats.shadow++;
        collect(e.shadowRoot, out, depth + 1, stats);
      }
      if (e.tagName === 'IFRAME') {
        stats.iframes.push(e.src || '(без src)');
        try {
          var d = e.contentDocument;
          if (d) collect(d, out, depth + 1, stats);
        } catch (x) {}
      }
    }
  }

  function area(v) {
    var r = v.getBoundingClientRect();
    return r.width * r.height;
  }

  function findVideo(stats, allowDeep) {
    var list = [];
    var fast = document.getElementsByTagName('video');
    for (var f = 0; f < fast.length; f++) list.push(fast[f]);
    if (!list.length && allowDeep) collect(document, list, 0, stats);
    if (!list.length) return null;
    var best = list[0];
    for (var i = 1; i < list.length; i++) {
      if (area(list[i]) > area(best)) best = list[i];
    }
    return best;
  }

  // Поднимаемся от видео к корню страницы: прячем всех «соседей» на пути
  // и сбрасываем стили предков, которые мешают position:fixed.
  function isolate(v) {
    var docsSeen = [];
    var el = v;
    var guard = 0;
    while (el && guard++ < 200) {
      var doc = el.ownerDocument;
      if (docsSeen.indexOf(doc) < 0) docsSeen.push(doc);
      if (el === doc.body || el === doc.documentElement) {
        var win = doc.defaultView;
        var fe = null;
        try { fe = win && win.frameElement; } catch (x) {}
        if (!fe) break;
        el = fe;
        continue;
      }
      var p = el.parentNode;
      if (!p) break;
      var sibs = p.children || [];
      for (var i = 0; i < sibs.length; i++) {
        var s = sibs[i];
        if (s !== el && !SKIP.test(s.tagName)) {
          s.style.setProperty('display', 'none', 'important');
        }
      }
      if (el !== v) {
        imp(el, {
          'transform': 'none', 'filter': 'none', 'contain': 'none',
          'will-change': 'auto', 'perspective': 'none', 'backdrop-filter': 'none',
          'overflow': 'visible', 'margin': '0', 'padding': '0', 'border': '0',
          'max-width': 'none', 'max-height': 'none', 'clip-path': 'none'
        });
        if (el.tagName === 'IFRAME') {
          imp(el, {
            'position': 'fixed', 'top': '0', 'left': '0', 'width': '100vw',
            'height': '100vh', 'z-index': '2147483646', 'background': '#000'
          });
        }
      }
      // ShadowRoot (nodeType 11) -> поднимаемся к элементу-хозяину.
      el = (p.nodeType === 11 && p.host) ? p.host : p;
    }
    for (var d = 0; d < docsSeen.length; d++) {
      var dd = docsSeen[d];
      if (dd.documentElement) imp(dd.documentElement, { 'background': '#000', 'overflow': 'hidden' });
      if (dd.body) imp(dd.body, { 'background': '#000', 'overflow': 'hidden', 'margin': '0', 'padding': '0' });
    }
    imp(v, {
      'position': 'fixed', 'top': '0', 'left': '0', 'width': '100vw', 'height': '100vh',
      'z-index': '2147483647', 'background': '#000', 'object-fit': 'contain',
      'display': 'block', 'visibility': 'visible', 'opacity': '1', 'transform': 'none',
      'margin': '0', 'padding': '0', 'border': '0', 'max-width': 'none', 'max-height': 'none'
    });
  }

  function run() {
    var v = cached;
    if (!v || !v.isConnected) {
      var deep = Date.now() - lastDeep > 1000;
      if (deep) {
        lastDeep = Date.now();
        lastStats = { shadow: 0, iframes: [] };
      }
      v = findVideo(lastStats, deep);
      cached = v;
    }
    if (!v) {
      if (!reported && Date.now() - started > 20000) {
        reported = true;
        var srcs = lastStats.iframes.slice(0, 2).map(function (s) { return String(s).substring(0, 70); });
        report('Видео не найдено. iframe: ' + lastStats.iframes.length + ' ' + srcs.join(' | ') +
               '; shadow: ' + lastStats.shadow);
      }
      return;
    }
    isolate(v);
    v.removeAttribute('controls');
    if (v.muted) v.muted = false;
    if (v.volume === 0) v.volume = 1;
    if (v.paused && !window.__frostUserPaused) {
      var r = v.play();
      if (r && r.catch) r.catch(function () {});
    }
    if (!readySent) {
      readySent = true;
      try { if (window.FrostBridge && window.FrostBridge.ready) window.FrostBridge.ready(); } catch (e) {}
    }
    if (observer) {
      observer.disconnect();
      observer = null;
    }
  }

  function safeRun() {
    try {
      run();
    } catch (e) {
      if (!errorReported) {
        errorReported = true;
        report('Ошибка скрипта: ' + (e && e.message ? e.message : e));
      }
    }
  }

  // Статистика воспроизведения для диагностики лагов.
  window.__frostStats = function () {
    try {
      var v = (cached && cached.isConnected) ? cached : findVideo({ shadow: 0, iframes: [] }, true);
      if (!v) return 'видео не найдено';
      var q = v.getVideoPlaybackQuality ? v.getVideoPlaybackQuality() : null;
      var out = v.videoWidth + 'x' + v.videoHeight;
      if (q) out += ', кадров: ' + q.totalVideoFrames + ', потеряно: ' + q.droppedVideoFrames;
      return out;
    } catch (e) {
      return 'ошибка: ' + e.message;
    }
  };


  // ---- Выбор качества через родное меню плеера VK ----
  // Мы не знаем точную разметку плеера, поэтому ищем кнопку настроек и пункты по тексту.
  // Скрытые (display:none) элементы тоже можно «нажать» программно, поэтому меню не мелькает.
  function allElements() {
    var out = [];
    (function walk(root, depth) {
      if (!root || depth > 8 || !root.querySelectorAll) return;
      var all = root.querySelectorAll('*');
      for (var i = 0; i < all.length; i++) {
        var e = all[i];
        out.push(e);
        if (e.shadowRoot) walk(e.shadowRoot, depth + 1);
        if (e.tagName === 'IFRAME') {
          try { if (e.contentDocument) walk(e.contentDocument, depth + 1); } catch (x) {}
        }
      }
    })(document, 0);
    return out;
  }

  function press(el) {
    var types = ['pointerdown', 'mousedown', 'pointerup', 'mouseup', 'click'];
    for (var i = 0; i < types.length; i++) {
      var Ctor = types[i].indexOf('pointer') === 0 && window.PointerEvent ? PointerEvent : MouseEvent;
      el.dispatchEvent(new Ctor(types[i], { bubbles: true, cancelable: true, view: window }));
    }
  }

  function ownText(e) {
    var t = '';
    for (var i = 0; i < e.childNodes.length; i++) {
      if (e.childNodes[i].nodeType === 3) t += e.childNodes[i].nodeValue;
    }
    return t.replace(/\s+/g, ' ').trim();
  }

  function fullText(e) {
    return (e.textContent || '').replace(/\s+/g, ' ').trim();
  }

  function labelOf(e) {
    return (e.getAttribute('aria-label') || e.getAttribute('title') || e.getAttribute('data-testid') || '');
  }

  function findGear(els) {
    var re = /настройк|settings|качеств|quality/i;
    for (var i = 0; i < els.length; i++) {
      var e = els[i];
      if (e.tagName === 'VIDEO') continue;
      if (re.test(labelOf(e))) return e;
    }
    return null;
  }

  function optionRegex(q) {
    if (q === 'auto') return /^(авто|auto)/i;
    return new RegExp('^' + q + '\\s*p?(\\s|$)', 'i');
  }

  function findByText(els, re) {
    // Сначала элементы, где совпадает собственный текст, потом любые с коротким полным текстом.
    var i, e;
    for (i = 0; i < els.length; i++) {
      e = els[i];
      if (re.test(ownText(e))) return e;
    }
    for (i = 0; i < els.length; i++) {
      e = els[i];
      var t = fullText(e);
      if (t.length <= 24 && re.test(t)) return e;
    }
    return null;
  }

  function labelsHint(els) {
    var seen = [];
    for (var i = 0; i < els.length && seen.length < 8; i++) {
      var l = labelOf(els[i]);
      if (l && l.length < 40 && seen.indexOf(l) < 0) seen.push(l);
    }
    return seen.join(' | ') || 'нет подписей';
  }

  window.__frostSetQuality = function (q, manual) {
    var busy = window.__frostQualityBusy;
    if (busy) return;
    window.__frostQualityBusy = true;
    function done(msg, ok) {
      window.__frostQualityBusy = false;
      if (!ok || manual) report(msg);
    }
    try {
      var label = q === 'auto' ? 'Авто' : q + 'p';
      var re = optionRegex(q);
      var els = allElements();
      var gear = findGear(els);
      if (!gear) {
        // Возможно, пункты уже в разметке без кнопки.
        var direct = findByText(els, re);
        if (direct) { press(direct); return done('Качество: ' + label, true); }
        return done('Не нашёл кнопку настроек плеера. Подписи: ' + labelsHint(els), false);
      }
      press(gear);
      setTimeout(function () {
        try {
          var e1 = allElements();
          var opt = findByText(e1, re);
          if (opt) { press(opt); return done('Качество: ' + label, true); }
          // Возможно, нужно сначала открыть подменю «Качество».
          var sub = findByText(e1, /^(качество|quality)/i);
          if (!sub) return done('Не нашёл пункт «' + label + '» в меню плеера', false);
          press(sub);
          setTimeout(function () {
            try {
              var e2 = allElements();
              var opt2 = findByText(e2, re);
              if (opt2) { press(opt2); return done('Качество: ' + label, true); }
              done('Не нашёл пункт «' + label + '» в подменю качества', false);
            } catch (err) { done('Ошибка выбора качества: ' + err.message, false); }
          }, 500);
        } catch (err) { done('Ошибка выбора качества: ' + err.message, false); }
      }, 500);
    } catch (err) {
      done('Ошибка выбора качества: ' + err.message, false);
    }
  };

  // Пауза / продолжить (вызывается из приложения по кнопке ОК на пульте).
  window.__frostToggle = function () {
    try {
      var v = (cached && cached.isConnected) ? cached : findVideo({ shadow: 0, iframes: [] }, true);
      if (!v) return '';
      if (v.paused) {
        window.__frostUserPaused = false;
        var r = v.play();
        if (r && r.catch) r.catch(function () {});
        return 'Воспроизведение';
      }
      window.__frostUserPaused = true;
      v.pause();
      return 'Пауза';
    } catch (e) {
      return '';
    }
  };

  function schedule() {
    if (scheduled) return;
    scheduled = true;
    setTimeout(function () { scheduled = false; safeRun(); }, 120);
  }

  safeRun();
  if (!cached && window.MutationObserver) {
    observer = new MutationObserver(schedule);
    observer.observe(document.documentElement, { childList: true, subtree: true });
  }
  setInterval(safeRun, 2000);
})();
