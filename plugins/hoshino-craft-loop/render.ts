import {stat,readFile} from 'node:fs/promises';
import type {Audit,Kind,Dependencies,Recipe,Run,Issue} from './types.js';
import {auditWeb} from './web.js';
import {resolveRecipe} from './planner.js';
import {compact,store,hash} from './io.js';
import {inspectRaster,imageChecks,score} from './invariants.js';

export type Observer=(name:string,fields:Record<string,unknown>)=>((result:any)=>Promise<void>)|undefined;
export function receiptTool(kind:Kind){
  return ({model:'model3d_turntable',video:'media_qa_frames',web:'browser_verify'} as Partial<Record<Kind,string>>)[kind];
}
function base(t:Recipe&{kind:Kind},sha256:string,issues:Issue[],details?:Record<string,unknown>):Audit{
  return {kind:t.kind,path:t.path,sha256,issues,pass:!issues.length,score:score(issues),details};
}
function ledger(dep:Dependencies,run:Run,t:Recipe&{kind:Kind},sha:string){
  const record=dep.ledger?.(run.sid),domain=t.kind==='phone'?'cross_app':t.kind==='code'?'script':t.kind;
  const keys=record?.domains[domain];
  const issues:Issue[]=[],passed=[];
  if(!keys?.length)issues.push({code:'missing-ledger',severity:'P0'});
  for(const key of keys??[]){
    if(record?.proof?.[key]?.ok===true)passed.push(key);
    else issues.push({code:'missing-proof',part:key,severity:'P0'});
  }
  return {...base(t,sha,issues,{domain,passed}),score:keys?.length?Math.round(100*passed.length/keys.length):0};
}
export async function audit(dep:Dependencies,run:Run,recipe:Recipe,observe?:Observer):Promise<Audit>{
  const {rt}=dep,{root,signal,out,sid}=run,dir=run.artRoot??root,t=resolveRecipe(recipe);
  signal?.throwIfAborted();
  if(!/^(?:[A-Za-z0-9._-]+\/)*[A-Za-z0-9._-]+$/.test(out)||out.split('/').some(k=>k==='.'||k==='..')||
    t.path===out||t.path.startsWith(out+'/'))throw Error('质检目录不能覆盖原件');
  const pureLedger=['api','code','phone','android'].includes(t.kind);
  const file=pureLedger?undefined:await rt.file(root,t.path);
  const digest=file?await rt.hash(file):'';
  const tool=receiptTool(t.kind);
  const accept=tool?observe?.(tool,{path:t.path}):undefined;
  let proof:unknown,result:Audit;
  const bad=(code:string):Issue=>({code,severity:'P0'});
  if(['vector','web','document'].includes(t.kind)){
    const web=await auditWeb(dep,run,t,digest);proof=web.receipt;result=web.result;
  }else if(t.kind==='model'||t.kind==='video'){
    if(dir!==root)throw Error('远程质检需要独立的可读资产副本');
    const issues:Issue[]=[],model=t.kind==='model';
    const path=out+(model?'/mesh-4.jpg':'/frames-9.jpg');
    if(model){
      if(!dep.mesh)throw Error('三维工坊未启用');
      const r=await dep.mesh(rt,root,{path:t.path,budget:t.budget,plate:path},'turntable',signal,sid);
      proof=r;
      for(const [k,value] of Object.entries(r.checks??{}))if(value!==true)issues.push(bad(k));
      if(!r.ok||r.nonmanifoldEdges!==0||r.flippedNormals!==0||r.faces<=0)issues.push(bad('mesh-topology'));
      if(!r.plate?.ok||r.plate.coverage?.length!==4||!r.plateSha)issues.push(bad('four-views'));
      result=base(t,digest,issues,{faces:r.faces,nonmanifold:r.nonmanifoldEdges,flipped:r.flippedNormals,
        checks:r.checks,coverage:r.plate?.coverage});
    }else{
      if(!dep.media)throw Error('视频工坊未启用');
      const r=await dep.media(rt,root,t.path,path,signal,sid);proof=r;
      if(!r.ok||r.frames!==9||r.black.length||r.freeze.length||r.silence.length)issues.push(bad('frame-check'));
      for(const [k,value] of Object.entries(r.checks))if(value===false)issues.push(bad(k));
      if(t.audio&&(!r.audio||r.checks.sound!==true||r.checks.sync!==true))issues.push(bad('no-audio-proof'));
      result=base(t,digest,issues,{checks:r.checks,audio:r.audio,black:r.black,freeze:r.freeze,silence:r.silence,
        frames:r.media.frames,fps:r.media.fps,grid:r.frames});
    }
    const src=await rt.file(root,path),sha256=await rt.hash(src),bytes=(await stat(src)).size;
    if(sha256!==(model?(proof as any).plateSha:(proof as any).gridSha))throw Error('多视图文件已变化');
    result.sheet={path,sha256,bytes};
    const stats=await inspectRaster(await readFile(src));
    result.issues.push(...imageChecks(stats.metrics));
    result.details={...result.details,image:stats.metrics};
    result.pass=!result.issues.length;result.score=score(result.issues);
  }else if(t.kind==='image'){
    const bytes=await compact(rt,root,t.path);
    const stats=await inspectRaster(bytes);
    result=base(t,digest,imageChecks(stats.metrics),{image:stats.metrics,width:stats.width,height:stats.height});
    result.sheet=await store(rt,dir,out+'/preview.jpg',bytes);
  }else result=ledger(dep,run,t,hash(JSON.stringify(dep.ledger?.(sid)?.proof??{})));
  signal?.throwIfAborted();
  if(file&&await rt.hash(await rt.file(root,t.path))!==digest)throw Error('交付件在检查期间发生变化，作废旧结论');
  if(proof&&accept)await accept(proof);
  result.report=await store(rt,dir,out+'/check.json',Buffer.from(JSON.stringify(result,null,2)));
  return result;
}
export function compactReport(r:Audit){
  return {path:r.path,sha256:r.sha256,kind:r.kind,pass:r.pass,score:r.score,
    issues:r.issues.slice(0,12),issueCount:r.issues.length,sheet:r.sheet?.path,report:r.report?.path,details:r.details,
    views:r.views?.map(v=>({width:v.width,frames:v.frames.length,interaction:v.interaction,animation:v.animation,
      fill:v.frames[0].metrics.fill,contacts:v.frames[0].scene.contacts.length}))};
}
