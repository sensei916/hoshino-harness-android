import { test } from 'node:test';
import assert from 'node:assert/strict';
import { buildProviderRoutes } from '../dist/plugins/android-api/routes.js';
import { modelProfile } from '../dist/plugins/android-api/model-profile.js';
import { rewriteRequest } from '../dist/plugins/android-api/hosted-search.js';
import { explicitOutputLimit, sendWithOutputCapacity } from '../dist/plugins/android-api/wire-capacity.js';
import { toolSnapshot, outputBudget } from '../dist/plugins/hoshino-stability/unified.js';

const relay = { id:'relay', type:'openai-compatible', baseURL:'https://relay.invalid/v1', apiKey:'KEY_REF' };
test('bare relay listings preserve family capability; aliases, off switches, and ceilings are explicit', () => {
  const ids = ['gpt-6.2-astra','org/gpt-6.2-sol','claude-4.5-sonnet','gemini-2.5-pro','deepseek-r1','glm-5','qwen3','unknown-custom'];
  const {map} = buildProviderRoutes([{...relay,models:ids}]);
  assert.equal(map.relay.api,'openai-completions');
  for (const row of map.relay.models) {
    assert.ok(row.maxTokens >= 16384, row.id);
    assert.equal(Boolean(row.reasoningEfforts), row.id !== 'unknown-custom');
  }
  assert.deepEqual(map.relay.models[1].input,['text','image']);
  assert.deepEqual(map.relay.models.at(-1).input,['text']);
  assert.equal(map.relay.models[1].reasoningEfforts.xhigh,'xhigh');
  assert.equal(map.relay.models[4].compat.thinkingFormat,'deepseek');
  assert.equal(map.relay.models[5].compat.thinkingFormat,'zai');
  assert.equal(map.relay.models[6].compat.thinkingFormat,'qwen');
  const off = {...relay,models:[ids[0]],metadata:{models:[{id:ids[0],reasoning:false,vision:false,maxOutput:1024}]}};
  assert.equal(buildProviderRoutes([off]).map.relay.models[0].reasoningEfforts,undefined);
  assert.deepEqual(buildProviderRoutes([off]).map.relay.models[0].input,['text']);
  assert.equal(outputBudget(modelProfile(off,ids[0],'chat'), 'artifact',true),1024);
  const small = {...relay,models:[ids[7]],metadata:{models:[{id:ids[7],contextLength:4096}]}};
  assert.equal(modelProfile(small,ids[7],'chat').maxOutput,2048,'respect genuinely small declared context');
});

test('Responses is a real saved relay protocol, independent of hosted search', () => {
  const {map,search} = buildProviderRoutes([{...relay,type:'openai-responses',baseURL:relay.baseURL+'/responses',models:['gpt-6.2-sol'],metadata:{models:[{id:'gpt-6.2-sol',webSearchMode:'off'}]}}]);
  assert.equal(map.relay.api,'openai-responses');
  assert.equal(map.relay.baseURL,relay.baseURL);
  assert.equal(search[0].models['gpt-6.2-sol'].mode,'off');
  const input = [{role:'developer',content:'stable'}], encrypted = {type:'reasoning', encrypted_content:'opaque'};
  const body = rewriteRequest(search[0],{model:'gpt-6.2-sol',temperature:0,top_p:0.9,reasoning:{effort:'xhigh'},input:[...input,encrypted]},undefined).body;
  assert.equal(body.temperature,undefined);
  assert.equal(body.top_p,undefined);
  assert.deepEqual(body.input,[...input,encrypted]);
  assert.equal(body.reasoning.effort,'xhigh');
});

