import {test} from 'node:test';
import assert from 'node:assert/strict';
import {mkdtemp,mkdir,writeFile,readFile,rm,readdir,symlink,stat} from 'node:fs/promises';
import {tmpdir} from 'node:os';
import {join} from 'node:path';
import {createHash} from 'node:crypto';
import {profile,templates} from '../dist/plugins/hoshino-custom-ai/schema.js';
import {compile} from '../dist/plugins/hoshino-custom-ai/compiler.js';
import {packProfile,unpackProfile} from '../dist/plugins/hoshino-custom-ai/capsule.js';
import {allowed,hiddenTools} from '../dist/plugins/hoshino-custom-ai/mask.js';
import {StudioStore,browse,confinedPath,fingerprint,readMount} from '../dist/plugins/hoshino-custom-ai/store.js';
import {apply} from '../dist/plugins/hoshino-custom-ai/index.js';
import {studioWireStream,allowStudioEncrypted} from '../dist/plugins/android-api/studio-wire.js';
const fresh=()=>structuredClone(templates()[0]);
const temp=async(t)=>{const x=await mkdtemp(join(tmpdir(),'hh-studio-'));t.after(()=>rm(x,{recursive:true,force:true}));return x;};
const one='dee1d237-369c-43a7-8d51-66bbf28d4f66',two='4a400ad9-8920-4bbb-b413-da0ced180965';

test('three real editable templates; six separate axes, lock, reorder, precise additive token budget',()=>{
 assert.equal(templates().length,3);for(const p of templates())assert.deepEqual(profile(p),p);
 const p=fresh(),base=compile(p);for(let i=0;i<6;i++){const q=structuredClone(p);q.radar[i]=99;assert.notEqual(compile(q).prompt,base.prompt);}
 p.layers[1].locked=true;p.layers[1].text='仅保留我写的句子';p.layers.reverse();p.layers.find(l=>l.key==='skills').enabled=false;
 const result=compile(p);assert.equal(result.layers[0].key,'output');assert.equal(result.layers.find(l=>l.key==='persona').text,'仅保留我写的句子');
 assert.equal(result.layers.find(l=>l.key==='skills').tokens,0);assert.equal(result.tokens,result.layers.reduce((n,l)=>n+l.tokens,0));assert.ok(result.preview.length>0);
 assert.throws(()=>profile({...p,radar:[2,4]}));assert.throws(()=>profile({...p,radar:[1,2,3,4,5,101]}));assert.throws(()=>profile({...p,layers:p.layers.map(()=>p.layers[0])}));
});

test('layer permission mask intersection: readable tools only, fail closed unknown, per-dispatch approval and trial denies all',()=>{
 const p=fresh(),all=['read','apply_patch','new_write_tool','mcp__store__remove','phone_device_status','custom_ai_get','bash','subagent','render_interactive_ui'];
 assert.deepEqual(hiddenTools(p,all),['apply_patch','new_write_tool','mcp__store__remove','phone_device_status','bash','subagent']);
 p.capabilities.files='ask';p.capabilities.mcp='read';assert.ok(allowed(p,'edit'));assert.equal(allowed(p,'mcp__store__remove'),false);
 p.capabilities.mcp='auto';assert.ok(allowed(p,'mcp__store__remove'));assert.deepEqual(hiddenTools(p,all,true),all);
});

test('atomic storage keeps only newest 20 rollback snapshots and rejects race/repeated stale edit',async(t)=>{
 const path=await temp(t),s=new StudioStore(path);let p=await s.save(fresh(),0);
 for(let i=0;i<24;i++)p=await s.save({...p,name:'更新 '+i},p.version);
 assert.equal(p.version,25);assert.equal((await s.history(p.id)).length,20);assert.equal((await s.history(p.id)).at(-1),5);
 assert.equal((await s.read(p.id,22)).name,'更新 20');
 const pair=await Promise.allSettled([s.save({...p,name:'一'},25),s.save({...p,name:'二'},25)]);assert.deepEqual(pair.map(x=>x.status).sort(),['fulfilled','rejected']);
 const v=await s.read(p.id);const rolled=await s.save(await s.read(p.id,22),v.version);assert.equal(rolled.version,27);assert.equal(rolled.name,'更新 20');
 await assert.rejects(s.read('../'),/标识/);
});

