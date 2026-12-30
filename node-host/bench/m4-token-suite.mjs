import assert from 'node:assert/strict';
import {mkdtemp,rm,readFile,readdir,writeFile} from 'node:fs/promises';
import {tmpdir} from 'node:os';
import {join} from 'node:path';
import {execFileSync} from 'node:child_process';
import {comparison,root} from './tokens.mjs';
import {project,tap} from './browser-fixture.mjs';
import {BrowserPool} from '../dist/plugins/hoshino-browser-cdp/pool.js';
import {StudioRuntime} from '../dist/plugins/hoshino-unified/studio.js';
import {CodegraphClient} from '../dist/plugins/hoshino-code-intel/worker.js';
import {brief,recall,digest,redact} from '../dist/plugins/hoshino-token-diet/rtk.js';
import {delta,restore} from '../dist/plugins/hoshino-token-diet/delta.js';

const home=await mkdtemp(join(tmpdir(),'token-five-'));
const host=join(root,'node-host'),plugins=join(root,'plugins');
const pool=new BrowserPool(new StudioRuntime()),graph=new CodegraphClient(plugins,home);
const cases=[];
async function logCase(scenario,log,code,needle){
  const r=await brief(home,log,code);
  assert.equal(r.exitCode,code);assert.match(r.text,needle);
  let recovered='',at=0;
  do{const part=await recall(home,r.uri,at);recovered+=part.text;at=part.next;}while(at!==null);
  assert.equal(recovered.trim(),log.split(/\r?\n/).map(redact).join('\n').trim());
  cases.push({...comparison(scenario,log,r.text),retainedBytes:Buffer.byteLength(recovered)});
}
try{
  const sources=[],symbols=[];
  for(const [query,file] of [['fusionRouter','hoshino-codex-native/fusion-router.ts'],['compress','hoshino-token-diet/rtk.ts'],
    ['AccountPool','hoshino-quota-router/pool.ts'],['Scheduler','hoshino-mesh/scheduler.ts']]){
    const text=await readFile(join(plugins,file),'utf8');
    const res=await graph.query({operation:'definition',query});
    const row=res.rows.find(x=>x.path===file);
    assert.ok(row);const signature=text.split('\n')[row.line-1];assert.ok(signature.includes(query));
    sources.push(text);symbols.push({file,line:row.line,signature});
  }
  cases.push(comparison('定位四项定义和签名',sources,symbols));
  const tests=execFileSync(process.execPath,['--test','--test-reporter=tap','--test-concurrency=1','test/architecture.test.mjs',
    'test/monotonic-freedom.test.mjs','test/macro-compiler.test.mjs','test/quota-router.test.mjs','test/rtk-pipe.test.mjs'],
    {cwd:host,encoding:'utf8',timeout:180000});
  assert.match(tests,/# fail 0/);
  await logCase('读取五组真实 TAP 测试的退出码和回执',tests,0,/exit=0/);
  const invalid=join(home,'diagnostic.ts');
  await writeFile(invalid,Array.from({length:32},(_,n)=>'const item'+n+': number = "word";').join('\n'));
  let log='';
  try{execFileSync(process.execPath,['node_modules/typescript-native/bin/tsc','--ignoreConfig','--noEmit','--pretty','false',invalid],
    {cwd:host,encoding:'utf8',timeout:60000});}catch(e){log=e.stdout;}
  assert.ok(log.includes('TS2322'));
  await logCase('定位编译失败的第一项类型错误及其文件',log,2,/TS2322/);
  const header={tab:'tokens',width:390,height:844,sessionId:'bench'};
  const start=await pool.dispatch({...header,action:'open',html:project});
  const full=[start.nodes],thin=[start.nodes],current=new Map(start.nodes.map(x=>[x.ref,x]));
  for(let n=1;n<=8;n++){
    const d=await pool.dispatch({...header,action:'step',actions:[tap],picture:false,delta:true});
    const snapshot=await pool.dispatch({...header,action:'step',actions:[],picture:false,delta:false});
    d.removed?.forEach(k=>current.delete(k));
    d.nodes.forEach(x=>current.set(x.ref,x));
    assert.ok(d.nodes.some(x=>x.label==='完成 '+n));
    assert.deepEqual(new Map(snapshot.nodes.map(x=>[x.ref,x])),current);
    full.push(snapshot.nodes);thin.push({nodes:d.nodes,removed:d.removed});
  }
  cases.push(comparison('连续八次真实触控后同步可访问节点，计入初始树',full,thin));
  const dir=join(plugins,'hoshino-codex-native');
  const initial=await Promise.all((await readdir(dir)).filter(f=>f.endsWith('.ts')).sort().map(async id=>{
    const src=await readFile(join(dir,id),'utf8');return {id,sha256:digest(src),bytes:Buffer.byteLength(src)};
  }));
  const all=[initial],updates=[initial];
  for(const name of ['bootstrap.ts','runtime.ts','responses-gateway.ts']){
    const prev=all.at(-1),src=await readFile(join(dir,name),'utf8')+'\n// fixture update\n';
    const next=prev.map(x=>x.id===name?{id:name,sha256:digest(src),bytes:Buffer.byteLength(src)}:x);
    const change=delta(prev,next);
    assert.deepEqual(restore(prev,change),next);assert.equal(change.put.length,1);
    updates.push(change);all.push(next);
  }
  cases.push(comparison('三个逐文件更新夹具的工作区指纹同步，计入首轮',all,updates));
  const before=cases.reduce((n,c)=>n+c.input,0),after=cases.reduce((n,c)=>n+c.result,0);
  const saved=1-after/before,pass=saved>=.55;
  console.log(JSON.stringify({benchmark:'m4-token-suite',encoding:'o200k_base',scope:'五个确定性任务的输入文本，不含图像、后续回读、模型输出或付费账单',cases,before,after,saved,pass}));
  if(!pass)process.exitCode=1;
}finally{graph.close();await pool.dispose();await rm(home,{recursive:true,force:true,maxRetries:3});}
