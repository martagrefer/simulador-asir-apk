import http from 'node:http';
import fs from 'node:fs/promises';
import path from 'node:path';
import { fileURLToPath } from 'node:url';

const __filename = fileURLToPath(import.meta.url);
const __dirname = path.dirname(__filename);

const PORT = Number(process.env.DEFAULT_APP_PORT) || 3000;
const HOST = '0.0.0.0';
const ASSETS_DIR = path.resolve(__dirname, 'app', 'src', 'main', 'assets');
const INDEX_FILE = path.join(ASSETS_DIR, 'index.html');
const GRADLE_FILE = path.resolve(__dirname, 'app', 'build.gradle');
const STRINGS_FILE = path.resolve(__dirname, 'app', 'src', 'main', 'res', 'values', 'strings.xml');

const MIME_TYPES = {
  '.html': 'text/html; charset=utf-8',
  '.css': 'text/css; charset=utf-8',
  '.js': 'application/javascript; charset=utf-8',
  '.mjs': 'application/javascript; charset=utf-8',
  '.json': 'application/json; charset=utf-8',
  '.svg': 'image/svg+xml',
  '.png': 'image/png',
  '.jpg': 'image/jpeg',
  '.jpeg': 'image/jpeg',
  '.webp': 'image/webp',
  '.ico': 'image/x-icon',
  '.woff2': 'font/woff2',
  '.woff': 'font/woff',
  '.ttf': 'font/ttf',
};

function getMimeType(filePath) {
  return MIME_TYPES[path.extname(filePath).toLowerCase()] || 'application/octet-stream';
}

/** Reads versionName, versionCode, and update_repo dynamically from the Android project files. */
async function readAndroidMetadata() {
  let versionName = '2.2';
  let versionCode = 6;
  let updateRepo = '';

  try {
    const gradle = await fs.readFile(GRADLE_FILE, 'utf8');
    const vnMatch = gradle.match(/versionName\s+["']([^"']+)["']/);
    const vcMatch = gradle.match(/versionCode\s+(\d+)/);
    if (vnMatch) versionName = vnMatch[1].trim();
    if (vcMatch) versionCode = parseInt(vcMatch[1], 10) || versionCode;
  } catch {
    // Fallback defaults
  }

  try {
    const stringsXml = await fs.readFile(STRINGS_FILE, 'utf8');
    const repoMatch = stringsXml.match(/<string\s+name="update_repo"[^>]*>([^<]*)<\/string>/);
    if (repoMatch) updateRepo = repoMatch[1].trim();
  } catch {
    // Unconfigured
  }

  return { versionName, versionCode, updateRepo };
}

/** Numeric version comparison mirroring UpdateManager.compareVersions in Java. */
function compareVersions(a, b) {
  const pa = a ? String(a).split(/[^0-9]+/) : [];
  const pb = b ? String(b).split(/[^0-9]+/) : [];
  const n = Math.max(pa.length, pb.length);
  for (let i = 0; i < n; i++) {
    const x = i < pa.length && pa[i] ? parseInt(pa[i], 10) : 0;
    const y = i < pb.length && pb[i] ? parseInt(pb[i], 10) : 0;
    if (x !== y) return x < y ? -1 : 1;
  }
  return 0;
}

/** Queries real GitHub Releases API mirroring UpdateManager.check(). */
async function checkGitHubUpdate(manual) {
  const meta = await readAndroidMetadata();
  const current = meta.versionName;
  const repo = meta.updateRepo;

  if (!repo || !/^[A-Za-z0-9_.-]+\/[A-Za-z0-9_.-]+$/.test(repo)) {
    return { status: 'unconfigured', current, manual: !!manual };
  }

  try {
    const resp = await fetch(`https://api.github.com/repos/${repo}/releases/latest`, {
      headers: {
        Accept: 'application/vnd.github+json',
        'User-Agent': 'SimuladorASIR-Android',
      },
      signal: AbortSignal.timeout(10000),
    });

    if (resp.status === 404) {
      return { status: 'none', current, manual: !!manual };
    }
    if (!resp.ok) {
      return { status: 'error', current, manual: !!manual };
    }

    const rel = await resp.json();
    const tag = typeof rel.tag_name === 'string' ? rel.tag_name : '';
    const version = tag.replace(/^[vV]/, '');
    const notes = typeof rel.body === 'string' ? rel.body : '';
    let apkUrl = null;

    if (Array.isArray(rel.assets)) {
      for (const asset of rel.assets) {
        if (asset && typeof asset.name === 'string' && asset.name.toLowerCase().endsWith('.apk')) {
          apkUrl = typeof asset.browser_download_url === 'string' ? asset.browser_download_url : null;
          break;
        }
      }
    }

    const newer = Boolean(apkUrl && compareVersions(version, current) > 0);
    return {
      status: newer ? 'available' : 'none',
      version: version || undefined,
      notes: notes || undefined,
      url: apkUrl || undefined,
      current,
      manual: !!manual,
    };
  } catch {
    return { status: 'error', current, manual: !!manual };
  }
}

