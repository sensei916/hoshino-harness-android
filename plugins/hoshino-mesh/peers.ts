import {mkdir,readFile,writeFile,rename,rm,realpath} from 'node:fs/promises';
import {join} from 'node:path';
import {randomUUID,createHash} from 'node:crypto';
import type {Context} from '../../node-host/src/platform.js';
import type {} from '../hoshino-unified/studio.js';
import {dial,peer,type Peer,type Identity,type Link} from './transport.js';
import {addresses,discover,type Role} from './mdns.js';
import {Cas} from './cas-sync.js';
import {request,acceptPatch,type WriterRequest} from './writer.js';
import {startWorker,type Features} from './worker.js';
import {Scheduler,type Request} from './scheduler.js';
import {topics} from './jobs.js';

export type Device={id:string;label:string;card:Peer;role:Role;offset?:number};
type Caps={role:Role;tasks:string[];drivers:string[];slots:number;hardware4k:boolean;checked:number};
const fingerprint=(v:string)=>createHash('sha256').update(v).digest('hex');
const deviceId=(p:Peer)=>fingerprint(p.serverKey).slice(0,20);
const title=(s:any)=>String(s??'').replace(/[^\p{L}\p{N} ._-]/gu,'').slice(0,28);
function describe(raw:any):Caps{
  if(!raw||raw.version!==2||!['worker','handset'].includes(raw.role))throw Error('需要支持第二版协议的自有节点');
  const role=raw.role as Role;
  return {role,tasks:topics.filter(t=>raw.tasks?.includes(t)),drivers:['dsh','codex'].filter(t=>raw.drivers?.includes(t)),
    slots:role==='handset'?3:0,hardware4k:raw.hardware4k===true,checked:Date.now()};
}
export class PeerHub{
  private mutex=Promise.resolve();
  private servers?:Awaited<ReturnType<typeof startWorker>>;
  private online=new Map<string,Caps>();
  private active=new Map<AbortController,{id:string;sid:string}>();
  private dir:string;
  private file:string;
  constructor(private ctx:Context,base:string,private key:()=>Promise<Identity>,private handset:NonNullable<Features['handset']>){
    this.dir=join(base,'hive-v2');this.file=join(this.dir,'devices.json');
  }
  async list():Promise<Device[]>{
    try{
      const rows=JSON.parse(await readFile(this.file,'utf8'));
      if(!Array.isArray(rows)||rows.length>12)throw Error();
      return rows.map(d=>{
        const card=peer(d.card);
        if(deviceId(card)!==d.id||!['worker','handset'].includes(d.role)||d.role==='handset'&&![4,7].includes(d.offset))throw Error();
        return {id:d.id,label:title(d.label),card,role:d.role,offset:d.offset};
      });
    }catch(e:any){if(e.code==='ENOENT')return [];throw Error('设备配置读取失败，未自动覆盖');}
  }
  private async write(rows:Device[]){
    await mkdir(this.dir,{recursive:true,mode:0o700});
    const part=this.file+'.'+randomUUID();
    await writeFile(part,JSON.stringify(rows),{flag:'wx',mode:0o600});await rename(part,this.file);
  }
  async status(){
    const rows=await this.list();
    return {devices:rows.map(d=>{
      const caps=this.online.get(d.id);
      return {id:d.id,name:d.label,role:d.role,firstLane:d.offset,lastLane:d.offset?d.offset+2:undefined,
        capabilities:caps,online:!!caps&&Date.now()-caps.checked<60000};
    }),active:this.active.size,sharing:!!this.servers};
  }
  private async use<T>(d:Device,sid:string,signal:AbortSignal,fn:(link:Link,caps:Caps,s:AbortSignal)=>Promise<T>){
    const op=new AbortController(),s=AbortSignal.any([op.signal,signal]);
    this.active.set(op,{sid,id:d.id});
    let link:Link|undefined;
    try{
      link=await dial(d.card,await this.key(),s,6000);
      const caps=describe(await link.ask({op:'status'}));
      if(caps.role!==d.role)throw Error('设备角色变化，请重新配对');
      this.online.set(d.id,caps);
      return await fn(link,caps,s);
    }catch(e){this.online.delete(d.id);throw e;}
    finally{link?.close();this.active.delete(op);}
  }
  async control(sid:string,q:Record<string,unknown>){
    const action=String(q.action??'status');
    if(action==='discover')return {offers:await discover(String(q.host))};
    const job=this.mutex.catch(()=>{}).then(async()=>{
      const rows=await this.list(),key=await this.key();
      const pub=key.publicKey.toString('hex');
      if(action==='pair'){
        const card=peer(JSON.parse(String(q.contact)));
        const id=deviceId(card);
        if(card.serverKey===pub||rows.some(d=>d.id===id)||rows.length>=12)throw Error('节点重复或已达到设备上限');
        const link=await dial(card,key,AbortSignal.timeout(10000),6000);
        try{
          const caps=describe(await link.ask({op:'status'}));
          const offset=caps.role==='handset'?[4,7].find(n=>!rows.some(r=>r.offset===n)):undefined;
          if(caps.role==='handset'&&!offset)throw Error('第 4–9 路已全部分配');
          const label=title(q.name)||(caps.role==='handset'?'备用手机':'工作节点')+' '+(rows.length+1);
          await this.write([...rows,{id,card,role:caps.role,label,offset}]);this.online.set(id,caps);
        }finally{link.close();}
      }else if(action==='forget'){
        const id=String(q.id);if(!rows.some(d=>d.id===id))throw Error('设备不存在');
        for(const [ctrl,data] of this.active)if(data.id===id)ctrl.abort();
        await this.write(rows.filter(r=>r.id!==id));this.online.delete(id);
        await rm(join(this.dir,'cache',id),{force:true,recursive:true});
      }else if(action==='probe'){
        await Promise.allSettled(rows.map(d=>this.use(d,sid,AbortSignal.timeout(8000),async()=>true)));
      }else if(action==='share'){
        if(this.servers)throw Error('本机已在提供虚拟屏');
        const host=String(q.host),allow=String(q.primary);
        if(allow===pub||!/^[a-f0-9]{64}$/.test(allow))throw Error('请输入主手机的公开配对标识');
        const port=q.port===undefined?17733:Number(q.port);
        if(!Number.isInteger(port)||port<0||port>65535)throw Error('端口无效');
        this.servers=await startWorker(join(this.dir,'handset'),host,port,[allow],{},
          {identity:key,mdns:q.mdns===true,handset:this.handset});
      }else if(action==='stop'){await this.closeServer();}
      else if(action!=='status')throw Error('未知设备操作');
      const devices=await this.list();
      return {...await this.status(),publicKey:pub,addresses:addresses(),contact:this.servers?.peer,
        advertising:this.servers?.advertising,paired:devices.map(d=>({id:d.id,host:d.card.host,pin:d.card.pin}))};
    });
    this.mutex=job.then(()=>{},()=>{});return job;
  }
  private async device(id:string){
    const d=(await this.list()).find(d=>d.id===id&&d.role==='worker');
    if(!d)throw Error('请先在算力页配对工作节点');return d;
  }
  async writeLane(sid:string,root:string,id:string,raw:WriterRequest,signal:AbortSignal){
    const d=await this.device(id),q=request(raw);
    if(root!==await realpath(root))throw Error('目录不能是链接');
    const w=this.ctx.hoshinoSwarm.wt.forSession(sid);
    if(!w?.owned||w.path!==root||w.baseHead!==q.base||JSON.stringify(w.owned)!==JSON.stringify(q.owned)||
      JSON.stringify(w.contracts??[])!==JSON.stringify(q.contracts))throw Error('请求的写入范围与隔离副本不一致');
    return this.use(d,sid,signal,async(link,caps,s)=>{
      if(!caps.drivers.includes(q.core))throw Error('指定节点没有启用该执行器');
      link.timeout(1860000);
      const patch=await link.ask({...q,op:'writer'});link.timeout(60000);
      return acceptPatch(root,q,patch,link,new Cas(join(this.dir,'cache',id)),s);
    });
  }
  async phone(sid:string,lane:number,intent:string,operation:string,signal:AbortSignal){
    if(!Number.isInteger(lane)||lane<4||lane>9||typeof intent!=='string'||!intent.trim()||intent.length>512||
      /(?:bearer\s+|sk-[\w-]{12,}|password\s*=|cookie:|token\s*=)/i.test(intent))throw Error('请指定第 4–9 路及不含凭据的操作');
    const d=(await this.list()).find(r=>r.offset&&lane>=r.offset&&lane<r.offset+3);
    if(!d)throw Error('这一路还没有绑定备用手机');
    return this.use(d,sid,signal,async link=>{
      const slot=1+lane-d.offset!;
      link.timeout(300000);
      const r=await link.ask({op:'handset',slot,intent,operation});
      if(r?.slot!==slot||typeof r.ok!=='boolean'||!/^[a-f0-9]{64}$/.test(r.receipt))throw Error('缺少匹配的操作回执');
      return {ok:r.ok,lane,device:d.id,ms:r.ms,receipt:r.receipt};
    });
  }
  async submit(sid:string,root:string,id:string,q:Request,signal:AbortSignal){
    const d=await this.device(id),op=new AbortController();
    this.active.set(op,{sid,id});
    try{
      const scheduler=new Scheduler(join(this.dir,'cache',id),this.ctx.studioRuntime,this.key);
      scheduler.current=async()=>d.card;
      return await scheduler.submit(sid,root,q,AbortSignal.any([op.signal,signal]));
    }finally{this.active.delete(op);}
  }
  abort(sid?:string){for(const [c,data] of this.active)if(!sid||data.sid===sid)c.abort();}
  async closeServer(){const current=this.servers;this.servers=undefined;await current?.close();}
  async close(){this.abort();await this.mutex;await this.closeServer();}
}
