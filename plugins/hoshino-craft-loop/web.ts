import {randomUUID} from 'node:crypto';
import {dirname,posix} from 'node:path';
import {setTimeout as delay} from 'node:timers/promises';
import {compareRaster,inspectFrame,inspectRaster,score,type Raster} from './invariants.js';
import {documentPage} from './documents.js';
import {source,store,sheet} from './io.js';
import type {View,Issue,Run,Recipe,Audit,Dependencies,Format,Kind} from './types.js';
import type {Request,Snapshot} from '../hoshino-browser-cdp/axtree.js';
const sizes=[{width:390,height:844},{width:844,height:390},{width:1280,height:800}];
const policy='<meta http-equiv="Content-Security-Policy" content="default-src '+
  "'none'; style-src 'unsafe-inline';script-src 'unsafe-inline';font-src data:;img-src data: blob:;media-src data: blob:;"+
  "base-uri 'none';form-action 'none'"+'">';
export async function localPage(text:string,path:string):Promise<Format>{
  if(/\.(md|mmd|mermaid|markdown)$/i.test(path))return documentPage(text,/\.(mmd|mermaid)$/i.test(path));
  if(/\.svg$/i.test(path)){
    if(!/<svg(?:\s|>)/i.test(text)||/<!ENTITY|<!DOCTYPE[^>]*\[/i.test(text))throw Error('需要独立的 SVG 文件');
    const raw=text.replace(/<\?xml[^>]*>/g,'').replace(/<!DOCTYPE[^>]*>/gi,'');
    return {html:'<!DOCTYPE html><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">'+
      policy+'<style>body{margin:0}body>svg{display:block;width:100vw;height:100vh}</style><body>'+raw+'</body>'};
  }
  if(/<head(?:\s|>)/i.test(text))return {html:text.replace(/<head\b[^>]*>/i,s=>s+policy)};
  return {html:(text.match(/^\s*<!doctype[^>]*>/i)?.[0]??'<!doctype html>')+policy+text.replace(/^\s*<!doctype[^>]*>/i,'')};
}
async function documentChecks(dep:Dependencies,run:Run,t:Recipe,doc:NonNullable<Format['document']>,issues:Issue[]){
  issues.push(...doc.issues);
  if(t.citations&&!doc.links)issues.push({code:'missing-citations',severity:'P0'});
  if(doc.local.length>128)issues.push({code:'link-budget',severity:'P0'});
  for(const f of doc.local.slice(0,128)){
    try{
      if(!f||posix.isAbsolute(f)||/^[a-z]+:/i.test(f))throw Error();
      await dep.rt.file(run.root,posix.join(dirname(t.path),decodeURIComponent(f)));
    }catch{issues.push({code:'broken-local-link',severity:'P0'});}
  }
  if(doc.remote&&t.citations&&dep.ledger?.(run.sid).proof?.grounding?.ok!==true)
    issues.push({code:'external-citations-unverified',severity:'P1',detail:doc.remote});
}
function verifyFit(r:Snapshot,v:View){
  v.overflow=Math.max(v.overflow,r.overflow);v.covered=[...new Set([...v.covered,...r.covered])];
  v.touch=v.touch&&r.touch;v.engine=r.engine;
  if(r.issues.length)v.faults=[...new Set([...(v.faults??[]),...r.issues.map(e=>e.category)])];
}
function proofData(views:View[]){
  return views.map(v=>({width:v.width,height:v.height,touch:v.touch,viewport:v.frames.length>0&&v.fitted,
    engine:v.engine,overflow:v.overflow,covered:v.covered,issues:v.faults??[],animation:v.animation,interaction:v.interaction,
    before:v.before,after:v.revision,post:v.after,shots:v.frames.map(f=>({path:f.path,sha256:f.sha256,targetMs:f.at})),
    diffs:v.frames.flatMap(f=>f.delta?[f.delta]:[])}));
}
export async function auditWeb(dep:Dependencies,run:Run,t:Recipe&{kind:Kind},sha256:string){
  const {rt,browser}=dep,{sid:sessionId,root,out,signal}=run;
  const text=await source(rt,root,t.path),page=await localPage(text,t.path),dir=run.artRoot??root;
  const animate=!!t.animate||(!page.document&&/<animate(?:Motion|Transform)?\b|@keyframes\b|\brequestAnimationFrame\s*\(/i.test(text));
  const views:View[]=[],issues:Issue[]=[];
  if(page.document)await documentChecks(dep,run,t,page.document,issues);
  if((t.interactive||t.expect)&&!t.actions?.length)issues.push({code:'missing-actions',severity:'P0'});
  if(t.interactive&&!t.expect?.trim())issues.push({code:'missing-expectation',severity:'P0'});
  for(const size of sizes){
    const common={...size,sessionId,tab:'craft-'+randomUUID(),signal};
    const step=(r:Partial<Request>)=>browser.dispatch({...common,action:'step',...r});
    const v:View={...size,engine:'',overflow:0,covered:[],touch:true,frames:[],fitted:true};
    try{
      let last=await step({action:'open',html:page.html});
      verifyFit(last,v);
      if(page.document?.diagrams){
        const expected=page.document.diagrams;
        const ready=(s:Snapshot)=>s.nodes.map(n=>n.label).join('\n').match(/图表 (\d+)\/(\d+) 已检查|图表引擎未就绪/);
        const start=performance.now();
        while(!ready(last)&&performance.now()-start<12000)last=await step({actions:[{kind:'wait',ms:120}]});
        if(Number(ready(last)?.[1])!==expected)
          issues.push({code:'mermaid-render',severity:'P0',view:v.width,detail:(ready(last)?.[1]??'?')+'/'+expected});
      }
      let prev:Raster|undefined;
      const start=performance.now(),elapsed=()=>Math.round(performance.now()-start);
      for(const at of animate?[0,400,900]:[0]){
        await delay(Math.max(0,at-elapsed()),undefined,{signal});
        const requested=elapsed();
        last=await step({picture:true,craft:{links:t.links,at}});
        const captured=elapsed();
        if(!last.image||!last.scene)throw Error('当前浏览器没有返回画面和几何数据');
        verifyFit(last,v);
        const buf=Buffer.from(last.image,'base64'),raster=await inspectRaster(buf);
        const delta=prev&&compareRaster(prev,raster);prev=raster;
        const frameIssues=inspectFrame(last,raster,t,v,at,delta);
        if(frameIssues.some(i=>i.code==='viewport'))v.fitted=false;
        issues.push(...frameIssues);
        const receipt=await store(rt,dir,out+'/vp-'+v.width+'-'+at+'.jpg',buf);
        v.frames.push({...receipt,at,requested,captured,metrics:raster.metrics,scene:last.scene,delta});
      }
      if(animate)v.animation=v.frames.length===3&&v.frames.slice(1).every(f=>f.delta&&f.delta.pixels>0&&!f.delta.flash)&&
        !issues.some(i=>i.view===v.width&&i.code==='no-animation');
      if(t.actions?.length){
        try{
          const after=await step({picture:true,actions:t.actions,craft:{at:animate?900:0,links:t.links}});
          if(!after.image)throw Error('未返回动作后截图');
          verifyFit(after,v);
          const buf=Buffer.from(after.image,'base64'),raster=await inspectRaster(buf);
          issues.push(...inspectFrame(after,raster,t,v,animate?900:0));
          v.after=await store(rt,dir,out+'/vp-'+v.width+'-post.jpg',buf);
          v.before=last.revision;v.revision=after.revision;
          const ok=(s:Snapshot)=>s.nodes.some(n=>n.label.includes(t.expect!));
          v.interaction=!!v.touch&&v.before!==v.revision&&!!prev&&compareRaster(prev,raster).pixels>0&&(!t.expect||ok(after)&&!ok(last));
        }catch{signal?.throwIfAborted();v.interaction=false;}
        if(!v.interaction)issues.push({code:'interaction',severity:'P0',view:v.width});
      }
      if(v.overflow&&!issues.some(i=>i.code==='overflow'&&i.view===v.width))issues.push({code:'overflow',severity:'P0',view:v.width});
      if(!v.touch)issues.push({code:'no-touch',severity:'P0',view:v.width});
      views.push(v);
    }finally{await step({signal:undefined,action:'close'});}
  }
  const doc=page.document;
  const details=doc?{tables:doc.tables,diagrams:doc.diagrams,headings:doc.headings,links:doc.links,remote:doc.remote}:undefined;
  const result:Audit={path:t.path,kind:t.kind,sha256,pass:!issues.length,issues:issues.slice(0,160),score:score(issues,views),
    views,sheet:await sheet(rt,dir,out,views),details};
  return {result,receipt:{reports:proofData(views),entrySha256:sha256}};
}
