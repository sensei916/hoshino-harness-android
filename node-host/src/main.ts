import { boot, loadLayeredEnv } from '@deepseek-ai/dsh-app-boot';
import { DSH_LAUNCH_ENVIRONMENT_KEY } from '@deepseek-ai/dsh-launch-environment';
import { mkdir, writeFile,readFile } from 'node:fs/promises';
import { resolve, dirname } from 'node:path';
import { fileURLToPath } from 'node:url';
import { createInterface } from 'node:readline';
import {writeSelfDocs} from './self-docs.js';
import { AndroidBridge, type Bootstrap, type Context } from './platform.js';

// 287: Node's built-in undici drops idle HTTP/1.1 keep-alive connections after 4 s when servers omit a Keep-Alive header
// (OpenAI / Cloudflare / relays), forcing a full TCP+TLS handshake after every 4-6 s phone batch. Keep sockets warm for 55 s
// while preserving HTTP_PROXY / HTTPS_PROXY / NO_PROXY via EnvHttpProxyAgent.
let keepAliveDispatcher: { close?: () => Promise<void> } | undefined;
try {
  const undiciName = 'undici';
  const u: any = await import(undiciName);
  if (typeof u.EnvHttpProxyAgent === 'function' && typeof u.setGlobalDispatcher === 'function') {
    const existingNoProxy = process.env.NO_PROXY || process.env.no_proxy || '';
    const noProxy = [existingNoProxy, '127.0.0.1', 'localhost', '::1'].filter(Boolean).join(',');
    const agent = new u.EnvHttpProxyAgent({ noProxy, keepAliveTimeout: 55_000, keepAliveMaxTimeout: 120_000, connectTimeout: 15_000 });
    u.setGlobalDispatcher(agent);
    keepAliveDispatcher = agent;
  }
} catch { /* fall back to default global fetch dispatcher */ }
// Bootstrap travels over a private stdin pipe, never argv, environment, or a file.
const lines = createInterface({ input: process.stdin });
const line = await new Promise<string>((accept, reject) => {
  lines.once('line', accept); lines.once('close', () => reject(new Error('Missing bootstrap')));
});
lines.close();
const bootstrap = JSON.parse(line) as Bootstrap;
if (!Number.isInteger(bootstrap.callbackPort) || bootstrap.callbackPort < 1 || !bootstrap.callbackToken) throw new Error('Invalid bootstrap');
const bridge = new AndroidBridge(bootstrap);
await mkdir(bootstrap.workspace, { recursive: true });
await mkdir(bootstrap.home, { recursive: true });
const selfHome = bootstrap.selfHome ?? resolve(bootstrap.home, 'hoshino');
await mkdir(resolve(selfHome, 'skills'), { recursive: true });
const proc=await readFile('/proc/self/stat','utf8').catch(()=>'');
await writeFile(resolve(selfHome,'runtime-process.json'),JSON.stringify({pid:process.pid,startTicks:proc?proc.slice(proc.lastIndexOf(')')+2).split(' ')[19]:'',entry:'/opt/hoshino/node-host/dist/node-host/src/main.js'}));
process.chdir(bootstrap.workspace);
process.env.DSH_HOME = bootstrap.home;
process.env.DSH_TELEMETRY_DISABLED = '1';
const plugins = resolve(dirname(fileURLToPath(import.meta.url)), '../../plugins');
type Row = { id: string; name: string; config?: object; inject?: string[] };
const rows: Row[] = [];
const deferredRows: Row[] = [];
const row = (id: string, pkg = id, config?: object, inject?: string[]) => (/^(subagent|tool-subagent|goal|tool-goal|schedule|tool-schedule)/.test(id)?deferredRows:rows).push({ id, name: `@deepseek-ai/dsh-${pkg}`, ...(config && {config}), ...(inject && {inject}) });
row('timer', '../cordis-plugin-timer'); rows[0]!.name = '@deepseek-ai/cordis-plugin-timer';
for (const id of ['llm', 'session-store', 'session-data-persisted', 'session-projection', 'agent', 'tools', 'working-directory', 'commands', 'llm-retry', 'jobs-local']) row(id);

