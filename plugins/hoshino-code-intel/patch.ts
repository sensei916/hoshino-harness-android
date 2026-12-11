import { randomBytes,createHash } from 'node:crypto';
import { open,rename,unlink } from 'node:fs/promises';
import { basename,dirname,join } from 'node:path';
import {filePath,textFile,MAX_FILE,cleanPath} from './workspace.js';
export const digest=(s:string)=>createHash('sha256').update(s,'utf8').digest('hex');
export type Edit = {path:string;sha256:string;before?:string;after?:string;diff?:string};
function unified(original:string,diff:string,path:string){
  const eol=original.includes('\r\n')?'\r\n':'\n';
  if(eol==='\r\n'&&original.replaceAll('\r\n','').includes('\n'))throw Error('Mixed line endings; use an exact anchor');
  const norm=original.replaceAll(eol,'\n'),ends=norm.endsWith('\n'),old=norm?norm.split('\n'):[];
  if(ends)old.pop();
  let ls=diff.replace(/\r\n/g,'\n').split('\n');if(ls.at(-1)==='')ls.pop();
  if(ls[0]?.startsWith('--- ')){
    const a=ls.shift()!.slice(4).split('\t')[0],b=ls.shift()??'';
    if(![path,'a/'+path].includes(a)||!b.startsWith('+++ ')||![path,'b/'+path].includes(b.slice(4).split('\t')[0]))throw Error('Diff header does not match path');
  }
  const out:string[]=[];let cursor=0,idx=0,hunks=0,noFinal=ends===false;
  while(idx<ls.length){
    const m=/^@@ -(\d+)(?:,(\d+))? \+(\d+)(?:,(\d+))? @@(?: .*)?$/.exec(ls[idx++]!);if(!m)throw Error('Expected unified hunk header');
    const oc=Number(m[2]??1),nc=Number(m[4]??1),at=Number(m[1])-(oc?1:0),na=Number(m[3])-(nc?1:0);
    if(at<cursor||at>old.length||na!==out.length+at-cursor)throw Error('Hunk line anchor mismatch'); out.push(...old.slice(cursor,at));cursor=at;
    let consumed=0,made=0,changed=false,context=false,last='';hunks++;
    while(idx<ls.length&&!ls[idx]!.startsWith('@@ ')){
      const l=ls[idx++]!,tag=l[0],body=l.slice(1);
      if(l==='\\ No newline at end of file'){
        if(!last)throw Error('Invalid EOF marker');
        if(last!=='+'&&(cursor!==old.length||ends))throw Error('EOF marker disagrees with original');
        if(last!=='-')noFinal=true;continue;
      }
      if(tag!==' '&&tag!=='+'&&tag!=='-')throw Error('Invalid unified diff line');
      if(tag!=='+' ){if(old[cursor]!==body)throw Error('Context mismatch '+path+':'+(cursor+1));cursor++;consumed++;context=true;}
      if(tag!=='-'){out.push(body);made++;if(cursor===old.length)noFinal=false;}
      if(tag!==' ')changed=true;last=tag;
    }
    if(consumed!==oc||made!==nc||!changed||(!context&&oc!==0))throw Error('Wrong hunk counts or no change');
  }
  if(!hunks)throw Error('Empty unified diff');
  if(cursor<old.length)noFinal=!ends;out.push(...old.slice(cursor)); return out.join(eol)+(out.length&&!noFinal?eol:'');
}
export function proposed(source:string,e:Edit){
  if(typeof e.sha256!=='string'||!/^[a-f0-9]{64}$/i.test(e.sha256)||digest(source)!==e.sha256.toLowerCase())throw Error('Stale revision: '+e.path);
  let next:string;
  if(typeof e.diff==='string'&&e.before===undefined&&e.after===undefined) next=unified(source,e.diff,e.path);
  else if(e.diff===undefined&&typeof e.before==='string'&&e.before&&typeof e.after==='string'){
    const i=source.indexOf(e.before);if(i<0||source.indexOf(e.before,i+1)!==-1)throw Error('Anchor missing or ambiguous: '+e.path);
    next=source.slice(0,i)+e.after+source.slice(i+e.before.length);
  } else throw Error('Choose exactly one unified diff or one before/after anchor');
  if(next===source||next.includes('\0')||Buffer.byteLength(next)>MAX_FILE)throw Error('No change, binary content, or file over budget');
  return next;
}
const busy=new Set<string>();
type Entry={rel:string;file:string;before:string;after:string;mode:number;temp?:string};
async function staged(file:string,value:string,mode:number){
  const p=join(dirname(file),'.hoshino-'+randomBytes(16).toString('hex')+'.tmp');
  const f=await open(p,'wx',0o600);try{await f.writeFile(value,'utf8');await f.chmod(mode);await f.sync();}catch(e){await f.close();await unlink(p);throw e;}await f.close();return p;
}
/** Prepared together; no partial writes for invalid edits. Cooperating edits serialize, failures roll back in reverse.
 * Concurrent external edits never get intentionally clobbered on rollback. Cross-file rename is not a crash atomic filesystem primitive. */
export async function transact(root:string,edits:Edit[],guard:(path:string)=>Promise<void>,signal?:AbortSignal){
  if(!Array.isArray(edits)||edits.length<1||edits.length>16||Buffer.byteLength(JSON.stringify(edits))>2*MAX_FILE)throw Error('Expected 1–16 edits, total ≤2 MiB');
  const keys=edits.map(e=>join(root,cleanPath(e.path)));
  if(new Set(keys).size!==keys.length||keys.some(k=>busy.has(k)))throw Error('Duplicate or locked file');
  keys.forEach(k=>busy.add(k));
  const entries:Entry[]=[],applied:Entry[]=[],left:string[]=[];
  try{
    for(const e of edits){signal?.throwIfAborted();const file=await filePath(root,e.path);await guard(file);const {text,mode}=await textFile(root,e.path);
      entries.push({rel:e.path,file,before:text,after:proposed(text,e),mode});}
    for(const e of entries){signal?.throwIfAborted();e.temp=await staged(e.file,e.after,e.mode);}
    for(const e of entries){
      signal?.throwIfAborted();await guard(e.file);
      if(await filePath(root,e.rel)!==e.file || (await textFile(root,e.rel)).text!==e.before)throw Error('File changed before commit: '+e.rel);
      await rename(e.temp!,e.file);e.temp=undefined;applied.push(e);
    }
    return {ok:true,files:entries.map(e=>({path:e.rel,sha256:digest(e.after)}))};
  }catch(error){
    for(const e of applied.reverse()){try{
      if(await filePath(root,e.rel)!==e.file||(await textFile(root,e.rel)).text!==e.after){left.push(e.rel);continue;}
      const p=await staged(e.file,e.before,e.mode);try{await rename(p,e.file);}catch(x){await unlink(p);throw x;}
    }catch{left.push(e.rel);}}
    throw Error((error instanceof Error?error.message:String(error))+(left.length?'; concurrent changes prevent rollback: '+left.join(', '):applied.length?'; rolled back all prior edits':''));
  }finally{
    try{for(const e of entries)if(e.temp)await unlink(e.temp).catch(x=>{if(x.code!=='ENOENT')throw x;});}finally{keys.forEach(k=>busy.delete(k));}
  }
}
