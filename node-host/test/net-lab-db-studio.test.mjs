import test from 'node:test';
import assert from 'node:assert/strict';
import {once} from 'node:events';
import {connect} from 'node:net';
import {createRequire} from 'node:module';
import {join} from 'node:path';
import {mkdtemp,rm,writeFile} from 'node:fs/promises';
import {tmpdir} from 'node:os';
import {Backend} from '../dist/plugins/hoshino-backend-debug/runner.js';
import {StudioRuntime} from '../dist/plugins/hoshino-unified/studio.js';
import {redact} from '../dist/plugins/hoshino-token-diet/rtk.js';
import {NetLab} from '../dist/plugins/hoshino-net-lab/lab.js';
import {Trace,frames,validPath} from '../dist/plugins/hoshino-net-lab/trace.js';
import {local} from '../dist/plugins/hoshino-net-lab/channels.js';
const WS=createRequire(import.meta.url)('ws');
const sid='engine',signal=()=>AbortSignal.timeout(15000);
function setup(t){
  const backend=new Backend(new StudioRuntime(),redact),lab=new NetLab(backend,redact);
  t.after(async()=>{await lab.close();await backend.dispose();});
  const mock=(mode='http1',p=[{fault:'ok'}])=>lab.start(sid,mode,p);
  const forward=(m)=>lab.start(sid,m.mode,[{fault:'ok'}],{mock:m.id});
  return {backend,lab,mock,forward};
}
const post=(port,body,mode='http1',type='application/json',path='/v1/tasks/1482')=>
  local(port,{method:'POST',protocol:mode,type,body:Buffer.from(body),path},signal());

