const $ = (sel) => document.querySelector(sel);

const el = {
  statusDot: $('#statusDot'),
  statusText: $('#statusText'),
  ssidTitle: $('#ssidTitle'),
  methodText: $('#methodText'),
  powerBtn: $('#powerBtn'),
  powerLabel: $('#powerLabel'),
  restartBtn: $('#restartBtn'),
  themeBtn: $('#themeBtn'),
  adminBadge: $('#adminBadge'),
  dpBadge: $('#dpBadge'),
  kvSsid: $('#kvSsid'),
  kvPass: $('#kvPass'),
  kvBand: $('#kvBand'),
  kvUplink: $('#kvUplink'),
  devices: $('#devices'),
  devicesEmpty: $('#devicesEmpty'),
  deviceCount: $('#deviceCount'),
  blacklist: $('#blacklist'),
  blacklistEmpty: $('#blacklistEmpty'),
  blackCount: $('#blackCount'),
  tabDevicesBtn: $('#tabDevicesBtn'),
  tabBlackBtn: $('#tabBlackBtn'),
  tabDevicesPanel: $('#tabDevicesPanel'),
  tabBlackPanel: $('#tabBlackPanel'),
  rateDown: $('#rateDown'),
  rateUp: $('#rateUp'),
  chart: $('#chart'),
  log: $('#log'),
  logCount: $('#logCount'),
  logToggleBtn: $('#logToggleBtn'),
  logToggleLabel: $('#logToggleLabel'),
  logPanel: $('#logPanel'),
  tIpv6: $('#tIpv6'),
  tMcast: $('#tMcast'),
  tTtl: $('#tTtl'),
  tAutostart: $('#tAutostart'),
  tAutoHotspot: $('#tAutoHotspot'),
  tOfflineHotspot: $('#tOfflineHotspot'),
  autostartBadge: $('#autostartBadge'),
  autostartActionBox: $('#autostartActionBox'),
  autostartActionMsg: $('#autostartActionMsg'),
  autostartActionBtn: $('#autostartActionBtn'),
  asMethod: $('#asMethod'),
  asBehavior: $('#asBehavior'),
  asPrompts: $('#asPrompts'),
  permState: $('#permState'),
  autostartHint: $('#autostartHint'),
  adminBanner: $('#adminBanner'),
  elevateBtn: $('#elevateBtn'),
  ttlTag: $('#ttlTag'),
  totalMbps: $('#totalMbps'),
  hostPrio: $('#hostPrio'),
  policyHint: $('#policyHint'),
  toast: $('#toast'),
  netDialog: $('#netDialog'),
  deviceDialog: $('#deviceDialog'),
  dAlias: $('#dAlias'),
  dNote: $('#dNote'),
  dHint: $('#dHint'),
  doctorDialog: $('#doctorDialog'),
  doctorOut: $('#doctorOut'),
  doctorCopy: $('#doctorCopy'),
  topVer: $('#topVer'),
};

let status = null;
let busy = false;
let editingMac = null;
let activeTab = 'devices';
let showPass = false;

const BAND_LABEL = { auto: '自动', '2.4': '2.4 GHz', '5': '5 GHz' };
const PRIO_LABEL = { 1: 'P1 · 最高', 2: 'P2', 3: 'P3 · 默认', 4: 'P4', 5: 'P5 · 最低' };
const APP_VERSION = '4';

function showStaleBanner(show) {
  const b = document.getElementById('staleBanner');
  if (b) b.hidden = !show;
}

async function checkBackend() {
  try {
    const r = await fetch('/api/health', { cache: 'no-store' }).then((x) => x.json());
    const stale = (r.api || r.version) !== APP_VERSION;
    showStaleBanner(stale);
    return !stale;
  } catch {
    showStaleBanner(true);
    return false;
  }
}

function fmtRate(bps) {
  if (!bps || bps < 1) return '0 B/s';
  const units = ['B/s', 'KB/s', 'MB/s', 'GB/s'];
  let i = 0;
  let v = bps;
  while (v >= 1024 && i < units.length - 1) { v /= 1024; i++; }
  return `${v >= 100 ? Math.round(v) : v.toFixed(1)} ${units[i]}`;
}

function fmtMbps(mbps) {
  return mbps ? `${mbps} Mbps` : '不限';
}

function toast(msg, isError = false) {
  el.toast.textContent = msg;
  el.toast.className = 'toast' + (isError ? ' err' : '');
  el.toast.hidden = false;
  clearTimeout(toast._t);
  toast._t = setTimeout(() => { el.toast.hidden = true; }, 3200);
}

async function api(path, options) {
  const res = await fetch(path, { headers: { 'Content-Type': 'application/json' }, ...options });
  const data = await res.json().catch(() => ({}));
  if (data && data.error === 'unknown endpoint') {
    showStaleBanner(true);
    toast('服务端还是旧版本，请重启「kwifi 服务」窗口', true);
  }
  return data;
}

// ---------------- tabs & log toggle ----------------

function switchTab(tab) {
  activeTab = tab;
  const isDevices = tab === 'devices';
  el.tabDevicesBtn.classList.toggle('active', isDevices);
  el.tabDevicesBtn.setAttribute('aria-selected', String(isDevices));
  el.tabBlackBtn.classList.toggle('active', !isDevices);
  el.tabBlackBtn.setAttribute('aria-selected', String(!isDevices));
  el.tabDevicesPanel.hidden = !isDevices;
  el.tabBlackPanel.hidden = isDevices;
}

el.tabDevicesBtn.addEventListener('click', () => switchTab('devices'));
el.tabBlackBtn.addEventListener('click', () => switchTab('blacklist'));

