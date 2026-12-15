(function () {
  const IGNORE_EXT_RE = /\.(js|mjs|css|png|jpe?g|webp|svg|gif|ico|bmp|avif|heic|heif|tiff?|woff2?|ttf|otf|eot|vtt|srt|ass|json|map|xml|html?)(\?|$|#)/i;
  const IMAGE_FORMAT_PARAM_RE = /[?&](format|ext|fm|f|output|type)=(png|jpe?g|webp|gif|svg|ico|bmp|avif)(&|$|#)/i;

  function isLikelyImage(url) {
    if (!url || !/^https?:/i.test(url)) return true;
    const cleanPath = url.split('?')[0].split('#')[0].toLowerCase();
    return IGNORE_EXT_RE.test(cleanPath) || IMAGE_FORMAT_PARAM_RE.test(url);
  }

  function sendMedia(url, source, title) {
    if (isLikelyImage(url)) return;
    try {
      chrome.runtime.sendMessage({
        type: 'MEDIA_FOUND',
        payload: {
          url: url,
          source: source || 'dom',
          title: title || document.title || '',
          referer: location.href,
          cookie: document.cookie || '',
          userAgent: navigator.userAgent || ''
        }
      });
    } catch (_) {}
  }

  window.addEventListener('message', function (event) {
    const data = event && event.data;
    if (!data || data.__ghostGrabber !== true || !data.url) return;
    sendMedia(data.url, data.source, data.title);
  });

  function scanDom() {
    try {
      const nodes = document.querySelectorAll('video, audio, source');
      for (let i = 0; i < nodes.length; i++) {
        const el = nodes[i];
        const candidates = [el.currentSrc, el.src, el.getAttribute && el.getAttribute('src')];
        for (let j = 0; j < candidates.length; j++) {
          const raw = candidates[j];
          if (!raw || raw.startsWith('blob:') || raw.startsWith('data:')) continue;
          try {
            const abs = new URL(raw, location.href).href;
            sendMedia(abs, 'dom', document.title || '');
          } catch (_) {}
        }
      }
    } catch (_) {}
  }

  chrome.runtime.onMessage.addListener(function (msg, _sender, sendResponse) {
    if (msg && msg.type === 'SCAN_DOM') {
      scanDom();
      sendResponse({ ok: true });
    }
  });

  if (document.readyState === 'loading') {
    document.addEventListener('DOMContentLoaded', scanDom, { once: true });
  } else {
    scanDom();
  }
  window.addEventListener('load', scanDom, { once: true });
  setInterval(scanDom, 3500);
})();
