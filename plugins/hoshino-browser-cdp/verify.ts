import {createRequire} from 'node:module';
import {randomUUID} from 'node:crypto';
import {writeFile,rename,rm} from 'node:fs/promises';
import {setTimeout as delay} from 'node:timers/promises';
import {sizes,type Request,type Snapshot,type Action} from './axtree.js';
import type {BrowserPool} from './pool.js';
import type {StudioRuntime} from '../hoshino-unified/studio.js';
const require=createRequire(import.meta.url);
export async function saveShot(rt:StudioRuntime,root:string,path:string,shot:Snapshot){
  if(!/\.jpe?g$/i.test(path)||!shot.image)throw Error('缺少 JPEG 截图或文件名');
  const file=await rt.file(root,path,'output');
  const bytes=Buffer.from(shot.image,'base64'),tmp=file+'.'+randomUUID();
  if(bytes.length<8||bytes.readUInt16BE(0)!==0xffd8)throw Error('浏览器返回损坏的截图');
  try{await writeFile(tmp,bytes,{mode:0o600,flag:'wx'});await rename(tmp,file);}finally{await rm(tmp,{force:true});}
  return {path,bytes:bytes.length,sha256:await rt.hash(file)};
}
export async function publicReceipt(rt:StudioRuntime,root:string,s:Snapshot,name?:string){
  const {image,...other}=s;
  return {...other,...(name?{frame:await saveShot(rt,root,name,s)}:{})};
}
export function difference(b:Buffer,c:Buffer){
  if(c.length!==b.length)throw Error('视口尺寸不一致');
  let count=0,total=0;
  for(let i=0;i<b.length;i++){
    const d=Math.abs(b[i]-c[i]);total+=d;
    if(d>12)count++;
  }
  return {pixels:count,ratio:count/b.length,mean:total/b.length};
}
type Fixture={url?:string;html?:string;out:string;actions?:Action[];expect?:string;animate?:boolean};
export async function verify(pool:BrowserPool,rt:StudioRuntime,root:string,sessionId:string,src:Fixture,signal?:AbortSignal){
  const reports=[];
  const tab='qa-'+randomUUID();
  for(const size of sizes){
    const common={...size,sessionId,tab,signal};
    try{
      const initial=await pool.dispatch({...common,action:'open',url:src.url,html:src.html});
      const shots=[],diffs=[];
      let before:Buffer|undefined,last:Snapshot=initial;
      const start=performance.now();
      const times=src.animate===false?[0]:[0,400,900];
      for(const at of times){
        await delay(Math.max(0,at-(performance.now()-start)),undefined,{signal});
        const elapsed=Math.round(performance.now()-start);
        last=await pool.dispatch({...common,action:'step',picture:true,settle:false});
        const receipt=await saveShot(rt,root,src.out+'/vp-'+size.width+'-'+at+'.jpg',last);
        const buf:Buffer=await require('sharp')(Buffer.from(last.image!,'base64')).greyscale().raw().toBuffer();
        if(before)diffs.push(difference(before,buf));
        before=buf;
        shots.push({...receipt,targetMs:at,requestedMs:elapsed,capturedMs:Math.round(performance.now()-start)});
      }
      const after=src.actions?.length?await pool.dispatch({...common,action:'step',actions:src.actions,picture:true}):last;
      const changed=after.revision!==last.revision;
      const touch=after.touch;
      const interaction=src.actions?.length?changed&&touch&&(!src.expect||after.nodes.some(n=>n.label.includes(src.expect!))):null;
      const animation=times.length>1?diffs.every(x=>x.pixels>0):null;
      const covered=[...new Set([...last.covered,...after.covered])];
      const overflow=Math.max(initial.overflow,last.overflow,after.overflow);
      const viewport=after.viewport.width===size.width&&after.viewport.height===size.height;
      const pass=viewport&&touch&&!covered.length&&!overflow&&!after.issues.length&&animation!==false&&interaction!==false;
      const post=src.actions?.length?await saveShot(rt,root,src.out+'/vp-'+size.width+'-after.jpg',after):undefined;
      reports.push({pass,engine:after.engine,...size,viewport,touch,overflow,covered,issues:after.issues,animation,interaction,
        before:last.revision,after:after.revision,post,shots,diffs});
    }finally{await pool.dispatch({...common,signal:undefined,action:'close'});}
  }
  return {pass:reports.every(r=>r.pass),reports};
}