row('tool-registry-native');
row('token-meter');
row('auxiliary-model');
row('session-search-sqlite','session-search-sqlite',{warmup:true,warmupDelayMs:200,queryWaitMs:1800});
row('agent-default-model', 'agent-default-model', { provider: 'unconfigured', model: 'unconfigured' });
row('session-title', 'session-title', { fallbackMaxWords: 5, fallbackMaxBytes: 40, maxTitleBytes: 80 });
row('agent-loop', 'agent-loop', { agents: [] });
row('system-prompt', 'system-prompt', { personaPrefix: 'You are Hoshino on Android. 先答对方刚问的事，用日常说法，闲聊不写成报告。Follow the requested voice, language and exact format; keep code and quoted text intact.', includeRuntimeContext: false });
row('filesystem', 'fs-local', { cwd: bootstrap.workspace });
row('sandbox', 'sandbox-local');
row('sandbox-policy', 'sandbox-policy', { mode: 'danger-full-access', workspaceRoot: bootstrap.workspace });
row('tool-fs', 'tool-fs', { read: true, write: true, edit: true, readImage: true, applyPatch:false });
row('sessions', 'session-persistence-jsonl', { root: resolve(bootstrap.home, 'sessions'), compression: 'none' });
row('session-checkpoint-policy');
row('attachment-local');
row('session-query', 'session-query-sqlite', { path: ':memory:', openAt: 'first-search' });
row('storage'); row('storage-json', 'storage-json', { root: resolve(bootstrap.home, 'storages') });
row('storage-domain', 'storage-domain', { backend: 'json' }); row('workspace');
rows.push({ id: 'subprocess', name: resolve(plugins, 'android-subprocess', 'index.js') });
row('shell-env');
row('shell', 'bash-local', { cwd: bootstrap.workspace, timeoutMs: 120000, maxTimeoutMs: 600000, maxOutputBytes: 64000, maxSpillBytes: 67108864 });
row('tool-bash', 'tool-bash', { enableRunInBackground: true, promoteOnTimeout: true });
row('terminals', 'terminal');
row('terminal-bash', 'terminal-bash', { shellPath: '/bin/bash', timeoutMs: 120000 });
row('skills', 'skill');
rows.push({ id:'skill-filesystem',name:resolve(plugins,'android-skills','index.js'),config:{includeDefaultRoots:false,customSkillDirs:[resolve(selfHome,'skills')],watch:false} });
row('tool-skill');
row('tool-todo','tool-todo',{allowParallelInProgress:true});
row('subagent');row('subagent-spawn-in-process');row('subagent-fork-in-process');
row('tool-subagent','tool-subagent',{provider:'spawn',toolName:'subagent',maxDepth:3,modelSelection:true,modelDiscovery:true});
row('tool-subagent-fork','tool-subagent',{provider:'fork',toolName:'fork_agent',maxDepth:3});
row('tool-subagent-control');
row('goal');row('goal-round-driver');row('tool-goal');
row('schedule');row('tool-schedule');
row('typert', 'typert-registry'); row('typert-loader'); row('remote-access', 'api-remote-access');
row('webserver', 'host-webserver', { host: '127.0.0.1', port: 0 });
row('connection', 'client-connection', {}, ['webServer']);
row('typert-gateway', 'api-gateway');
row('file-upload', 'client-file-upload');
row('session-controller', 'api-session-controller', {});
row('workspace-controller', 'api-workspace-controller');
row('terminal-controller', 'api-terminal-controller', { shell: { path: '/bin/bash', name: 'bash', args: ['--noprofile', '--norc', '-i'] }, unattendedTimeoutMs: 0 });
// M3.5 unified kernel layer: loads first so every later plugin registers its hooks and components through it.
rows.push({ id: 'hoshino-unified', name: resolve(plugins, 'hoshino-unified', 'index.js') });
for (const id of ['android-credentials', 'android-policy', 'android-device-info', 'android-ui', 'android-shizuku', 'hoshino-m2', 'hoshino-self', 'android-api']) rows.push({ id, name: resolve(plugins, id, 'index.js') });
rows.push({ id: 'android-phone', name: resolve(plugins, 'android-phone', 'index.js') });
rows.push({ id: 'hoshino-workspace-dav', name: resolve(plugins, 'hoshino-workspace-dav', 'index.js') });
rows.push({ id: 'android-tweaks', name: resolve(plugins, 'android-tweaks', 'index.js') });
if (bootstrap.tuningMasterEnabled !== false && (!bootstrap.safeMode || process.argv.includes('--self-document-only'))) rows.push({ id: 'hoshino-tuning-master', name: resolve(plugins, 'hoshino-tuning-master', 'index.js') });
// m2.31 MCP client (stdio + Streamable HTTP / legacy SSE), official SDK bundled in plugins/hoshino-mcp/vendor.
rows.push({ id: 'hoshino-mcp', name: resolve(plugins, 'hoshino-mcp', 'index.js') });
rows.push({ id: 'hoshino-connectors', name: resolve(plugins, 'hoshino-connectors', 'index.js') });
rows.push({ id: 'hoshino-workflows', name: resolve(plugins, 'hoshino-workflows', 'index.js') });
// m2.32 reasoning slider + Ultra: reasoning_level, subagent_batch (dsh native subagent runtime), deep-think prompt for models without a reasoning parameter.
rows.push({ id: 'hoshino-reasoning', name: resolve(plugins, 'hoshino-reasoning', 'index.js') });
// WP9-B context & loop quality: original dsh packages (locked version, unmodified) + Hoshino plugins.
row('compaction-tool-result-pruner'); row('compaction-image-offload');
rows.push({ id: 'compaction', name: resolve(plugins, 'hoshino-context', 'compaction.js'), config: { thresholdRatio: 0.7, headroomTokens: 4096, maxTokens: 8192, retainRatio: 0.16, maxOverflowRetries: 1 } });
row('command-compact'); row('repeat-tool-reminder', 'repeat-tool-reminder', { thresholds: [3, 5, 8], exclude: ['todo_write', 'ask_user'] }); row('tool-call-timeout-policy');
row('time-context', 'time-context', { refreshIntervalMs: 300000, ...(((tz) => { try { return tz ? (new Intl.DateTimeFormat('en', { timeZone: tz }), { timeZone: tz }) : {}; } catch { return {}; } })((bootstrap as { timeZone?: string }).timeZone)) });
for (const id of ['hoshino-quota-router', 'hoshino-context', 'hoshino-squad', 'hoshino-custom-ai', 'hoshino-intelligent-ui', 'hoshino-turn-policy', 'hoshino-delivery-gate', 'hoshino-code-intel', 'hoshino-outcome', 'hoshino-stability','hoshino-token-diet','hoshino-studio-3d','hoshino-studio-media','hoshino-browser-cdp','hoshino-backend-debug','hoshino-mesh','hoshino-overnight-director','hoshino-hive-mesh','hoshino-net-lab','hoshino-db-studio','hoshino-patch-engine','hoshino-memory-local','hoshino-codex-native','hoshino-craft-loop']) rows.push({ id, name: resolve(plugins, id, 'index.js') });
const configPath = resolve(bootstrap.home, 'mobile.cordis.yml');
await writeFile(configPath, JSON.stringify(rows));
let bootContext: Context | undefined;
const startupWatch=setTimeout(() => {
  for (const service of ['agents','fs','attachments','sessionController','connection','webServer','subprocess','shell','skills','terminals','terminalController']) {
    console.error(`hoshino: boot ${service} ${bootContext?.get(service) ? 'ready' : 'pending'}`);
  }
}, 10000).unref();
const ctx = await boot('hoshino', configPath, [], (ctx) => {
  bootContext=ctx;
  ctx.provide('androidBridge', bridge);
  ctx.provide(DSH_LAUNCH_ENVIRONMENT_KEY, loadLayeredEnv('hoshino'));
}, new URL('../../../package.json', import.meta.url).href);
clearTimeout(startupWatch);
for (const key of ['agents', 'sessionController', 'connection', 'webServer', 'mobileApi']) {
  if (!ctx.get(key)) throw new Error(`Kernel required service did not start: ${key}`);
}
const inputPath=resolve(dirname(fileURLToPath(import.meta.url)),'../../self-input.json');
if(process.argv.includes('--self-document-only')) {await writeSelfDocs(ctx,[...rows,...deferredRows],resolve(selfHome,'self'),inputPath);await ctx.fiber.dispose();process.exit(0);}