test('工作区自有服务，先显式绑定、私密字段不落盘，生成的 service_probe 可运行',async t=>{
  const {lab,backend,mock}=setup(t);
  const root=await mkdtemp(join(tmpdir(),'netlab-'));t.after(()=>rm(root,{force:true,recursive:true}));
  await writeFile(join(root,'service.mjs'),[
    "import {createServer} from 'node:http';",
    "createServer(async(req,res)=>{let b='';for await(const v of req)b+=v;",
    "res.writeHead(req.url==='/health'?200:201,{'Content-Type':'application/json','set-cookie':'sample=unused'});",
    "res.end(JSON.stringify({ok:!req.headers.authorization&&!req.headers.cookie,data:{count:1,private:'not-stored'},echo:b}));",
    "}).listen(Number(process.env.PORT),process.env.HOST);"
  ].join('\n'));
  const svc=await backend.launch(root,sid,{entry:'service.mjs'},signal());
  await assert.rejects(lab.start('other','http1',[{fault:'ok'}],{service:svc.id}));
  await assert.rejects(lab.start(sid,'http1',[{fault:'ok'}],{service:'http://127.0.0.1:1'}));
  const src=await lab.start(sid,'http1',[{fault:'ok'}],{service:svc.id});
  const body={title:'不应出现在报告里',token:'dummy-only',count:3,location:'住址示例',description:'a'.repeat(13000)};
  const raw=JSON.stringify(body);
  const r=await fetch(src.origin+'/v1/items/81934?code=private-query',{method:'POST',body:raw,
    headers:{'content-type':'application/json',authorization:'Bearer example-only-placeholder',cookie:'demo=discard'}});
  assert.equal(r.status,201);assert.equal((await r.json()).ok,true);
  assert.equal(r.headers.get('set-cookie'),null);
  const report=lab.report(sid,src.id);
  assert.equal(report.api.openapi,'3.1.0');
  const set=report.api.paths['/v1/items/{arg3}'].post;
  assert.equal(set.requestBody.content['application/json'].schema.properties.count.type,'integer');
  assert.equal(set.responses['201'].content['application/json'].schema.type,'object');
  assert.equal(report.curl.length,1);assert.match(report.curl[0],/127\.0\.0\.1:\$PORT\/v1\/items\/1/);
  assert.doesNotMatch(JSON.stringify(report),/不应出现在报告里|dummy-only|住址示例|token|Bearer|discard|81934|private-query|not-stored|sample=unused/);
  const item=report.service_probe[0];const result=await backend.probe(sid,svc.id,item,signal());assert.equal(result.pass,true);
  t.diagnostic(JSON.stringify({raw:report.rawBytes,summary:report.summaryBytes,commands:report.curl.length}));
  assert.throws(()=>lab.report('other',src.id));
  const m=await mock();
  assert.equal((await lab.replay(sid,src.id,1,m.id,signal())).status,200);
  assert.equal(lab.report(sid,m.id).records[0].input.properties.title.type,'string');
  await assert.rejects(lab.replay(sid,src.id,1,src.id,signal()));
  await backend.stop(sid,svc.id);
  assert.equal((await post(src.port,'{}')).status,502);
});
test('真实 HTTP/2 和 gRPC 消息边界，包含分片、空消息、异常长度与合成回放',async t=>{
  const {lab,mock,forward}=setup(t),h=await mock('h2'),p=await forward(h);
  assert.equal((await post(p.port,'{"count":3}','h2')).status,200);
  const frame=Buffer.concat([Buffer.from([0,0,0,0,4]),Buffer.from('demo'),Buffer.alloc(5)]);
  const result=await post(p.port,frame,'grpc','application/grpc','/example.Test/Ping');
  assert.equal(result.status,200);assert.equal(result.grpc,'0');
  assert.deepEqual(frames(result.body),[{size:0,compressed:false}]);
  const report=lab.report(sid,p.id);
  assert.equal(report.seen,2);assert.deepEqual(report.protocols,{h2:1,grpc:1});
  const row=report.records[1];
  assert.equal(row.sent.length,2);assert.equal(row.sent[0].size,4);
  assert.equal(row.grpcStatus,'0');assert.ok(row.valid);assert.ok(!JSON.stringify(report).includes('demo'));
  const again=await lab.replay(sid,p.id,2,h.id,signal());assert.equal(again.valid,true);assert.equal(again.grpcStatus,'0');
  assert.throws(()=>frames(frame.subarray(0,7)));
  assert.equal((await post(h.port,[0,0,0,0,5],'grpc','application/grpc')).status,400);
  assert.equal(lab.report(sid,h.id).records.at(-1).valid,false);
});
test('WebSocket 文本和二进制流仅保留长度和方向，重放时使用合成内容',async t=>{
  const {lab,mock,forward}=setup(t),m=await mock(),p=await forward(m);
  const socket=new WS(p.origin.replace('http:','ws:')+'/ws?token=unused');
  socket.on('error',()=>{});t.after(()=>socket.terminate());
  await once(socket,'open',{signal:signal()});
  for(const data of ['private-case',Buffer.from([4,5,6])]){
    const result=once(socket,'message',{signal:signal()});socket.send(data);
    const [msg]=await result;assert.equal(JSON.parse(msg).bytes,data.length);
  }
  const report=lab.report(sid,p.id);
  assert.equal(report.seen,4);assert.equal(report.records[2].sent[0].type,'binary');
  assert.doesNotMatch(JSON.stringify(report),/private-case|unused/);
  assert.equal((await lab.replay(sid,p.id,1,m.id,signal())).status,101);
  await lab.close(sid,m.id);assert.equal(lab.status(sid).entries.length,0);
  if(socket.readyState!==WS.CLOSED)await once(socket,'close',{signal:signal()});
});
test('故障序列具备延迟、429、502、503、截断 JSON 与掉线；关闭后端口不再可用',async t=>{
  const {lab,mock}=setup(t);
  const m=await mock('http1',['429','502','503','malformed','drop','ok'].map((fault,i)=>({fault,latencyMs:i?0:60})));
  const start=performance.now();const one=await post(m.port,'{}');assert.equal(one.status,429);
  assert.ok(performance.now()-start>=50);assert.equal((await post(m.port,'{}')).status,502);
  assert.equal((await post(m.port,'{}')).status,503);
  const broken=await post(m.port,'{}');assert.throws(()=>JSON.parse(broken.body.toString()));
  await assert.rejects(post(m.port,'{}'));assert.equal((await post(m.port,'{}')).status,200);
  const report=lab.report(sid,m.id);
  assert.equal(report.records[3].valid,false);assert.deepEqual(report.records.map(s=>s.status),[429,502,503,200,0,200]);
  assert.equal((await fetch(m.origin,{headers:{origin:'https://example.invalid'}})).status,403);
  assert.equal(lab.status('other').entries.length,0);
  await assert.rejects(lab.start(sid,'http1',[{fault:'other'}]));
  await assert.rejects(lab.start(sid,'http1',[{fault:'ok',latencyMs:-1}]));
  await lab.close(sid,m.id);
  await assert.rejects(once(connect(m.port,'127.0.0.1'),'connect'));
});
test('只保留九十六条结构记录，未知路由不进入命令',()=>{
  const trace=new Trace(redact);
  for(const p of ['https://example.invalid','//example','/a/../b','/c%0D','/q#x'])assert.equal(validPath(p),false);
  for(let i=0;i<140;i++)trace.append({method:'GET',status:200,protocol:'http1',ms:i,requestBytes:0,responseBytes:0},
    '/secret-text/$mydata/'+i);
  const out=trace.report(undefined,0);assert.equal(out.seen,140);assert.equal(out.retained,96);
  assert.doesNotMatch(out.curl.join(' '),/mydata|secret-text/);assert.throws(()=>trace.get(1));
});