el.logToggleBtn.addEventListener('click', () => {
  const open = el.logPanel.hidden;
  el.logPanel.hidden = !open;
  el.logToggleBtn.setAttribute('aria-expanded', String(open));
  el.logToggleLabel.textContent = open ? '收起' : '展开';
  if (open) el.log.scrollTop = el.log.scrollHeight;
});

el.kvPass.style.cursor = 'pointer';
el.kvPass.title = '点击切换明文显示';
el.kvPass.addEventListener('click', () => {
  showPass = !showPass;
  if (status) renderPassword();
});

function renderPassword() {
  const pw = status?.config?.password || '';
  if (!pw) {
    el.kvPass.textContent = '—';
  } else {
    el.kvPass.textContent = showPass ? pw : '•'.repeat(Math.min(12, pw.length));
  }
}

// ---------------- devices ----------------

function createDeviceCard(c) {
  const card = document.createElement('div');
  card.className = 'device-card';
  card.dataset.mac = c.mac;
  card.innerHTML = `
    <div class="device-top">
      <div class="avatar js-avatar">·</div>
      <div class="device-id">
        <div class="device-name-row">
          <span class="js-name">—</span>
          <span class="pill js-pill">在线</span>
        </div>
        <div class="device-sub">
          <span class="js-rate mono-num"></span>
          <span class="js-kind"></span>
        </div>
      </div>
      <div class="device-actions">
        <button class="icon-btn" data-act="edit" type="button" title="改名 / 备注">
          <svg viewBox="0 0 24 24" width="14" height="14" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round">
            <path d="M4 20h4l10-10-4-4L4 16v4z"/><path d="M13.5 6.5l4 4"/>
          </svg>
        </button>
        <button class="icon-btn" data-act="del" type="button" title="删除这条记录" hidden>
          <svg viewBox="0 0 24 24" width="14" height="14" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round">
            <path d="M4 7h16M9 7V5h6v2M6 7l1 13h10l1-13"/>
          </svg>
        </button>
        <button class="icon-btn danger" data-act="block" type="button" title="封禁 / 解封">
          <svg viewBox="0 0 24 24" width="14" height="14" fill="none" stroke="currentColor" stroke-width="1.8">
            <circle cx="12" cy="12" r="9"/><path d="M6 6l12 12"/>
          </svg>
        </button>
      </div>
    </div>

    <div class="device-meta-bar mono-text">
      <span class="js-ip"></span>
      <span class="js-mac"></span>
      <span class="js-note"></span>
      <span class="js-drops" hidden></span>
      <button class="js-merge chip-link" type="button" hidden></button>
    </div>

    <div class="limits-grid">
      <div class="limit-cell">
        <span class="limit-label">下载</span>
        <input type="checkbox" class="switch mini" data-toggle="down" title="开启/关闭下载限速" />
        <span class="num-input"><input type="number" min="0" step="0.5" inputmode="decimal" data-dir="down" placeholder="不限" /><em>M</em></span>
      </div>
      <div class="limit-cell">
        <span class="limit-label">上传</span>
        <input type="checkbox" class="switch mini" data-toggle="up" title="开启/关闭上传限速" />
        <span class="num-input"><input type="number" min="0" step="0.5" inputmode="decimal" data-dir="up" placeholder="不限" /><em>M</em></span>
      </div>
      <label class="limit-cell limit-cell-prio">
        <span class="limit-label">优先级</span>
        <select data-role="prio">
          <option value="1">P1 · 最高</option>
          <option value="2">P2</option>
          <option value="3">P3 · 默认</option>
          <option value="4">P4</option>
          <option value="5">P5 · 最低</option>
        </select>
      </label>
    </div>`;

  card.querySelector('[data-act="edit"]').addEventListener('click', () => openDeviceDialog(card.dataset.mac));

  card.querySelector('[data-act="del"]').addEventListener('click', async () => {
    if (!confirm('删除这条设备记录？它的备注、限速、封禁状态会一起清掉。')) return;
    const r = await api('/api/device/delete', {
      method: 'POST',
      body: JSON.stringify({ mac: card.dataset.mac }),
    });
    if (!r.ok) toast(r.error || '删除失败', true);
    else {
      toast('已删除记录');
      card.remove();
    }
  });

  const blockBtn = card.querySelector('[data-act="block"]');
  blockBtn.addEventListener('click', async () => {
    if (blockBtn.disabled) return;
    const cur = (status?.clients || []).find((x) => x.mac === card.dataset.mac);
    const want = !cur?.blocked;
    blockBtn.disabled = true;
    try {
      const r = await api('/api/device', {
        method: 'POST',
        body: JSON.stringify({ mac: card.dataset.mac, blocked: want }),
      });
      if (!r.ok) {
        toast(r.error || '操作失败', true);
        pollNow();
      } else {
        if (cur) {
          cur.blocked = Boolean(r.data.blocked);
          if (!cur.blocked) cur.drops = 0;
          render(status);
        }
        toast(r.data.blocked ? '已封禁该设备' : '已解封');
        pollNow();
      }
    } catch (e) {
      toast(e.message, true);
    } finally {
      blockBtn.disabled = false;
    }
  });

  const downInput = card.querySelector('[data-dir="down"]');
  const upInput = card.querySelector('[data-dir="up"]');
  const downToggle = card.querySelector('[data-toggle="down"]');
  const upToggle = card.querySelector('[data-toggle="up"]');

  const applyDir = async (dir, val) => {
    const body = { mac: card.dataset.mac };
    body[dir === 'down' ? 'downMbps' : 'upMbps'] = val;
    card.dataset.pendingUntil = String(Date.now() + 3000);
    const r = await api('/api/device', { method: 'POST', body: JSON.stringify(body) });
    if (!r.ok) {
      toast(r.error || '保存失败', true);
      return false;
    }
    const label = dir === 'down' ? '下载' : '上传';
    toast(val > 0 ? `${label}限速已开启：${fmtMbps(val)}` : `${label}限速已关闭`);
    if (r.warning) toast(r.warning, true);
    return true;
  };

  const wire = (dir, input, toggle) => {
    toggle.addEventListener('change', async () => {
      if (toggle.checked) {
        let v = Number(input.value) || 0;
        if (v <= 0) {
          v = Number(input.dataset.last) || 10;
          input.value = v;
        }
        input.dataset.last = v;
        const ok = await applyDir(dir, v);
        if (!ok) toggle.checked = false;
      } else {
        if (Number(input.value) > 0) input.dataset.last = input.value;
        const ok = await applyDir(dir, 0);
        if (!ok) toggle.checked = true;
      }
    });

    const commit = async () => {
      const v = Math.max(0, Number(input.value) || 0);
      if (v > 0) input.dataset.last = v;
      toggle.checked = v > 0;
      await applyDir(dir, v);
    };

    input.addEventListener('change', () => {
      if (toggle.checked || Number(input.value) > 0) commit();
    });
    input.addEventListener('keydown', (e) => {
      if (e.key === 'Enter') { e.preventDefault(); commit(); }
    });
  };

  wire('down', downInput, downToggle);
  wire('up', upInput, upToggle);

  card.querySelector('[data-role="prio"]').addEventListener('change', async (e) => {
    const r = await api('/api/device', {
      method: 'POST',
      body: JSON.stringify({ mac: card.dataset.mac, prio: Number(e.target.value) }),
    });
    if (!r.ok) toast(r.error || '保存失败', true);
    else {
      toast(`优先级 ${PRIO_LABEL[e.target.value]}`);
      if (r.warning) toast(r.warning, true);
    }
  });

  el.devices.appendChild(card);
  return card;
}

