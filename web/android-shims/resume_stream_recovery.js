(function () {
  'use strict';
  if (window.__agyResumeStreamRecovery && window.__agyResumeStreamRecovery.__installed) {
    return;
  }

  var activeStreams = new Set();
  var origFetch = typeof window.fetch === 'function' ? window.fetch.bind(window) : null;
  var lastRecoverAt = 0;
  var debounceTimer = null;

  function isStreamUrl(url) {
    if (!url || typeof url !== 'string') return false;
    return /\/(?:exa\.|jetski\.|google\.)/.test(url) &&
      /(?:Stream|Subscribe)/i.test(url);
  }

  function wrapStreamingFetch(resource, init) {
    var url = typeof resource === 'string' ? resource : (resource && resource.url) || '';
    if (!isStreamUrl(url)) {
      return origFetch(resource, init);
    }
    var controller = new AbortController();
    var entry = { controller: controller, url: url, closed: false };
    activeStreams.add(entry);

    var mergedInit = init ? Object.assign({}, init) : {};
    var upstreamSignal = mergedInit.signal || (resource && typeof resource === 'object' ? resource.signal : null);
    if (upstreamSignal) {
      if (upstreamSignal.aborted) {
        activeStreams.delete(entry);
        return origFetch(resource, init);
      }
      upstreamSignal.addEventListener('abort', function () {
        entry.closed = true;
        activeStreams.delete(entry);
        try { controller.abort(upstreamSignal.reason); } catch (_) { controller.abort(); }
      }, { once: true });
    }
    mergedInit.signal = controller.signal;

    return origFetch(resource, mergedInit).then(function (resp) {
      if (!resp || !resp.body || typeof resp.body.getReader !== 'function') {
        entry.closed = true;
        activeStreams.delete(entry);
        return resp;
      }
      return resp;
    }, function (err) {
      entry.closed = true;
      activeStreams.delete(entry);
      throw err;
    });
  }

  if (origFetch) {
    window.fetch = function (resource, init) {
      return wrapStreamingFetch(resource, init);
    };
  }

  function recoverStreams(reason) {
    var now = Date.now();
    if (now - lastRecoverAt < 800) return;
    lastRecoverAt = now;
    if (!activeStreams.size) return;
    console.info('[AGY StreamRecovery] resetting ' + activeStreams.size + ' stream(s) on ' + (reason || 'resume'));
    var snapshot = Array.from(activeStreams);
    activeStreams.clear();
    for (var i = 0; i < snapshot.length; i++) {
      var entry = snapshot[i];
      if (entry && !entry.closed) {
        entry.closed = true;
        try { entry.controller.abort(); } catch (_) {}
      }
    }
  }

  window.addEventListener('agy:host-resume', function () {
    recoverStreams('agy:host-resume');
  });

  document.addEventListener('visibilitychange', function () {
    if (document.visibilityState !== 'visible') return;
    if (debounceTimer) clearTimeout(debounceTimer);
    debounceTimer = setTimeout(function () {
      debounceTimer = null;
      recoverStreams('visibilitychange');
    }, 350);
  });

  window.__agyResumeStreamRecovery = {
    __installed: true,
    recover: recoverStreams,
    activeCount: function () { return activeStreams.size; }
  };
})();
