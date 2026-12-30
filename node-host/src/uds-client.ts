import {createConnection,type Socket} from 'node:net';
export const MAGIC=0x484d3401;
export const LIMIT=16*1024*1024;
export function header(id:number,length:number) {
  const h=Buffer.allocUnsafe(12);
  h.writeUInt32BE(MAGIC);h.writeUInt32BE(id,4);h.writeUInt32BE(length,8);return h;
}
export class Frames {
  private fragments:Buffer[]=[];
  private size=0;
  private needed=12;
  private id?:number;
  constructor(readonly accept:(id:number,b:Buffer)=>void){}
  push(b:Buffer){
    while(b.length){
      const n=Math.min(this.needed-this.size,b.length);
      this.fragments.push(b.subarray(0,n));b=b.subarray(n);this.size+=n;
      if(this.size!==this.needed)continue;
      const part=this.fragments.length===1?this.fragments[0]!:Buffer.concat(this.fragments,this.size);
      this.size=0;this.fragments=[];
      if(this.id===undefined){
        if(part.readUInt32BE()!==MAGIC)throw Error('UDS 协议错误');
        this.id=part.readUInt32BE(4);this.needed=part.readUInt32BE(8);
        if(this.needed<1||this.needed>LIMIT)throw Error('UDS 帧长度错误');
      }else{
        const id=this.id;this.id=undefined;this.needed=12;this.accept(id,part);
      }
    }
  }
}
interface Pending {done:(value:unknown)=>void;fail:(e:Error)=>void}
export class UdsClient {
  private seq=0;
  private socket?:Socket;
  private connecting?:Promise<Socket>;
  private jobs=new Map<number,Pending>();
  constructor(readonly path:string,private token:string){}
  private inherited?:Socket;
  attach(sock:Socket) {if(this.socket||this.connecting)throw Error('UDS 正在使用');this.inherited=sock;}
  private async open(){
    if(this.socket&&!this.socket.destroyed)return this.socket;
    if(this.connecting)return this.connecting;
    this.connecting=new Promise<Socket>((resolve,reject)=>{
      const existing=this.inherited;this.inherited=undefined;
      const sock=existing??createConnection({path:this.path});
      const timer=setTimeout(()=>sock.destroy(Error('UDS 连接超时')),1500);
      const frames=new Frames((id,b)=>{
        const reply=JSON.parse(b.toString('utf8'));
        if(id===0){
          if(reply.ok!==true){sock.destroy();return;}
          clearTimeout(timer);this.socket=sock;resolve(sock);return;
        }
        const request=this.jobs.get(id);
        if(!request)return;
        if(reply.ok)request.done(reply.value);else request.fail(Error(String(reply.error??'本机回调失败')));
      });
      sock.on('data',b=>{try{frames.push(b);}catch{sock.destroy();}});
      if(existing)this.send(sock,0,{auth:this.token});
      else sock.once('connect',()=>this.send(sock,0,{auth:this.token}));
      sock.on('error',()=>{});
      sock.once('close',()=>{
        clearTimeout(timer);
        reject(Object.assign(Error('UDS 未连接'),{beforeSend:true}));
        if(this.socket===sock){
          this.socket=undefined;
          for(const job of this.jobs.values())job.fail(Error('UDS 连接中断，操作没有自动重放'));
        }
      });
    }).finally(()=>{this.connecting=undefined;});
    return this.connecting;
  }
  private send(sock:Socket,id:number,payload:unknown){
    const body=Buffer.from(JSON.stringify(payload));
    if(body.length>LIMIT)throw Error('UDS 消息过大');
    sock.cork();sock.write(header(id,body.length));sock.write(body);sock.uncork();
  }
  async call<T>(method:string,body:unknown={},signal:AbortSignal=AbortSignal.timeout(300000)){
    signal.throwIfAborted();const sock=await this.open();signal.throwIfAborted();
    this.seq=(this.seq%0x7ffffffe)+1;
    const id=this.seq;
    return new Promise<T>((resolve,reject)=>{
      const clean=()=>{signal.removeEventListener('abort',abort);this.jobs.delete(id);};
      const abort=()=>{
        clean();
        if(!sock.destroyed)this.send(sock,0,{cancel:id});
        reject(signal.reason);
      };
      this.jobs.set(id,{done:v=>{clean();resolve(v as T);},fail:e=>{clean();reject(e);}});
      signal.addEventListener('abort',abort,{once:true});
      try{this.send(sock,id,{method,body});}catch(e){clean();reject(e);}
    });
  }
  close(){this.socket?.destroy();this.token='';}
}