function timeAgo(ts) {
  if (!ts) return '';
  const s = Math.max(0, Math.floor((Date.now() - ts) / 1000));
  if (s < 60) return '刚刚';
  if (s < 3600) return `${Math.floor(s / 60)} 分钟前`;
  if (s < 86400) return `${Math.floor(s / 3600)} 小时前`;
  return `${Math.floor(s / 86400)} 天前`;
}

function deviceAvatarHtml(icon, name) {
  switch (icon) {
    case 'phone':
      return `<svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.9" stroke-linecap="round" stroke-linejoin="round"><rect x="7" y="2" width="10" height="20" rx="2"/><path d="M11 18h2"/></svg>`;
    case 'tablet':
      return `<svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.9" stroke-linecap="round" stroke-linejoin="round"><rect x="4" y="3" width="16" height="18" rx="2"/><path d="M11 17h2"/></svg>`;
    case 'laptop':
      return `<svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.9" stroke-linecap="round" stroke-linejoin="round"><rect x="4" y="4" width="16" height="11" rx="2"/><path d="M2 19h20"/></svg>`;
    case 'console':
      return `<svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.9" stroke-linecap="round" stroke-linejoin="round"><rect x="2" y="7" width="20" height="10" rx="4"/><path d="M7 10v4M5 12h4M16 11h.01M18 13h.01"/></svg>`;
    default:
      return (name || '?').slice(0, 1).toUpperCase();
  }
}

function updateDeviceCard(card, c) {
  const offline = c.online === false;
  card.classList.toggle('blocked', Boolean(c.blocked));
  card.classList.toggle('offline', offline);
  const avatar = card.querySelector('.js-avatar');
  if (c.icon && c.icon !== 'device') {
    avatar.innerHTML = deviceAvatarHtml(c.icon, c.name);
  } else {
    avatar.textContent = (c.name || '?').slice(0, 1).toUpperCase();
  }
  card.querySelector('.js-name').textContent = c.name || '未知设备';
  card.querySelector('.js-kind').textContent =
    [c.kind && c.kind !== c.name ? c.kind : '', c.model && c.model !== c.name ? c.model : ''].filter(Boolean).join(' · ');
  card.querySelector('.js-ip').textContent = c.ip || '—';
  card.querySelector('.js-mac').textContent = c.mac.toUpperCase() + (c.randomMac ? ' (随机)' : '');

  const pill = card.querySelector('.js-pill');
  pill.textContent = offline ? (c.blocked ? '已封禁 · 离线' : '离线') : c.blocked ? '已封禁' : '在线';
  pill.className = 'pill js-pill ' + (c.blocked ? 'off' : offline ? 'muted' : 'on');
  card.querySelector('[data-act="block"]').classList.toggle('active', Boolean(c.blocked));

  const note = card.querySelector('.js-note');
  note.textContent = c.note ? `备注: ${c.note}` : '';
  note.title = c.note || '';

  const dropEl = card.querySelector('.js-drops');
  if (dropEl) {
    const drops = Number(c.drops || 0);
    if (c.blocked) {
      dropEl.hidden = false;
      dropEl.textContent = drops > 0
        ? `已拦截 ${drops.toLocaleString()} 包`
        : '尚未拦截到流量';
      dropEl.classList.toggle('warn-text', drops === 0);
    } else {
      dropEl.hidden = true;
    }
  }

  card.querySelector('[data-act="del"]').hidden = c.online !== false;

  const mergeBtn = card.querySelector('.js-merge');
  const sibling = findSibling(c);
  if (c.randomMac && sibling) {
    mergeBtn.hidden = false;
    mergeBtn.textContent = `合并到 ${sibling.name}`;
    mergeBtn.title = `把 ${c.mac} 归到 ${sibling.mac}，共用同一套限速和封禁`;
    mergeBtn.onclick = async (e) => {
      e.stopPropagation();
      const r = await api('/api/device/link', {
        method: 'POST',
        body: JSON.stringify({ mac: c.mac, aliasTo: sibling.mac }),
      });
      if (!r.ok) toast(r.error || '合并失败', true);
      else toast(`已合并到 ${sibling.name}`);
    };
  } else if (c.mergedCount > 0) {
    mergeBtn.hidden = false;
    mergeBtn.textContent = `+${c.mergedCount} 随机地址`;
    mergeBtn.title = '这些随机 MAC 共用本设备的限速和封禁';
    mergeBtn.onclick = async (e) => {
      e.stopPropagation();
      if (!confirm('拆开这些随机地址？')) return;
      for (const x of (status?.clients || []).filter((v) => v.aliasTo === c.mac)) {
        await api('/api/device/link', { method: 'POST', body: JSON.stringify({ mac: x.mac, aliasTo: '' }) });
      }
      toast('已拆开');
    };
  } else {
    mergeBtn.hidden = true;
  }

  const rate = card.querySelector('.js-rate');
  if (offline) {
    rate.textContent = c.lastSeen ? `最后在线 ${timeAgo(c.lastSeen)}` : '离线';
  } else {
    rate.textContent = c.downBps !== undefined ? `↓ ${fmtRate(c.downBps)} · ↑ ${fmtRate(c.upBps)}` : '在线';
  }

  const down = card.querySelector('[data-dir="down"]');
  const up = card.querySelector('[data-dir="up"]');
  const prio = card.querySelector('[data-role="prio"]');
  const downT = card.querySelector('[data-toggle="down"]');
  const upT = card.querySelector('[data-toggle="up"]');

  const pending = Number(card.dataset.pendingUntil || 0) > Date.now();
  if (!pending) {
    if (document.activeElement !== down) down.value = c.downMbps || '';
    if (document.activeElement !== up) up.value = c.upMbps || '';
    if (document.activeElement !== downT) downT.checked = (c.downMbps || 0) > 0;
    if (document.activeElement !== upT) upT.checked = (c.upMbps || 0) > 0;
  }
  if (document.activeElement !== prio) prio.value = String(c.prio || 3);
}