/** Preview-only client script implementing window.AndroidBridge + IndexedDB auto-backups + collapsible dock. */
const PREVIEW_BRIDGE_JS = String.raw`(function () {
  if (window.__asirPreviewInstalled) return;
  window.__asirPreviewInstalled = true;

  var MODE_KEY = 'asir_preview_mode_v1';
  var STATE_KEY = 'asir_preview_android_state_v1';
  var AUTO_CHECK_INTERVAL_MS = 6 * 60 * 60 * 1000;
  var AUTO_BACKUPS_TO_KEEP = 7;
  var IDB_NAME = 'simulador_asir_preview_backups_db';
  var IDB_STORE = 'backups';

  var cfg = window.__ASIR_PREVIEW_CONFIG__ || { versionName: '2.2', versionCode: 6, updateRepo: '' };

  function getPreviewMode() {
    try {
      var params = new URLSearchParams(window.location.search);
      var qMode = params.get('previewMode');
      if (qMode === 'web' || qMode === 'android') {
        localStorage.setItem(MODE_KEY, qMode);
        return qMode;
      }
      var stored = localStorage.getItem(MODE_KEY);
      if (stored === 'web' || stored === 'android') return stored;
    } catch (e) { /* fallback */ }
    return 'android';
  }

  function setPreviewMode(mode) {
    try { localStorage.setItem(MODE_KEY, mode); } catch (e) { /* ignore */ }
    var url = new URL(window.location.href);
    url.searchParams.delete('previewMode');
    window.location.href = url.toString();
  }

  function loadPreviewState() {
    var def = {
      reminder: { enabled: false, hour: 17, minute: 0 },
      planSummary: 'Repasa unos minutos tu plan de hoy en el Simulador ASIR',
      lastUpdateCheck: 0
    };
    try {
      var raw = localStorage.getItem(STATE_KEY);
      if (!raw) return def;
      var parsed = JSON.parse(raw);
      return {
        reminder: {
          enabled: Boolean(parsed.reminder && parsed.reminder.enabled),
          hour: Number.isInteger(parsed.reminder && parsed.reminder.hour) ? parsed.reminder.hour : 17,
          minute: Number.isInteger(parsed.reminder && parsed.reminder.minute) ? parsed.reminder.minute : 0
        },
        planSummary: typeof parsed.planSummary === 'string' && parsed.planSummary
          ? parsed.planSummary.slice(0, 300)
          : def.planSummary,
        lastUpdateCheck: Number(parsed.lastUpdateCheck) || 0
      };
    } catch (e) {
      return def;
    }
  }

  function savePreviewState(st) {
    try {
      localStorage.setItem(STATE_KEY, JSON.stringify({
        reminder: st.reminder,
        planSummary: String(st.planSummary || '').slice(0, 300),
        lastUpdateCheck: st.lastUpdateCheck || 0
      }));
    } catch (e) { /* never risk filling localStorage */ }
  }

  var previewMode = getPreviewMode();
  var previewState = loadPreviewState();
  var runtimeStatus = {
    keepScreenOn: false,
    lastVibrate: null,
    simulatedUpdateActive: false
  };
  var wakeLockSentinel = null;
  var dockRefreshers = [];

  function notifyDock() {
    for (var i = 0; i < dockRefreshers.length; i++) {
      try { dockRefreshers[i](); } catch (e) { /* ignore */ }
    }
  }

  function safeName(n, fallback) {
    if (!n || !String(n).trim()) return fallback;
    return String(n).replace(/[\\/:*?"<>|]/g, '_').trim();
  }

  function formatToday() {
    var d = new Date();
    var y = d.getFullYear();
    var m = String(d.getMonth() + 1).padStart(2, '0');
    var day = String(d.getDate()).padStart(2, '0');
    return y + '-' + m + '-' + day;
  }

  function triggerDownload(fileName, mimeType, content) {
    var blob = new Blob([content == null ? '' : String(content)], {
      type: mimeType || 'application/octet-stream'
    });
    var url = URL.createObjectURL(blob);
    var a = document.createElement('a');
    a.href = url;
    a.download = fileName;
    a.style.display = 'none';
    document.body.appendChild(a);
    a.click();
    setTimeout(function () {
      try { a.remove(); } catch (e) { /* ignore */ }
      URL.revokeObjectURL(url);
    }, 1000);
  }

  function appToast(msg, ms) {
    if (typeof window.showToast === 'function') {
      try { window.showToast(msg, ms); return; } catch (e) { /* fallback */ }
    }
    console.info('[AndroidPreview]', msg);
  }

  // --- IndexedDB store for simulated auto-backups (never touches localStorage quota) ---
  function openBackupDB() {
    return new Promise(function (resolve, reject) {
      if (!window.indexedDB) {
        reject(new Error('IndexedDB no disponible'));
        return;
      }
      var req = window.indexedDB.open(IDB_NAME, 1);
      req.onupgradeneeded = function () {
        var db = req.result;
        if (!db.objectStoreNames.contains(IDB_STORE)) {
          var store = db.createObjectStore(IDB_STORE, { keyPath: 'fileName' });
          store.createIndex('prefix', 'prefix', { unique: false });
        }
      };
      req.onsuccess = function () { resolve(req.result); };
      req.onerror = function () { reject(req.error || new Error('Error abriendo IndexedDB')); };
    });
  }

  function idbSaveAndPruneBackup(userKey, jsonStr) {
    var key = safeName(userKey, 'usuario').replace(/ /g, '_');
    var day = formatToday();
    var prefix = 'auto_' + key + '_';
    var fileName = prefix + day + '.json';
    var record = {
      fileName: fileName,
      prefix: prefix,
      userKey: key,
      date: day,
      savedAt: Date.now(),
      size: typeof jsonStr === 'string' ? jsonStr.length : 0,
      json: String(jsonStr || '')
    };

    return openBackupDB().then(function (db) {
      return new Promise(function (resolve, reject) {
        var tx = db.transaction(IDB_STORE, 'readwrite');
        var store = tx.objectStore(IDB_STORE);
        store.put(record);
        var idx = store.index('prefix');
        var getAllReq = idx.getAll(prefix);
        getAllReq.onsuccess = function () {
          var items = (getAllReq.result || []).slice().sort(function (a, b) {
            return b.fileName.localeCompare(a.fileName);
          });
          for (var i = AUTO_BACKUPS_TO_KEEP; i < items.length; i++) {
            store.delete(items[i].fileName);
          }
        };
        tx.oncomplete = function () { db.close(); resolve(record); };
        tx.onerror = function () { db.close(); reject(tx.error); };
      });
    });
  }

  function idbListBackups() {
    return openBackupDB().then(function (db) {
      return new Promise(function (resolve, reject) {
        var tx = db.transaction(IDB_STORE, 'readonly');
        var req = tx.objectStore(IDB_STORE).getAll();
        req.onsuccess = function () {
          var list = (req.result || []).slice().sort(function (a, b) {
            return (b.savedAt || 0) - (a.savedAt || 0);
          });
          db.close();
          resolve(list);
        };
        req.onerror = function () { db.close(); reject(req.error); };
      });
    }).catch(function () { return []; });
  }

  function idbClearBackups() {
    return openBackupDB().then(function (db) {
      return new Promise(function (resolve, reject) {
        var tx = db.transaction(IDB_STORE, 'readwrite');
        tx.objectStore(IDB_STORE).clear();
        tx.oncomplete = function () { db.close(); resolve(); };
        tx.onerror = function () { db.close(); reject(tx.error); };
      });
    }).catch(function () {});
  }

  function syncWakeLock(on) {
    if (!navigator.wakeLock || typeof navigator.wakeLock.request !== 'function') return;
    if (on) {
      if (wakeLockSentinel || document.visibilityState !== 'visible') return;
      navigator.wakeLock.request('screen').then(function (sentinel) {
        wakeLockSentinel = sentinel;
        sentinel.addEventListener('release', function () { wakeLockSentinel = null; });
      }).catch(function () { /* iframe permissions may block Wake Lock */ });
    } else if (wakeLockSentinel) {
      wakeLockSentinel.release().catch(function () {});
      wakeLockSentinel = null;
    }
  }

  function deliverUpdateResult(res) {
    if (typeof window.apkUpdateResult === 'function') {
      try { window.apkUpdateResult(res); } catch (e) { console.warn('apkUpdateResult', e); }
    }
  }

  function nextSimulatedVersion(ver) {
    var parts = String(ver || '2.2').split('.').map(function (p) { return parseInt(p, 10); });
    if (parts.length >= 2 && !isNaN(parts[0]) && !isNaN(parts[1])) {
      parts[parts.length - 1] = parts[parts.length - 1] + 1;
      return parts.join('.');
    }
    return '2.3';
  }

  // --- Define window.AndroidBridge SYNCHRONOUSLY before simulator <script> executes ---
  if (previewMode === 'android' && typeof window.AndroidBridge === 'undefined') {
    window.AndroidBridge = {
      saveFile: function (fileName, mimeType, content) {
        var name = safeName(fileName, 'exportacion_simulador.txt');
        var mime = (mimeType || 'application/octet-stream').split(';')[0].trim();
        try {
          triggerDownload(name, mime, content);
          appToast('✓ Guardado en Descargas/SimuladorASIR/' + name);
        } catch (e) {
          appToast('✕ No se pudo guardar el archivo: ' + (e && e.message ? e.message : String(e)));
        }
      },

      saveFailed: function (reason) {
        appToast('✕ No se pudo preparar el archivo: ' + String(reason || 'error'));
      },

      saveAutoBackup: function (userKey, json) {
        idbSaveAndPruneBackup(userKey, json)
          .then(function () { notifyDock(); })
          .catch(function (e) { console.warn('[AndroidPreview] autoBackup', e); });
      },

      vibrate: function (pattern) {
        var raw = pattern == null ? '40' : String(pattern);
        var parts = raw.split(',').map(function (n) { return parseInt(n.trim(), 10); }).filter(function (n) { return !isNaN(n) && n >= 0; });
        if (parts.length && navigator.vibrate) {
          try { navigator.vibrate(parts.length === 1 ? parts[0] : parts); } catch (e) { /* ignore */ }
        }
        runtimeStatus.lastVibrate = { pattern: raw, at: Date.now() };
        notifyDock();
      },

      setKeepScreenOn: function (on) {
        runtimeStatus.keepScreenOn = Boolean(on);
        syncWakeLock(runtimeStatus.keepScreenOn);
        notifyDock();
      },

      updatePlanSummary: function (text) {
        if (typeof text !== 'string') return;
        previewState.planSummary = text.length > 300 ? text.slice(0, 297) + '…' : text;
        savePreviewState(previewState);
        notifyDock();
      },

      getAppVersion: function () {
        return JSON.stringify({
          versionName: cfg.versionName,
          versionCode: cfg.versionCode
        });
      },

      checkForUpdate: function (manual) {
        fetch('/__preview/check-update?manual=' + (manual ? '1' : '0'), { cache: 'no-store' })
          .then(function (r) { return r.json(); })
          .then(function (res) {
            previewState.lastUpdateCheck = Date.now();
            savePreviewState(previewState);
            runtimeStatus.simulatedUpdateActive = false;
            deliverUpdateResult(res);
            notifyDock();
          })
          .catch(function () {
            deliverUpdateResult({ status: 'error', current: cfg.versionName, manual: Boolean(manual) });
          });
      },

      downloadUpdate: function (url, version) {
        if (url === '#preview-simulated-update') {
          appToast('⬇️ [Simulación] En Android se descargaría SimuladorASIR-v' + String(version || 'nueva') + '.apk y se abriría el instalador.', 5500);
          return;
        }
        if (typeof url === 'string' && /^https:\/\//i.test(url)) {
          var a = document.createElement('a');
          a.href = url;
          a.target = '_blank';
          a.rel = 'noopener noreferrer';
          document.body.appendChild(a);
          a.click();
          a.remove();
          appToast('⬇️ Descargando actualización v' + String(version || '') + ' desde GitHub…', 4500);
        }
      },

      getReminder: function () {
        return JSON.stringify({
          enabled: previewState.reminder.enabled,
          hour: previewState.reminder.hour,
          minute: previewState.reminder.minute
        });
      },

      setReminder: function (enabled, hour, minute, planText) {
        previewState.reminder = {
          enabled: Boolean(enabled),
          hour: Math.max(0, Math.min(23, Number(hour) || 0)),
          minute: Math.max(0, Math.min(59, Number(minute) || 0))
        };
        if (typeof planText === 'string' && planText) {
          previewState.planSummary = planText.length > 300 ? planText.slice(0, 297) + '…' : planText;
        }
        savePreviewState(previewState);
        notifyDock();
      }
    };

    // Mirror MainActivity.onPause() -> apkAutoBackup() & autoCheck on startup
    window.addEventListener('pagehide', function () {
      if (typeof window.apkAutoBackup === 'function') {
        try { window.apkAutoBackup(); } catch (e) { /* ignore */ }
      }
    });
    document.addEventListener('visibilitychange', function () {
      if (document.visibilityState === 'hidden') {
        if (typeof window.apkAutoBackup === 'function') {
          try { window.apkAutoBackup(); } catch (e) { /* ignore */ }
        }
      } else if (runtimeStatus.keepScreenOn) {
        syncWakeLock(true);
      }
    });
    window.addEventListener('load', function () {
      setTimeout(function () {
        if (Date.now() - (previewState.lastUpdateCheck || 0) >= AUTO_CHECK_INTERVAL_MS) {
          window.AndroidBridge.checkForUpdate(false);
        }
      }, 900);
    });
  }

  // --- Collapsible Android Preview Dock (isolated inside Shadow DOM) ---
  function mountPreviewDock() {
    if (!document.body || document.getElementById('asir-preview-dock-host')) return;

    var host = document.createElement('div');
    host.id = 'asir-preview-dock-host';
    host.style.position = 'fixed';
    host.style.zIndex = '9999';
    host.style.bottom = '14px';
    host.style.right = '14px';
    document.body.appendChild(host);

    var shadow = host.attachShadow({ mode: 'open' });

    var style = document.createElement('style');
    style.textContent = [
      ':host { all: initial; font-family: Inter, ui-sans-serif, system-ui, -apple-system, sans-serif; }',
      '.wrap { position: relative; display: flex; flex-direction: column; align-items: flex-end; gap: 8px; }',
      '.fab { display: inline-flex; align-items: center; gap: 7px; padding: 8px 13px; border-radius: 14px; font-size: 12px; font-weight: 700; cursor: pointer; border: 1px solid var(--bd); background: var(--bg); color: var(--fg); box-shadow: 0 8px 24px rgba(2,6,23,.28); backdrop-filter: blur(10px); transition: transform .12s ease, border-color .15s ease; }',
      '.fab:hover { border-color: #06b6d4; }',
      '.fab:active { transform: scale(.97); }',
      '.dot { width: 8px; height: 8px; border-radius: 99px; background: #10b981; }',
      '.dot.web { background: #64748b; }',
      '.dot.vibe { background: #f59e0b; box-shadow: 0 0 0 4px rgba(245,158,11,.35); }',
      '.panel { width: min(350px, calc(100vw - 28px)); max-height: min(74vh, 560px); overflow-y: auto; border-radius: 18px; border: 1px solid var(--bd); background: var(--bg); color: var(--fg); box-shadow: 0 18px 44px rgba(2,6,23,.42); padding: 12px; display: none; flex-direction: column; gap: 10px; }',
      '.panel.open { display: flex; }',
      '.head { display: flex; align-items: center; justify-content: space-between; gap: 8px; padding-bottom: 8px; border-bottom: 1px solid var(--bd); }',
      '.title { font-size: 13px; font-weight: 800; display: flex; align-items: center; gap: 6px; }',
      '.ver { font-family: "JetBrains Mono", ui-monospace, monospace; font-size: 11px; opacity: .7; font-weight: 600; }',
      '.head-actions { display: flex; align-items: center; gap: 6px; }',
      '.sec { display: flex; flex-direction: column; gap: 6px; padding: 9px 10px; border-radius: 12px; background: var(--card); border: 1px solid var(--bd); }',
      '.sec-h { font-size: 10px; font-weight: 800; text-transform: uppercase; letter-spacing: .06em; opacity: .65; display: flex; justify-content: space-between; align-items: center; }',
      '.row { display: flex; flex-wrap: wrap; gap: 6px; }',
      '.btn { border: 1px solid var(--bd); background: var(--btn); color: var(--fg); border-radius: 10px; padding: 6px 9px; font-size: 11.5px; font-weight: 600; cursor: pointer; display: inline-flex; align-items: center; gap: 5px; transition: border-color .12s ease, background .12s ease; }',
      '.btn:hover { border-color: #06b6d4; }',
      '.btn.primary { background: #4f46e5; border-color: #4f46e5; color: #fff; }',
      '.btn.primary:hover { background: #4338ca; }',
      '.btn.sm { padding: 4px 7px; font-size: 11px; border-radius: 8px; }',
      '.meta { font-size: 11px; opacity: .78; line-height: 1.4; }',
      '.status-grid { display: grid; grid-template-columns: 1fr 1fr; gap: 6px; }',
      '.pill-stat { font-size: 11px; padding: 6px 8px; border-radius: 9px; background: var(--btn); border: 1px solid var(--bd); display: flex; flex-direction: column; gap: 2px; }',
      '.pill-stat b { font-size: 11.5px; }',
      '.pill-stat span { font-size: 10px; opacity: .7; }',
      '.bk-list { display: flex; flex-direction: column; gap: 5px; max-height: 130px; overflow-y: auto; }',
      '.bk-item { display: flex; align-items: center; justify-content: space-between; gap: 6px; padding: 5px 7px; border-radius: 9px; background: var(--btn); border: 1px solid var(--bd); font-size: 11px; }',
      '.bk-name { font-family: "JetBrains Mono", ui-monospace, monospace; font-size: 10.5px; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; flex: 1; }',
      '.bk-acts { display: flex; gap: 4px; flex-shrink: 0; }',
      '.notif { position: fixed; top: 14px; left: 50%; transform: translateX(-50%); width: min(390px, calc(100vw - 24px)); border-radius: 16px; border: 1px solid #06b6d4; background: var(--bg); color: var(--fg); box-shadow: 0 18px 42px rgba(2,6,23,.5); padding: 12px 14px; display: none; flex-direction: column; gap: 6px; z-index: 10000; }',
      '.notif.show { display: flex; }',
      '.notif-top { display: flex; justify-content: space-between; align-items: center; font-size: 11px; opacity: .75; }',
      '.notif-title { font-size: 13px; font-weight: 800; }',
      '.notif-body { font-size: 12px; line-height: 1.4; opacity: .9; }',
      '.notif-acts { display: flex; gap: 8px; margin-top: 4px; }',
      '.wrap.dark, .notif.dark { --bg: rgba(15,23,42,.96); --card: rgba(30,41,59,.65); --btn: rgba(15,23,42,.85); --bd: rgba(148,163,184,.24); --fg: #e2e8f0; }',
      '.wrap.light, .notif.light { --bg: rgba(255,255,255,.97); --card: rgba(241,245,249,.9); --btn: #ffffff; --bd: rgba(15,23,42,.14); --fg: #0f172a; }'
    ].join('\n');
    shadow.appendChild(style);

    // Notification preview banner (top of viewport)
    var notifEl = document.createElement('div');
    notifEl.className = 'notif';
    var notifTop = document.createElement('div');
    notifTop.className = 'notif-top';
    var notifApp = document.createElement('span');
    notifApp.textContent = 'Simulador ASIR · Recordatorio diario';
    var notifTime = document.createElement('span');
    notifTop.appendChild(notifApp);
    notifTop.appendChild(notifTime);
    var notifTitle = document.createElement('div');
    notifTitle.className = 'notif-title';
    notifTitle.textContent = '📅 Tu plan de repaso de hoy';
    var notifBody = document.createElement('div');
    notifBody.className = 'notif-body';
    var notifActs = document.createElement('div');
    notifActs.className = 'notif-acts';
    var notifOpenBtn = document.createElement('button');
    notifOpenBtn.type = 'button';
    notifOpenBtn.className = 'btn primary sm';
    notifOpenBtn.textContent = 'Tocar para empezar';
    notifOpenBtn.addEventListener('click', function () {
      notifEl.classList.remove('show');
      if (typeof window.apkRunAction === 'function') window.apkRunAction('plan');
    });
    var notifDismissBtn = document.createElement('button');
    notifDismissBtn.type = 'button';
    notifDismissBtn.className = 'btn sm';
    notifDismissBtn.textContent = 'Cerrar';
    notifDismissBtn.addEventListener('click', function () {
      notifEl.classList.remove('show');
    });
    notifActs.appendChild(notifOpenBtn);
    notifActs.appendChild(notifDismissBtn);
    notifEl.appendChild(notifTop);
    notifEl.appendChild(notifTitle);
    notifEl.appendChild(notifBody);
    notifEl.appendChild(notifActs);
    shadow.appendChild(notifEl);

    var wrap = document.createElement('div');
    wrap.className = 'wrap';
    shadow.appendChild(wrap);

    var panel = document.createElement('div');
    panel.className = 'panel';
    wrap.appendChild(panel);

    var fab = document.createElement('button');
    fab.type = 'button';
    fab.className = 'fab';
    var fabDot = document.createElement('span');
    fabDot.className = 'dot' + (previewMode === 'web' ? ' web' : '');
    var fabLabel = document.createElement('span');
    fabLabel.textContent = previewMode === 'android' ? 'Android v' + cfg.versionName : 'Modo Web';
    fab.appendChild(fabDot);
    fab.appendChild(fabLabel);
    wrap.appendChild(fab);

    // Hidden file picker to simulate opening/sharing an external .json into the Android app
    var fileInput = document.createElement('input');
    fileInput.type = 'file';
    fileInput.accept = '.json,application/json';
    fileInput.style.display = 'none';
    fileInput.addEventListener('change', function () {
      var file = fileInput.files && fileInput.files[0];
      fileInput.value = '';
      if (!file) return;
      file.text().then(function (txt) {
        if (typeof window.importBackupFromText === 'function') {
          window.importBackupFromText(txt);
        }
      }).catch(function () {
        appToast('✕ No se pudo leer el archivo .json');
      });
    });
    wrap.appendChild(fileInput);

    var isOpen = false;
    function setOpen(next) {
      isOpen = Boolean(next);
      panel.classList.toggle('open', isOpen);
      if (isOpen) renderPanel();
    }
    fab.addEventListener('click', function () { setOpen(!isOpen); });

    function makeBtn(label, onClick, cls) {
      var b = document.createElement('button');
      b.type = 'button';
      b.className = 'btn' + (cls ? ' ' + cls : '');
      b.textContent = label;
      b.addEventListener('click', onClick);
      return b;
    }

    function makeSection(titleText, rightText) {
      var sec = document.createElement('div');
      sec.className = 'sec';
      var h = document.createElement('div');
      h.className = 'sec-h';
      var left = document.createElement('span');
      left.textContent = titleText;
      h.appendChild(left);
      if (rightText) {
        var right = document.createElement('span');
        right.textContent = rightText;
        h.appendChild(right);
      }
      sec.appendChild(h);
      return sec;
    }

    function syncTheme() {
      var dark = document.documentElement.classList.contains('dark');
      wrap.classList.toggle('dark', dark);
      wrap.classList.toggle('light', !dark);
      notifEl.classList.toggle('dark', dark);
      notifEl.classList.toggle('light', !dark);
    }

    function renderPanel() {
      panel.textContent = '';

      // Header
      var head = document.createElement('div');
      head.className = 'head';
      var title = document.createElement('div');
      title.className = 'title';
      title.textContent = previewMode === 'android' ? '🤖 Vista previa Android' : '🌐 Vista previa Web';
      var ver = document.createElement('span');
      ver.className = 'ver';
      ver.textContent = 'v' + cfg.versionName + ' (' + cfg.versionCode + ')';
      title.appendChild(ver);

      var headActs = document.createElement('div');
      headActs.className = 'head-actions';
      headActs.appendChild(makeBtn(
        previewMode === 'android' ? 'Ver modo Web' : 'Activar Android',
        function () { setPreviewMode(previewMode === 'android' ? 'web' : 'android'); },
        'sm'
      ));
      headActs.appendChild(makeBtn('✕', function () { setOpen(false); }, 'sm'));
      head.appendChild(title);
      head.appendChild(headActs);
      panel.appendChild(head);

      if (previewMode !== 'android') {
        var webSec = makeSection('Modo Web puro');
        var webMeta = document.createElement('div');
        webMeta.className = 'meta';
        webMeta.textContent = 'window.AndroidBridge está desactivado. Pulsa «Activar Android» para probar todas las funciones nativas de la app.';
        webSec.appendChild(webMeta);
        panel.appendChild(webSec);
        return;
      }

      // 1. Navigation & App Shortcuts
      var navSec = makeSection('Navegación y accesos directos');
      var navRow = document.createElement('div');
      navRow.className = 'row';
      navRow.appendChild(makeBtn('◀ Botón Atrás', function () {
        if (typeof window.apkHandleBack === 'function') {
          var handled = window.apkHandleBack();
          if (!handled) appToast('En Android aquí se cerraría la app (ya estás en Inicio).');
        }
      }, 'primary'));
      navRow.appendChild(makeBtn('📅 Plan de hoy', function () {
        if (typeof window.apkRunAction === 'function') window.apkRunAction('plan');
      }));
      navRow.appendChild(makeBtn('🔁 Mis fallos', function () {
        if (typeof window.apkRunAction === 'function') window.apkRunAction('fails');
      }));
      navRow.appendChild(makeBtn('📝 Simulacro 50', function () {
        if (typeof window.apkRunAction === 'function') window.apkRunAction('exam50');
      }));
      navSec.appendChild(navRow);
      panel.appendChild(navSec);

      // 2. Live native hardware state
      var hwSec = makeSection('Estado nativo en vivo');
      var grid = document.createElement('div');
      grid.className = 'status-grid';

      var screenPill = document.createElement('div');
      screenPill.className = 'pill-stat';
      var screenB = document.createElement('b');
      screenB.textContent = runtimeStatus.keepScreenOn ? '🔆 Encendida' : '🌙 Normal';
      var screenS = document.createElement('span');
      screenS.textContent = 'Pantalla (simulacro)';
      screenPill.appendChild(screenB);
      screenPill.appendChild(screenS);

      var vibePill = document.createElement('div');
      vibePill.className = 'pill-stat';
      var vibeB = document.createElement('b');
      vibeB.textContent = runtimeStatus.lastVibrate ? '📳 ' + runtimeStatus.lastVibrate.pattern + ' ms' : '📳 Sin pulsos';
      var vibeS = document.createElement('span');
      vibeS.textContent = 'Última vibración';
      vibePill.appendChild(vibeB);
      vibePill.appendChild(vibeS);

      grid.appendChild(screenPill);
      grid.appendChild(vibePill);
      hwSec.appendChild(grid);
      panel.appendChild(hwSec);

      // 3. Daily Reminder Notification
      var rem = previewState.reminder;
      var hh = String(rem.hour).padStart(2, '0');
      var mm = String(rem.minute).padStart(2, '0');
      var remSec = makeSection('Recordatorio diario', rem.enabled ? 'Activo · ' + hh + ':' + mm : 'Desactivado');
      var remMeta = document.createElement('div');
      remMeta.className = 'meta';
      remMeta.textContent = previewState.planSummary;
      remSec.appendChild(remMeta);
      var remRow = document.createElement('div');
      remRow.className = 'row';
      remRow.appendChild(makeBtn('🔔 Probar notificación', function () {
        notifTime.textContent = hh + ':' + mm;
        notifBody.textContent = previewState.planSummary;
        notifEl.classList.add('show');
      }));
      remRow.appendChild(makeBtn('⚙️ Abrir Ajustes', function () {
        if (typeof window.toggleAppSettingsModal === 'function') window.toggleAppSettingsModal(true);
      }));
      remSec.appendChild(remRow);
      panel.appendChild(remSec);

      // 4. GitHub Updates (real + simulated)
      var updSec = makeSection('Actualizaciones (GitHub Releases)', cfg.updateRepo || 'sin repo');
      var updRow = document.createElement('div');
      updRow.className = 'row';
      updRow.appendChild(makeBtn('🔄 Comprobar GitHub', function () {
        window.AndroidBridge.checkForUpdate(true);
      }));
      updRow.appendChild(makeBtn('🆕 Simular v' + nextSimulatedVersion(cfg.versionName), function () {
        var nextVer = nextSimulatedVersion(cfg.versionName);
        try { localStorage.removeItem('asir_app_update_dismissed'); } catch (e) { /* ignore */ }
        runtimeStatus.simulatedUpdateActive = true;
        deliverUpdateResult({
          status: 'available',
          version: nextVer,
          current: cfg.versionName,
          notes: '• Vista previa de aviso de nueva versión\n• Se muestra en Inicio y en Ajustes de la app\n• En Android descarga la APK y abre el instalador',
          url: '#preview-simulated-update',
          manual: true
        });
        renderPanel();
      }));
      if (runtimeStatus.simulatedUpdateActive) {
        updRow.appendChild(makeBtn('Quitar simulación', function () {
          runtimeStatus.simulatedUpdateActive = false;
          deliverUpdateResult({ status: 'none', current: cfg.versionName, manual: false });
          renderPanel();
        }));
      }
      updSec.appendChild(updRow);
      panel.appendChild(updSec);

      // 5. Auto-backups (IndexedDB) + External JSON import
      var bkSec = makeSection('Copias automáticas (IndexedDB · 7 días)');
      var bkRow = document.createElement('div');
      bkRow.className = 'row';
      bkRow.appendChild(makeBtn('💾 Simular salida', function () {
        if (typeof window.apkAutoBackup === 'function') {
          window.apkAutoBackup();
          appToast('💾 Copia automática guardada en IndexedDB');
          setTimeout(renderPanel, 150);
        }
      }));
      bkRow.appendChild(makeBtn('📂 Abrir .json con app', function () {
        fileInput.click();
      }));
      bkSec.appendChild(bkRow);

      var bkList = document.createElement('div');
      bkList.className = 'bk-list';
      var loadingEl = document.createElement('div');
      loadingEl.className = 'meta';
      loadingEl.textContent = 'Cargando copias…';
      bkList.appendChild(loadingEl);
      bkSec.appendChild(bkList);
      panel.appendChild(bkSec);

      idbListBackups().then(function (items) {
        bkList.textContent = '';
        if (!items.length) {
          var empty = document.createElement('div');
          empty.className = 'meta';
          empty.textContent = 'Sin copias automáticas todavía. Pulsa «Simular salida» o cambia de pestaña para generar una.';
          bkList.appendChild(empty);
          return;
        }
        items.forEach(function (item) {
          var rowEl = document.createElement('div');
          rowEl.className = 'bk-item';
          var nameEl = document.createElement('span');
          nameEl.className = 'bk-name';
          var kb = Math.max(1, Math.round((item.size || 0) / 1024));
          nameEl.textContent = item.fileName + ' (' + kb + ' KB)';
          nameEl.title = item.fileName;

          var acts = document.createElement('div');
          acts.className = 'bk-acts';
          acts.appendChild(makeBtn('⬇️', function () {
            triggerDownload(item.fileName, 'application/json', item.json);
          }, 'sm'));
          acts.appendChild(makeBtn('📥', function () {
            if (typeof window.importBackupFromText === 'function') {
              window.importBackupFromText(item.json);
            }
          }, 'sm'));

          rowEl.appendChild(nameEl);
          rowEl.appendChild(acts);
          bkList.appendChild(rowEl);
        });
        var clearRow = document.createElement('div');
        clearRow.className = 'row';
        clearRow.appendChild(makeBtn('🗑️ Vaciar copias de prueba', function () {
          idbClearBackups().then(renderPanel);
        }, 'sm'));
        bkList.appendChild(clearRow);
      });
    }

    var vibePulseTimer = null;
    dockRefreshers.push(function () {
      if (runtimeStatus.lastVibrate && Date.now() - runtimeStatus.lastVibrate.at < 900) {
        fabDot.classList.add('vibe');
        clearTimeout(vibePulseTimer);
        vibePulseTimer = setTimeout(function () { fabDot.classList.remove('vibe'); }, 700);
      }
      if (isOpen) renderPanel();
    });

    syncTheme();
    new MutationObserver(syncTheme).observe(document.documentElement, {
      attributes: true,
      attributeFilter: ['class']
    });
  }

  if (document.readyState === 'loading') {
    window.addEventListener('DOMContentLoaded', mountPreviewDock);
  } else {
    mountPreviewDock();
  }
})();
`;