// M3.5 beta.2 LazyPluginManifest: modules off the first screen load on first use (a call to one of their tools, the
// kernel_activate tool) or in an idle warm-up when their tools must stay visible / their timers must run. A failed load
// keeps its real error in kernel_status and is reported to the caller; nothing is swallowed.
const lazy=(ctx.get('hoshinoUnified' as any) as any)?.lazy;
if(!lazy) throw new Error('Kernel required service did not start: hoshinoUnified');
const toolsService=ctx.get('tools' as any) as any;
const lazyGroup=(id:string,title:string,prefix:RegExp,tools:string[],warm:'idle'|'never')=>{
  const group=deferredRows.filter(r=>prefix.test(r.id));
  lazy.define({id,title,tools,plugins:group.map(r=>r.id),warm,load:async()=>{
    const modules=await Promise.all(group.map(async item=>({item,module:await import(item.name)})));
    for(const {item,module} of modules) await ctx.plugin(module.default??module,item.config??{});
    const missing=typeof toolsService?.get==='function'?tools.filter(t=>!toolsService.get(t)&&!t.startsWith('m3_')&&t!=='subagent_batch'):[];
    if(missing.length) throw new Error('loaded but tools are not registered: '+missing.join(', '));
  }});
};
lazyGroup('subagents','子代理池（spawn / fork / 控制）',/^(subagent|tool-subagent)/,['subagent','fork_agent','list_subagent_models','interrupt_agent','list_agents','send_message'],'idle');
lazyGroup('schedule','定时调度',/^(schedule|tool-schedule)/,['schedule_create','schedule_list','schedule_edit','schedule_view'],'idle');
lazyGroup('goals','长目标（目标与回合驱动）',/^(goal|tool-goal)/,['create_goal','get_goal','update_goal'],'never');
// Commit always-visible tool declarations before admitting a first user turn.
// 0.4 converts a mid-turn tool load into a new user-role reminder after tool output.
const outcome=await lazy.warm();
for(const o of outcome)if(!o.ok)console.error('hoshino: tool group failed to warm up: '+o.id);
// Publish the live identity before accepting a restored session's first request.
await writeSelfDocs(ctx,[...rows,...deferredRows],resolve(selfHome,'self'),inputPath)
  .catch(()=>console.error('hoshino: runtime manual refresh unavailable'));
await bridge.call('ready', ctx.get('mobileApi'));
bridge.markReady();
ctx.fiber.task(async()=>{try{await ctx.get('hoshinoMissions')?.boot();}catch{ctx.logger.warn('夜间任务扫描失败，请检查本地任务数据库');}});
const shutdown = async () => { bridge.close(); await ctx.fiber.dispose(); await keepAliveDispatcher?.close?.().catch(() => undefined); process.exit(0); };
process.once('SIGTERM', () => void shutdown());
process.once('SIGINT', () => void shutdown());
