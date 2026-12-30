/*
  Hoshino Harness · 移动端 UI 原型（纯前端，不含任何模型逻辑）
  设计令牌、组件尺寸、文案、图标与鱼形标志均取自 DeepSeek Harness 官方 Web UI 源码
  https://github.com/deepseek-ai/deepseek-harness  (MIT License, Copyright (c) 2026 DeepSeek)
  packages/client/ui-theme · ui-primitives · ui-chat · ui-tool · ui-conversation · ui-sidebar · ui-settings-* · ui-plugin-manager
*/
(() => {
'use strict';
const $ = (s, r = document) => r.querySelector(s);
const $$ = (s, r = document) => [...r.querySelectorAll(s)];
const store = {
  get: (k, d) => { try { const v = localStorage.getItem('hh0.' + k); return v === null ? d : JSON.parse(v); } catch { return d; } },
  set: (k, v) => { try { localStorage.setItem('hh0.' + k, JSON.stringify(v)); } catch {} },
};
const ICON = {
  check: `<svg viewBox="0 0 16 16" fill="none" stroke-width="1"> <path d="M2.25 8.5L5.49732 11.7473C5.90519 12.1552 6.57263 12.1344 6.95426 11.7018L13.75 4" stroke="currentColor" /> </svg>`,
  chev: `<svg viewBox="0 0 16 16" fill="none" stroke-width="1"> <path d="M4 6L7.29289 9.29289C7.68342 9.68342 8.31658 9.68342 8.70711 9.29289L12 6" stroke="currentColor" /> </svg>`,
  api: `<svg viewBox="0 0 16 16" fill="none" stroke-width="1"> <path d="M3 4L7 8L3 12" stroke="currentColor" /> <path d="M9 12H13" stroke="currentColor" /> </svg>`,
  edit: `<svg viewBox="0 0 16 16" fill="none" stroke-width="1"> <path d="M8.85596 2.69971H4.19971C3.37141 2.69971 2.69992 3.37146 2.69971 4.19971V11.8003C2.69992 12.6285 3.37141 13.3003 4.19971 13.3003H11.8003C12.6283 13.2999 13.3001 12.6283 13.3003 11.8003V7.89893H14.3003V11.8003C14.3001 13.1806 13.1806 14.2999 11.8003 14.3003H4.19971C2.81913 14.3003 1.69992 13.1808 1.69971 11.8003V4.19971C1.69992 2.81918 2.81913 1.69971 4.19971 1.69971H8.85596V2.69971Z" fill="currentColor" /> <path d="M7.7849 8.23878L13.888 2.13574" stroke="currentColor" /> </svg>`,
  trash: `<svg viewBox="0 0 16 16" fill="none" stroke-width="1"> <path d="M1.28149 3.88831H14.7187" stroke="currentColor" /> <path d="M5.41602 3.88833V2.47962C5.41602 2.29282 5.52492 2.11366 5.71876 1.98157C5.9126 1.84948 6.17551 1.77527 6.44964 1.77527H9.55053C9.82466 1.77527 10.0876 1.84948 10.2814 1.98157C10.4753 2.11366 10.5842 2.29282 10.5842 2.47962V3.88833" stroke="currentColor" /> <path d="M2.57349 3.88831L3.19366 13.2943C3.21937 13.5502 3.33952 13.7872 3.53065 13.9593C3.72178 14.1313 3.97016 14.2259 4.22729 14.2246H11.7728C12.0299 14.2259 12.2783 14.1313 12.4694 13.9593C12.6605 13.7872 12.7807 13.5502 12.8064 13.2943L13.4266 3.88831" stroke="currentColor" /> <path d="M6.44946 6.98926V11.1238" stroke="currentColor" /> <path d="M9.55054 6.98926V11.1238" stroke="currentColor" /> </svg>`,
  plug: `<svg viewBox="0 0 16 16" fill="none" stroke-width="1"> <path d="M3.16143 6.59068L1.75205 8.00006L3.10619 9.35419L2.39908 10.0613L0.832948 8.49517C0.559581 8.2218 0.559582 7.77831 0.832948 7.50494L2.45432 5.88357L3.16143 6.59068ZM8.49511 15.1671C8.22176 15.4405 7.77826 15.4404 7.50489 15.1671L5.93461 13.5968L6.64172 12.8897L8 14.248L9.40938 12.8386L10.1165 13.5457L8.49511 15.1671ZM15.1671 7.50494C15.4403 7.7782 15.4401 8.22179 15.1671 8.49517L13.652 10.0102L12.9449 9.30309L14.248 8.00006L12.8897 6.64178L13.5968 5.93467L15.1671 7.50494ZM9.35414 3.10624L8 1.7521L6.69696 3.05514L5.98986 2.34803L7.50489 0.833003C7.77828 0.559981 8.22186 0.559752 8.49511 0.833003L10.0612 2.39913L9.35414 3.10624Z" fill="currentColor" /> <circle cx="8" cy="8" r="1.76221" stroke="currentColor" /> </svg>`,
  stop: '<svg width="16" height="16" viewBox="0 0 16 16"><rect x="3" y="3" width="10" height="10" rx="3" fill="currentColor"/></svg>',
  send: '<svg width="16" height="16" viewBox="0 0 16 16"><path d="M8.3125 0.980183C8.66767 1.0531 8.97902 1.20418 9.2627 1.43233C9.48724 1.61297 9.73029 1.85793 9.97949 2.10714L14.707 6.83468L13.293 8.24874L9 3.95577V15.0417H7V3.95577L2.70703 8.24874L1.29297 6.83468L6.02051 2.10714C6.26971 1.85793 6.51277 1.61297 6.7373 1.43233C6.97662 1.23986 7.28445 1.04402 7.6875 0.980183C7.8973 0.947006 8.1031 0.95516 8.3125 0.980183Z" fill="currentColor"/></svg>',
};

/* ---------- Theme（浅色 / 深色 / 跟随系统） ---------- */
const mq = matchMedia('(prefers-color-scheme: dark)');
let themeMode = store.get('theme', 'system');
function applyTheme() {
  const dark = themeMode === 'dark' || (themeMode === 'system' && mq.matches);
  document.body.toggleAttribute('data-ds-dark-theme', dark);
  $$('meta[name=theme-color]').forEach(m => m.setAttribute('content', dark ? '#151517' : '#ffffff'));
  $$('#themeSeg button').forEach(b => b.setAttribute('aria-pressed', String(b.dataset.theme === themeMode)));
}
mq.addEventListener('change', applyTheme);
$('#themeSeg').addEventListener('click', e => { const b = e.target.closest('button'); if (!b) return; themeMode = b.dataset.theme; store.set('theme', themeMode); applyTheme(); });
$('#themeQuick').addEventListener('click', () => { themeMode = { system: 'light', light: 'dark', dark: 'system' }[themeMode]; store.set('theme', themeMode); applyTheme(); toast({ system: '跟随系统', light: '浅色', dark: '深色' }[themeMode]); });
applyTheme();

/* ---------- Font size ---------- */
let fs = store.get('fs', 14), cfs = store.get('cfs', 13);
function applyFs() {
  const r = document.documentElement.style;
  r.setProperty('--dsh-content-font-size', fs + 'px');
  r.setProperty('--dsh-content-font-size-secondary', (fs <= 14 ? fs - 1 : fs - 2) + 'px');
  r.setProperty('--dsw-font-markdown-code-block', `${cfs}px/${cfs + 9}px var(--ds-font-family-code)`);
  r.setProperty('--dsw-font-markdown-code-block-small', `${cfs - 1}px/${cfs + 5}px var(--ds-font-family-code)`);
  $('#fsVal').textContent = fs + 'px'; $('#cfsVal').textContent = cfs + 'px';
}
$('#fsDec').onclick = () => { fs = Math.max(12, fs - 1); store.set('fs', fs); applyFs(); };
$('#fsInc').onclick = () => { fs = Math.min(20, fs + 1); store.set('fs', fs); applyFs(); };
$('#cfsDec').onclick = () => { cfs = Math.max(11, cfs - 1); store.set('cfs', cfs); applyFs(); };
$('#cfsInc').onclick = () => { cfs = Math.min(18, cfs + 1); store.set('cfs', cfs); applyFs(); };
applyFs();

/* ---------- Toast ---------- */
let toastTimer;
function toast(msg) { const t = $('#toast'); t.textContent = msg; t.classList.add('on'); clearTimeout(toastTimer); toastTimer = setTimeout(() => t.classList.remove('on'), 1800); }
document.addEventListener('click', e => { const t = e.target.closest('[data-toast]'); if (t) { toast(t.dataset.toast); if (t.hasAttribute('data-close')) closeSheet(); } });

/* ---------- Sidebar ---------- */
const sidebar = $('#sidebar'), scrim = $('#scrim');
const openSidebar = () => { sidebar.classList.add('on'); scrim.classList.add('on'); };
const closeSidebar = () => { sidebar.classList.remove('on'); scrim.classList.remove('on'); };
$('#openSidebar').onclick = openSidebar; $('#closeSidebar').onclick = closeSidebar; scrim.onclick = closeSidebar;
let sx = null;
document.addEventListener('touchstart', e => { const x = e.touches[0].clientX; sx = (x < 24 || sidebar.classList.contains('on')) ? x : null; }, { passive: true });
document.addEventListener('touchend', e => { if (sx === null) return; const dx = e.changedTouches[0].clientX - sx; if (dx > 60) openSidebar(); if (dx < -60) closeSidebar(); sx = null; }, { passive: true });
$$('.wsRow').forEach(r => r.onclick = () => r.parentElement.classList.toggle('closed'));
$$('.sessRow').forEach(r => r.onclick = () => {
  $$('.sessRow').forEach(x => x.classList.remove('active')); r.classList.add('active');
  $('#sessTitle').textContent = $('.t', r).textContent; closeSidebar(); showChat();
});
$('#sessSearch').addEventListener('input', e => {
  const q = e.target.value.trim().toLowerCase();
  $$('.sessRow').forEach(r => r.hidden = q && !$('.t', r).textContent.toLowerCase().includes(q));
  $$('.wsGroup').forEach(g => { if (q) g.classList.remove('closed'); });
});
$$('.expandMore').forEach(b => b.onclick = () => { b.textContent = b.textContent === '收起' ? '展开其余 4 个会话' : '收起'; });

/* ---------- Hero / new session ---------- */
const hero = $('#hero'), scroll = $('#scroll'), wrap = $('#composerWrap'), card = $('#card');
function showHero() {
  hero.hidden = false; scroll.hidden = true; $('#toBottom').classList.remove('on');
  $('#heroComposerSlot').appendChild(card); $('#todo').hidden = true; $('#queueDock').hidden = true; wrap.hidden = true;
  $('#input').placeholder = '描述你想要构建的内容, / 调用指令, @ 文件或对话';
  $('#sessTitle').textContent = '新会话'; setRunning(false); $('#column').innerHTML = ''; $$('.sessRow').forEach(x => x.classList.remove('active')); $('#input').focus();
}
function showChat() {
  if (!hero.hidden) { hero.hidden = true; scroll.hidden = false; wrap.hidden = false; wrap.appendChild(card); $('#input').placeholder = '发消息或创建任务, / 调用指令, @ 文件或对话'; }
}
$('#newSession').onclick = () => { closeSidebar(); showHero(); };
$('#newChatTop').onclick = showHero;

/* ---------- Disclosures ---------- */
document.addEventListener('click', e => {
  const h = e.target.closest('.discHead'); if (h) { h.parentElement.toggleAttribute('data-open'); return; }
  const tp = e.target.closest('.turnProcess');
  if (tp) { const open = tp.toggleAttribute('data-open'); tp.setAttribute('aria-expanded', open); $('#' + tp.id + 'Body').hidden = !open; }
});
if ($('#todoHead')) $('#todoHead').onclick = () => $('#todo').classList.toggle('closed');
$$('.wrapToggle').forEach(b => b.onclick = () => b.closest('.codeBlock').querySelector('pre').classList.toggle('wrap'));
$$('.expandRest').forEach(b => b.onclick = () => { b.textContent = '已显示全部输出'; b.disabled = true; });
$$('.fb').forEach(b => b.onclick = () => { $$('.fb').forEach(x => x.style.color = ''); b.style.color = 'var(--dsw-alias-label-primary)'; toast('感谢反馈'); });

/* ---------- Sheets ---------- */
const sheetScrim = $('#sheetScrim'); let openSheetEl = null;
function openSheet(id) { closeSheet(); openSheetEl = $('#' + id); if (!openSheetEl) return; if (id === 'modelMenu') renderModelMenu(); openSheetEl.classList.add('on'); sheetScrim.classList.add('on'); }
function closeSheet() { if (openSheetEl) openSheetEl.classList.remove('on'); sheetScrim.classList.remove('on'); openSheetEl = null; }
sheetScrim.onclick = closeSheet;
document.addEventListener('click', e => { const t = e.target.closest('[data-sheet]'); if (t) { e.stopPropagation(); openSheet(t.dataset.sheet); } }, true);
$$('[data-radio]').forEach(b => b.onclick = () => { $$(`[data-radio="${b.dataset.radio}"]`).forEach(x => x.setAttribute('aria-checked', 'false')); b.setAttribute('aria-checked', 'true'); });

/* preset */
let preset = store.get('preset', '标准模式');
function applyPreset() {
  $$('.presetLabel').forEach(l => l.textContent = preset); $('#headerPreset').textContent = preset;
  $$('[data-preset]').forEach(b => b.setAttribute('aria-checked', String(b.dataset.preset === preset)));
}
$$('[data-preset]').forEach(b => b.onclick = () => { preset = b.dataset.preset; store.set('preset', preset); applyPreset(); closeSheet(); });
$$('.presetCard').forEach(c => c.onclick = () => {
  preset = c.dataset.p; store.set('preset', preset); applyPreset();
  $$('.inUse').forEach(x => x.remove()); $('.nm', c).insertAdjacentHTML('beforeend', '<span class="inUse">新任务默认</span>'); toast('已设为新任务默认');
});
applyPreset();

/* permission */
let perm = store.get('perm', '工作区内修改');
function applyPerm() {
  $$('.permLabel').forEach(l => l.textContent = perm);
  $$('[data-perm]').forEach(b => b.setAttribute('aria-checked', String(b.dataset.perm === perm)));
  $('#permSelect').classList.toggle('warn', perm === '完全权限' || perm === '自动审查');
}
function setPerm(p) { perm = p; store.set('perm', p); applyPerm(); }
$$('[data-perm]').forEach(b => b.onclick = () => {
  const p = b.dataset.perm; closeSheet();
  if (p === '完全权限') confirmModal({ title: '确认启用完全权限？', desc: '启用完全权限后，智能体将减少确认步骤，并且可以直接执行更多操作，包括敏感操作、文件修改或外部命令。仅建议在你信任当前任务时使用。', ack: '我已了解风险，并愿意继续', ok: '启用完全权限', onOk: () => setPerm(p) });
  else if (p === '自动审查') confirmModal({ title: '确认启用自动审查（实验）？', desc: '自动审查不使用沙箱。每次原生工具调用和 PTC 内层调用前，都会由与当前 agent 相同的模型进行审查；审查拒绝的调用由你批准或拒绝。此功能仍属实验性，可能误放行或误拒绝，并会消耗额外 token。', ack: '我已了解这些风险，并愿意继续', ok: '启用自动审查', onOk: () => setPerm(p) });
  else setPerm(p);
});
applyPerm();

/* workspace */
$$('[data-ws]').forEach(b => b.onclick = () => { $$('[data-ws]').forEach(x => x.setAttribute('aria-checked', 'false')); b.setAttribute('aria-checked', 'true'); $('#heroWs').textContent = b.dataset.ws; closeSheet(); });

/* add menu */
$$('[data-insert]').forEach(b => b.onclick = () => { closeSheet(); showChat(); const i = $('#input'); i.value = (i.value ? i.value + ' ' : '') + b.dataset.insert; i.dispatchEvent(new Event('input')); i.focus(); });
$('#addFile').onclick = () => { closeSheet(); $('#fileInput').click(); };
$('#fileInput').onchange = e => {
  for (const f of e.target.files) {
    const el = document.createElement('div'); el.className = 'attach';
    el.innerHTML = `<div class="fileIcon">${(f.name.split('.').pop() || 'F').slice(0, 3).toUpperCase()}</div><div style="min-width:0;max-width:140px"><div style="white-space:nowrap;overflow:hidden;text-overflow:ellipsis">${esc(f.name)}</div><div style="color:var(--dsw-alias-label-tertiary);font-size:11px;line-height:14px">${(f.size / 1024).toFixed(1)} KB</div></div><button class="x" aria-label="移除文件">✕</button>`;
    $('.x', el).onclick = () => { el.remove(); updateSend(); }; $('#attachRow').appendChild(el);
  }
  e.target.value = ''; updateSend();
};

/* ---------- Providers（模型提供商） ---------- */
let providers = store.get('providers', []);
let currentModel = store.get('model', '');
function renderProviders() {
  const list = $('#provList');
  list.innerHTML = providers.map((p, i) => `<div class="provRow"><div class="provLogo">${esc(p.id.slice(0, 2).toUpperCase())}</div><div style="min-width:0"><div class="nm">${esc(p.id)}</div><div class="sub"><span class="sdot ${p.key ? 'done' : 'warn'}"></span>${p.key ? 'API 密钥已配置' : 'API 密钥缺失'} · ${p.type === 'anthropic' ? 'Anthropic Messages' : 'OpenAI 兼容'}</div></div><div class="acts"><button class="btn ghost sm" data-edit="${i}">编辑</button><button class="btn ghost sm" data-del="${i}" style="color:var(--dsw-alias-state-error-primary)">删除</button></div></div>`).join('') || '<div class="provRow" style="color:var(--dsw-alias-label-tertiary)">还没有提供商</div>';
  $$('[data-del]', list).forEach(b => b.onclick = () => { const p = providers[+b.dataset.del]; confirmModal({ title: `删除 ${p.id}？`, desc: `删除 ${p.id} 会移除其配置和存储的 API 密钥。`, ok: `删除 ${p.id}`, danger: true, onOk: () => { providers.splice(+b.dataset.del, 1); store.set('providers', providers); renderProviders(); toast(`已删除 ${p.id}`); } }); });
  $$('[data-edit]', list).forEach(b => b.onclick = () => openProvider(+b.dataset.edit));
}
function renderModelMenu() {
  $('#modelList').innerHTML = providers.length ? '' : '<div class="menuHead" style="padding:10px">还没有可用模型，先添加模型提供商</div>';
  $('#modelList').innerHTML += providers.map(p => p.models.map(m => `<button class="menuItem" data-model="${esc(p.id)}" aria-checked="${p.id === currentModel}">${ICON.api.replace('<svg', '<svg class="ic"')}<span class="mt">${esc(p.id)}<span class="md2">${p.type === 'anthropic' ? 'Anthropic Messages' : 'OpenAI 兼容'} · ${esc(p.base)}</span></span>${ICON.check.replace('<svg', '<svg class="ic chk"')}</button>`).join('')).join('');
  $$('#modelList [data-model]').forEach(b => b.onclick = () => { currentModel = b.dataset.model; store.set('model', currentModel); $('#modelLabel').textContent = currentModel || '选择模型'; closeSheet(); });
}
$('#modelLabel').textContent = currentModel || '选择模型';
let editing = -1;
function openProvider(i = -1) {
  editing = i; const p = providers[i];
  $('#provPageTitle').textContent = p ? `编辑 ${p.id}` : '添加模型提供商';
  $('#pName').value = p ? p.id : ''; $('#pBase').value = p ? p.base : ''; $('#pKey').value = '';
  $('#pKey').placeholder = p && p.key ? '留空使用已保存凭据' : '输入 API 密钥';
  setAddMode(p ? 'custom' : 'catalog'); if (p) segSelect($('#protoSeg'), p.type === 'anthropic' ? 0 : 1);
  $('#providerPage').classList.add('on');
}
function setAddMode(m) {
  $$('#addModeSeg button').forEach(b => b.setAttribute('aria-pressed', String(b.dataset.mode === m)));
  $('#fCatalog').hidden = m !== 'catalog'; $('#fName').hidden = $('#fProto').hidden = m !== 'custom';
  $('#addModeHint').textContent = m === 'catalog' ? '从内置目录中选择 OpenAI、Anthropic、Kimi 等提供商，填入其 API 密钥即可使用。' : '连接中转站、自部署服务或其他兼容 OpenAI / Anthropic 协议的接口，需填写 API 地址、协议和模型。';
  $('#baseHint').textContent = m === 'catalog' ? '留空使用默认地址' : '请填写兼容所选协议的 API 地址。';
}
const catalogBase = { Anthropic: 'https://api.anthropic.com', OpenAI: 'https://api.openai.com/v1', DeepSeek: 'https://api.deepseek.com', Kimi: 'https://api.moonshot.cn/v1', Ollama: 'http://127.0.0.1:11434/v1' };
$('#addModeSeg').onclick = e => { const b = e.target.closest('button'); if (b) setAddMode(b.dataset.mode); };
$('#catalogChips').onclick = e => { const b = e.target.closest('button'); if (!b) return; $$('#catalogChips button').forEach(x => x.setAttribute('aria-pressed', 'false')); b.setAttribute('aria-pressed', 'true'); $('#pBase').placeholder = catalogBase[b.textContent]; };
$('#keyReveal').onclick = () => { const k = $('#pKey'); k.type = k.type === 'password' ? 'text' : 'password'; };
$$('.toggleChip').forEach(b => b.onclick = () => b.setAttribute('aria-pressed', String(b.getAttribute('aria-pressed') !== 'true')));
const closeProv = () => $('#providerPage').classList.remove('on');
$('#closeProvider').onclick = closeProv; $('#cancelProvider').onclick = closeProv;
$('#saveProvider').onclick = () => {
  const custom = $('#fCatalog').hidden;
  const cat = $('#catalogChips [aria-pressed=true]').textContent;
  const id = custom ? ($('#pName').value.trim() || 'custom') : cat.toLowerCase();
  const type = custom ? ($('#protoSeg button').getAttribute('aria-pressed') === 'true' ? 'anthropic' : 'openai-compatible') : (cat === 'Anthropic' ? 'anthropic' : 'openai-compatible');
  const entry = { id, type, base: $('#pBase').value.trim() || (custom ? '' : catalogBase[cat]), key: !!$('#pKey').value || (editing >= 0 && providers[editing].key), models: [id] };
  if (editing >= 0) providers[editing] = entry; else providers.push(entry);
  store.set('providers', providers); renderProviders(); closeProv(); toast(`已保存 ${id}。`);
};
$('#addProvider').onclick = () => openProvider(-1);
renderProviders();

/* ---------- Settings page ---------- */
const settings = $('#settings');
function openSettings(tab = 'general') { closeSidebar(); closeSheet(); selectTab(tab); settings.classList.add('on'); }
function selectTab(tab) { $$('.tab').forEach(t => t.setAttribute('aria-selected', String(t.dataset.tab === tab))); $$('.pane').forEach(p => p.hidden = p.dataset.pane !== tab); }
$$('.tab').forEach(t => t.onclick = () => selectTab(t.dataset.tab));
document.addEventListener('click', e => { const t = e.target.closest('[data-open-settings]'); if (t) openSettings(t.dataset.openSettings); });
$('#closeSettings').onclick = () => settings.classList.remove('on');
function segSelect(seg, idx) { $$('button', seg).forEach((b, i) => b.setAttribute('aria-pressed', String(i === idx))); }
$$('[data-seg]').forEach(seg => seg.addEventListener('click', e => {
  const b = e.target.closest('button'); if (!b) return;
  const go = () => segSelect(seg, $$('button', seg).indexOf(b));
  if (b.hasAttribute('data-full')) confirmModal({ title: '确认启用完全权限？', desc: '启用完全权限后，新会话将减少确认步骤，并且可以直接执行更多操作，包括敏感操作、文件修改或外部命令。仅建议在你信任后续任务时使用。', ack: '我已了解风险，并愿意继续', ok: '启用完全权限', onOk: go });
  else go();
}));
$('#protoSeg').onclick = e => { const b = e.target.closest('button'); if (b) segSelect($('#protoSeg'), $$('#protoSeg button').indexOf(b)); };
$$('.switch').forEach(s => s.onclick = () => s.setAttribute('aria-checked', String(s.getAttribute('aria-checked') !== 'true')));
$('#addPlugin').onclick = () => confirmModal({ title: '添加插件', desc: '输入插件的包名、GitHub 仓库地址或本地目录路径。', input: '例如 dsh-plugin-whale-pet', ok: '安装', onOk: v => toast(v ? `正在安装 ${v}…` : '请输入包名或地址') });

/* ---------- Modal ---------- */
const ms = $('#modalScrim'); let modalOk = null;
function confirmModal({ title, desc, ack, ok, danger, input, onOk }) {
  $('#mTitle').textContent = title; $('#mDesc').textContent = desc;
  $('#mAckRow').hidden = !ack; $('#mAck').checked = false; if (ack) $('#mAckText').textContent = ack;
  $('#mInputRow').hidden = !input; $('#mInput').value = ''; if (input) $('#mInput').placeholder = input;
  const okBtn = $('#mOk'); okBtn.textContent = ok; okBtn.className = 'btn ' + (danger ? 'danger' : 'primary'); okBtn.disabled = !!ack;
  modalOk = onOk; ms.classList.add('on'); if (input) setTimeout(() => $('#mInput').focus(), 50);
}
$('#mAck').onchange = e => $('#mOk').disabled = !e.target.checked;
$('#mCancel').onclick = () => ms.classList.remove('on');
ms.onclick = e => { if (e.target === ms) ms.classList.remove('on'); };
$('#mOk').onclick = () => { ms.classList.remove('on'); modalOk && modalOk($('#mInput').value.trim()); };
$('#renameBtn').onclick = () => { closeSheet(); confirmModal({ title: '重命名会话', desc: '会话名称', input: $('#sessTitle').textContent, ok: '保存', onOk: v => { if (v) { $('#sessTitle').textContent = v; const a = $('.sessRow.active .t'); if (a) a.textContent = v; } } }); };
$('#archiveBtn').onclick = () => { closeSheet(); confirmModal({ title: '停止并归档此会话？', desc: `“${$('#sessTitle').textContent}”仍有正在进行的工作。归档会先停止这些工作；之后可在侧栏筛选“全部对话（显示已归档）”中恢复会话，被停止的工作不会自动继续。`, ok: '停止并归档', danger: true, onOk: () => { setRunning(false); toast('已停止并归档'); showHero(); } }); };

/* ---------- Ask / approval cards ---------- */
$$('.opt').forEach(o => o.onclick = () => { $$('.opt').forEach(x => x.setAttribute('aria-checked', 'false')); o.setAttribute('aria-checked', 'true'); });
function settleAsk(text) {
  const c = $('#askCard');
  c.outerHTML = `<div class="disc g12"><div class="discHead"><span class="lead"><span class="iconIdle"><svg class="ic14" viewBox="0 0 16 16"><circle cx="8" cy="8" r="6" fill="none" stroke="currentColor"/><path d="M8 7v4M8 5v.01" stroke="currentColor" stroke-linecap="round"/></svg></span><span class="chevHover">${ICON.chev.replace('<svg', '<svg class="ic14"')}</span></span><span class="discTitle">提问</span><span class="sep2"></span><span class="discSum">${esc(text)}</span><span class="discSuffix">· 已回答</span></div></div>`;
}
if ($('#askSubmit')) $('#askSubmit').onclick = () => { const custom = $('.custom input').value.trim(); settleAsk(custom || $('.opt[aria-checked=true] .ot').firstChild.textContent); };
if ($('#askSkip')) $('#askSkip').onclick = () => settleAsk('未回答');
function settleApproval(label, ok) {
  const c = $('#approveCard');
  c.outerHTML = `<div class="disc g12"><div class="discHead"><span class="lead"><span class="iconIdle"><span class="sdot ${ok ? 'done' : 'err'}"></span></span><span class="chevHover">${ICON.chev.replace('<svg', '<svg class="ic14"')}</span></span><span class="discTitle">运行命令</span><span class="sep2"></span><span class="discSum ${ok ? '' : 'errorSummary'}">${ok ? 'mkdir -p .github/workflows' : '已拒绝'}</span><span class="discSuffix">· ${label}</span></div></div>`;
}
if ($('#allowBtn')) $('#allowBtn').onclick = () => settleApproval('已允许', true);
if ($('#allowSessionBtn')) $('#allowSessionBtn').onclick = () => settleApproval('本会话内允许', true);
if ($('#denyBtn')) $('#denyBtn').onclick = () => settleApproval('已拒绝', false);

/* ---------- Composer / running ---------- */
const input = $('#input'), sendBtn = $('#sendBtn');
let running = false, runStart = Date.now(), runTimer = null, queued = [];
function fmtDur(ms) { const s = Math.max(1, Math.floor(ms / 1000)); return s < 60 ? `${s}秒` : `${Math.floor(s / 60)}分${s % 60}秒`; }
function tick() { const t = `思考中，用时 ${fmtDur(Date.now() - runStart)} ···`; const el = $('#runText'); if (el) { el.textContent = t; el.dataset.text = t; } }
function setRunning(on) {
  running = on; clearInterval(runTimer);
  const r = $('#running');
  if (on) { if (!r) appendRunning(); runStart = Date.now(); tick(); runTimer = setInterval(tick, 1000); }
  else if (r) { r.outerHTML = `<button class="turnProcess g16" disabled><span>已停止</span></button>`; }
  $('#connDot').className = 'dot6'; updateSend();
}
function appendRunning() {
  $('#column').insertAdjacentHTML('beforeend', `<div class="running g12" id="running"><span class="runningDivider"></span><span class="runningContent"><svg class="whale" viewBox="0 0 24 18"><path fill-rule="evenodd" fill="currentColor" d="M2 11.5C2 8 5 6 9.5 6C13 6 15.5 7.5 17 9.5L20 6.5C20.6 5.9 21.6 6.4 21.4 7.2L20.5 10.5L22.8 11.6C23.5 12 23.2 13 22.4 12.9L18.5 12.4C17 15 14 16.5 10 16.5L6 16.5C3.7 16.5 2 14.5 2 11.5ZM4.8 10.2Q6.2 11.6 7.6 10.2L7.6 10.9Q6.2 12.4 4.8 10.9ZM8.5 0L9.3 1.7L11 2.5L9.3 3.3L8.5 5L7.7 3.3L6 2.5L7.7 1.7Z"/></svg><span class="shimmer" id="runText" data-text="思考中">思考中</span></span></div>`);
}
function updateSend() {
  const has = input.value.trim() || $('#attachRow').children.length;
  if (running && !has) { sendBtn.innerHTML = ICON.stop; sendBtn.disabled = false; sendBtn.setAttribute('aria-label', '停止生成'); }
  else { sendBtn.innerHTML = ICON.send; sendBtn.disabled = !has; sendBtn.setAttribute('aria-label', running ? '排队发送' : '发送消息'); }
}
function autosize() { input.style.height = 'auto'; input.style.height = input.scrollHeight + 'px'; }
input.addEventListener('input', () => { autosize(); updateSend(); });
input.addEventListener('keydown', e => { if (e.key === 'Enter' && !e.shiftKey && !e.isComposing && matchMedia('(pointer:fine)').matches) { e.preventDefault(); submit(); } });
sendBtn.onclick = () => { if (running && !input.value.trim() && !$('#attachRow').children.length) setRunning(false); else submit(); };
function esc(s) { return String(s).replace(/[&<>"']/g, c => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' }[c])); }
function submit() {
  const text = input.value.trim(); const files = $$('#attachRow .attach');
  if (!text && !files.length) return;
  showChat();
  if (running) { queued.push(text || '附件'); renderQueue(); }
  else {
    const fileHtml = files.map(f => `<div class="fileCard">${f.children[0].outerHTML}<div style="min-width:0">${f.children[1].innerHTML}</div></div>`).join('');
    $('#column').insertAdjacentHTML('beforeend', `<div class="userRow g20"><div class="userStack">${fileHtml}${text ? `<div class="bubble">${esc(text)}</div>` : ''}</div></div>`);
    if ($('#sessTitle').textContent === '新会话') { const nm = text.slice(0, 24) || '未命名'; $('#sessTitle').textContent = nm; const e = $('#emptySess'); if (e) e.remove(); $$('.sessRow').forEach(x => x.classList.remove('active')); $('#sessList').insertAdjacentHTML('afterbegin', `<div class="sessRow active"><span class="t">${esc(nm)}</span><span class="time">现在</span></div>`); }
    setRunning(true); /* 不含模型逻辑：此处由内核事件流驱动后续渲染 */
  }
  input.value = ''; $('#attachRow').innerHTML = ''; autosize(); updateSend(); toBottom();
}
function renderQueue() {
  const d = $('#queueDock'); d.hidden = !queued.length;
  $('#queueText').textContent = queued.length > 1 ? `${queued.length} 条排队消息` : queued[0] || '';
}
$('#queueDel').onclick = () => { queued.shift(); renderQueue(); };
$('#steerBtn').onclick = () => { const m = queued.splice(0).join('\n'); renderQueue(); $('#column').insertAdjacentHTML('beforeend', `<div class="userRow g12"><div class="userStack"><div class="bubble">${esc(m)}</div></div><span style="font-size:12px;color:var(--dsw-alias-label-tertiary)">插话发送</span></div>`); toBottom(); };

/* ---------- Scroll follow / to-bottom ---------- */
function toBottom() { scroll.scrollTo({ top: scroll.scrollHeight, behavior: 'smooth' }); }
scroll.addEventListener('scroll', () => { $('#toBottom').classList.toggle('on', scroll.scrollHeight - scroll.scrollTop - scroll.clientHeight > 160); }, { passive: true });
$('#toBottom').onclick = toBottom;

/* ---------- Connection indicator demo ---------- */
window.addEventListener('offline', () => { $('#connDot').className = 'dot6 err'; $('#connText').textContent = '连接异常，点击立即重连'; });
window.addEventListener('online', () => { $('#connDot').className = 'dot6'; $('#connText').textContent = '连接成功'; });

/* ---------- Back button closes overlays ---------- */
document.addEventListener('keydown', e => { if (e.key === 'Escape') { if (ms.classList.contains('on')) ms.classList.remove('on'); else if (openSheetEl) closeSheet(); else if ($('#providerPage').classList.contains('on')) closeProv(); else if (settings.classList.contains('on')) settings.classList.remove('on'); else closeSidebar(); } });

showHero(); updateSend();
})();
