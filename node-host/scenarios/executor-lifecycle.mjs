import test from 'node:test';
import assert from 'node:assert/strict';
import { setTimeout as wait } from 'node:timers/promises';
import { CodexAppServer } from '../dist/plugins/hoshino-unified/codex.js';
import { fixture } from './executor-protocol.mjs';

const hooks = { approve: async () => false, progress() {} };
function manualServer() {
  const links = [];
  const app = new CodexAppServer('/local', '/w', 5000, () => {
    const link = {
      sent: [], onLine(f) { this.line = m => f(JSON.stringify(m)); },
      onClose(f) { this.drop = f; }, close() { this.drop('offline'); },
      send(s) { this.sent.push(JSON.parse(s)); },
      hello() { this.line({ id: this.sent[0].id, result: { userAgent: 'codex/0.163.0' } }); },
    };
    links.push(link);
    return link;
  });
  return { app, links };
}

test('concurrent connects share initialize and stale failure cannot close a replacement', async () => {
  const { app, links } = manualServer();
  const first = app.connect(hooks), second = app.connect(hooks);
  assert.equal(app.connected, false);
  assert.equal(links[0].sent.length, 1);
  links[0].drop('reset');
  const fresh = app.connect(hooks);
  links[1].hello();
  await Promise.all([assert.rejects(first, /reset/), assert.rejects(second, /reset/)]);
  assert.equal((await fresh).userAgent, 'codex/0.163.0');
  assert.equal(app.connected, true);
  app.close();
  assert.equal(app.serverInfo, undefined);
});

test('old async approval and remaining batch cannot be delivered to the new connection', async () => {
  const { app, links } = manualServer();
  const answer = Promise.withResolvers();
  const first = app.connect({ ...hooks, approve: () => answer.promise });
  links[0].hello(); await first;
  links[0].line([{ id: 55, method: 'item/fileChange/requestApproval' }, { id: null, error: { message: 'stale' } }]);
  app.close();
  const next = app.connect(hooks);
  answer.resolve(true);
  await wait(2);
  links[1].hello(); await next;
  assert.deepEqual(links[1].sent.map(m => m.method), ['initialize', 'initialized']);
  app.close();
});

test('send failure frees pending slot and failed delegated turn removes listener and abort hook', async () => {
  const { app, links } = manualServer();
  const first = app.connect(hooks); links[0].hello(); await first;
  const controller = new AbortController();
  links[0].send = () => { throw Error('send failed'); };
  await assert.rejects(app.runTurn('go', hooks, { threadId: 'th', signal: controller.signal }), /send failed/);
  assert.equal(app.pending.size, 0);
  assert.equal(app.listeners.size, 0);
  controller.abort();
  app.close();
});

test('B stops while waiting for initialize, without waiting for server deadlines', async () => {
  for (const abort of [true, false]) {
    const { app } = manualServer();
    const controller = new AbortController();
    const job = app.drive('go', { signal: controller.signal, tools: [], progress() {}, timeoutMs: 40 });
    if (abort) controller.abort();
    const keepAlive = setTimeout(() => app.close(), 1000);
    try { await assert.rejects(job, abort ? /中止/ : /回合超时/); }
    finally { clearTimeout(keepAlive); }
    assert.equal(app.pending.size, 0);
    assert.equal(app.connected, false);
  }
});

test('B refuses unscoped approval during startup and revokes before the next tool call', async () => {
  const { app, links } = manualServer();
  const job = app.drive('go', { signal: new AbortController().signal, tools: [], progress() {} });
  links[0].line({ id: 7, method: 'execCommandApproval', params: {} });
  await assert.rejects(job, { code: 'APPROVAL_FORCED' });
  assert.equal(links[0].sent.at(-1).error.code, -32601);
  const f = fixture(), active = f.start();
  await f.ready();
  f.call(7, { turnId: undefined }, 'item/permissions/requestApproval');
  f.call(8);
  await assert.rejects(active, { code: 'APPROVAL_FORCED' });
  assert.equal(f.executed.length, 0);
});

test('B consumes turn/start and immediate delta + completion in the same read', async () => {
  const { app, links } = manualServer();
  const job = app.drive('go', { signal: new AbortController().signal, tools: [], progress() {}, timeoutMs: 500 });
  const t = links[0];
  t.hello();
  await wait(2);
  t.line({ id: t.sent.at(-1).id, result: { thread: { id: 'th' }, approvalPolicy: 'never' } });
  await wait(2);
  t.line({ id: t.sent.at(-1).id, result: { turn: { id: 'tu' } } });
  t.line({ method: 'item/agentMessage/delta', params: { threadId: 'th', turnId: 'tu', delta: 'ok' } });
  t.line({ method: 'turn/completed', params: { threadId: 'th', turn: { id: 'tu', status: 'completed' } } });
  assert.equal((await job).message, 'ok');
});

