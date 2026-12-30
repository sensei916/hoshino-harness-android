import {test} from 'node:test';import assert from 'node:assert/strict';
import {mkdtemp,writeFile,rm,readFile} from 'node:fs/promises';import {tmpdir} from 'node:os';import {join} from 'node:path';import {createServer} from 'node:http';
import {DeliveryLedger,matrix,domainsFor} from '../dist/plugins/hoshino-delivery-gate/engine.js';
import {ownedApi,verifyLocal} from '../dist/plugins/hoshino-delivery-gate/validators.js';
import {apply} from '../dist/plugins/hoshino-delivery-gate/index.js';
import {inspect} from '../dist/plugins/hoshino-code-intel/intel.js';
import {ground} from '../dist/plugins/hoshino-outcome/grounding.js';
const fixture=async t=>{const root=await mkdtemp(join(tmpdir(),'delivery271-'));t.after(()=>rm(root,{recursive:true,force:true}));return root;};
test('frontend + backend union; chats skip; first HTML or Android write establishes task despite vague human text',()=>{
 assert.deepEqual(domainsFor('你好',[]),[]);assert.deepEqual(domainsFor('做一个全栈网站',[]).sort(),['api','web']);assert.deepEqual(domainsFor('弄好',['web/a.htm']),['web']);assert.deepEqual(domainsFor('go',['app/Main.kt']),['android']);assert.deepEqual(domainsFor('写研究报告',[]),['research']);
});
test('freshness: concurrent mutation invalidates old proof + late worker; cannot mint a matching receipt; latest failure wins',()=>{
 const l=new DeliveryLedger,t=l.begin('s',1,'/p','/p/a.html');for(const k of matrix.web)assert.equal(l.record(t,k,true,'observed'),true);
 assert.equal(l.decide('s',1,['web']).state,'PASS');assert.equal(l.record({...t},'static',true,'fake'),false);
 l.dirty();assert.equal(l.record(t,'static',true,'stale'),false);assert.equal(l.decide('s',1,['web']).state,'REPAIR');
 const t2=l.begin('s',1,'/p');assert.equal(l.record(t2,'static',false,'x.ts:3:2 bad type'),true);assert.match(l.decide('s',1,['web']).issues[0],/x.ts:3/);
 const t3=l.begin('s',1,'/q');assert.equal(l.record(t2,'static',true,'wrong subject'),false);l.begin('s',2);assert.equal(l.record(t3,'static',true,'old turn'),false);
});
test('3 repair attempts, repeated hash changes strategy; research limit 2; absent permission blocks immediately',()=>{
 const l=new DeliveryLedger;l.begin('a',3,'/a');const check=()=>l.decide('a',3,['web']);
 assert.equal(check().changeStrategy,false);assert.equal(check().changeStrategy,true);assert.equal(check().state,'REPAIR');assert.equal(check().state,'BLOCK');assert.equal(check().attempt,3);
 for(let i=0;i<2;i++)assert.equal(l.decide('r',9,['research']).state,'REPAIR');assert.equal(l.decide('r',9,['research']).state,'BLOCK');assert.equal(l.decide('m',9,['android'],true).attempt,0);
});
const suite={health:{path:'/health',status:200},normal:{path:'/v?id=A',status:200,json:{field:'id',equals:'A'}},invalid:{path:'/v?id=',status:400},boundary:{path:'/v?id=0',status:200,json:{field:'id',equals:'0'}}};
function api(bad){return createServer((q,r)=>{const url=new URL(q.url,'http://127.0.0.1'),id=url.searchParams.get('id');
 if(url.pathname==='/health')return r.writeHead(200).end('up');if(id==='')return r.writeHead(bad?500:400).end('invalid');r.writeHead(200,{'content-type':'application/json'}).end(JSON.stringify({id}));});}