function createBlackCard(c) {
  const card = document.createElement('div');
  card.className = 'device-card black-card';
  card.dataset.mac = c.mac;
  card.innerHTML = `
    <div class="device-top" style="flex:1">
      <div class="avatar js-avatar">·</div>
      <div class="device-id">
        <div class="device-name-row">
          <span class="js-name">—</span>
          <span class="pill off">已封禁</span>
        </div>
        <div class="device-sub mono-text">
          <span class="js-ip"></span>
          <span class="js-mac"></span>
          <span class="js-seen"></span>
        </div>
      </div>
    </div>
    <div class="device-actions">
      <button class="ghost-btn small" data-act="unblock" type="button">解封</button>
    </div>`;

  const unblockBtn = card.querySelector('[data-act="unblock"]');
  unblockBtn.addEventListener('click', async () => {
    if (unblockBtn.disabled) return;
    unblockBtn.disabled = true;
    try {
      const r = await api('/api/device', {
        method: 'POST',
        body: JSON.stringify({ mac: card.dataset.mac, blocked: false }),
      });
      if (!r.ok) {
        toast(r.error || '解封失败', true);
      } else {
        const cur = (status?.clients || []).find((x) => x.mac === card.dataset.mac);
        if (cur) {
          cur.blocked = false;
          cur.drops = 0;
          render(status);
        }
        toast('已解封');
        if (r.warning) toast(r.warning, true);
        pollNow();
      }
    } catch (e) {
      toast(e.message, true);
    } finally {
      unblockBtn.disabled = false;
    }
  });

  el.blacklist.appendChild(card);
  return card;
}

function updateBlackCard(card, c) {
  const avatar = card.querySelector('.js-avatar');
  if (c.icon && c.icon !== 'device') {
    avatar.innerHTML = deviceAvatarHtml(c.icon, c.name);
  } else {
    avatar.textContent = (c.name || '?').slice(0, 1).toUpperCase();
  }
  card.querySelector('.js-name').textContent = c.name || '未知设备';
  card.querySelector('.js-ip').textContent = c.ip || '无 IP';
  card.querySelector('.js-mac').textContent = c.mac.toUpperCase();
  const seen = card.querySelector('.js-seen');
  let text = c.online === false
    ? (c.lastSeen ? `最后在线 ${timeAgo(c.lastSeen)}` : '离线')
    : '在线';
  if (c.online !== false) {
    const drops = Number(c.drops || 0);
    text += drops > 0 ? ` · 已拦截 ${drops.toLocaleString()} 包` : ' · 尚未拦截到流量';
  }
  seen.textContent = text;
}

function renderBlacklist(list) {
  el.blackCount.textContent = String(list.length);
  el.blacklistEmpty.hidden = list.length > 0;

  const seen = new Set();
  for (const c of list) {
    seen.add(c.mac);
    let card = el.blacklist.querySelector(`[data-mac="${c.mac}"]`);
    if (!card) card = createBlackCard(c);
    updateBlackCard(card, c);
  }
  for (const card of [...el.blacklist.children]) {
    if (!seen.has(card.dataset.mac)) card.remove();
  }
}

function findSibling(c) {
  const all = status?.clients || [];
  if (!c.randomMac || !c.hostname) return null;
  const h = c.hostname.toLowerCase();
  return all.find((x) =>
    x.mac !== c.mac && !x.aliasTo && !x.randomMac &&
    x.hostname && x.hostname.toLowerCase() === h
  ) || null;
}

