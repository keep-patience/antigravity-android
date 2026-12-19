(function () {
  'use strict';
  if (window !== window.top) return;
  if (window.__agyPowertoolsLoader && window.__agyPowertoolsLoader.__installed) return;

  var loaded = false;
  var loading = false;
  var pollTimer = null;
  var eventSeq = 0;
  var eventTimer = null;
  var attempts = 0;
  var MAX_ATTEMPTS = 120; // ~6 minutes while nodejs installs on first launch

  function installHostBinding() {
    if (typeof globalThis.__agyPowertoolsHost === 'function') return;
    globalThis.__agyPowertoolsHost = function (payloadJson) {
      try {
        var token = globalThis.__AG_NATIVE_BRIDGE_TOKEN__ || '';
        if (globalThis.Android && typeof globalThis.Android.powertoolsRpc === 'function') {
          globalThis.Android.powertoolsRpc(token, String(payloadJson || '{}'));
          return;
        }
      } catch (e) {
        console.warn('[AGY Powertools] powertoolsRpc error:', e);
      }
      try {
        var parsed = JSON.parse(String(payloadJson || '{}'));
        if (parsed && typeof parsed.id === 'number' && typeof globalThis.__agyPowertoolsReceive === 'function') {
          globalThis.__agyPowertoolsReceive(parsed.id, { error: 'Android Powertools bridge unavailable' });
        }
      } catch (_) {}
    };
  }

  function startEventPoller() {
    if (eventTimer) return;
    eventTimer = setInterval(function () {
      if (!loaded) return;
      fetch('/__agy_powertools__/events?since=' + eventSeq, { cache: 'no-store' })
        .then(function (r) { return r.ok ? r.json() : null; })
        .then(function (data) {
          if (!data || !Array.isArray(data.events)) return;
          for (var i = 0; i < data.events.length; i++) {
            var ev = data.events[i];
            if (ev && typeof ev.seq === 'number' && ev.seq > eventSeq) {
              eventSeq = ev.seq;
            }
            if (ev && typeof ev.expression === 'string' && ev.expression) {
              try { (0, eval)(ev.expression); } catch (e) {
                console.warn('[AGY Powertools] live event eval error:', e);
              }
            }
          }
        })
        .catch(function () {});
    }, 3000);
  }

  function loadNativeScript() {
    if (loaded || loading) return;
    loading = true;
    installHostBinding();
    var script = document.createElement('script');
    script.src = '/__agy_powertools__/native-source.js?origin=' +
      encodeURIComponent(location.origin) +
      '&t=' + Date.now();
    script.async = true;
    script.onload = function () {
      loaded = true;
      loading = false;
      if (pollTimer) { clearInterval(pollTimer); pollTimer = null; }
      console.info('[AGY Powertools] Android WebView native bundle loaded.');
      startEventPoller();
    };
    script.onerror = function (err) {
      loading = false;
      console.warn('[AGY Powertools] Failed to load native-source.js, will retry:', err);
    };
    (document.head || document.documentElement).appendChild(script);
  }

  function checkReady() {
    if (loaded || loading) return;
    attempts += 1;
    if (attempts > MAX_ATTEMPTS) {
      if (pollTimer) { clearInterval(pollTimer); pollTimer = null; }
      return;
    }
    fetch('/__agy_powertools__/status', { cache: 'no-store' })
      .then(function (r) { return r.ok ? r.json() : null; })
      .then(function (status) {
        if (status && status.ready === true) {
          loadNativeScript();
        }
      })
      .catch(function () {});
  }

  installHostBinding();
  checkReady();
  pollTimer = setInterval(checkReady, 3000);

  window.__agyPowertoolsLoader = {
    __installed: true,
    reload: function () { loaded = false; loading = false; checkReady(); }
  };
})();