test('fresh local API: genuine 500 blocks; fixed handler passes normal, invalid, boundary; no listener left',async()=>{
 for(const bad of [true,false]){const r={},s=api(bad);await ownedApi(s,suite,(k,ok,detail)=>r[k]={ok,detail},AbortSignal.timeout(4000));
 assert.equal(r['cold-start'].ok,true);assert.equal(r['api-normal'].ok,true);assert.equal(r['api-invalid'].ok,!bad);assert.equal(r['api-boundary'].ok,true);
 if(bad)assert.match(r['api-invalid'].detail,/expected HTTP 400, got 500/);assert.equal(r.cleanup.ok,true);assert.equal(s.listening,false);}
});
test('static Web actually serves selected bytes on ephemeral loopback; no fabricated visual/interaction proof',async t=>{
 const root=await fixture(t);await writeFile(join(root,'index.html'),'<!DOCTYPE html><html><body>ok</body><script>const sample = 1;</script></html>');
 const r={};await verifyLocal(root,['web'],'index.html',{inspect},(k,ok,d)=>r[k]={ok,d},AbortSignal.timeout(10000));assert.equal(r.static.ok,true);assert.equal(r.server.ok,true);assert.match(r.server.d,/HTTP 200.+sha256=/);assert.equal(r.desktop,undefined);assert.equal(r.telemetry,undefined);
 await writeFile(join(root,'index.html'),'<html><script>const !! =</script></html>');await verifyLocal(root,['web'],'index.html',{inspect},(k,ok,d)=>r[k]={ok,d},AbortSignal.timeout(10000));assert.equal(r.static.ok,false);
});
async function ctxOf(t,human){
 const root=await fixture(t),handlers={},notices=[],steers=[],tools={};
 const events=[{type:'turn/start',data:{turn:1}},{type:'user/message',data:{source:{kind:'user'},content:[{type:'text',text:human}]}}];
 const a={id:'S1',session:{get seq(){return events.length},eventAt:i=>events[i]},steer:m=>steers.push(m)};
 const ctx={androidBridge:{bootstrap:{workspace:root}},workingDirectory:{ensure:async()=>root},hoshinoContext:{notify:(_b,_s,k,msg,o)=>notices.push({k,msg,o})},hoshinoGrounding:ground,hoshinoCodeIntel:{inspect},
 hoshinoUnified:{tap:(_,s,fn)=>{handlers[s]=fn},component:()=>()=>{}},tools:{register:d=>{tools[d.name]=d}},provide:(k,v)=>ctx[k]=v,effect:()=>{},get:()=>undefined};
 apply(ctx);const stop=()=>handlers['agent/turn-stopping']({agent:a,turn:1,signal:AbortSignal.timeout(12000)});
 const say=s=>events.push({type:'assistant/message',data:{message:{content:[{type:'text',text:s}]}}});return {ctx,a,stop,say,root,events,steers,notices,handlers,tools};
}
test('real turn-stopping integration: compiler failure steers, same defect forces strategy change, exhausted BLOCK published once, corrected TS passes static but cannot fake backend proofs',async t=>{
 const {ctx,a,stop,say,root,steers,notices,handlers}=await ctxOf(t,'修复后端 API 服务');await writeFile(join(root,'server.ts'),'export const port: string = 5;');await writeFile(join(root,'package.json'),'{"name":"test","dependencies":{}}');say('我已经全部通过了');
 await stop();assert.equal(steers.length,1);assert.match(steers.at(-1).content[0].text,/TS2322/);await stop();assert.match(steers.at(-1).content[0].text,/换一种/);await stop();await stop();await stop();assert.equal(notices.length,1);assert.match(notices[0].msg,/TS2322/);assert.equal(ctx.hoshinoDeliveryGate.snapshot(a).status.state,'BLOCK');
 const old=steers.length;ctx.hoshinoDeliveryGate.record(ctx.hoshinoDeliveryGate.begin(a),'api-invalid',false,'different error after exhaustion');await stop();assert.equal(steers.length,old);assert.equal(notices.length,1);
 await writeFile(join(root,'server.ts'),'export const port: number = 5;');await handlers['tools/post-execute']({name:'edit',arguments:{file_path:'server.ts'}},{},async()=>({}));
 await ctx.hoshinoDeliveryGate.verifyApprovedApi(a,root,api(false),suite,AbortSignal.timeout(4000));await stop();assert.equal(ctx.hoshinoDeliveryGate.snapshot(a).status.state,'PASS');
});
test('research: claims without references block, real read plus exact file/numeric evidence clears; discussion-only squad never steers',async t=>{
 const {ctx,a,stop,say,events,steers}=await ctxOf(t,'写一份研究报告');say('见 `server.ts`，延迟 321ms。');await stop();assert.match(steers[0].content[0].text,/No source/);
 events.push({type:'tool/call',data:{callId:'1',name:'read',arguments:'{"file_path":"trace.log"}'}},{type:'tool/result',data:{message:{toolCallId:'1',content:[{type:'text',text:'server.ts measured = 321ms'}]}}});await stop();assert.equal(ctx.hoshinoDeliveryGate.snapshot(a).status.state,'PASS');
 ctx.get=()=>({locked:()=>true});say('依据不存在的证据得出 999ms。');const n=steers.length;await stop();assert.equal(steers.length,n);
});

test('sibling page cannot satisfy the delivery: screenshots both before and after target binding require canonical edited entry',async t=>{
 const {ctx,a,stop,say,root,events}=await ctxOf(t,'修复前端 target.html');const page='<!doctype html><html><body>Hello</body></html>';
 await writeFile(join(root,'target.html'),page);await writeFile(join(root,'sibling.html'),page);
 events.push({type:'tool/call',data:{callId:'w',name:'write',arguments:JSON.stringify({file_path:'target.html'})}},{type:'tool/result',data:{message:{toolCallId:'w',content:[{type:'text',text:'OK'}]}}});say('完成');
 const svc=ctx.hoshinoDeliveryGate,bad=svc.begin(a,root,join(root,'sibling.html'));
 const visual=['desktop','mobile','telemetry','interaction'];for(const k of visual)assert.equal(svc.record(bad,k,true,'real sibling capture'),true);
 await stop();assert.equal(svc.snapshot(a).status.state,'REPAIR');assert.equal(svc.snapshot(a).proof.desktop,undefined);
 assert.equal(svc.record(bad,'desktop',true,'captured wrong sibling again'),false);assert.equal(svc.record(svc.begin(a,root),'mobile',true,'omitted file'),false);
 assert.throws(()=>svc.begin(a,root,join(root,'sub/sibling.html')),/parent directory/);
 const good=svc.begin(a,root,join(root,'target.html'));for(const k of visual)assert.equal(svc.record(good,k,true,'correct target observation'),true);
 await stop();assert.equal(svc.snapshot(a).status.state,'REPAIR','v1 screenshots cannot stand in for v2 animation and three viewports');
 for(const k of matrix.web.slice(2))assert.equal(svc.record(good,k,true,'fixture on exact target'),true);
 await stop();assert.equal(svc.snapshot(a).status.state,'PASS');assert.equal(svc.snapshot(a).proof.desktop.source,join(root,'target.html'));
});
