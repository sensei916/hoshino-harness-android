import { mkdir,writeFile,rename,readdir,lstat,open,rm,realpath } from 'node:fs/promises';
import { constants } from 'node:fs';
import { join,resolve,dirname,relative,isAbsolute } from 'node:path';
import { createHash,randomUUID } from 'node:crypto';
import { idOf,profile,relativePath,type Profile } from './schema.js';
const missing=(e:unknown)=>(e as NodeJS.ErrnoException).code==='ENOENT';
export async function folder(p:string){await mkdir(p,{recursive:true,mode:0o700});if(!(await lstat(p)).isDirectory())throw Error('配置目录无效');}
export async function bytes(path:string,limit:number){const fd=await open(path,constants.O_RDONLY|constants.O_NOFOLLOW);try{const st=await fd.stat();if(!st.isFile()||st.size>limit)throw Error('文件超出限制');const dest=Buffer.alloc(st.size);let used=0;while(used<dest.length){const {bytesRead}=await fd.read(dest,used,dest.length-used,used);if(!bytesRead)break;used+=bytesRead;}if(used!==st.size||(await fd.stat()).size!==st.size)throw Error('文件读取期间已改变');return dest;}finally{await fd.close();}}
export async function atomic(path:string,data:string){await folder(dirname(path));const tmp=path+'.'+randomUUID()+'.tmp';try{await writeFile(tmp,data,{mode:0o600,flag:'wx'});await rename(tmp,path);}finally{await rm(tmp,{force:true}).catch(()=>{});}}
export class StudioStore{
 private tail:Promise<unknown>=Promise.resolve();
 constructor(readonly root:string){}
 serial<T>(fn:()=>Promise<T>):Promise<T>{const p=this.tail.then(fn);this.tail=p.catch(()=>{});return p;}
 private base(id:string){return join(this.root,idOf(id));}
 async read(id:string,version?:number):Promise<Profile>{const dir=this.base(id);if(!(await lstat(dir)).isDirectory())throw Error('此角色目录无效');const h=join(dir,'history');if(version!==undefined&&!(await lstat(h)).isDirectory())throw Error('快照目录无效');const path=version===undefined?join(dir,'profile.json'):join(h,String(version)+'.json');const p=profile(JSON.parse((await bytes(path,200_000)).toString('utf8')));if(p.id!==id||version!==undefined&&p.version!==version)throw Error('配置标识不符');return p;}
 async list(){await folder(this.root);const result:Profile[]=[];for(const d of await readdir(this.root,{withFileTypes:true})){if(d.isDirectory()&&/^[a-z][a-z0-9_-]{0,39}$/.test(d.name))try{result.push(await this.read(d.name));}catch(e){if(!missing(e))throw e;}}return result.sort((a,b)=>a.name.localeCompare(b.name,'zh')||a.id.localeCompare(b.id));}
 async history(id:string){const h=join(this.base(id),'history');try{if(!(await lstat(h)).isDirectory())throw Error('快照目录无效');return (await readdir(h,{withFileTypes:true})).filter(f=>f.isFile()&&/^[1-9][0-9]{0,9}\.json$/.test(f.name)).map(f=>Number(f.name.split('.')[0])).sort((a,b)=>b-a);}catch(e){if(missing(e))return[];throw e;}}
 save(input:unknown,expected:number){return this.serial(async()=>{const p=profile(input);let old:Profile|undefined;try{old=await this.read(p.id);}catch(e){if(!missing(e))throw e;}if((old?.version??0)!==expected)throw Error('版本已改变，请重新打开并核对');if(!old&&(await this.list()).length>=96)throw Error('最多保存 96 个角色');
  for(const q of await this.list())if(q.id!==p.id&&q.triggerIds.some(id=>p.triggerIds.includes(id)))throw Error('同一触发器不能绑定两个角色');
  if(old&&JSON.stringify({...p,version:old.version})===JSON.stringify(old))return old;
  const dest=this.base(p.id);await folder(dest);const hist=join(dest,'history');await folder(hist);
  if(old)await atomic(join(hist,old.version+'.json'),JSON.stringify(old));p.version=expected+1;await atomic(join(dest,'profile.json'),JSON.stringify(p));
  for(const n of (await this.history(p.id)).slice(20))await rm(join(hist,n+'.json'));return p;
 });}
 async memory(id:string,mode:Profile['memory']){if(mode==='none')return'';const target=mode==='private'?join(this.base(id),'memory.md'):join(this.root,'_shared-memory.md');try{return (await bytes(target,24000)).toString();}catch(e){if(missing(e))return'';throw e;}}
 async writeMemory(id:string,text:string){await this.read(id);if(Buffer.byteLength(text)>24000)throw Error('记忆限 24 KB');return this.serial(()=>atomic(join(this.base(id),'memory.md'),text));}
 async writeShared(text:string){if(Buffer.byteLength(text)>24000)throw Error('记忆限 24 KB');return this.serial(()=>atomic(join(this.root,'_shared-memory.md'),text));}
}
export async function fileEntry(workspace:string,rel:string,directory=false){
 const p=relativePath(rel,directory),base=await realpath(workspace);let at=base;
 for(const component of p?p.split('/'):[]){at=join(at,component);if((await lstat(at)).isSymbolicLink())throw Error('不接受符号链接');}
 const path=await realpath(at),r=relative(base,path);if(isAbsolute(r)||r.startsWith('..'))throw Error('不在工作区内');return path;
}
export async function browse(workspace:string,rel:string){const dir=await fileEntry(workspace,rel,true);const items=(await readdir(dir,{withFileTypes:true})).filter(x=>x.isDirectory()||x.isFile()).filter(x=>!x.name.startsWith('.')&&!['node_modules','hoshino-isolated'].includes(x.name)).sort((a,b)=>Number(b.isDirectory())-Number(a.isDirectory())||a.name.localeCompare(b.name));if(items.length>1000)throw Error('目录项目过多，请选择更小的目录');return{items:items.map(x=>({path:rel?rel+'/'+x.name:x.name,isDir:x.isDirectory()}))};}
const PAGE_BYTES=16_384;
/** Capture the requested excerpt from the very same descriptor stream that produces its approved digest; never reopen a named file after checking it. */
async function digest(workspace:string,rel:string,want?:{name:string,offset:number}){
 const start=await fileEntry(workspace,rel);let count=0,total=0;const hash=createHash('sha256');let captured:{buf:Buffer,size:number}|undefined;
 const visit=async(path:string,name:string):Promise<void>=>{if(++count>2000)throw Error('目录项目超过 2000');const st=await lstat(path);if(st.isSymbolicLink()||(!st.isFile()&&!st.isDirectory()))throw Error('含不支持的文件类型');
  if(st.isDirectory()){hash.update('dir\0'+name+'\0');const names=(await readdir(path)).sort();for(const child of names)if(!child.startsWith('.')&&!['node_modules','hoshino-isolated'].includes(child))await visit(join(path,child),name?name+'/'+child:child);return;}
  total+=st.size;if(total>128*1024*1024)throw Error('单次指纹计算限 128 MiB');const fd=await open(path,constants.O_RDONLY|constants.O_NOFOLLOW);try{if((await fd.stat()).ino!==st.ino)throw Error('文件已变更');if(name)hash.update('file\0'+name+'\0'+st.size+'\0');
   const offset=want?.name===name?want.offset:undefined;const page=offset===undefined||offset>st.size?undefined:Buffer.alloc(Math.min(PAGE_BYTES,st.size-offset));
   const buf=Buffer.alloc(65536);let pos=0;while(pos<st.size){const {bytesRead:n}=await fd.read(buf,0,Math.min(st.size-pos,buf.length),pos);if(!n)throw Error('文件已变更');hash.update(buf.subarray(0,n));
    if(page&&offset!==undefined){const a=Math.max(pos,offset),b=Math.min(pos+n,offset+page.length);if(a<b)buf.copy(page,a-offset,a-pos,b-pos);}
    pos+=n;}const final=await fd.stat();if(final.size!==st.size||final.mtimeMs!==st.mtimeMs)throw Error('文件已变更');if(page)captured={buf:page,size:st.size};
  }finally{await fd.close();}};
 await visit(start,'');return{sha256:hash.digest('hex'),captured};
}
export async function fingerprint(workspace:string,rel:string){return{path:rel,sha256:(await digest(workspace,rel)).sha256};}
/** A mounted directory is an index, not a prompt. Verify the exact bytes to be used under the mounted tree digest. */
export async function readMount(workspace:string,p:Profile,path:string,offset:number){
 const rel=relativePath(path);const root=p.mounts.find(m=>rel===m.path||rel.startsWith(m.path+'/'));
 if(!root||!p.layers.some(l=>l.key==='knowledge'&&l.enabled))throw Error('这个项目没有挂载到当前角色');
 if(!Number.isSafeInteger(offset)||offset<0)throw Error('无效的读取起点');
 const {sha256,captured}=await digest(workspace,root.path,{name:rel===root.path?'':rel.slice(root.path.length+1),offset});if(sha256!==root.sha256)throw Error('知识文件已改变，请在工坊重新选择并确认指纹');
 if(!captured)throw Error('不是可读文件或起点超出文件长度');const {buf,size}=captured;if(buf.includes(0))throw Error('该资料没有可直接读取的文本层');if(!buf.length)return{path:rel,offset,next:offset,more:false,text:''};
 const split=offset+buf.length<size;
 for(let last=buf.length;last>=Math.max(1,buf.length-(split?3:0));last--){try{const text=new TextDecoder('utf-8',{fatal:true,ignoreBOM:offset!==0}).decode(buf.subarray(0,last));return{path:rel,offset,next:offset+last,more:offset+last<size,text};}catch{/* A byte boundary may bisect a single four-byte scalar. */}}
 throw Error('资料不是 UTF-8 文本，或读取起点不在字符边界');
}
/** Unlike a realpath-on-existing-parent check, a dangling symlink is rejected too. For create, suffixes may not exist yet. */
export async function confinedPath(root:string,input:string){
 const base=await realpath(root),full=resolve(base,input),rel=relative(base,full);if(!rel||isAbsolute(rel)||rel==='..'||rel.startsWith('../'))throw Error('不在授权的工作区');
 let cur=base;for(const component of rel.split('/')){cur=join(cur,component);try{if((await lstat(cur)).isSymbolicLink())throw Error('符号链接不受支持');}catch(e){if(missing(e))break;throw e;}}return full;
}