test('capsule only contains sanitized portable settings; fresh ID, no auto grants, secrets, private mounts, or private transcript',()=>{
 const p=fresh();p.description='api_key: sk-secretkeywhichmustnotleak';p.layers[0].text='Bearer privateCredentialHere';p.capabilities.device='auto';p.capabilities.files='off';p.triggerIds=['secret-trigger'];p.memory='shared';p.mounts=[{path:'note-secret.txt',sha256:'a'.repeat(64)}];p.primary={providerId:'local',modelId:'qwen3:8b'};
 const zip=packProfile(p),q=unpackProfile(zip);assert.notEqual(q.id,p.id);assert.equal(q.version,0);assert.equal(q.memory,'none');assert.deepEqual(q.primary,p.primary);
 assert.deepEqual(q.mounts,[]);assert.deepEqual(q.triggerIds,[]);assert.equal(q.capabilities.device,'off');assert.equal(q.capabilities.files,'off');
 assert.doesNotMatch(JSON.stringify(q),/sk-secret|privateCredential|secret-trigger|note-secret/);
 const modified=Buffer.from(zip);modified[30]=46;assert.throws(()=>unpackProfile(modified));const compressed=Buffer.from(zip);compressed.writeUInt32LE(1<<25,22);assert.throws(()=>unpackProfile(compressed));
 const tail=Buffer.concat([zip,Buffer.from([0,0])]);assert.throws(()=>unpackProfile(tail));assert.throws(()=>unpackProfile(Buffer.alloc(300000)));
});

test('mounts provide actual SHA-256 and bounded UTF-8 excerpts; stale data, links and path escapes rejected',async(t)=>{
 const workspace=await temp(t),sub=join(workspace,'docs');await mkdir(sub);const body='甲'.repeat(7000);
 await writeFile(join(sub,'a.txt'),body);const m=await fingerprint(workspace,'docs/a.txt');assert.equal(m.sha256,createHash('sha256').update(body).digest('hex'));
 const p={...fresh(),mounts:[m]};const first=await readMount(workspace,p,'docs/a.txt',0);const second=await readMount(workspace,p,'docs/a.txt',first.next);assert.equal(first.text+second.text,body);assert.equal(second.more,false);
 p.mounts=[await fingerprint(workspace,'docs')];const nested=await readMount(workspace,p,'docs/a.txt',first.next);assert.equal(nested.text,second.text);
 await assert.rejects(readMount(workspace,p,'docs/a.txt',1),/UTF-8/);await assert.rejects(readMount(workspace,p,'docs/a.txt',9999999),/起点/);
 assert.ok((await browse(workspace,'')).items.some(x=>x.path==='docs'&&x.isDir));await writeFile(join(sub,'a.txt'),'changed');await assert.rejects(readMount(workspace,p,'docs/a.txt',0),/改变/);
 await symlink('/path/that/does/not/exist',join(sub,'gone'));await assert.rejects(confinedPath(workspace,join(sub,'gone','child')));await assert.rejects(fingerprint(workspace,'docs/gone'));await assert.rejects(browse(workspace,'../else'));await assert.rejects(readMount(workspace,p,'docs/else',0));
});

test('wire privacy is request scoped across simultaneous async iterators and ordinary traffic',async()=>{
 const get=(flag)=>studioWireStream(flag,async function*(){await new Promise(r=>setImmediate(r));yield allowStudioEncrypted();});
 const r=await Promise.all([get(false)[Symbol.asyncIterator]().next(),get(true)[Symbol.asyncIterator]().next()]);assert.deepEqual(r.map(x=>x.value),[false,true]);assert.equal(allowStudioEncrypted(),true);
});

