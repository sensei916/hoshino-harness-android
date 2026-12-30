import {createRequire} from 'node:module';
import {once} from 'node:events';
import {connect,type TLSSocket} from 'node:tls';
import {createHash,X509Certificate} from 'node:crypto';
import {isIPv4} from 'node:net';

const require=createRequire(import.meta.url);
const Noise=require('noise-handshake'),Cipher=require('noise-handshake/cipher');
const purpose=Buffer.from('app.hoshino.harness/mesh/1');
export type Identity={publicKey:Buffer;secretKey:Buffer};
export type Peer={host:string;port:number;pin:string;serverKey:string};
export function newIdentity():Identity{return new Noise('IK',true).s;}
export function packIdentity(k:Identity){return Buffer.concat([k.publicKey,k.secretKey]).toString('base64');}
export function unpackIdentity(s:string):Identity{
  const k=Buffer.from(s,'base64');
  if(k.length!==64)throw Error('配对标识已失效');
  return {publicKey:k.subarray(0,32),secretKey:k.subarray(32)};
}
export function privateAddress(host:string){
  if(!isIPv4(host))return false;
  const [a,b]=host.split('.').map(Number);
  return a===127||a===10||a===172&&b>=16&&b<=31||a===192&&b===168||a===100&&b>=64&&b<=127;
}
export function peer(p:Peer):Peer{
  if(!p||!privateAddress(p.host)||!Number.isInteger(p.port)||p.port<1||p.port>65535||
    ![p.pin,p.serverKey].every(x=>typeof x==='string'&&/^[a-f0-9]{64}$/.test(x)))throw Error('请粘贴自有电脑的局域网、Tailscale 或 SSH 隧道配对信息');
  return {host:p.host,port:p.port,pin:p.pin,serverKey:p.serverKey};
}
export function pin(cert:Buffer){
  const c=new X509Certificate(cert),time=Date.now();
  if(Date.parse(c.validFrom)>time||Date.parse(c.validTo)<=time)throw Error('配对证书不在有效期内');
  return createHash('sha256').update(c.raw).digest('hex');
}
class Wire{
  private iter:AsyncIterator<Buffer>;
  private buf:Buffer=Buffer.alloc(0);
  constructor(readonly socket:TLSSocket){
    this.iter=socket[Symbol.asyncIterator]();
    socket.setNoDelay(true);
    socket.on('error',()=>{socket.destroy();});
    this.deadline(7000);
  }
  deadline(ms:number){this.socket.setTimeout(ms);return this;}
  private async take(n:number){
    while(this.buf.length<n){
      const row=await this.iter.next();
      if(row.done)throw Error('算力节点已断开');
      this.buf=this.buf.length?Buffer.concat([this.buf,row.value]):row.value;
    }
    const b=this.buf.subarray(0,n);this.buf=this.buf.subarray(n);
    return b;
  }
  async read(){
    const n=(await this.take(2)).readUInt16BE();
    if(n<16)throw Error('无效帧');
    return this.take(n);
  }
  async write(data:Buffer){
    if(data.length>65535||this.socket.destroyed)throw Error('无法发送数据帧');
    const len=Buffer.alloc(2);len.writeUInt16BE(data.length);
    if(!this.socket.write(Buffer.concat([len,data])))await once(this.socket,'drain');
  }
}
export class Link{
  private tx;private rx;
  constructor(private wire:Wire,state:any){
    this.tx=new Cipher(state.tx);this.rx=new Cipher(state.rx);
    this.wire.deadline(60000);
  }
  close(){this.wire.socket.destroy();}
  timeout(ms:number){this.wire.deadline(ms);}
  async send(obj:unknown){
    const b=Buffer.from(JSON.stringify(obj));
    if(b.length>2097152)throw Error('单次回执过大');
    for(let i=0;i<b.length;i+=60000){
      const part=Buffer.concat([Buffer.of(Number(i+60000<b.length)),b.subarray(i,i+60000)]);
      await this.wire.write(this.tx.encrypt(part));
    }
  }
  async read(){
    const chunks:Buffer[]=[];let size=0;
    for(;;){
      const b:Buffer=this.rx.decrypt(await this.wire.read());
      if(b.length<2||b[0]>1||(size+=b.length-1)>2097152||chunks.length>=36)throw Error('节点回执无效');
      chunks.push(b.subarray(1));
      if(!b[0])return JSON.parse(Buffer.concat(chunks).toString('utf8'));
    }
  }
  async ask(req:unknown){
    await this.send(req);
    const r=await this.read();
    if(!r?.ok)throw Error('节点未完成操作 '+String(r?.code??'FAILED').replace(/[^0-9A-Z_]/g,'').slice(0,40));
    return r.value;
  }
}
export async function dial(p:Peer,key:Identity,signal?:AbortSignal,timeout=1800){
  peer(p);signal?.throwIfAborted();
  // The operator pairs a self-signed certificate. Verify the entire DER fingerprint before writing any app data.
  const s=connect({host:p.host,port:p.port,minVersion:'TLSv1.3',rejectUnauthorized:false});
  const stop=()=>s.destroy();signal?.addEventListener('abort',stop,{once:true});
  s.once('close',()=>signal?.removeEventListener('abort',stop));
  s.on('timeout',stop);
  const wire=new Wire(s).deadline(timeout);
  try{
    await Promise.race([once(s,'secureConnect'),once(s,'close').then(()=>{throw Error('连接已关闭');})]);
    if(pin(s.getPeerCertificate().raw)!==p.pin)throw Error('节点证书指纹变化，未发送数据');
    const state=new Noise('IK',true,key);
    state.initialise(purpose,Buffer.from(p.serverKey,'hex'));
    await wire.write(state.send());
    state.recv(await wire.read());
    return new Link(wire,state);
  }catch(err){stop();throw err;}
}
export async function accept(s:TLSSocket,key:Identity,allows:(pub:string)=>boolean){
  s.on('timeout',()=>s.destroy());
  const wire=new Wire(s),state=new Noise('IK',false,key);
  state.initialise(purpose);
  state.recv(await wire.read());
  const pub=state.rs.toString('hex');
  if(!allows(pub))throw Error('尚未配对');
  await wire.write(state.send());
  return {link:new Link(wire,state),pub};
}