test('limits learn from an explicit output rejection, retry once, and remain account/endpoint scoped', async () => {
  const calls = [];
  const reject = {error:{param:'max_output_tokens',message:'max_output_tokens exceeds limit; maximum is 8192.'}};
  assert.equal(explicitOutputLimit(400,reject,'max_output_tokens',32768),8192);
  for (const [status,message] of [[400,'context window maximum is 8192.'],[400,'maximum is 8,192'],[400,'maximum is 10.2'],[401,'maximum is 8192']]) {
    assert.equal(explicitOutputLimit(status,{error:{param:'max_output_tokens',message}},'max_output_tokens',32768),undefined);
  }
  const url = 'https://relay.invalid/v1/responses', options = {model:'gpt-6.2-sol',max_output_tokens:32768,reasoning:{effort:'xhigh'}};
  const send = async body => {
    calls.push(body);
    return body.max_output_tokens > 8192 ? Response.json(reject,{status:400}) : Response.json({ok:true});
  };
  const call = (account, endpoint = url) => sendWithOutputCapacity('responses',endpoint,new Headers({authorization:account}),options,undefined,send);
  assert.ok((await call('account-a')).ok);
  assert.ok((await call('account-a')).ok);
  assert.ok((await call('account-b')).ok);
  assert.ok((await call('account-a',url.replace('/v1/','/other/'))).ok);
  assert.deepEqual(calls.map(b=>b.max_output_tokens),[32768,8192,8192,32768,8192,32768,8192]);
  assert.ok(calls.every(b=>b.reasoning.effort==='xhigh'));
  let rejected = 0;
  const bad = async () => { rejected++; return Response.json(reject,{status:400}); };
  assert.equal((await sendWithOutputCapacity('responses',url,new Headers({authorization:'account-c'}),options,undefined,bad)).status,400);
  assert.equal(rejected,2);
});

test('artifact tools survive discovery, permission removal still applies, and existing order stays stable', () => {
  const names = ['discover_tools','write','bash','artifact','inspect_render','read_image','deliver_file','phone_status','read',...Array.from({length:8},(_,i)=>'extra-'+i)];
  const catalog = names.map(name=>({name,description:name,parameters:{}}));
  for (const mode of ['general','development','design']) {
    const base = toolSnapshot(catalog,mode,new Set()).map(t=>t.name);
    for (const name of names.slice(0,7)) assert.ok(base.includes(name), mode+' '+name);
    const more = toolSnapshot(catalog,mode,new Set(names.slice(-8)),base).map(t=>t.name);
    assert.deepEqual(more.slice(0,base.length),base);
    assert.deepEqual(toolSnapshot(catalog.filter(t=>t.name!=='bash'),mode,new Set(['bash']),more).map(t=>t.name).includes('bash'),false);
  }
});

test('artifact publication confines symlinks; concurrent resumed chunks are written once', async t => {
  const {mkdtemp,mkdir,symlink,rm} = await import('node:fs/promises');
  const {tmpdir} = await import('node:os');
  const {join} = await import('node:path');
  const {artifactTarget,Drafts} = await import('../dist/plugins/hoshino-unified/core.js');
  const root = await mkdtemp(join(tmpdir(),'hoshino-artifact-'));
  t.after(()=>rm(root,{force:true,recursive:true}));
  const workspace=join(root,'workspace'), outside=join(root,'outside');
  await Promise.all([mkdir(workspace),mkdir(outside)]);
  await symlink(outside,join(workspace,'escape'),'dir');
  await assert.rejects(artifactTarget(workspace,'escape/page.html'),/symbolic/);
  await assert.rejects(artifactTarget(workspace,'../outside/page.html'),/inside/);
  assert.equal(await artifactTarget(workspace,'missing/page.html'),join(workspace,'missing/page.html'));
  const drafts = new Drafts(join(workspace,'drafts'));
  const row = await drafts.begin('page.html','html');
  const a = await Promise.all([drafts.append(row.id,0,'<html>'), drafts.append(row.id,0,'<html>')]);
  assert.deepEqual(a.map(r=>r.skipped),[false,true]);
  await assert.rejects(drafts.append(row.id,1,'x'.repeat(512 * 1024 + 1)),/512 KiB/);
  await drafts.append(row.id,1,'<body>fixture</body></html>');
  assert.equal((await drafts.publish(row.id,await artifactTarget(workspace,'page.html'))).meta.published.sha256.length,64);
  assert.equal(await drafts.content(row.id),'<html><body>fixture</body></html>');
});