function renderDevices(all) {
  const mergedBy = {};
  for (const c of all) if (c.aliasTo) mergedBy[c.aliasTo] = (mergedBy[c.aliasTo] || 0) + 1;
  const list = all.filter((c) => !c.aliasTo).map((c) => ({ ...c, mergedCount: mergedBy[c.mac] || 0 }));
  const blocked = list.filter((c) => c.blocked);

  const onlineCount = list.filter((c) => c.online !== false).length;
  el.deviceCount.textContent = onlineCount === list.length ? `${list.length}` : `${onlineCount}/${list.length}`;
  el.devicesEmpty.hidden = list.length > 0;

  const seen = new Set();
  for (const c of list) {
    seen.add(c.mac);
    let card = el.devices.querySelector(`[data-mac="${c.mac}"]`);
    if (!card) card = createDeviceCard(c);
    updateDeviceCard(card, c);
  }
  for (const card of [...el.devices.children]) {
    if (!seen.has(card.dataset.mac)) card.remove();
  }

  renderBlacklist(blocked);
}

function openDeviceDialog(mac) {
  const c = (status?.clients || []).find((x) => x.mac === mac);
  if (!c) return;
  editingMac = mac;
  el.dAlias.value = c.alias || '';
  el.dNote.value = c.note || '';
  el.dHint.textContent = `${c.kind || '未知设备'} · ${c.ip || '—'} · ${c.mac.toUpperCase()}`;
  el.deviceDialog.showModal();
}

$('#deviceForm').addEventListener('submit', async (e) => {
  if (e.submitter?.value !== 'save') return;
  e.preventDefault();
  const r = await api('/api/device', {
    method: 'POST',
    body: JSON.stringify({ mac: editingMac, alias: el.dAlias.value, note: el.dNote.value }),
  });
  el.deviceDialog.close();
  if (!r.ok) toast(r.error || '保存失败', true);
  else toast('已保存');
});

// ---------------- chart / logs ----------------

function renderChart(history) {
  const canvas = el.chart;
  if (!canvas) return;
  const dpr = window.devicePixelRatio || 1;
  const w = canvas.clientWidth || 300;
  const h = 84;
  if (canvas.width !== Math.round(w * dpr) || canvas.height !== Math.round(h * dpr)) {
    canvas.width = Math.round(w * dpr);
    canvas.height = Math.round(h * dpr);
  }
  const ctx = canvas.getContext('2d');
  ctx.setTransform(dpr, 0, 0, dpr, 0, 0);
  ctx.clearRect(0, 0, w, h);

  const dark = document.documentElement.dataset.theme === 'dark';
  const gridColor = dark ? 'rgba(255,255,255,0.06)' : 'rgba(16,24,40,0.06)';
  const downStroke = dark ? '#3B82F6' : '#2563EB';
  const downFill = dark ? 'rgba(59,130,246,0.14)' : 'rgba(37,99,235,0.10)';
  const upStroke = dark ? '#14B8A6' : '#0D9488';
  const upFill = dark ? 'rgba(20,184,166,0.12)' : 'rgba(13,148,136,0.08)';

  // subtle horizontal grid lines
  ctx.strokeStyle = gridColor;
  ctx.lineWidth = 1;
  for (const frac of [0.33, 0.66]) {
    const gy = Math.round(h * frac) + 0.5;
    ctx.beginPath();
    ctx.moveTo(0, gy);
    ctx.lineTo(w, gy);
    ctx.stroke();
  }

  const data = history || [];
  if (data.length < 2) return;
  const max = Math.max(1024, ...data.map((d) => Math.max(d.inBps, d.outBps)));

  const drawSeries = (key, stroke, fill) => {
    ctx.beginPath();
    data.forEach((d, i) => {
      const x = (i / (data.length - 1)) * w;
      const y = h - (d[key] / max) * (h - 10) - 4;
      i ? ctx.lineTo(x, y) : ctx.moveTo(x, y);
    });
    ctx.strokeStyle = stroke;
    ctx.lineWidth = 2;
    ctx.lineJoin = 'round';
    ctx.stroke();

    ctx.lineTo(w, h);
    ctx.lineTo(0, h);
    ctx.closePath();
    ctx.fillStyle = fill;
    ctx.fill();
  };

  drawSeries('inBps', downStroke, downFill);
  drawSeries('outBps', upStroke, upFill);
}

function renderLogs(logs) {
  const items = (logs || []).slice(-50);
  if (el.logCount) el.logCount.textContent = String(items.length);
  el.log.textContent = items
    .map((l) => `[${new Date(l.t).toLocaleTimeString('zh-CN', { hour12: false })}] ${l.message}`)
    .join('\n');
  if (!el.logPanel.hidden) el.log.scrollTop = el.log.scrollHeight;
}

// ---------------- render ----------------