import {readFile,symlink,link} from 'node:fs/promises';
import {DbStudio} from '../dist/plugins/hoshino-db-studio/studio.js';
import {plan,compose} from '../dist/plugins/hoshino-db-studio/sqlite.js';
import {makeSample,tools,services} from '../fixtures/db-test.mjs';
import {kernel,until} from '../fixtures/m45.mjs';

const change={kind:'create_index',table:'book',column:'author_id'};
const query={table:'book',filter:{column:'author_id',op:'eq'},columns:['id','title'],limit:25};
const safe=v=>assert.doesNotMatch(JSON.stringify(v),/ROW_VALUE_MUST_NOT_BE_RETURNED|PRIVATE_TEST_LABEL|temporary_test_key|private_example_value/);
async function sampleDb(t){
  const root=await mkdtemp(join(tmpdir(),'sqlite-workspace-'));
  t.after(()=>rm(root,{recursive:true,force:true}));
  const rt=new StudioRuntime(),db=new DbStudio(rt);
  const path='project.db',source={path},file=join(root,path);
  makeSample(file);
  const control=(action,args={})=>db.control(sid,root,{action,path,...args});
  return {db,rt,root,source,file,control};
}

test('SQLite 只读计划、外键和三类迁移都只触及临时副本，正向后回退到原结构',async t=>{
  const {rt,db,root,source,file,control}=await sampleDb(t);
  const before=await rt.hash(file);
  const schema=await control('inspect');
  assert.deepEqual(schema.tables.map(x=>x.name),['author','book']);
  assert.deepEqual(schema.edges,[{source:'book',column:'author_id',target:'author',other:'id'}]);
  assert.equal(schema.tables[0].columns[0].primary,true);safe(schema);
  const info=await control('explain',{query});
  assert.equal(info.queryExecuted,false);assert.ok(info.fullScan);safe(info);
  for(const spec of [change,{kind:'add_column',table:'book',column:'summary'},{kind:'create_table',table:'notes',column:'id',type:'INTEGER'}]){
    const result=await control('plan',{change:spec});
    assert.equal(result.verified,true);
    assert.equal(result.before,result.after);assert.notEqual(result.before,result.applied);
    assert.equal(result.sourceChanged,false);
    assert.equal(await rt.hash(file),before);
    safe(result);
  }
  const out=await db.migration(sid,root,source,change,signal(),'draft/rev1');
  const sql=await readFile(join(root,'draft/rev1/up.sql'),'utf8');
  assert.ok(sql.includes(out.up)&&sql.includes('COMMIT;'));
  assert.ok((await readFile(join(root,'draft/rev1/down.sql'),'utf8')).includes(out.down));
  await assert.rejects(db.migration(sid,root,source,change,signal(),'draft/rev1'));
  t.diagnostic('实际计划 '+info.steps.join(', ')+' · 正反迁移 3 组，源文件哈希一致');
});
test('只允许结构中已知字段，拒绝原始 SQL、目录穿越、链接、未连接端口与跨会话访问',async t=>{
  const {db,root,file,source,control}=await sampleDb(t);
  const schema=await control('inspect');
  for(const name of ['a b','x;test','b"','sqlite_master','__proto__','/tmp/test','constructor']){
    assert.throws(()=>plan({...change,table:name}));assert.throws(()=>compose(schema,{...query,columns:[name]}));
  }
  for(const arg of [{limit:0},{limit:5001},{orderBy:'mistyped'},{columns:[]},{filter:{op:'bad',column:'id'}}])
    assert.throws(()=>compose(schema,{...query,...arg}));
  await assert.rejects(control('explain',{query:'SELECT * FROM book'}));
  await assert.rejects(control('inspect',{path:'../private.db'}));
  await assert.rejects(control('inspect',{path:'/tmp/other.db'}));
  await symlink(file,join(root,'sym.db'));await assert.rejects(control('inspect',{path:'sym.db'}));
  await link(file,join(root,'hard.db'));await assert.rejects(control('inspect',{path:'hard.db'}));
  for(const details of [{port:0},{port:99999},{host:'localhost',port:42000},{port:80},{port:40000,password:'blocked'}])
    await assert.rejects(db.control(sid,root,{action:'attach',dialect:'redis',...details}));
  await assert.rejects(db.read('different',root,{tunnel:'not-open'},signal()));
  await assert.rejects(db.migration(sid,root,source,change,AbortSignal.abort()));
});
test('真实 PostgreSQL 与 Redis 经临时本地隧道读取结构及计数，连接隔离并随会话关闭',
  {skip:tools?false:'需要本地临时服务测试依赖 HOSHINO_DB_TOOLS',timeout:50000},async t=>{
    const {root,pg,redis}=await services(t);
    const db=new DbStudio(new StudioRuntime());t.after(()=>db.close());
    const a=await db.control(sid,root,{action:'attach',...pg});safe(a);
    assert.equal(a.schema.edges.length,1);assert.equal(a.schema.edges[0].target,'author');
    const link={tunnel:a.tunnel};
    const result=await db.read(sid,root,link,signal(),query);
    assert.equal(result.queryExecuted,false);assert.ok(result.steps.some(s=>s.includes('Scan')));safe(result);
    const script=await db.migration(sid,root,link,change,signal());
    assert.match(script.up,/ON "public"\."book"/);assert.match(script.down,/DROP INDEX "public"\./);
    assert.equal(script.verified,false);
    await assert.rejects(db.read('another',root,link,signal()));
    const b=await db.control(sid,root,{action:'attach',...redis});safe(b);
    assert.equal(b.schema.total,1);assert.equal(b.schema.keyspaces[0].expiring,1);
    assert.equal(db.status(sid).tunnels.length,2);
    await assert.rejects(db.read(sid,root,{tunnel:b.tunnel},signal(),query));
    db.close(sid);assert.equal(db.status(sid).tunnels.length,0);
    await assert.rejects(db.read(sid,root,link,signal()));
    t.diagnostic('PostgreSQL 外键 '+a.schema.edges.length+'，'+result.steps.join(' / ')+'，Redis 仅计数 '+b.schema.total);
});
test('原生 /mobile/control → 调试页，及 session/prompt → SQLite 与本机故障模拟工具（本地模型替身）',
 {timeout:110000},async t=>{
  const tasks=[{name:'db_schema',args:{path:'demo.db'}},{name:'db_explain',args:{path:'demo.db',query}},
    {name:'netlab_mock',args:{mode:'http1',plan:[{fault:'429'},{fault:'ok'}]}}];
  const used=[];
  const k=await kernel(t,{toolFor:b=>{
    const x=tasks[used.length];
    if(x&&b.tools?.some(v=>v.function?.name===x.name)){used.push(x.name);return x;}
  }});
  makeSample(join(k.workspace,'demo.db'));
  const id=await k.create();
  await k.ctl(id,{op:'select',core:'dsh'});
  const db=await k.ctl(id,{op:'db',action:'inspect',path:'demo.db'});
  assert.deepEqual(db.tables?.map(t=>t.name),['author','book']);safe(db);
  const local=await k.ctl(id,{op:'netlab',action:'mock',mode:'http1',plan:[{fault:'502'}]});
  assert.equal((await fetch(local.origin+'/test')).status,502);
  const report=await k.ctl(id,{op:'netlab',action:'report',id:local.id});
  assert.equal(report.seen,1);
  await k.ctl(id,{op:'netlab',action:'close',id:local.id});
  const replies=[];
  for(const step of tasks){
    await k.prompt(id,'用数据库或接口模拟服务工具 '+step.name+' 处理这个调试步骤。');
    const n=replies.length;
    const reply=await until(()=>k.requests().at(-1)?.messages.filter(m=>m.role==='tool')?.[n],15000);
    replies.push(reply);
  }
  assert.deepEqual(used,tasks.map(x=>x.name));safe(replies);
  assert.match(JSON.stringify(replies[0].content),/author_id/);assert.match(JSON.stringify(replies[1].content),/SCAN/);
  const state=await k.ctl(id,{op:'netlab',action:'status'});assert.equal(state.entries.length,1);
  assert.equal((await fetch(state.entries[0].origin+'/test')).status,429);
  assert.equal((await fetch(state.entries[0].origin+'/test')).status,200);
  await k.ctl(id,{op:'netlab',action:'close',id:state.entries[0].id});
  assert.equal(k.callbacks.includes('/approve'),false);
});
