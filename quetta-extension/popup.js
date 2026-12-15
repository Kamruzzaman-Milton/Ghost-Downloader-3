let activeTabId = null;
let cachedItems = [];

const listEl = document.getElementById('list');
const statusEl = document.getElementById('statusText');
const hideSegsEl = document.getElementById('hideSegs');
const scanBtn = document.getElementById('scanBtn');
const clearBtn = document.getElementById('clearBtn');

function formatBytes(bytes, estimated) {
  if (!(bytes > 0)) return '';
  const prefix = estimated ? '~' : '';
  const units = ['B', 'KB', 'MB', 'GB'];
  let val = bytes;
  let u = 0;
  while (val >= 1024 && u < units.length - 1) {
    val /= 1024;
    u++;
  }
  const decimals = u >= 2 ? 1 : 0;
  return `${prefix}${val.toFixed(decimals)} ${units[u]}`;
}

function formatDuration(sec) {
  if (!(sec > 0)) return '';
  const h = Math.floor(sec / 3600);
  const m = Math.floor((sec % 3600) / 60);
  const s = sec % 60;
  if (h > 0) return `${h}:${String(m).padStart(2, '0')}:${String(s).padStart(2, '0')}`;
  return `${m}:${String(s).padStart(2, '0')}`;
}

async function copyTextSafe(text) {
  try {
    await navigator.clipboard.writeText(text);
    return true;
  } catch (_) {
    const ta = document.createElement('textarea');
    ta.value = text;
    ta.style.position = 'fixed';
    ta.style.opacity = '0';
    document.body.appendChild(ta);
    ta.focus();
    ta.select();
    let ok = false;
    try {
      ok = document.execCommand('copy');
    } catch (_) {}
    document.body.removeChild(ta);
    return ok;
  }
}

function flashCopied(btn, originalLabel) {
  btn.textContent = 'Copied! \u2713';
  btn.classList.add('btn-copied');
  setTimeout(() => {
    btn.textContent = originalLabel;
    btn.classList.remove('btn-copied');
  }, 1500);
}

function buildGhostBundle(item) {
  const payload = {
    ghost_bundle: 1,
    url: item.url,
    filename: item.title ? item.title : undefined,
    headers: item.headers || {}
  };
  return JSON.stringify(payload);
}

function buildCompactDeepLink(item) {
  const hdrs = {};
  const srcHdrs = item.headers || {};
  for (const [k, v] of Object.entries(srcHdrs)) {
    const lk = k.toLowerCase();
    if (lk === 'referer' || lk === 'origin' || lk === 'user-agent' || lk === 'authorization') {
      hdrs[k] = v;
    } else if (lk === 'cookie' && String(v).length <= 1200) {
      hdrs[k] = v;
    }
  }
  const payload = {
    ghost_bundle: 1,
    url: item.url,
    filename: item.title ? String(item.title).slice(0, 120) : undefined,
    headers: hdrs
  };
  return 'ghostdownloader://capture?data=' + encodeURIComponent(JSON.stringify(payload));
}