function render(s) {
  if (!s) return;
  status = s;
  const on = Boolean(s.active);

  el.statusDot.className = 'dot' + (busy ? ' pending' : on ? ' on' : '');
  el.statusText.textContent = busy ? '处理中…' : on ? '热点运行中' : '热点已关闭';
  el.ssidTitle.textContent = s.ssid || s.config?.ssid || '未设置';
  el.methodText.textContent = on
    ? (s.method === 'offline_ap'
        ? '离线热点 · Wi-Fi Direct 本地共享（未联网）'
        : `通过 ${s.method === 'winrt' ? '系统热点' : '承载网络'} 共享 · 上行 ${s.uplinkNic?.name || '—'}`)
    : '开启后，设备连接即可上网';

  el.powerBtn.setAttribute('aria-pressed', String(on));
  el.powerLabel.textContent = on ? '关闭热点' : '开启热点';
  el.adminBadge.hidden = Boolean(s.admin);
  document.body.classList.toggle('hotspot-on', on);

  el.kvSsid.textContent = s.config?.ssid || '—';
  renderPassword();
  el.kvBand.textContent = BAND_LABEL[s.config?.band] || '自动';
  el.kvUplink.textContent = s.uplinkNic?.name
    ? `${s.uplinkNic.name}${s.uplinkNic.ipv4?.[0] ? ' · ' + s.uplinkNic.ipv4[0] : ''}`
    : '—';

  el.rateDown.textContent = fmtRate(s.traffic?.inBps);
  el.rateUp.textContent = fmtRate(s.traffic?.outBps);

  renderDevices(s.clients || []);
  renderChart(s.traffic?.history);
  renderLogs(s.logs);

  const net = s.network || {};
  if (document.activeElement !== el.totalMbps) el.totalMbps.value = net.totalMbps || '';
  if (document.activeElement !== el.hostPrio) el.hostPrio.value = String(net.hostPrio || 3);
  const autoEst = net.autoMbps || Math.round((s.uplinkNic?.speedMbps || 0) * 0.9);
  el.policyHint.textContent = net.auto
    ? (autoEst > 0 ? `自动：按上行链路速率的 90%（当前约 ${autoEst} Mbps），填 0 保持自动` : '自动：按上行链路速率的 90%，填 0 保持自动')
    : `手动上限 ${net.totalMbps} Mbps`;

  el.tIpv6.checked = s.config?.stealth?.ipv6 ?? false;
  el.tMcast.checked = s.config?.stealth?.multicast ?? false;
  el.tTtl.checked = Boolean(s.config?.stealth?.ttl);
  if (el.tOfflineHotspot && !el.tOfflineHotspot.disabled) {
    el.tOfflineHotspot.checked = s.config?.offlineHotspot !== false;
  }

  const ttlState = s.stealth?.ttl || 'missing';
  paintDataPlane(Boolean(s.dataplane));
  const av = $('#appVer');
  if (av && s.appVersion) av.textContent = s.appVersion;
  if (el.topVer && s.appVersion) el.topVer.textContent = s.appVersion;
  if (el.permState) el.permState.textContent = s.admin ? '管理员' : '普通用户';
  if (el.ttlTag) {
    el.ttlTag.textContent = ttlState === 'active' ? '运行中' : ttlState === 'ready' ? '已就绪' : '未安装';
    el.ttlTag.className = 'badge ' + (ttlState === 'active' ? 'badge-ok' : ttlState === 'ready' ? 'badge-soft' : 'badge-warn');
  }

  if (el.dpBadge) {
    el.dpBadge.hidden = !on;
    if (ttlState === 'active') {
      el.dpBadge.textContent = '数据面 运行中';
      el.dpBadge.className = 'badge badge-ok';
    } else if (ttlState === 'ready') {
      el.dpBadge.textContent = '数据面 未运行';
      el.dpBadge.className = 'badge badge-warn';
    } else {
      el.dpBadge.textContent = '数据面 缺失';
      el.dpBadge.className = 'badge badge-warn';
    }
  }
}

// ---------------- events ----------------

async function toggleHotspot() {
  if (busy) return;
  const on = Boolean(status?.active);
  if (!status?.admin) {
    toast('需要管理员权限：请点击上方「授予管理员权限」按钮', true);
    return;
  }

  busy = true;
  el.powerBtn.disabled = true;
  el.statusText.textContent = on ? '正在关闭…' : '正在启动…';
  el.statusDot.className = 'dot pending';

  try {
    const body = on
      ? { action: 'stop' }
      : { action: 'start', ssid: status.config?.ssid, password: status.config?.password, band: status.config?.band };
    const r = await api('/api/hotspot', { method: 'POST', body: JSON.stringify(body) });
    if (!r.ok) toast(r.error || '操作失败', true);
    else toast(on ? '热点已关闭' : '热点已开启');
    for (const w of r.warnings || []) toast(w, true);
  } catch (e) {
    toast(e.message, true);
  } finally {
    busy = false;
    el.powerBtn.disabled = false;
  }
}

el.powerBtn.addEventListener('click', toggleHotspot);

el.themeBtn.addEventListener('click', () => {
  const next = document.documentElement.dataset.theme === 'light' ? 'dark' : 'light';
  document.documentElement.dataset.theme = next;
  try { localStorage.setItem('rw-theme', next); } catch {}
  if (status) renderChart(status.traffic?.history);
});

el.restartBtn.addEventListener('click', async () => {
  if (busy) return;
  if (!status?.admin) {
    toast('需要管理员权限：请点击上方「授予管理员权限」按钮', true);
    return;
  }
  busy = true;
  el.restartBtn.disabled = true;
  el.powerBtn.disabled = true;
  el.statusText.textContent = '正在重启…';
  el.statusDot.className = 'dot pending';
  try {
    const r = await api('/api/hotspot/restart', { method: 'POST', body: '{}' });
    if (!r.ok) toast(r.error || '重启失败', true);
    else toast('热点已重启');
    for (const w of r.warnings || []) toast(w, true);
  } catch (e) {
    toast(e.message, true);
  } finally {
    busy = false;
    el.restartBtn.disabled = false;
    el.powerBtn.disabled = false;
  }
});

async function saveStealth() {
  const r = await api('/api/stealth', {
    method: 'POST',
    body: JSON.stringify({ ipv6: el.tIpv6.checked, multicast: el.tMcast.checked, ttl: el.tTtl.checked }),
  });
  if (!r.ok) toast(r.error || '设置失败', true);
  else if (r.ttl && !r.ttl.ok) toast(`数据面启动失败：${r.ttl.error || '需要管理员权限'}`, true);
}

el.tIpv6.addEventListener('change', saveStealth);
el.tMcast.addEventListener('change', saveStealth);
el.tTtl.addEventListener('change', saveStealth);

// ---------------- autostart (Task Scheduler \KwifiAutoStart) ----------------

let lastAutostart = null;

function updateBehaviorText() {
  if (!el.asBehavior) return;
  const asOn = Boolean(el.tAutostart?.checked);
  const hsOn = Boolean(el.tAutoHotspot?.checked);
  if (!asOn) {
    el.asBehavior.textContent = '仅手动';
  } else if (hsOn) {
    el.asBehavior.textContent = '托盘 + 开热点';
  } else {
    el.asBehavior.textContent = '托盘常驻';
  }
}