test('initialize drops only the offending field, dual fallback and failed archive are visible', async () => {
  const {app,links}=manualServer();
  const probe=app.probe();
  const t=links[0];
  const reply=async payload=>{t.line({id:t.sent.at(-1).id,...payload}); await wait(1);};
  await reply({error:{code:-32602,message:'unknown field capabilities, expected jsonrpc'}});
  assert.equal(t.sent[1].jsonrpc,'2.0');
  assert.equal(t.sent[1].params.capabilities,undefined);
  await reply({error:{code:-32600,message:'unknown field "jsonrpc"'}});
  assert.equal(t.sent[2].jsonrpc,undefined);
  await reply({result:{userAgent:'codex/0.163.0'}});
  await reply({error:{code:-32602,message:'unknown field ephemeral'}});
  await reply({result:{thread:{id:'persistent'},approvalPolicy:'never'}});
  assert.equal(t.sent.at(-1).method,'thread/archive');
  await reply({error:{code:-32601,message:'not supported'}});
  const result=await probe;
  assert.equal(result.ok,false);
  assert.match(result.reason,/persistent.*归档被拒绝/);
  assert.doesNotMatch(result.checks[1].detail,/experimentalApi/);
});

test('legacy delegation Stop before handshake cannot dispatch, delayed startup interrupts under never',async()=>{
  for(const early of [true,false]){
    const {app,links}=manualServer(), c=new AbortController();
    const job=app.runTurn('go',{...hooks,noApproval:true},{signal:c.signal,threadId:'th'});
    const t=links[0];
    if(early){
      c.abort(); await assert.rejects(job);
      assert.equal(t.sent.length,1);
    }else{
      t.hello(); await wait(1);
      assert.equal(t.sent.at(-1).method,'thread/resume');
      assert.equal(t.sent.at(-1).params.approvalPolicy,'never');
      t.line({id:t.sent.at(-1).id,result:{thread:{id:'th'},approvalPolicy:'never'}});
      await wait(1);
      c.abort();
      t.line({id:t.sent.at(-1).id,result:{turn:{id:'tu'}}});
      await assert.rejects(job,/Cancelled/);
      assert.equal(t.sent.at(-1).method,'turn/interrupt');
      assert.equal(t.sent.at(-1).params.turnId,'tu');
    }
    app.close();
  }
});

test('legacy never rejects forced policy before starting a turn and ignores late unnumbered errors',async()=>{
  const {app,links}=manualServer();
  const job=app.runTurn('go',{...hooks,noApproval:true});
  const t=links[0];
  t.hello(); await wait(1);
  assert.equal(t.sent.at(-1).params.approvalPolicy,'never');
  t.line({id:null,error:{message:'unrelated'}});
  t.line({id:t.sent.at(-1).id,result:{approvalPolicy:'on-request',thread:{id:'th'}}});
  await assert.rejects(job,{code:'APPROVAL_FORCED'});
  assert.equal(t.sent.at(-1).method,'thread/start');
  app.close();
});

test('a forbidden request anywhere in a batch preempts tools and never echoes policy or method secrets',async()=>{
  const secret=crypto.randomUUID();
  const f=fixture({execute:()=>new Promise(()=>{})}), job=f.start();
  await f.ready();
  f.send([
    {id:80,method:'item/tool/call',params:{threadId:'th',turnId:'tu',tool:'phone_tap',arguments:{x:1},callId:'slow'}},
    {id:81,method:'requestApproval/'+secret,params:{}}
  ]);
  f.call(82);
  await assert.rejects(job,e=>e.code==='APPROVAL_FORCED'&&!e.message.includes(secret));
  assert.equal(f.sent.find(m=>m.id===81).error.code,-32601);
  assert.equal(f.sent.some(m=>m.id===82),false);
  for(const threadId of [undefined,'th']){
    await assert.rejects(fixture({policy:secret,threadId}).start(),e=>e.code==='APPROVAL_FORCED'&&!e.message.includes(secret));
  }
});

test('startup notice before/after Stop identifies an interrupt only, even without the RPC response',async()=>{
  for(const legacy of [true,false])for(const before of [true,false]){
    const {app,links}=manualServer(),c=new AbortController();
    const opts={signal:c.signal,tools:[],progress(){}};
    const job=legacy?app.runTurn('go',{...hooks,noApproval:true},opts):app.drive('go',opts);
    const t=links[0];t.hello();await wait(2);
    t.line({id:t.sent.at(-1).id,result:{thread:{id:'th',turns:[{id:'old'}]},approvalPolicy:'never'}});
    await wait(2);
    assert.equal(t.sent.at(-1).method,'turn/start');
    const notify=(threadId,id)=>t.line({method:'turn/started',params:{threadId,turn:{id}}});
    notify('other','wrong');notify('th','old');
    if(before)notify('th','new');
    assert.equal(app.turnId,undefined);
    c.abort();
    notify('th','new');notify('th','new');
    await assert.rejects(job);
    assert.deepEqual(t.sent.filter(m=>m.method==='turn/interrupt').map(m=>m.params),[{threadId:'th',turnId:'new'}]);
    app.close();
  }
});

test('active B tool outlives idle interval, idle connection still reclaimed',async()=>{
  const deferred=Promise.withResolvers();
  const f=fixture({execute:()=>deferred.promise});
  f.app.idleMs=25;
  const job=f.start();
  await f.ready();
  f.call(50);
  await wait(80);
  assert.ok(f.app.connected);
  deferred.resolve({success:true,contentItems:[]});
  await wait(3);
  assert.ok(f.sent.find(m=>m.id===50).result.success);
  f.finish();await job;
  const idle=fixture();
  idle.app.idleMs=25;
  await idle.app.connect(hooks);
  await wait(80);
  assert.equal(idle.app.connected,false);
});
