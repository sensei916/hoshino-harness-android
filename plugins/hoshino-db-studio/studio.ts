import {randomUUID} from 'node:crypto';
import type {StudioRuntime} from '../hoshino-unified/studio.js';
import {inspect,explain,plan,dryRun,scripts,type Projection,type Migration} from './sqlite.js';
import {endpoint,inspectLocal,type Endpoint} from './tunnels.js';

type Source={path?:string;tunnel?:string};
type Entry={key:string;target:Endpoint;owner:string;expires:number;timer:NodeJS.Timeout;stop:AbortController};
const only=(s:Source)=>{if(!!s.path===!!s.tunnel)throw Error('请选择一个工作区数据库或已连接的本地隧道');};

export class DbStudio{
  private entries=new Map<string,Entry>();
  private busy=new Set<string>();
  constructor(private rt:StudioRuntime){}
  private selected(owner:string,key:string){
    const t=this.entries.get(key);
    if(!t||t.owner!==owner||t.expires<=Date.now())throw Error('当前会话找不到这个数据源，请重新连接');
    return t;
  }
  private info(e:Entry){
    return {tunnel:e.key,dialect:e.target.dialect,port:e.target.port,expires:e.expires};
  }
  status(owner:string){
    return {tunnels:[...this.entries.values()].filter(e=>e.owner===owner&&e.expires>Date.now()).map(e=>this.info(e))};
  }
  close(owner?:string,key?:string){
    if(key)this.selected(owner!,key);
    for(const [id,t] of this.entries)if((!owner||owner===t.owner)&&(!key||key===t.key)){
      clearTimeout(t.timer);t.stop.abort();this.entries.delete(id);
    }
    return {closed:true};
  }
  private async attach(owner:string,data:Record<string,unknown>,signal:AbortSignal){
    const target=endpoint(data);
    if(this.entries.size>=8)throw Error('请先断开一个数据库连接');
    const stop=new AbortController(),key=randomUUID(),ttl=30*60000;
    const timer=setTimeout(()=>{stop.abort();this.entries.delete(key);},ttl).unref();
    const row={key,target,owner,timer,stop,expires:Date.now()+ttl};
    this.entries.set(key,row);
    try{
      const schema=await inspectLocal(target,undefined,AbortSignal.any([stop.signal,signal]));
      stop.signal.throwIfAborted();
      return {...this.info(row),schema};
    }catch(e){clearTimeout(timer);this.entries.delete(key);throw e;}
  }
  private async file(root:string,name?:string){
    if(!name||typeof name!=='string'||!/\.(?:db|sqlite|sqlite3|db3)$/i.test(name))throw Error('请输入项目内的 SQLite 文件路径');
    return this.rt.file(root,name);
  }
  async read(owner:string,root:string,s:Source,signal:AbortSignal,projection?:Projection){
    only(s);signal.throwIfAborted();
    if(s.tunnel){
      const t=this.selected(owner,s.tunnel);
      return inspectLocal(t.target,projection,AbortSignal.any([t.stop.signal,signal]));
    }
    const file=await this.file(root,s.path);
    try{return projection?explain(file,projection):inspect(file);}
    catch(e:any){
      if(e.code?.startsWith('ERR_SQLITE'))throw Error('SQLite 结构检查失败，请选择有效的开发数据库');
      throw e;
    }
  }
  async migration(owner:string,root:string,s:Source,q:Migration,signal:AbortSignal,output?:string){
    only(s);signal.throwIfAborted();
    if(!q||typeof q!=='object')throw Error('需要迁移说明');
    const pair=plan(q,s.tunnel?'postgres':'sqlite');
    let result:Awaited<ReturnType<typeof dryRun>>|{up:string;down:string;verified:false;method:string;sourceChanged:false};
    if(s.tunnel){
      const t=this.selected(owner,s.tunnel);
      if(t.target.dialect!=='postgres')throw Error('Redis 不支持 SQL 迁移');
      const schema=await this.read(owner,root,s,signal);
      if(!('tables' in schema))throw Error('结构不可用');
      const tbl=schema.tables.find(v=>v.name===q.table);
      if(q.kind==='create_table'?!!tbl:!tbl)throw Error('目标表状态不符合迁移条件');
      if(tbl&&tbl.columns.some(c=>c.name===q.column)!==(q.kind==='create_index'))throw Error('目标列状态不符合迁移条件');
      result={up:pair.up.replace('TABLE ','TABLE "public".').replace(' ON ',' ON "public".'),
        down:pair.down.replace('TABLE ','TABLE "public".').replace('INDEX ','INDEX "public".'),
        verified:false,method:'仅生成草案，未在远端执行',sourceChanged:false};
    }else{
      const file=await this.file(root,s.path);
      if(this.busy.has(file))throw Error('请等待上次迁移预演完成');
      this.busy.add(file);
      try{result=await dryRun(file,q,signal);}
      catch(e:any){
        if(e.code?.startsWith('ERR_SQLITE'))throw Error('迁移预演失败，请检查表和列的状态');
        throw e;
      }finally{this.busy.delete(file);}
    }
    if(output)await scripts(await this.rt.file(root,output,'output'),result,signal);
    return {...result,output};
  }
  async control(owner:string,root:string,q:Record<string,unknown>){
    if(!owner)throw Error('请选择本地会话');
    const signal=AbortSignal.timeout(12000);
    if(q.action==='attach')return this.attach(owner,q,signal);
    if(q.action==='detach')return this.close(owner,String(q.tunnel));
    const s={path:typeof q.path==='string'?q.path:undefined,tunnel:typeof q.tunnel==='string'?q.tunnel:undefined};
    if(q.action==='inspect')return this.read(owner,root,s,signal);
    if(q.action==='explain'&&q.query)return this.read(owner,root,s,signal,q.query as Projection);
    // The native screen previews drafts. File export goes through DSH permission tiers.
    if(q.action==='plan')return this.migration(owner,root,s,q.change as Migration,signal);
    if(!q.action||q.action==='status')return this.status(owner);
    throw Error('不支持的数据库操作');
  }
}