async function resolveFile(requestPath) {
  const safePath = decodeURIComponent(requestPath).replace(/^\/+/, '');
  const candidate = path.resolve(ASSETS_DIR, safePath);
  if (!candidate.startsWith(ASSETS_DIR)) {
    return INDEX_FILE;
  }
  try {
    const stat = await fs.stat(candidate);
    if (stat.isFile()) return candidate;
  } catch {
    // Fall back to index.html for SPA/root routes
  }
  return INDEX_FILE;
}

const server = http.createServer(async (req, res) => {
  if (req.method !== 'GET' && req.method !== 'HEAD') {
    res.writeHead(405, { 'Content-Type': 'text/plain; charset=utf-8' });
    res.end('Method Not Allowed');
    return;
  }

  try {
    const url = new URL(req.url || '/', `http://${req.headers.host || 'localhost'}`);

    if (url.pathname === '/__preview/android-bridge.js') {
      const body = Buffer.from(PREVIEW_BRIDGE_JS, 'utf8');
      res.writeHead(200, {
        'Content-Type': 'application/javascript; charset=utf-8',
        'Content-Length': body.length,
        'Cache-Control': 'no-store',
      });
      if (req.method === 'HEAD') { res.end(); return; }
      res.end(body);
      return;
    }

    if (url.pathname === '/__preview/check-update') {
      const manual = url.searchParams.get('manual') === '1';
      const result = await checkGitHubUpdate(manual);
      const body = Buffer.from(JSON.stringify(result), 'utf8');
      res.writeHead(200, {
        'Content-Type': 'application/json; charset=utf-8',
        'Content-Length': body.length,
        'Cache-Control': 'no-store',
      });
      if (req.method === 'HEAD') { res.end(); return; }
      res.end(body);
      return;
    }

    const filePath = await resolveFile(url.pathname);
    if (filePath === INDEX_FILE) {
      const [rawHtml, meta] = await Promise.all([
        fs.readFile(INDEX_FILE, 'utf8'),
        readAndroidMetadata(),
      ]);
      const safeMetaJson = JSON.stringify(meta).replace(/</g, '\\u003c');
      const injection =
        `<script>window.__ASIR_PREVIEW_CONFIG__=${safeMetaJson};</script>` +
        `<script src="/__preview/android-bridge.js"></script></head>`;
      const html = rawHtml.includes('</head>')
        ? rawHtml.replace('</head>', injection)
        : rawHtml;
      const body = Buffer.from(html, 'utf8');
      res.writeHead(200, {
        'Content-Type': 'text/html; charset=utf-8',
        'Content-Length': body.length,
        'Cache-Control': 'no-store',
      });
      if (req.method === 'HEAD') { res.end(); return; }
      res.end(body);
      return;
    }

    const content = await fs.readFile(filePath);
    res.writeHead(200, {
      'Content-Type': getMimeType(filePath),
      'Content-Length': content.length,
      'Cache-Control': 'no-store',
    });
    if (req.method === 'HEAD') { res.end(); return; }
    res.end(content);
  } catch (err) {
    res.writeHead(500, { 'Content-Type': 'text/plain; charset=utf-8' });
    res.end(`Failed to serve simulator: ${err instanceof Error ? err.message : String(err)}`);
  }
});

server.listen(PORT, HOST, () => {
  console.log(`Simulador ASIR web preview running at http://${HOST}:${PORT}`);
});