async function fixture(t,root){const workspace=join(root,'work');await mkdir(workspace,{recursive:true});let svc,active,approve=false,calls=0,onApprove;
 const hooks=new Map(),events=new Map(),tools=new Map();let prompt;
 const ctx={androidBridge:{bootstrap:{workspace,home:root,selfHome:join(root,'user')},call:async()=>{calls++;if(onApprove)await onApprove();return{approved:approve};}},
  agents:{get:()=>undefined,currentInitiator:()=>active?{id:active}:undefined},on:(n,f)=>events.set(n,f),get:()=>undefined,
  hoshinoStudioIsolation:{ensure:async()=>{const dir=join(workspace,'copy');await mkdir(dir,{recursive:true});return dir;}},
  workingDirectory:{ensure:async()=>workspace},systemPrompt:{section:p=>prompt=p},tools:{definitions:()=>[...tools.keys(),'read','write','bash'].map(name=>({name})),register:t=>tools.set(t.name,t)},
  hoshinoUnified:{tap:(_ctx,n,f)=>hooks.set(n,f)},effect:()=>{},provide:(n,s)=>{if(n==='hoshinoCustomAi')svc=s;},logger:{warn(){}}};
 await apply(ctx);
 return{svc,ctrl:(op,extra={})=>svc.control({op,...extra}),tools,hooks,events,workspace,setActive:id=>active=id,prompt:()=>prompt.text({agent:active?{id:active}:undefined}),setApproval(v){approve=v;},duringApproval(fn){onApprove=fn;},calls:()=>calls};
}

test('native owner actions and actual registered model tools: manual diff approval and refusal never silently change config',async(t)=>{
 const root=await temp(t),f=await fixture(t,root);let p=(await f.ctrl('save',{profile:fresh(),expected:0})).profile;
 await f.ctrl('bind',{id:p.id,sessionId:one});f.setActive(one);assert.match(f.prompt(),/责任编辑/);
 const tool=f.tools.get('custom_ai_propose_patch'),path=join(root,'user','custom-agents',p.id,'profile.json'),before=await readFile(path);
 const exec={agent:{id:one}};const prop=JSON.parse(await tool.execute({patch:{name:'新名字'}},exec));
 assert.deepEqual(await readFile(path),before);await f.ctrl('decide',{id:p.id,key:prop.key,accept:false});assert.deepEqual(await readFile(path),before);
 const prop2=JSON.parse(await tool.execute({patch:{name:'已核对'}},exec));await f.ctrl('decide',{id:p.id,key:prop2.key,accept:true});assert.equal((await f.ctrl('get',{id:p.id})).profile.name,'已核对');await assert.rejects(f.ctrl('decide',{id:p.id,key:prop2.key,accept:true}));
 await assert.rejects(tool.execute({patch:{capabilities:{files:'auto'}}},exec));assert.ok(!f.tools.has('custom_ai_save')&&!f.tools.has('custom_ai_approve'));
 assert.deepEqual(tool.parameters.properties.patch.additionalProperties,false);
 const source=f.tools.get('custom_ai_list');assert.match(await source.execute({},exec),/已核对/);
 assert.equal(allowed(p,'custom_ai_propose_patch'),true,'proposing a diff is not a profile edit');
 const k='scoped-knowledge.txt';await writeFile(join(f.workspace,k),'real mounted content');
 const {mount}=await f.ctrl('fingerprint',{path:k});p=(await f.ctrl('get',{id:p.id})).profile;
 await f.ctrl('save',{profile:{...p,mounts:[mount]},expected:p.version});
 const read=f.tools.get('custom_ai_read_knowledge'),input={agent:{id:one,session:{header:{}}},name:read.name,arguments:{path:k}};
 const admitted=await f.hooks.get('tools/pre-execute')(input,async()=>({kind:'ok',result:await read.execute(input.arguments,input)}));
 assert.equal(admitted.kind,'ok');assert.equal(JSON.parse(admitted.result).text,'real mounted content');
 await writeFile(join(f.workspace,k),'unapproved replacement');await assert.rejects(read.execute(input.arguments,input),/改变/);
});

