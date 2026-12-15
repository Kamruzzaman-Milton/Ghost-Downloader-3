(function () {
  if (window.__ghostPageHookInstalled) return;
  window.__ghostPageHookInstalled = true;

  const MEDIA_EXT_RE = /\.(m3u8|m3u|mpd|mp4|m4v|webm|mkv|mov|flv|avi|mp3|m4a|aac|ogg|flac|wav|m4s|ts)(\?|$|#)/i;
  const MEDIA_HINT_RE = /(videoplayback|mime=video|mime=audio|master\.m3u8|playlist\.m3u8)/i;
  const IGNORE_EXT_RE = /\.(js|mjs|css|png|jpe?g|webp|svg|gif|ico|bmp|avif|heic|heif|tiff?|woff2?|ttf|otf|eot|vtt|srt|ass|json|map|xml|html?)(\?|$|#)/i;
  const IMAGE_FORMAT_PARAM_RE = /[?&](format|ext|fm|f|output|type)=(png|jpe?g|webp|gif|svg|ico|bmp|avif)(&|$|#)/i;

  function toAbsUrl(raw) {
    if (!raw || typeof raw !== 'string') return '';
    const trimmed = raw.trim();
    if (!trimmed || trimmed.startsWith('blob:') || trimmed.startsWith('data:')) return '';
    try {
      return new URL(trimmed, location.href).href;
    } catch (_) {
      return '';
    }
  }

  function looksLikeMedia(absUrl) {
    if (!absUrl || !/^https?:/i.test(absUrl)) return false;
    const cleanPath = absUrl.split('?')[0].split('#')[0].toLowerCase();
    if (IGNORE_EXT_RE.test(cleanPath)) return false;
    if (IMAGE_FORMAT_PARAM_RE.test(absUrl)) return false;
    return MEDIA_EXT_RE.test(cleanPath) || MEDIA_HINT_RE.test(absUrl);
  }

  function emit(url, source) {
    const abs = toAbsUrl(url);
    if (!looksLikeMedia(abs)) return;
    try {
      window.postMessage({
        __ghostGrabber: true,
        url: abs,
        source: source || 'dom',
        pageUrl: location.href,
        title: document.title || ''
      }, '*');
    } catch (_) {}
  }

  if (typeof window.fetch === 'function') {
    const origFetch = window.fetch;
    window.fetch = function (input) {
      try {
        const reqUrl = typeof input === 'string' ? input : (input && input.url);
        const abs = toAbsUrl(reqUrl);
        if (looksLikeMedia(abs)) emit(abs, 'fetch');
      } catch (_) {}
      return origFetch.apply(this, arguments);
    };
  }

  if (typeof XMLHttpRequest !== 'undefined') {
    const origOpen = XMLHttpRequest.prototype.open;
    XMLHttpRequest.prototype.open = function (_method, url) {
      try {
        const abs = toAbsUrl(url);
        if (looksLikeMedia(abs)) emit(abs, 'xhr');
      } catch (_) {}
      return origOpen.apply(this, arguments);
    };
  }

  if (typeof HTMLMediaElement !== 'undefined' && HTMLMediaElement.prototype.play) {
    const origPlay = HTMLMediaElement.prototype.play;
    HTMLMediaElement.prototype.play = function () {
      try {
        if (this.currentSrc) emit(this.currentSrc, 'play');
        if (this.src) emit(this.src, 'play');
        const sources = this.querySelectorAll ? this.querySelectorAll('source') : [];
        for (let i = 0; i < sources.length; i++) {
          if (sources[i].src) emit(sources[i].src, 'source');
        }
      } catch (_) {}
      return origPlay.apply(this, arguments);
    };
  }
})();
