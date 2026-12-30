import type {} from '@deepseek-ai/dsh-workspace';
import {registerSearch} from './session-search.js';
import { studioWireStream } from './studio-wire.js';
import { lastWireCapacity, scopedWireCapacity } from './wire-capacity.js';
import { randomBytes, timingSafeEqual } from 'node:crypto';
import {readFile} from 'node:fs/promises';
import {createRequire} from 'node:module';
import { modelProfile, type ModelProfile } from './model-profile.js';
import type { Context, Provider } from '../../node-host/src/platform.js';
import * as piAi from '@deepseek-ai/dsh-llm-pi-ai';
import { registerMobilePeer } from './mobile-peer.js';
import '@deepseek-ai/dsh-host-webserver';
import '@deepseek-ai/dsh-api-session-controller';
import type {} from '../hoshino-self/index.js';
import { providerBaseURL } from './provider-config.js';
import { installAnthropicCompatFetch, setThirdPartyAnthropicBases } from './anthropic-compat.js';
import { installStreamGuardFetch } from './stream-guard.js';
import { installHostedSearchFetch, setHostedSearchRoutes } from './hosted-search.js';
import { getModelFastConfig, learnedCapabilityCounts, modelFastStats, setModelFastConfig } from './model-fast.js';
import { buildProviderRoutes, usableProviders } from './routes.js';
import { installGeminiRedirectGuard } from './gemini-fetch.js';
import { installReasoningReplayFetch, scopedReasoningStream, setNoCacheControlBases, setReasoningReplayEnabled, replayStats, replayStoreSize } from './reasoning-replay.js';
import type {} from '../hoshino-unified/index.js';
export const name = 'android-api';
export const inject = ['workspaceRegistry','llm', 'connection', 'connection:authentication', 'webServer', 'sessionController', 'androidBridge', 'hoshinoControl', 'hoshinoUnified'];
export async function apply(ctx: Context): Promise<void> {
  const kernel = ctx.hoshinoUnified;
  let activeProviders:Provider[]=[];
  let profiles = new Map<string, ModelProfile>();
  const unregister = [
    kernel.component('model-profile', 'dialect', 'ModelProfile：模型家族、协议、输出上限与原生思考参数', ['plugins/android-api/model-profile.ts', 'plugins/android-api/routes.ts'], { status: () => ({ models: profiles.size }) }),
    kernel.component('reasoning-replay', 'dialect', '原生思考块原样回放（Gemini 签名、Claude 签名与缓存标记、Responses 加密推理、DeepSeek/GLM/Qwen/Ollama 推理字段）', ['plugins/android-api/reasoning-replay.ts'], { switch: ['reasoningReplay', '原生思考块原样回放', true], status: () => ({ ...replayStats, stored: replayStoreSize() }) }),
    kernel.component('wire-guards', 'dialect', '流式收尾保护、第三方 Messages 兼容、托管搜索', ['plugins/android-api/stream-guard.ts', 'plugins/android-api/anthropic-compat.ts', 'plugins/android-api/hosted-search.ts']),
    kernel.component('gpt-fast', 'dialect', '全模型协议级快速层（Responses/Chat/Anthropic/Gemini：分步降推理、前缀缓存断点与对齐、国产推理探测学习、视觉分级、400 自动降级）', ['plugins/android-api/model-fast.ts', 'plugins/android-api/hosted-search.ts', 'plugins/android-api/gemini-fetch.ts'], { status: () => ({ config: getModelFastConfig(), ...modelFastStats, learnedCapabilities: learnedCapabilityCounts() }) }),
  ];
  kernel.switches.watch('reasoningReplay', setReasoningReplayEnabled);
  ctx.effect(() => () => { unregister.forEach(f => f()); });
  ctx.on('llm/stream',(options,next) => studioWireStream(!options.sessionId || ctx.get('hoshinoCustomAi')?.profileForSession(options.sessionId)?.encrypted !== false, () => scopedReasoningStream(options, () => {
    const scope = options.sessionId && !options.purpose ? { provider: options.provider, model: options.model, sessionId: String(options.sessionId) } : undefined;
    // Iteration, not just stream construction, must run in the scope: adapters use lazy async iterators.
    const quota=ctx.get('hoshinoQuota');
    const source=()=>{
      if(quota&&scope&&!quota.dsh.retrying(options)){
        const models=activeProviders.find(p=>p.id===scope.provider)?.models??[];
        const model=quota.resolveTier(scope.sessionId,scope.model,models);
        if(model!==scope.model)return ctx.llm.stream({...options,model});
      }
      return quota?.dsh.stream(options,activeProviders,next,o=>ctx.llm.stream(o))??next();
    };
    const iterator = scopedWireCapacity(scope, () => source()[Symbol.asyncIterator]());
    return { [Symbol.asyncIterator]() { return {
      next: () => scopedWireCapacity(scope, () => iterator.next()),
      return: () => scopedWireCapacity(scope, () => iterator.return?.() ?? Promise.resolve({ done: true as const, value: undefined })),
    }; } };
  })));
  ctx.provide('androidWireCapacity', lastWireCapacity);
  ctx.provide('androidGptFast', { stats: () => ({ ...modelFastStats }), config: getModelFastConfig, configure: setModelFastConfig, learned: learnedCapabilityCounts });
  ctx.provide('androidModelProfile', (provider, model) => profiles.get(JSON.stringify([provider, model])));
  let providerFiber: ReturnType<Context['plugin']> | undefined;
  let lastGood: Record<string, object> | undefined;
  const reload = async () => {
    const listed = await ctx.androidBridge.call<Provider[]>('providers');
    // m3.5-beta.3: one malformed provider used to reject the whole list, leaving every model of every provider
    // "unavailable". Keep each provider that builds on its own and name the ones left out.
    const providers = usableProviders(listed, (id, reason) => console.error(`hoshino: provider ${id} left out: ${reason}`));
    // Load only the enabled providers' local wire implementation before reporting chat-ready. No network probe.
    // pi-ai exports ./api/<file>; the Anthropic wire file is anthropic-messages. Warm-up only: a failure here must never stop the kernel.
    const {map, search} = buildProviderRoutes(providers);
    const byId = new Map(providers.map(provider => [provider.id, provider]));
    const prepared = new Map<string, ModelProfile>();
    for (const route of search) {
      const provider = byId.get(route.provider);
      if (!provider) continue;
      for (const model of Object.keys(route.models)) prepared.set(JSON.stringify([route.route, model]), modelProfile(provider, model, route.kind));
    }
    for (const provider of providers.filter(p=>p.type==='gemini-native')) {
      for (const model of provider.models) prepared.set(JSON.stringify([provider.id, model]), modelProfile(provider, model, 'gemini-native'));
    }
    await Promise.all([...new Set(Object.entries(map).map(([id,r])=>(r as {api?:string}).api ?? (id==='google' ? 'google-generative-ai' : undefined)).filter((api): api is string => !!api))].map(api=>import('@earendil-works/pi-ai/api/'+api).catch(()=>undefined)));
    // Innermost wrapper (installed first): a reply whose end reason arrived survives a reset before [DONE] (m2.10 T4).
    installStreamGuardFetch();
    installGeminiRedirectGuard();
    installAnthropicCompatFetch();
    installHostedSearchFetch();
    // Outermost: restore native reasoning artefacts before any other wrapper rewrites the body (M3.5 layer 2).
    installReasoningReplayFetch();
    setThirdPartyAnthropicBases(providers.filter(p=>p.type==='anthropic').map(p=>{try{return providerBaseURL(p.type,p.baseURL);}catch{return '';}}));
    // 288: third-party Anthropic relays get optimistic cache_control + 400 strip-and-learn inside hostedFetch instead of blanket banning.
    setNoCacheControlBases([]);
    setHostedSearchRoutes(search, {
      // ChatGPT plan tokens are refreshed by Android; ask for a fresh one after a 401.
      refreshCredential: async route => { const p=providers.find(x=>x.id===route.provider); if(!p) return undefined; const hit=await ctx.androidBridge.call<{value?:string}>('credential',{ref:p.apiKey,fresh:true}); return hit?.value || undefined; },
      report: (provider, model, method) => { void ctx.androidBridge.call('web-search-capability',{provider,model,method}).catch(()=>undefined); },
      log: message => console.error('hoshino: '+message),
    });
    await providerFiber?.dispose();
    try {
      providerFiber = ctx.plugin(piAi, { providers: map });
      await providerFiber;
    } catch (error) {
      // Never leave the kernel with no providers because a new configuration was refused: bring the last working set back
      // (when there is one) and report the refusal to the caller.
      try { await providerFiber?.dispose(); } catch { /* the refused fiber may already be gone */ }
      if (lastGood) { providerFiber = ctx.plugin(piAi, { providers: lastGood }); await providerFiber; }
      throw error;
    }
    lastGood = map;
    profiles = prepared;
    activeProviders = providers;
  };
  // One rejected provider must never keep the whole kernel offline; start with none and let the app report the provider error.
  await reload().catch(async()=>{console.error('hoshino: provider configuration rejected; kernel started without providers');await providerFiber?.dispose();providerFiber=ctx.plugin(piAi,{providers:{}});await providerFiber;});
  const token = randomBytes(32).toString('hex');
  const exchange = registerMobilePeer(ctx);
  registerSearch(ctx);
  let exchanged = false;
  ctx.effect(() => ctx.webServer.register({ kind: 'exact', path: '/mobile/connect', auth:'anonymous', handler: (req, res) => {
    const url = new URL(req.url!, 'http://127.0.0.1');
    const candidate = Buffer.from(url.searchParams.get('token') ?? '');
    if (req.method !== 'GET' || exchanged || candidate.length !== token.length || !timingSafeEqual(candidate, Buffer.from(token))) {
      res.writeHead(401).end(); return;
    }
    exchanged = true;
    exchange(res);
  } }));
  ctx.effect(() => ctx.webServer.register({ kind: 'exact', path: '/mobile/providers', handler: async (req, res) => {
    if (req.method !== 'POST' || 'rejection' in ctx.connection.admit(req)) { res.writeHead(403).end(); return; }
    try { await reload(); res.writeHead(200, { 'Content-Type': 'application/json' }).end('{}'); }
    catch { res.writeHead(400).end(); }
  } }));
  const dshVersion=JSON.parse(await readFile(createRequire(import.meta.url).resolve('@deepseek-ai/dsh/package.json'),'utf8')).version;
  ctx.provide('mobileApi', { port: ctx.webServer.port, token, dshVersion });
  ctx.effect(()=>ctx.webServer.register({kind:'exact',path:'/mobile/control',handler:async(req,res)=> {
    if(req.method!=='POST' || 'rejection' in ctx.connection.admit(req)){res.writeHead(403).end();return;}
    try {
      const chunks:Buffer[]=[];let size=0;
      for await(const chunk of req){const bytes=Buffer.from(chunk);size+=bytes.length;if(size>8388608)throw new Error('Request too large');chunks.push(bytes);}
      const input=JSON.parse(Buffer.concat(chunks).toString('utf8')) as {action:string;request:Record<string,unknown>};
      if(input.action==='delete-session'){
        const sid=String(input.request?.sessionId??'');
        if(!/^[a-zA-Z0-9_-]{1,150}$/.test(sid))throw Error('无效会话');
        ctx.get('hoshinoCodex')?.stop(sid);
        await ctx.get('hoshinoMissions')?.beforeDelete(sid);
        // DSH acquires reserveDeletion for every owned session and releases reservations on failure.
        const deleted=await ctx.workspaceRegistry.deleteSession(sid as any);
        await ctx.get("hoshinoMissions")?.forget(sid);
        await ctx.get("hoshinoTimeline")?.forget(sid);
        await ctx.get("hoshinoContext")?.lens.forget(sid);
        res.writeHead(200,{'Content-Type':'application/json'}).end(JSON.stringify({deleted}));return;
      }
      // Native owner route. This operation intentionally does not exist on the model-callable control service.
      const studio=input.action==='custom-ai' ? ctx.get('hoshinoCustomAi') : undefined;
      if(input.action==='custom-ai' && !studio)throw Error('本地智能体工坊未就绪');
      const card=input.action==='studio-card-permission';
      const value=input.action==='m4' ? await ctx.get('hoshinoCodex')?.control(input.request??{}) : card ? await (async()=>{
        const sid=input.request?.sessionId,tool=input.request?.tool;
        if(typeof sid!=='string'||typeof tool!=='string'||!['audio_master_status','audio_master_switch_profile','phone_device_status'].includes(tool))return{allowed:false};
        const ok=ctx.get('mobileM2')?.cardAllows(sid,tool)===true;
        if(!ok)return{allowed:false};
        const role=ctx.get('hoshinoCustomAi');
        return role ? await role.control({op:'card_allowed',sessionId:sid,tool}) : {allowed:false};
      })() : studio
        ? await studio.control(input.request ?? {})
        : await ctx.hoshinoControl.invoke(input.action,input.request ?? {});
      res.writeHead(200,{'Content-Type':'application/json'}).end(JSON.stringify(value));
    } catch(failure) {
      const message=failure instanceof SyntaxError?'Invalid JSON configuration; check syntax':failure instanceof Error?failure.message.slice(0,1200):'Control operation failed; check arguments or rollback';
      res.writeHead(400,{'Content-Type':'application/json'}).end(JSON.stringify({error:message.replace(/Bearer\s+[^\s"']+/gi,'Bearer [redacted]').replace(/\bsk-[a-zA-Z0-9_-]{8,}/g,'[redacted]')}));
    }
  }}));
}