test('290: adapter, profile and wire agree on a positive half-window output budget', () => {
  for (const [contextLength, maxOutput, window, expected] of [
    [128000, 393216, 128000, 64000], [128000, 128000, 128000, 64000],
    [128001, 90000, 128001, 64000], [128000, 8192, 128000, 8192],
    [undefined, 393216, 128000, 64000], [0, 393216, 128000, 64000],
    [1, 393216, 128000, 64000], [NaN, -2, 128000, 16384],
    [4096, 0, 4096, 2048], [1048576, 393216, 1048576, 393216],
  ]) {
    const id = 'deepseek-flash';
    const entry = Object.freeze({ id, contextLength, maxOutput, webSearchMethod: 'responses:search' });
    const provider = { ...relay, models: [id], metadata: { models: [entry] } };
    const profile = modelProfile(provider, id, 'chat');
    assert.equal(profile.contextWindow, window);
    assert.equal(profile.maxOutput, expected);
    assert.equal(outputBudget(profile, 'artifact', true, 393216), expected);
    const { map } = buildProviderRoutes([provider]);
    for (const route of [map.relay, map['relay--responses']]) {
      assert.equal(route.models[0].contextWindow, window);
      assert.equal(route.models[0].maxTokens, expected);
    }
  }
});

test('290: dsh switch prices mode overrides and small-window headroom before deciding to compact', async () => {
  const { default: Engine } = await import('../dist/plugins/hoshino-context/compaction.js');
  const hooks = []; let priceSwitch;
  const profile = { contextWindow: 4096, maxOutput: 2048 };
  const ctx = {
    reflect: { provide() {} },
    get: key => key === 'androidModelProfile' ? () => profile : undefined,
    on: (key, fn, opts) => {
      if (key === 'agent/pre-step') priceSwitch=fn;
      if (key === 'agent/request') opts?.prepend ? hooks.unshift(fn) : hooks.push(fn);
    },
    sessionProjections:{register:()=>({read:()=>({}),get:()=>({})})},
    tokenMeter: { measure: () => ({ totalTokens: 100 }) },
    llm: { resolveModelInfo: async () => ({
      context: { contextWindow: profile.contextWindow }, defaultMaxTokens: profile.maxOutput,
    }) },
  };
  const engine = new Engine(ctx, { headroomTokens: 4096, maxTokens: 8192, retainRatio: 0.16 });
  const agent = { session: { seq: 0, requestHeader: () => ({ config: { provider: 'relay', model: 'old' } }) } };
  const payload = { agent, signal: new AbortController().signal };
  const propose = maxTokens => hooks.reduceRight((next, fn) => () => fn(payload, next),
    async () => Object.freeze({ provider: 'relay', model: 'new', maxTokens, reasoningEffort: 'high' }))();
  for (const cap of [393216, 0, NaN, 256, undefined]) {
    const result = await propose(cap);
    assert.equal(result.maxTokens ?? profile.maxOutput, cap === 256 ? 256 : 2048);
    assert.equal(result.reasoningEffort, 'high');
    assert.equal(engine.config.modelPolicies[0].headroomTokens, 1024);
  }
  profile.contextWindow = 128000;
  profile.maxOutput = 64000;
  await propose(393216);
  assert.equal(engine.config.modelPolicies[0].headroomTokens, 4096);
  const restored = Object.freeze({ provider: 'relay', model: 'new', maxTokens: 393216 });
  agent.session.requestHeader = () => ({ config: restored });
  assert.equal(await engine.compactIfNeeded(agent, 'pressure', payload.signal), null);
  assert.equal(restored.maxTokens, 393216);
  agent.session.requestHeader = () => ({ config: { provider: 'relay', model: 'old' } });
  ctx.tokenMeter.measure = () => ({ totalTokens: 128000, nodes: [] });
  const nextRoute = await propose(393216);
  await assert.rejects(priceSwitch({...payload,modelSelection:nextRoute},async()=>({kind:'enter',messages:[]})), /no safe compaction range/, 'real pressure still blocks unsafe switches');
});
