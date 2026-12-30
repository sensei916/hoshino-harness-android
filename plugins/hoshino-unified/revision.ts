import {join} from 'node:path';
import {createHash} from 'node:crypto';
import {readFileSync,realpathSync,lstatSync} from 'node:fs';
import {lstat,readFile,realpath,chmod,rm} from 'node:fs/promises';
import {atomicWrite} from './core.js';
import {cleanPath} from './swarm.js';
import {hashTree,ownedBy,type Worktree} from './worktree.js';

const sha=(b:string|Buffer)=>createHash('sha256').update(b).digest('hex');
type Snapshot={root:string;files:Record<string,string>;modes:Record<string,number>;seq:number};
const limit=1024*1024;
export async function changes(snapshot:Snapshot){
  const now=await hashTree(snapshot.root);
  const files=Object.keys(snapshot.files).filter(x=>Object.hasOwn(now,x)&&now[x]!==snapshot.files[x]);
  return {total:files.length,files:files.slice(0,150).map(path=>({path,before:snapshot.files[path],after:now[path]}))};
}
async function inspected(root:string,rel:string,hash:string){
  const path=join(root,cleanPath(rel)),s=await lstat(path);
  if(!s.isFile()||s.nlink!==1||s.size>limit||await realpath(path)!==path)throw Error('仅可回退 1 MiB 以内的普通文本文件');
  const b=await readFile(path);
  if(b.includes(0)||sha(b)!==hash)throw Error('文件已经变化，请重新预览');
  return {path,b,mode:s.mode&0o777};
}
function checkCurrent(path:string,digest:string){
  const st=lstatSync(path);
  if(!st.isFile()||st.nlink!==1||st.size>limit||realpathSync(path)!==path||sha(readFileSync(path))!==digest)
    throw Error('回退前文件已改变，操作已取消');
}
function diff(before:Buffer,after:Buffer,scrub:(s:string)=>string){
  const lines=(v:Buffer)=>scrub(v.toString('utf8')).split(/\r?\n/);
  const a=lines(before),b=lines(after);let i=0,j=0;
  while(i<a.length&&i<b.length&&a[i]===b[i])i++;
  while(j<a.length-i&&j<b.length-i&&a[a.length-j-1]===b[b.length-j-1])j++;
  const view=(v:string[])=>v.slice(i,Math.min(v.length-j,i+25)).map(s=>s.slice(0,180));
  return {line:i+1,before:view(a),after:view(b),removed:a.length-i-j,added:b.length-i-j};
}
export async function previewChange(snapshot:Snapshot,blob:(h:string)=>string,path:string,expected:string,scrub:(s:string)=>string){
  const h=snapshot.files[cleanPath(path)];
  if(!h)throw Error('快照中不存在该文件');
  const {b}=await inspected(snapshot.root,path,expected);
  const prior=await readFile(blob(h));
  if(prior.length>limit||prior.includes(0)||sha(prior)!==h)throw Error('版本缺失，或不是可预览的文本');
  return {path,expected,version:h,seq:snapshot.seq,diff:diff(prior,b,scrub)};
}
export async function restoreChange(snapshot:Snapshot,blob:(h:string)=>string,undoFile:string,tree:Worktree|undefined,
    path:string,expected:string,undo:boolean){
  const name=cleanPath(path);
  if(tree&&(!ownedBy(tree,name)||snapshot.root!==tree.path))throw Error('该文件不在本分支可写范围');
  const h=snapshot.files[name];
  if(!h)throw Error('快照不存在该文件');
  const current=await inspected(snapshot.root,name,expected);
  let bytes:Buffer,mode:number;
  if(undo){
    const u=JSON.parse(await readFile(undoFile,'utf8'));
    bytes=Buffer.from(u.data,'base64');mode=u.mode;
    if(u.seq!==snapshot.seq||u.path!==path||u.expected!==h||h!==expected||sha(bytes)!==u.digest||bytes.length>limit)
      throw Error('撤销记录与当前文件不符');
  }else{
    if((await lstat(blob(h))).size>limit)throw Error('旧版本过大');
    bytes=await readFile(blob(h));mode=snapshot.modes[name];
    if(sha(bytes)!==h||bytes.includes(0))throw Error('无法验证旧版本');
    await atomicWrite(undoFile,JSON.stringify({path,seq:snapshot.seq,expected:h,mode:current.mode,
      data:current.b.toString('base64'),digest:expected}),{});
  }
  await atomicWrite(current.path,bytes,{validate:()=>checkCurrent(current.path,expected)});
  await chmod(current.path,mode&0o777);
  if(undo)await rm(undoFile,{force:true});
  return {path,seq:snapshot.seq,digest:sha(bytes),canUndo:!undo};
}
