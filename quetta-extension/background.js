const MEDIA_EXT_RE = /\.(m3u8|m3u|mpd|mp4|m4v|webm|mkv|mov|flv|avi|mp3|m4a|aac|ogg|flac|wav)(\?|$|#)/i;
const SEGMENT_RE = /\.(ts|m4s|cmfv|cmfa)(\?|$|#)/i;
const MEDIA_HINT_RE = /(videoplayback|mime=video|mime=audio|master\.m3u8|playlist\.m3u8)/i;
const IGNORE_EXT_RE = /\.(js|mjs|css|png|jpe?g|webp|svg|gif|ico|bmp|avif|heic|heif|tiff?|woff2?|ttf|otf|eot|json|map|vtt|srt|ass|xml|html?)(\?|$|#)/i;
const IMAGE_FORMAT_PARAM_RE = /[?&](format|ext|fm|f|output|type)=(png|jpe?g|webp|gif|svg|ico|bmp|avif|ico)(&|$|#)/i;

const tabMediaCache = new Map(); // tabId -> Map<url, item>
const pendingReqHeaders = new Map(); // requestId -> headers map
const sizeProbeInFlight = new Set(); // url

function storageKey(tabId) {
  return `tab_${tabId}`;
}

function isIgnoredAsset(url, contentType) {
  if (!url || !/^https?:/i.test(url)) return true;
  const ct = (contentType || '').toLowerCase();
  if (
    ct.startsWith('image/') ||
    ct.startsWith('text/') ||
    ct.startsWith('font/') ||
    ct.includes('javascript') ||
    ct.includes('json') ||
    ct.includes('css')
  ) {
    return true;
  }
  const cleanPath = url.split('?')[0].split('#')[0].toLowerCase();
  if (IGNORE_EXT_RE.test(cleanPath)) return true;
  if (IMAGE_FORMAT_PARAM_RE.test(url)) return true;
  return false;
}

function detectFormat(url, contentType) {
  if (isIgnoredAsset(url, contentType)) return null;
  const ct = (contentType || '').toLowerCase();
  const cleanPath = url.split('?')[0].split('#')[0].toLowerCase();

  // Check segments FIRST before video/mp4 MIME matching (.m4s segments often carry video/mp4)
  if (SEGMENT_RE.test(cleanPath) || SEGMENT_RE.test(url)) {
    return { format: 'SEGMENT', isSegment: true };
  }
  if (
    ct.includes('mpegurl') ||
    ct.includes('m3u8') ||
    cleanPath.endsWith('.m3u8') ||
    cleanPath.endsWith('.m3u') ||
    /playlist\.m3u8|master\.m3u8/i.test(url)
  ) {
    return { format: 'HLS/M3U8', isSegment: false };
  }
  if (ct.includes('dash+xml') || cleanPath.endsWith('.mpd')) {
    return { format: 'DASH/MPD', isSegment: false };
  }
  if (ct.startsWith('video/mp4') || cleanPath.endsWith('.mp4') || cleanPath.endsWith('.m4v')) {
    return { format: 'MP4', isSegment: false };
  }
  if (ct.startsWith('video/webm') || cleanPath.endsWith('.webm')) {
    return { format: 'WEBM', isSegment: false };
  }
  if (
    cleanPath.endsWith('.mkv') ||
    cleanPath.endsWith('.mov') ||
    cleanPath.endsWith('.flv') ||
    cleanPath.endsWith('.avi')
  ) {
    return { format: cleanPath.split('.').pop().toUpperCase(), isSegment: false };
  }
  if (ct.startsWith('audio/') || /\.(mp3|m4a|aac|ogg|flac|wav)$/i.test(cleanPath)) {
    return { format: 'AUDIO', isSegment: false };
  }
  if (ct.startsWith('video/') || MEDIA_HINT_RE.test(url)) {
    return { format: 'VIDEO', isSegment: false };
  }
  return null;
}

function detectQualityHint(url) {
  const dim = url.match(/(?:^|[^0-9])(\d{3,4})x(\d{3,4})(?:[^0-9]|$)/i);
  if (dim) {
    const h = parseInt(dim[2], 10);
    if (h >= 2160) return '4K';
    if (h >= 1440) return '1440P';
    if (h >= 1080) return '1080P';
    if (h >= 720) return '720P';
    if (h >= 480) return '480P';
    if (h >= 360) return '360P';
    if (h >= 240) return '240P';
  }
  const m = url.match(/(?:^|[^0-9])(2160p|1440p|1080p|720p|480p|360p|240p|4k)(?:[^a-z0-9]|$)/i);
  return m ? m[1].toUpperCase() : '';
}

function sanitizeHeaders(raw) {
  const out = {};
  if (!raw) return out;
  for (const [k, v] of Object.entries(raw)) {
    if (!k || v == null) continue;
    const cleanV = String(v).replace(/[\r\n\u0000-\u001F\u007F]/g, '').trim();
    if (cleanV) out[k] = cleanV;
  }
  return out;
}

function parseHeaderBytes(headersList) {
  if (!Array.isArray(headersList)) return { sizeBytes: null, sizeEstimated: false, contentType: '' };
  let contentType = '';
  let contentLength = null;
  let contentRangeTotal = null;

  for (const h of headersList) {
    if (!h || !h.name || !h.value) continue;
    const name = h.name.toLowerCase();
    const val = String(h.value).trim();
    if (name === 'content-type') {
      contentType = val.split(';')[0].trim();
    } else if (name === 'content-range') {
      const m = val.match(/\/(\d+)\s*$/);
      if (m) {
        const parsed = parseInt(m[1], 10);
        if (Number.isFinite(parsed) && parsed > 0) contentRangeTotal = parsed;
      }
    } else if (name === 'content-length') {
      const parsed = parseInt(val, 10);
      if (Number.isFinite(parsed) && parsed > 0) contentLength = parsed;
    }
  }

  // For playlist manifests, response Content-Length is only the tiny text playlist, not video size
  const ctLower = contentType.toLowerCase();
  const isPlaylist = ctLower.includes('mpegurl') || ctLower.includes('m3u8') || ctLower.includes('dash+xml');
  if (isPlaylist) {
    return { sizeBytes: null, sizeEstimated: false, contentType };
  }
  if (contentRangeTotal != null) {
    return { sizeBytes: contentRangeTotal, sizeEstimated: false, contentType };
  }
  if (contentLength != null) {
    return { sizeBytes: contentLength, sizeEstimated: false, contentType };
  }
  return { sizeBytes: null, sizeEstimated: false, contentType };
}

async function getTabMap(tabId) {
  if (tabMediaCache.has(tabId)) return tabMediaCache.get(tabId);
  try {
    const key = storageKey(tabId);
    const res = await chrome.storage.local.get(key);
    const arr = Array.isArray(res[key]) ? res[key] : [];
    const map = new Map();
    for (const item of arr) {
      if (item && item.url && !isIgnoredAsset(item.url, '')) {
        map.set(item.url, item);
      }
    }
    tabMediaCache.set(tabId, map);
    return map;
  } catch (_) {
    const map = new Map();
    tabMediaCache.set(tabId, map);
    return map;
  }
}

async function saveTabMap(tabId, map) {
  const arr = Array.from(map.values()).slice(0, 60);
  try {
    await chrome.storage.local.set({ [storageKey(tabId)]: arr });
  } catch (_) {}
  updateBadge(tabId, arr);
  try {
    chrome.runtime.sendMessage({ type: 'MEDIA_UPDATED', tabId }).catch(() => {});
  } catch (_) {}
}

function updateBadge(tabId, items) {
  if (tabId == null || tabId < 0) return;
  const primary = items.filter((x) => !x.isSegment).length;
  const count = primary > 0 ? primary : items.length;
  try {
    chrome.action.setBadgeText({ tabId, text: count > 0 ? String(Math.min(count, 99)) : '' });
    chrome.action.setBadgeBackgroundColor({ tabId, color: '#38BDF8' });
  } catch (_) {}
}

async function fetchWithTimeout(url, options = {}, timeoutMs = 4500) {
  const controller = new AbortController();
  const timer = setTimeout(() => controller.abort(), timeoutMs);
  try {
    return await fetch(url, { ...options, signal: controller.signal, credentials: 'include' });
  } finally {
    clearTimeout(timer);
  }
}

async function probeRemoteSize(url) {
  try {
    const head = await fetchWithTimeout(url, { method: 'HEAD' });
    const ct = (head.headers.get('content-type') || '').split(';')[0].trim().toLowerCase();
    if (ct.startsWith('image/')) return { rejectImage: true };
    const cr = head.headers.get('content-range');
    if (cr) {
      const m = cr.match(/\/(\d+)\s*$/);
      if (m) return { sizeBytes: parseInt(m[1], 10), sizeEstimated: false };
    }
    const cl = parseInt(head.headers.get('content-length') || '', 10);
    if (Number.isFinite(cl) && cl > 0) return { sizeBytes: cl, sizeEstimated: false };
  } catch (_) {}

  try {
    const ranged = await fetchWithTimeout(url, {
      method: 'GET',
      headers: { Range: 'bytes=0-0' }
    });
    const ct = (ranged.headers.get('content-type') || '').split(';')[0].trim().toLowerCase();
    if (ct.startsWith('image/')) return { rejectImage: true };
    const cr = ranged.headers.get('content-range');
    if (cr) {
      const m = cr.match(/\/(\d+)\s*$/);
      if (m) return { sizeBytes: parseInt(m[1], 10), sizeEstimated: false };
    }
    if (ranged.status === 200) {
      const cl = parseInt(ranged.headers.get('content-length') || '', 10);
      if (Number.isFinite(cl) && cl > 0) return { sizeBytes: cl, sizeEstimated: false };
    }
  } catch (_) {}

  return null;
}

async function estimateHlsSize(m3u8Url) {
  try {
    const res = await fetchWithTimeout(m3u8Url, { method: 'GET' });
    if (!res.ok) return null;
    const text = await res.text();
    if (!text || !text.includes('#EXTM3U')) return null;

    let mediaText = text;
    let mediaUrl = m3u8Url;
    let topBandwidth = 0;
    let topQuality = '';

    // Master playlist -> follow highest-bandwidth variant
    if (text.includes('#EXT-X-STREAM-INF')) {
      const lines = text.split(/\r?\n/);
      let bestUri = '';
      for (let i = 0; i < lines.length; i++) {
        const line = lines[i].trim();
        if (!line.startsWith('#EXT-X-STREAM-INF')) continue;
        const bwMatch = line.match(/BANDWIDTH=(\d+)/i);
        const bw = bwMatch ? parseInt(bwMatch[1], 10) : 0;
        const resMatch = line.match(/RESOLUTION=\d+x(\d+)/i);
        const q = resMatch ? `${resMatch[1]}P` : '';
        let nextUri = '';
        for (let j = i + 1; j < lines.length; j++) {
          const cand = lines[j].trim();
          if (cand && !cand.startsWith('#')) {
            nextUri = cand;
            break;
          }
        }
        if (nextUri && bw >= topBandwidth) {
          topBandwidth = bw;
          topQuality = q;
          bestUri = new URL(nextUri, m3u8Url).href;
        }
      }
      if (bestUri) {
        const variantRes = await fetchWithTimeout(bestUri, { method: 'GET' });
        if (variantRes.ok) {
          mediaText = await variantRes.text();
          mediaUrl = bestUri;
        }
      }
    }

    const mediaLines = mediaText.split(/\r?\n/);
    let totalDurationSec = 0;
    let segmentCount = 0;
    let byteRangeSum = 0;
    let firstSegUrl = '';

    for (let i = 0; i < mediaLines.length; i++) {
      const line = mediaLines[i].trim();
      if (line.startsWith('#EXTINF:')) {
        const dur = parseFloat(line.slice(8).split(',')[0]);
        if (Number.isFinite(dur) && dur > 0) totalDurationSec += dur;
        segmentCount++;
      } else if (line.startsWith('#EXT-X-BYTERANGE:')) {
        const len = parseInt(line.slice(17).split('@')[0], 10);
        if (Number.isFinite(len) && len > 0) byteRangeSum += len;
      } else if (!firstSegUrl && line && !line.startsWith('#')) {
        try {
          firstSegUrl = new URL(line, mediaUrl).href;
        } catch (_) {}
      }
    }

    if (byteRangeSum > 0) {
      return {
        sizeBytes: byteRangeSum,
        sizeEstimated: true,
        durationSec: totalDurationSec > 0 ? Math.round(totalDurationSec) : null,
        quality: topQuality
      };
    }

    if (topBandwidth > 0 && totalDurationSec > 0) {
      return {
        sizeBytes: Math.round((topBandwidth / 8) * totalDurationSec),
        sizeEstimated: true,
        durationSec: Math.round(totalDurationSec),
        quality: topQuality
      };
    }

    if (firstSegUrl && segmentCount > 0) {
      const segProbe = await probeRemoteSize(firstSegUrl);
      if (segProbe && segProbe.sizeBytes > 0) {
        return {
          sizeBytes: segProbe.sizeBytes * segmentCount,
          sizeEstimated: true,
          durationSec: totalDurationSec > 0 ? Math.round(totalDurationSec) : null,
          quality: topQuality
        };
      }
    }

    if (totalDurationSec > 0 || topQuality) {
      return {
        sizeBytes: null,
        sizeEstimated: true,
        durationSec: totalDurationSec > 0 ? Math.round(totalDurationSec) : null,
        quality: topQuality
      };
    }
  } catch (_) {}
  return null;
}

async function probeSizeIfNeeded(tabId, item) {
  if (!item || item.isSegment || item.sizeBytes > 0 || sizeProbeInFlight.has(item.url)) return;
  sizeProbeInFlight.add(item.url);
  try {
    let result = null;
    if (item.format === 'HLS/M3U8') {
      result = await estimateHlsSize(item.url);
    } else if (item.format !== 'DASH/MPD') {
      result = await probeRemoteSize(item.url);
    }
    if (!result) return;

    const map = await getTabMap(tabId);
    const current = map.get(item.url);
    if (!current) return;

    if (result.rejectImage) {
      map.delete(item.url);
      await saveTabMap(tabId, map);
      return;
    }

    const updated = {
      ...current,
      sizeBytes: result.sizeBytes != null ? result.sizeBytes : current.sizeBytes,
      sizeEstimated: result.sizeEstimated != null ? result.sizeEstimated : current.sizeEstimated,
      durationSec: result.durationSec != null ? result.durationSec : current.durationSec,
      quality: current.quality || result.quality || ''
    };
    map.set(item.url, updated);
    await saveTabMap(tabId, map);
  } finally {
    sizeProbeInFlight.delete(item.url);
  }
}

async function recordMedia(tabId, item) {
  if (tabId == null || tabId < 0 || !item || !item.url) return;
  if (isIgnoredAsset(item.url, item.contentType || '')) return;

  const map = await getTabMap(tabId);
  const existing = map.get(item.url);
  const mergedHeaders = sanitizeHeaders({
    ...(existing && existing.headers ? existing.headers : {}),
    ...(item.headers || {})
  });
  const nextSize = item.sizeBytes > 0
    ? item.sizeBytes
    : (existing && existing.sizeBytes > 0 ? existing.sizeBytes : null);
  const nextEstimated = item.sizeBytes > 0
    ? Boolean(item.sizeEstimated)
    : (existing ? Boolean(existing.sizeEstimated) : false);

  const merged = {
    url: item.url,
    format: item.format || (existing && existing.format) || 'VIDEO',
    quality: item.quality || detectQualityHint(item.url) || (existing && existing.quality) || '',
    isSegment: Boolean(item.isSegment),
    title: item.title || (existing && existing.title) || '',
    sizeBytes: nextSize,
    sizeEstimated: nextEstimated,
    durationSec: (existing && existing.durationSec) || null,
    headers: mergedHeaders,
    capturedAt: Date.now()
  };

  map.delete(item.url);
  map.set(item.url, merged);
  await saveTabMap(tabId, map);

  if (!merged.isSegment && !(merged.sizeBytes > 0)) {
    probeSizeIfNeeded(tabId, merged);
  }
}

function shouldInspectUrl(url) {
  if (isIgnoredAsset(url, '')) return false;
  return MEDIA_EXT_RE.test(url) || MEDIA_HINT_RE.test(url) || SEGMENT_RE.test(url);
}

chrome.webRequest.onBeforeRequest.addListener(
  (details) => {
    if (details.tabId < 0) return;
    if (!shouldInspectUrl(details.url)) return;
    const fmt = detectFormat(details.url, '');
    if (!fmt) return;
    const headers = {};
    if (details.initiator && /^https?:/i.test(details.initiator)) {
      headers['Referer'] = details.initiator + '/';
      headers['Origin'] = details.initiator;
    }
    recordMedia(details.tabId, {
      url: details.url,
      format: fmt.format,
      isSegment: fmt.isSegment,
      headers
    });
  },
  { urls: ['<all_urls>'] }
);

function onSendHeadersHandler(details) {
  if (details.tabId < 0 || !details.requestHeaders) return;
  const captured = {};
  for (const h of details.requestHeaders) {
    if (!h.name || !h.value) continue;
    const ln = h.name.toLowerCase();
    if (ln === 'referer' || ln === 'origin' || ln === 'cookie' || ln === 'user-agent' || ln === 'authorization') {
      captured[h.name] = h.value;
    }
  }
  if (Object.keys(captured).length > 0) {
    pendingReqHeaders.set(details.requestId, captured);
    if (pendingReqHeaders.size > 300) {
      const firstKey = pendingReqHeaders.keys().next().value;
      pendingReqHeaders.delete(firstKey);
    }
    if (shouldInspectUrl(details.url)) {
      const fmt = detectFormat(details.url, '');
      if (fmt) {
        recordMedia(details.tabId, {
          url: details.url,
          format: fmt.format,
          isSegment: fmt.isSegment,
          headers: captured
        });
      }
    }
  }
}

try {
  chrome.webRequest.onSendHeaders.addListener(
    onSendHeadersHandler,
    { urls: ['<all_urls>'] },
    ['requestHeaders', 'extraHeaders']
  );
} catch (_) {
  chrome.webRequest.onSendHeaders.addListener(
    onSendHeadersHandler,
    { urls: ['<all_urls>'] },
    ['requestHeaders']
  );
}

chrome.webRequest.onHeadersReceived.addListener(
  (details) => {
    if (details.tabId < 0) return;
    const parsed = parseHeaderBytes(details.responseHeaders);
    const fmt = detectFormat(details.url, parsed.contentType);
    if (!fmt) return;
    const reqHeaders = pendingReqHeaders.get(details.requestId) || {};
    pendingReqHeaders.delete(details.requestId);
    recordMedia(details.tabId, {
      url: details.url,
      format: fmt.format,
      isSegment: fmt.isSegment,
      contentType: parsed.contentType,
      sizeBytes: parsed.sizeBytes,
      sizeEstimated: parsed.sizeEstimated,
      headers: reqHeaders
    });
  },
  { urls: ['<all_urls>'] },
  ['responseHeaders']
);

chrome.runtime.onMessage.addListener((msg, sender, sendResponse) => {
  if (!msg) return;

  if (msg.type === 'MEDIA_FOUND' && sender.tab && sender.tab.id >= 0) {
    const p = msg.payload || {};
    if (isIgnoredAsset(p.url, '')) {
      sendResponse({ ok: false });
      return true;
    }
    const fmt = detectFormat(p.url, '');
    if (!fmt) {
      sendResponse({ ok: false });
      return true;
    }
    const headers = {};
    if (p.userAgent) headers['User-Agent'] = p.userAgent;
    if (p.referer) headers['Referer'] = p.referer;
    if (p.cookie) headers['Cookie'] = p.cookie;
    recordMedia(sender.tab.id, {
      url: p.url,
      format: fmt.format,
      isSegment: fmt.isSegment,
      title: p.title || '',
      headers
    }).then(() => sendResponse({ ok: true }));
    return true;
  }

  if (msg.type === 'GET_TAB_MEDIA') {
    getTabMap(msg.tabId).then((map) => {
      const items = Array.from(map.values()).sort((a, b) => {
        if (a.isSegment !== b.isSegment) return a.isSegment ? 1 : -1;
        return (b.capturedAt || 0) - (a.capturedAt || 0);
      });
      for (const item of items) {
        if (!item.isSegment && !(item.sizeBytes > 0)) {
          probeSizeIfNeeded(msg.tabId, item);
        }
      }
      sendResponse({ items });
    });
    return true;
  }

  if (msg.type === 'CLEAR_TAB_MEDIA') {
    const empty = new Map();
    tabMediaCache.set(msg.tabId, empty);
    saveTabMap(msg.tabId, empty).then(() => sendResponse({ ok: true }));
    return true;
  }

  if (msg.type === 'TRIGGER_GHOST_POPUP' && msg.ghostUrl) {
    chrome.tabs.create({ url: msg.ghostUrl, active: true }, (createdTab) => {
      if (createdTab && createdTab.id != null) {
        setTimeout(() => {
          chrome.tabs.remove(createdTab.id).catch(() => {});
        }, 900);
      }
    });
    sendResponse({ ok: true });
    return true;
  }
});

chrome.tabs.onRemoved.addListener((tabId) => {
  tabMediaCache.delete(tabId);
  chrome.storage.local.remove(storageKey(tabId)).catch(() => {});
});

chrome.tabs.onUpdated.addListener((tabId, changeInfo) => {
  if (changeInfo.url && !changeInfo.url.startsWith('ghostdownloader:')) {
    const empty = new Map();
    tabMediaCache.set(tabId, empty);
    saveTabMap(tabId, empty);
  }
});
