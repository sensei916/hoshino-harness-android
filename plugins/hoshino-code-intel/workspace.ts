import { constants as C } from 'node:fs';
import { lstat,open,readdir,realpath } from 'node:fs/promises';
import { dirname, isAbsolute, join, relative, resolve, sep } from 'node:path';
export const MAX_FILE=1_048_576, MAX_TOTAL=8_388_608;
const EXCLUDE=new Set(['.git','.gradle','.idea','.android','.ssh','.aws','dist','build','coverage','.next','.husky','__pycache__','hoshino-isolated','hoshino-drafts','.hoshino']);
export const within=(root:string,p:string)=>{const q=relative(root,p);return q!=='..'&&!q.startsWith('..'+sep)&&!isAbsolute(q)};
export function cleanPath(p:string){
  if(!p||p.length>480||p.includes('\\')||/[\x00-\x1f]/.test(p)||isAbsolute(p)||p.split('/').some(s=>!s||s==='.'||s==='..'||s.startsWith('.')||EXCLUDE.has(s))) throw Error('Expected ordinary project-relative path without hidden directories');
  if(/(?:^|[/._-])(?:credentials?|secrets?|private[_-]?key|keystore)(?:[/.\-_]|$)|\.(?:p12|pem|key|jks|pfx)$/i.test(p))throw Error('Sensitive file excluded');
  return p;
}
export async function scopedDir(workspace:string,dir:string) {
  const root=await realpath(workspace), full=resolve(root,dir);
  if(!within(root,full) || !within(root,await realpath(full)))throw Error('Directory outside workspace');
  if(!(await lstat(full)).isDirectory())throw Error('Expected a real project directory');
  return await realpath(full);
}
export async function filePath(root:string,p:string){
  cleanPath(p);
  const full=resolve(root,p);
  if(!within(root,full) || await realpath(dirname(full))!==dirname(full) || (await lstat(full)).isSymbolicLink() || await realpath(full)!==full)throw Error('Linked or outside file refused');
  return full;
}
export async function textFile(root:string,p:string) {
  const full=await filePath(root,p),fd=await open(full,C.O_RDONLY|C.O_NOFOLLOW);
  try{
    const st=await fd.stat();if(!st.isFile()||st.size>MAX_FILE||st.nlink!==1)throw Error('Expected single-link regular text file ≤1 MiB');
    const bytes=await fd.readFile();if(bytes.length>MAX_FILE||bytes.includes(0))throw Error('Not bounded UTF-8 text');
    return {text:new TextDecoder('utf-8',{fatal:true,ignoreBOM:true}).decode(bytes),mode:st.mode&0o777};
  }finally{await fd.close();}
}
export type Inventory={files:Map<string,string>;truncated:boolean;skipped:number;tree:string[];bytes:number};
export async function scan(root:string,signal?:AbortSignal):Promise<Inventory>{
  const files=new Map<string,string>(),tree:string[]=[];let truncated=false,skipped=0,bytes=0,visited=0;
  // Source before declaration dependencies so summaries are useful even for large projects.
  const queue:string[]=[''];const deps:string[]=[];
  while(queue.length||deps.length){
    signal?.throwIfAborted();
    const sub=queue.shift()??deps.shift()!;
    let children;try{children=await readdir(join(root,sub),{withFileTypes:true});}catch(e){throw Error('Unable to enumerate '+(sub||'.')+': '+(e as Error).message);}
    for(const e of children.sort((a,b)=>a.name.localeCompare(b.name))){
      if(++visited>12000){truncated=true;break;}
      const p=sub?sub+'/'+e.name:e.name;
      if(e.name.startsWith('.')||EXCLUDE.has(e.name)||e.isSymbolicLink())continue;
      if(e.isDirectory()){if(sub.split('/').length>15){truncated=true;continue;}(p.split('/').includes('node_modules')?deps:queue).push(p);continue;}
      if(!e.isFile())continue;
      const dep=p.split('/').includes('node_modules');
      if(!dep&&tree.length<1500)tree.push(p);
      if(!/\.(?:[cm]?[jt]sx?|py|kt|kts|html?|vue|svelte|css|json|sh|gradle)$/i.test(p) || (dep && !/(?:\.d\.[cm]?ts|\/package\.json)$/.test(p))) continue;
      try{cleanPath(p);}catch{continue;}
      try{const {text}=await textFile(root,p),n=Buffer.byteLength(text);
        if(files.size>=850||bytes+n>MAX_TOTAL){truncated=true;break;}bytes+=n;files.set(p,text);
      }catch{skipped++;}
    }
    if(truncated && (visited>12000 || files.size>=850 || bytes>=MAX_TOTAL-1048576))break;
  }
  return {files,truncated,skipped,tree,bytes};
}
