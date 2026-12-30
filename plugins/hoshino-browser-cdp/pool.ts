import {Pipe} from './pipe.js';
import {DesktopTab} from './desktop.js';
import {DeltaTree,validate,type Request,type Snapshot} from './axtree.js';
import type {StudioRuntime} from '../hoshino-unified/studio.js';
type Bridge=(a:Record<string,unknown>,s?:AbortSignal)=>Promise<Snapshot>;
type Tab={impl?:DesktopTab;tree:DeltaTree;used:number;owner:string;name:string};
export class BrowserPool{
  private tabs=new Map<string,Tab>();
  private queues=new Map<string,Promise<unknown>>();
  private pipe:Pipe;
  constructor(rt:StudioRuntime,private bridge?:Bridge,private maxTabs=6){
    this.pipe=new Pipe(rt);
  }
  dispatch(r:Request):Promise<Snapshot>{
    validate(r);
    const key=JSON.stringify([r.sessionId,r.tab]);
    const work=(this.queues.get(key)??Promise.resolve()).catch(()=>{}).then(()=>this.locked(key,r));
    this.queues.set(key,work);
    return work.finally(()=>{if(this.queues.get(key)===work)this.queues.delete(key);});
  }
  private async release(key:string,t:Tab){
    this.tabs.delete(key);
    if(t.impl)await t.impl.close();
    else await this.bridge!({sessionId:t.owner,tab:t.name,action:'close'}).catch(()=>{});
  }
  private async locked(key:string,r:Request):Promise<Snapshot>{
    r.signal?.throwIfAborted();
    let t=this.tabs.get(key);
    if(r.action==='close'){
      if(t)await this.release(key,t);
      return {nodes:[],covered:[],overflow:0,issues:[],viewport:{width:r.width,height:r.height},engine:'closed',touch:false};
    }
    if(r.action==='open'){
      if(t)await this.release(key,t);
      if(this.tabs.size>=this.maxTabs)throw Error('请先释放已使用的标签页');
      t={tree:new DeltaTree(),used:Date.now(),owner:r.sessionId,name:r.tab,impl:this.bridge?undefined:new DesktopTab(this.pipe)};
      this.tabs.set(key,t);
    }
    if(!t)throw Error('尚未为本会话打开该标签');
    t.used=Date.now();
    try{
      const {signal,...body}=r;
      if(t.impl&&r.action==='open')await t.impl.open(r);
      signal?.throwIfAborted();
      const snap=t.impl?await t.impl.step(r):await this.bridge!(body,signal);
      if(!snap||!Array.isArray(snap.nodes))throw Error('无效的浏览器响应');
      signal?.throwIfAborted();
      return t.tree.diff(snap,!!r.delta);
    }catch(e){
      if(r.action==='open'||r.signal?.aborted)await this.release(key,t);
      throw e;
    }
  }
  async dispose(sid?:string){
    await Promise.allSettled([...this.queues.values()]);
    await Promise.allSettled([...this.tabs.entries()].filter(([,t])=>!sid||t.owner===sid).map(([k,t])=>this.release(k,t)));
    if(!sid)await this.pipe.stop();
  }
}
