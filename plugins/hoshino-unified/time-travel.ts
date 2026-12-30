import {changes,previewChange,restoreChange} from './revision.js';
import {createHash} from 'node:crypto';
import {join,relative,resolve,isAbsolute,dirname} from 'node:path';
import {readFile,readdir,mkdir,rm,lstat,chmod,realpath} from 'node:fs/promises';
import {atomicWrite} from './core.js';
import {hashTree,Worktrees,privatePath} from './worktree.js';
import {cleanPath} from './swarm.js';
const sha=(s:string|Buffer)=>createHash('sha256').update(s).digest('hex');
type CodexPoint={threadId:string;lastTurnId:string;provider:string;model:string;home:string;rollout?:string};
export type Checkpoint={owner:string;seq:number;turn:number;root:string;codex?:CodexPoint};
type Stored=Checkpoint&{files:Record<string,string>;modes:Record<string,number>;digest:string;at:number};
type Integrations={
  forkDsh:(owner:string,seq:number,wid:string,cwd:string)=>Promise<string>;
  forkCodex?:(sid:string,cwd:string,point:CodexPoint)=>Promise<string>;
  rollbackDsh?:(sid:string)=>Promise<void>;
};
export class TimeTravel{
  // Serialise the short publication and GC boundary. A new object must not be
  // collected between its creation and the commit of its referencing snapshot.
  private tail:Promise<unknown>=Promise.resolve();
  private queue=new Map<string,Promise<any>>();
  private failure=new Map<string,string>();
  constructor(private base:string,private workspace:string,readonly wt:Worktrees,private service:Integrations){}
  private home(id:string){return join(this.base,'sessions',sha(id));}
  private blob(hash:string){
    if(!/^[0-9a-f]{64}$/.test(hash))throw Error('无效的快照指纹');
    return join(this.base,'objects',hash.slice(0,2),hash);
  }
  private path(id:string,seq:number){
    if(!id||!Number.isSafeInteger(seq)||seq<0)throw Error('会话或事件序号无效');
    return join(this.home(id),seq+'.json');
  }
  private async read(id:string,seq:number){
    const p=JSON.parse(await readFile(this.path(id,seq),'utf8')) as Stored;
    const {digest,...data}=p;
    if(p.owner!==id||p.seq!==seq||sha(JSON.stringify(data))!==digest)throw Error('工作区快照不完整');
    const r=relative(await realpath(this.workspace),await realpath(p.root));
    if(r==='..'||r.startsWith('../')||isAbsolute(r))throw Error('快照不在当前项目');
    return p;
  }
  private summary(s:Stored){
    return {seq:s.seq,turn:s.turn,at:s.at,digest:s.digest,files:Object.keys(s.files).length,codex:!!s.codex};
  }
  capture(point:Checkpoint){
    const sid=point.owner;
    const write=this.tail.catch(()=>{}).then(async()=>{
      const destination=this.path(sid,point.seq),root=await realpath(point.root);
      const rel=relative(await realpath(this.workspace),root);
      if(rel==='..'||rel.startsWith('../')||isAbsolute(rel))throw Error('快照超出工作区');
      if(await lstat(destination).then(()=>true,()=>false))return this.summary(await this.read(sid,point.seq));
      const files=await hashTree(root),modes:Record<string,number>=Object.create(null);
      for(const [name,digest] of Object.entries(files)){
        const path=join(root,cleanPath(name)),st=await lstat(path);
        if(!st.isFile()||st.nlink!==1||await realpath(path)!==path)throw Error('快照包含链接');
        modes[name]=st.mode&0o777;
        const blob=this.blob(digest);
        if(await lstat(blob).then(s=>s.isFile()&&s.size===st.size,()=>false))continue;
        const contents=await readFile(path);
        if(sha(contents)!==digest)throw Error('快照期间文件发生变化');
        await atomicWrite(blob,contents);
      }
      if(JSON.stringify(files)!==JSON.stringify(await hashTree(root)))throw Error('快照期间项目发生变化');
      const source={...point,root,at:Date.now(),files,modes};
      const snapshot={...source,digest:sha(JSON.stringify(source))};
      await atomicWrite(destination,JSON.stringify(snapshot),{});
      this.failure.delete(sid);return this.summary(snapshot);
    });
    this.tail=write;this.queue.set(sid,write);
    return write.catch(e=>{this.failure.set(sid,'本轮快照不可用');throw e;}).finally(()=>{
      if(this.queue.get(sid)===write)this.queue.delete(sid);
    });
  }
  async list(id:string){
    await this.queue.get(id)?.catch(()=>{});
    const names=(await readdir(this.home(id)).catch(()=>[])).filter(s=>/^\d+\.json$/.test(s));
    const items=[];
    for(const name of names.sort((a,b)=>parseInt(b)-parseInt(a)).slice(0,200)){
      try{items.push(this.summary(await this.read(id,parseInt(name))));}
      catch{this.failure.set(id,'部分工作区快照已失效');}
    }
    return {items,warning:this.failure.get(id)};
  }
  private async materialize(folder:string,point:Stored){
      const now=await hashTree(folder);
      for(const f of Object.keys(now))if(!Object.hasOwn(point.files,f))
        await rm(join(folder,cleanPath(f)));
      for(const [name,digest] of Object.entries(point.files)){
        const path=join(folder,cleanPath(name));
        let parent=folder;
        for(const part of name.split('/').slice(0,-1)){
          parent=join(parent,part);
          await mkdir(parent,{mode:0o700}).catch((e:any)=>{if(e.code!=='EEXIST')throw e;});
          if(!(await lstat(parent)).isDirectory()||await realpath(parent)!==parent)throw Error('快照路径不安全');
        }
        const contents=await readFile(this.blob(digest));
        if(sha(contents)!==digest)throw Error('快照文件校验失败');
        await atomicWrite(path,contents);await chmod(path,point.modes[name]&0o777);
      }
      if(JSON.stringify(point.files)!==JSON.stringify(await hashTree(folder)))throw Error('分支文件与快照不一致');
  }
  /** Restore only into a newly created, isolated worktree. Keep the failed attempt for inspection. */
  async rewind(owner:string,seq:number,base:string,session:string,previous?:string){
    await this.queue.get(owner);
    const point=await this.read(owner,seq),old=previous?this.wt.get(previous):undefined;
    if(old?(old.base!==base||old.path!==point.root||!old.sessions.includes(session)||old.merged||old.frozen):point.root!==base)
      throw Error('不能跨项目倒带');
    const w=await this.wt.create(base,'重新执行 · '+point.turn);
    try{
      if(old?.baseHead&&old.baseHead!==w.baseHead)throw Error('主项目已变化');
      await this.materialize(w.path,point);
      w.owned=old?.owned;w.contracts=old?.contracts;
      if(old){old.frozen=true;old.sessions=old.sessions.filter(s=>s!==session);}
      await this.wt.bind(w.id,session);
      return w;
    }catch(e){
      if(old){old.frozen=false;if(!old.sessions.includes(session))old.sessions.push(session);}
      await this.wt.discard(w.id);throw e;
    }
  }
  async fork(owner:string,seq:number,label='倒带分支'){
    await this.queue.get(owner);
    const point=await this.read(owner,seq);
    const w=await this.wt.create(point.root,label.slice(0,80)+' · '+point.turn);
    let child:string|undefined;
    try{
      await this.materialize(w.path,point);
      child=await this.service.forkDsh(owner,seq,w.id,w.path);
      await this.wt.bind(w.id,child);
      let threadId:string|undefined;
      if(point.codex){
        if(!this.service.forkCodex)throw Error('Codex 未就绪，不能丢弃双核历史');
        threadId=await this.service.forkCodex(child,w.path,point.codex);
      }
      return {seq,turn:point.turn,sessionId:child,codex:!!threadId,workspaceId:w.id,branch:w.branch,
        path:relative(this.workspace,w.path),digest:point.digest};
    }catch(e){
      if(child)await this.service.rollbackDsh?.(child).catch(()=>{});
      await this.wt.discard(w.id);throw e;
    }
  }
  async compare(left:string,right:string){
    const a=this.wt.get(left),b=this.wt.get(right);
    if(a.base!==b.base||left===right)throw Error('请选择同一项目的不同分支');
    const [one,two]=await Promise.all([hashTree(a.path),hashTree(b.path)]);
    const paths=[...new Set([...Object.keys(one),...Object.keys(two)])].sort().filter(f=>one[f]!==two[f]&&!privatePath(f));
    return {left,right,total:paths.length,files:paths.slice(0,250).map(path=>({path,left:one[path],right:two[path],
      kind:one[path]&&two[path]?'changed':one[path]?'left':'right'}))};
  }
  async changes(id:string,seq:number,root:string,preview?:{path:string;expected:string;scrub:(s:string)=>string}){
    const snap=await this.read(id,seq);
    if(snap.root!==root)throw Error('当前目录和快照的工作区不同');
    return preview?previewChange(snap,h=>this.blob(h),preview.path,preview.expected,preview.scrub):changes(snap);
  }
  async restore(id:string,seq:number,root:string,path:string,expected:string,undo=false){
    const write=this.tail.catch(()=>{}).then(async()=>{
      const snap=await this.read(id,seq);
      if(snap.root!==root)throw Error('当前目录和快照的工作区不同');
      return restoreChange(snap,h=>this.blob(h),join(this.home(id),'undo.json'),this.wt.forSession(id),path,expected,undo);
    });
    this.tail=write;return write;
  }
  async forget(id:string){
    const sweep=this.tail.catch(()=>{}).then(async()=>{
      await rm(this.home(id),{recursive:true,force:true});
      this.failure.delete(id);
      const keep=new Set<string>(),sessions=join(this.base,'sessions'),objects=join(this.base,'objects');
      const list=async(path:string)=>readdir(path,{withFileTypes:true}).catch((e:any)=>{
        if(e.code==='ENOENT')return [];throw e;
      });
      for(const row of await list(sessions)){
        if(!row.isDirectory()||!/^[a-f0-9]{64}$/.test(row.name))continue;
        const dir=join(sessions,row.name);
        for(const file of await list(dir)){
          if(!file.isFile()||!/^\d+\.json$/.test(file.name))continue;
          const point=JSON.parse(await readFile(join(dir,file.name),'utf8')) as Stored;
          const {digest,...raw}=point;
          if(sha(JSON.stringify(raw))!==digest)throw Error('另一会话的索引不完整，已保留所有快照块');
          for(const key of Object.values(point.files))keep.add(key);
        }
      }
      for(const prefix of await list(objects)){
        if(!prefix.isDirectory()||!/^[a-f0-9]{2}$/.test(prefix.name))continue;
        for(const b of await list(join(objects,prefix.name))){
          if(b.isFile()&&b.name.startsWith(prefix.name)&&/^[0-9a-f]{64}$/.test(b.name)&&!keep.has(b.name))await rm(this.blob(b.name));
        }
      }
    });
    this.tail=sweep;await sweep;
  }
}