function render() {
  const hideSegs = hideSegsEl.checked;
  const visible = hideSegs ? cachedItems.filter((x) => !x.isSegment) : cachedItems;
  statusEl.textContent = visible.length > 0
    ? `${visible.length} stream${visible.length === 1 ? '' : 's'} detected`
    : 'No video streams grabbed yet';

  listEl.innerHTML = '';
  if (visible.length === 0) {
    const empty = document.createElement('div');
    empty.className = 'empty';
    empty.innerHTML = 'Play the video on the webpage first, then tap <b>Scan</b> or reopen this popup to send it straight to Ghost Downloader.';
    listEl.appendChild(empty);
    return;
  }

  for (const item of visible) {
    const card = document.createElement('div');
    card.className = 'card';

    const badges = document.createElement('div');
    badges.className = 'badges';

    const fmtPill = document.createElement('span');
    fmtPill.className = 'pill';
    fmtPill.textContent = item.format || 'VIDEO';
    badges.appendChild(fmtPill);

    if (item.quality) {
      const qPill = document.createElement('span');
      qPill.className = 'pill pill-qual';
      qPill.textContent = item.quality;
      badges.appendChild(qPill);
    }

    const sizeText = formatBytes(item.sizeBytes, item.sizeEstimated);
    if (sizeText) {
      const sPill = document.createElement('span');
      sPill.className = 'pill pill-size';
      sPill.textContent = sizeText;
      badges.appendChild(sPill);
    } else if (!item.isSegment) {
      const sPill = document.createElement('span');
      sPill.className = 'pill pill-hdr';
      sPill.textContent = item.durationSec > 0 ? formatDuration(item.durationSec) : 'Size unknown';
      badges.appendChild(sPill);
    }

    const headerKeys = Object.keys(item.headers || {});
    if (headerKeys.some((k) => k.toLowerCase() === 'cookie')) {
      const cPill = document.createElement('span');
      cPill.className = 'pill pill-hdr';
      cPill.textContent = 'Cookie';
      badges.appendChild(cPill);
    }
    if (headerKeys.some((k) => k.toLowerCase() === 'referer')) {
      const rPill = document.createElement('span');
      rPill.className = 'pill pill-hdr';
      rPill.textContent = 'Referer';
      badges.appendChild(rPill);
    }
    card.appendChild(badges);

    if (item.title) {
      const titleEl = document.createElement('div');
      titleEl.className = 'title-text';
      titleEl.textContent = item.title;
      card.appendChild(titleEl);
    }

    const urlEl = document.createElement('div');
    urlEl.className = 'url-text';
    urlEl.textContent = item.url;
    card.appendChild(urlEl);

    const btnRow = document.createElement('div');
    btnRow.className = 'btn-row';

    const popupBtn = document.createElement('button');
    popupBtn.className = 'btn-primary';
    popupBtn.textContent = 'Ghost Popup';
    popupBtn.title = 'Open Ghost Downloader floating popup above Quetta immediately';
    popupBtn.addEventListener('click', async () => {
      await copyTextSafe(buildGhostBundle(item));
      const ghostUrl = buildCompactDeepLink(item);
      chrome.runtime.sendMessage({
        type: 'TRIGGER_GHOST_POPUP',
        ghostUrl,
        tabId: activeTabId
      });
    });

    const copyBtn = document.createElement('button');
    copyBtn.className = 'btn-secondary';
    copyBtn.textContent = 'Copy Link';
    copyBtn.addEventListener('click', async () => {
      await copyTextSafe(item.url);
      flashCopied(copyBtn, 'Copy Link');
    });

    const bundleBtn = document.createElement('button');
    bundleBtn.className = 'btn-secondary';
    bundleBtn.textContent = '+Headers';
    bundleBtn.title = 'Copy URL + Referer + Cookie + User-Agent JSON';
    bundleBtn.addEventListener('click', async () => {
      await copyTextSafe(buildGhostBundle(item));
      flashCopied(bundleBtn, '+Headers');
    });

    btnRow.appendChild(popupBtn);
    btnRow.appendChild(copyBtn);
    btnRow.appendChild(bundleBtn);
    card.appendChild(btnRow);
    listEl.appendChild(card);
  }
}

async function refresh() {
  if (activeTabId == null) return;
  chrome.runtime.sendMessage({ type: 'GET_TAB_MEDIA', tabId: activeTabId }, (res) => {
    cachedItems = (res && Array.isArray(res.items)) ? res.items : [];
    render();
  });
}

chrome.runtime.onMessage.addListener((msg) => {
  if (msg && msg.type === 'MEDIA_UPDATED' && msg.tabId === activeTabId) {
    refresh();
  }
});

hideSegsEl.addEventListener('change', render);

scanBtn.addEventListener('click', async () => {
  if (activeTabId == null) return;
  try {
    await chrome.tabs.sendMessage(activeTabId, { type: 'SCAN_DOM' });
  } catch (_) {}
  setTimeout(refresh, 250);
});

clearBtn.addEventListener('click', () => {
  if (activeTabId == null) return;
  chrome.runtime.sendMessage({ type: 'CLEAR_TAB_MEDIA', tabId: activeTabId }, () => {
    cachedItems = [];
    render();
  });
});

chrome.tabs.query({ active: true, currentWindow: true }, (tabs) => {
  const tab = tabs && tabs[0];
  activeTabId = tab ? tab.id : null;
  refresh();
});