test('private/public, isolation, orange, original approval denial, unknown tools and rebooted trial are fail closed',async(t)=>{
 const root=await temp(t),f=await fixture(t,root);let p=fresh();p.memory='private';p.capabilities.files='ask';p.isolated=true;p=(await f.ctrl('save',{profile:p,expected:0})).profile;
 await f.ctrl('set_memory',{id:p.id,text:'PRIVATE_test_does_not_cross'});await f.ctrl('bind',{id:p.id,sessionId:one});f.setActive(one);assert.match(f.prompt(),/PRIVATE_test/);
 const before=f.hooks.get('tools/pre-execute'),exec=(id,tool,args)=>({agent:{id,session:{header:{}}},name:tool,arguments:args,signal:AbortSignal.timeout(2000)});let downstream=0;
 const original=async()=>{downstream++;return{kind:'deny',reason:'original approval denied'}};
 assert.equal((await before(exec(one,'write',{file_path:'original.txt'}),original)).kind,'deny');assert.equal(downstream,0);assert.equal(f.calls(),0);
 assert.equal((await before(exec(one,'write',{file_path:join(f.workspace,'copy','safe.txt')}),original)).kind,'deny');assert.equal(f.calls(),1);assert.equal(downstream,0);
 f.setApproval(true);assert.equal((await before(exec(one,'write',{file_path:join(f.workspace,'copy','safe.txt')}),original)).reason,'original approval denied');assert.equal(downstream,1);
 await before(exec(one,'bash',{}),original);assert.equal(downstream,1);
 await f.ctrl('bind',{id:p.id,sessionId:two,publicOnly:true});f.setActive(two);assert.doesNotMatch(f.prompt(),/PRIVATE_test/);assert.equal((await before(exec(two,'read',{file_path:'a'}),original)).kind,'deny');assert.equal(downstream,1);
 await f.ctrl('bind_trial',{profile:p,sessionId:two});f.setActive(two);assert.doesNotMatch(f.prompt(),/PRIVATE_test/);
 const g=await fixture(t,root);g.setActive(one);assert.match(g.prompt(),/PRIVATE_test/);g.setActive(two);assert.equal(g.prompt(),'');let called=false;await g.hooks.get('tools/pre-execute')(exec(two,'read',{file_path:'a'}),async()=>{called=true;});assert.equal(called,false);
 await f.ctrl('bind',{id:p.id,sessionId:two,background:true});f.setActive(two);assert.doesNotMatch(f.prompt(),/PRIVATE_test/);
 assert.equal((await before(exec(two,'read',{file_path:'a'}),original)).kind,'deny');
 assert.equal((await f.ctrl('card_allowed',{sessionId:two,tool:'phone_device_status'})).allowed,false);
 assert.equal((await f.ctrl('card_allowed',{sessionId:one,tool:'phone_device_status'})).allowed,false);
 assert.equal((await f.ctrl('card_allowed',{sessionId:one,tool:'audio_master_status'})).allowed,true);
 assert.equal((await f.ctrl('card_allowed',{sessionId:one,tool:'audio_master_switch_profile'})).allowed,false);
 const probe=await f.ctrl('for_trigger',{triggerId:'absent'});assert.equal(probe.profile,null);
});

test('approval response cannot change memory after owner rebound same role into restricted group scope',async t=>{
 const root=await temp(t),f=await fixture(t,root);const p=(await f.ctrl('save',{profile:{...fresh(),memory:'private',capabilities:{...fresh().capabilities,plugins:'ask'}},expected:0})).profile;
 await f.ctrl('bind',{id:p.id,sessionId:one});f.setApproval(true);f.duringApproval(()=>f.ctrl('bind',{id:p.id,sessionId:one,publicOnly:true}));
 const m=f.tools.get('custom_ai_memory');await assert.rejects(m.execute({op:'append',note:'不要写入'},{agent:{id:one}}),/未保存/);
 assert.equal((await f.ctrl('get_memory',{id:p.id})).text,'');
});