function renderAutostart(data) {
  lastAutostart = data || {};
  const enabled = Boolean(data?.enabled);
  const method = data?.method || 'none';
  const pathMatch = Boolean(data?.pathMatch);
  const legacyFound = Boolean(data?.legacyFound);
  const accessDenied = Boolean(data?.accessDenied);

  if (el.tAutostart) el.tAutostart.checked = enabled;

  if (el.autostartBadge) {
    if (method === 'task' && pathMatch) {
      el.autostartBadge.textContent = '计划任务 · 免 UAC';
      el.autostartBadge.className = 'badge badge-ok';
    } else if (method === 'task') {
      el.autostartBadge.textContent = '路径已变更';
      el.autostartBadge.className = 'badge badge-warn';
    } else if (method === 'legacy_run' || method === 'legacy_startup') {
      el.autostartBadge.textContent = '旧版自启 · 需升级';
      el.autostartBadge.className = 'badge badge-warn';
    } else if (accessDenied) {
      el.autostartBadge.textContent = '需要提权查看';
      el.autostartBadge.className = 'badge badge-warn';
    } else {
      el.autostartBadge.textContent = '未启用';
      el.autostartBadge.className = 'badge badge-soft';
    }
  }

  if (el.asMethod) {
    if (method === 'task') el.asMethod.textContent = '计划任务';
    else if (method === 'legacy_run') el.asMethod.textContent = '旧注册表 Run';
    else if (method === 'legacy_startup') el.asMethod.textContent = '旧启动文件夹';
    else el.asMethod.textContent = '未启用';
  }

  if (el.asPrompts) {
    if (method === 'task' && pathMatch) el.asPrompts.textContent = '0 次';
    else if (method === 'legacy_run' || method === 'legacy_startup') el.asPrompts.textContent = '每次弹窗';
    else if (method === 'task') el.asPrompts.textContent = '待更新路径';
    else el.asPrompts.textContent = '—';
  }

  if (el.autostartActionBox) {
    if (method === 'legacy_run' || method === 'legacy_startup') {
      el.autostartActionBox.hidden = false;
      el.autostartActionMsg.textContent = '检测到旧版自启项，开机仍会弹窗确认，建议一键升级为免确认计划任务。';
      el.autostartActionBtn.textContent = '升级为免确认自启';
    } else if (method === 'task' && !pathMatch) {
      el.autostartActionBox.hidden = false;
      el.autostartActionMsg.textContent = '当前程序位置与计划任务记录不一致，点击更新可避免启动旧文件。';
      el.autostartActionBtn.textContent = '更新自启程序路径';
    } else if (method === 'task' && legacyFound) {
      el.autostartActionBox.hidden = false;
      el.autostartActionMsg.textContent = '检测到残留的旧版自启/服务项，点击清理避免重复启动。';
      el.autostartActionBtn.textContent = '清理残留项';
    } else {
      el.autostartActionBox.hidden = true;
    }
  }

  if (el.autostartHint) {
    el.autostartHint.title = data?.command || '';
    if (method === 'task' && pathMatch) {
      el.autostartHint.textContent = '已启用计划任务 \\KwifiAutoStart，开机静默以管理员驻留托盘（0 次确认）。';
    } else if (method === 'legacy_run' || method === 'legacy_startup') {
      el.autostartHint.textContent = '当前仍使用旧版自启，点击上方「升级为免确认自启」即可消除开机弹窗。';
    } else if (accessDenied) {
      el.autostartHint.textContent = '当前为普通用户权限，无法读取系统计划任务详情；开启或点击上方「授予管理员权限」后可查看和修改。';
    } else {
      el.autostartHint.textContent = '开启自启只需授权一次；此后每次开机均直接静默启动，不再弹出任何确认框。';
    }
  }

  updateBehaviorText();
}

async function loadAutostart() {
  try {
    const r = await api('/api/autostart');
    if (!r.ok) return;
    renderAutostart(r.data);
  } catch {}
}

async function applyAutostart(want, btn) {
  if (el.tAutostart) el.tAutostart.disabled = true;
  if (btn) btn.disabled = true;
  try {
    const r = await api('/api/autostart', {
      method: 'POST',
      body: JSON.stringify({ enabled: want }),
    });
    if (!r.ok) {
      if (el.tAutostart && lastAutostart) el.tAutostart.checked = Boolean(lastAutostart.enabled);
      toast(r.error || '设置失败', true);
    } else {
      renderAutostart(r.data);
      toast(want ? '已开启免确认开机自启（开机直接静默运行）' : '已关闭开机自启并清理残留项');
    }
  } catch (e) {
    if (el.tAutostart && lastAutostart) el.tAutostart.checked = Boolean(lastAutostart.enabled);
    toast(e.message, true);
  } finally {
    if (el.tAutostart) el.tAutostart.disabled = false;
    if (btn) btn.disabled = false;
  }
}

el.tAutostart?.addEventListener('change', () => applyAutostart(el.tAutostart.checked, null));
el.autostartActionBtn?.addEventListener('click', () => applyAutostart(true, el.autostartActionBtn));

loadAutostart();

// ---------------- auto hotspot at boot ----------------

async function loadAutoHotspot() {
  try {
    const r = await api('/api/config');
    if (r.ok && r.data) {
      el.tAutoHotspot.checked = Boolean(r.data.autoHotspot);
      if (el.tOfflineHotspot) el.tOfflineHotspot.checked = r.data.offlineHotspot !== false;
      updateBehaviorText();
    }
  } catch {}
}

el.tOfflineHotspot?.addEventListener('change', async () => {
  const want = el.tOfflineHotspot.checked;
  el.tOfflineHotspot.disabled = true;
  try {
    const r = await api('/api/config', {
      method: 'POST',
      body: JSON.stringify({ offlineHotspot: want }),
    });
    if (!r.ok) {
      el.tOfflineHotspot.checked = !want;
      toast(r.error || '设置失败', true);
    } else {
      toast(want ? '已开启：未联网也能开启热点' : '已关闭：仅在联网时允许开启热点');
    }
  } catch (e) {
    el.tOfflineHotspot.checked = !want;
    toast(e.message, true);
  } finally {
    el.tOfflineHotspot.disabled = false;
  }
});

el.tAutoHotspot.addEventListener('change', async () => {
  const want = el.tAutoHotspot.checked;
  el.tAutoHotspot.disabled = true;
  try {
    const r = await api('/api/config', {
      method: 'POST',
      body: JSON.stringify({ autoHotspot: want }),
    });
    if (!r.ok) {
      el.tAutoHotspot.checked = !want;
      toast(r.error || '设置失败', true);
    } else {
      updateBehaviorText();
      if (want && !el.tAutostart?.checked) {
        toast('已开启自动开热点；请同时开启上方「开机自启（免确认）」以便开机生效');
      } else {
        toast(want ? '已开启：开机启动后自动开热点' : '已关闭自动开热点');
      }
    }
  } catch (e) {
    el.tAutoHotspot.checked = !want;
    toast(e.message, true);
  } finally {
    el.tAutoHotspot.disabled = false;
  }
});

loadAutoHotspot();

// ---------------- administrator rights on demand ----------------

async function refreshAdmin() {
  try {
    const r = await api('/api/elevate');
    if (!r.ok) return;
    const admin = Boolean(r.data?.admin);
    if (el.adminBanner) el.adminBanner.hidden = admin;
    if (el.permState) el.permState.textContent = admin ? '管理员' : '普通用户';
    document.body.classList.toggle('is-admin', admin);
  } catch {}
}

el.elevateBtn?.addEventListener('click', async () => {
  el.elevateBtn.disabled = true;
  el.elevateBtn.textContent = '正在请求…';
  try {
    const r = await api('/api/elevate', { method: 'POST' });
    if (r.data?.handover) {
      toast('已请求管理员权限，程序会重新启动');
      el.adminBanner.hidden = true;
    } else if (r.data?.admin) {
      el.adminBanner.hidden = true;
    }
  } catch {
    el.elevateBtn.disabled = false;
    el.elevateBtn.textContent = '授予管理员权限';
  }
});

refreshAdmin();

el.doctorCopy?.addEventListener('click', async () => {
  try {
    await navigator.clipboard.writeText($('#doctorOut').textContent || '');
    toast('诊断内容已复制');
  } catch {
    toast('复制失败，请手动选中', true);
  }
});

function paintDataPlane(up) {
  const dp = $('#dpState');
  if (!dp) return;
  dp.textContent = up ? '运行中' : '未运行';
  dp.classList.toggle('warn-text', !up);
}

const listenAddr = $('#listenAddr');
if (listenAddr) listenAddr.textContent = `127.0.0.1:${location.port || 17899}`;

async function saveNetwork() {
  const r = await api('/api/network', {
    method: 'POST',
    body: JSON.stringify({
      totalMbps: Math.max(0, Number(el.totalMbps.value) || 0),
      hostPrio: Number(el.hostPrio.value),
    }),
  });
  if (!r.ok) toast(r.error || '保存失败', true);
  else toast('带宽策略已更新');
}

el.totalMbps.addEventListener('change', saveNetwork);
el.hostPrio.addEventListener('change', saveNetwork);

$('#editNetBtn').addEventListener('click', () => {
  $('#fSsid').value = status?.config?.ssid || '';
  $('#fPass').value = status?.config?.password || '';
  $('#fBand').value = status?.config?.band || 'auto';
  el.netDialog.showModal();
});

$('#netForm').addEventListener('submit', async (e) => {
  if (e.submitter?.value !== 'save') return;
  e.preventDefault();
  const ssid = $('#fSsid').value.trim();
  const password = $('#fPass').value;
  const band = $('#fBand').value;
  await api('/api/config', { method: 'POST', body: JSON.stringify({ ssid, password, band }) });
  el.netDialog.close();
  if (status?.active) {
    await api('/api/hotspot', { method: 'POST', body: JSON.stringify({ action: 'stop' }) });
    const r = await api('/api/hotspot', { method: 'POST', body: JSON.stringify({ action: 'start', ssid, password, band }) });
    if (!r.ok) toast(r.error, true);
    else toast('已按新配置重启热点');
  } else {
    toast('已保存');
  }
});

$('#doctorBtn').addEventListener('click', async () => {
  el.doctorOut.textContent = '正在诊断…';
  el.doctorDialog.showModal();
  const r = await api('/api/doctor');
  el.doctorOut.textContent = JSON.stringify(r.data || r, null, 2);
});

$('#quitBtn').addEventListener('click', async () => {
  await api('/api/quit', { method: 'POST', body: JSON.stringify({ stopHotspot: status?.active }) });
  toast('已退出，可关闭此窗口');
  setTimeout(() => window.close(), 600);
});

const es = new EventSource('/api/events');
es.onmessage = (ev) => {
  try {
    const m = JSON.parse(ev.data);
    const s = m && m.data ? m.data : m;
    if (s && s.ts) render(s);
  } catch {}
};

function pollNow() {
  fetch('/api/status')
    .then((r) => r.json())
    .then((r) => r.data && render(r.data))
    .catch(() => {});
}

pollNow();
checkBackend();
setInterval(checkBackend, 10000);
window.addEventListener('resize', () => status && renderChart(status.traffic?.history));
