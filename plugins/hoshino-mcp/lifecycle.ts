import {createHmac} from 'node:crypto';
import {createSocket} from 'node:dgram';
import {setTimeout as wait} from 'node:timers/promises';
import {isLoopback} from './core.js';

export const wakeProfileKey = 'lifecycle.profile';
type Hook = {url:string; method:'GET'|'POST'|'PUT'; headers:Record<string,string>; body?:string; hmacKey?:string; status?:number; contains?:string};
type WakeStep = {kind:'wol';mac:string;host:string;port:number} | {kind:'hook';hook:Hook};
export type WakeProfile = {wake:WakeStep[]; health?:Hook; sleep?:Hook; idleMs:number; deadlineMs:number; firstFrame?:string};
type Phase = 'idle'|'probing'|'waking'|'connecting'|'ready'|'sleeping'|'asleep'|'failed';

function numeric(value:unknown, low:number, high:number, fallback:number) {
  if (value === undefined) return fallback;
  if (typeof value !== 'number' || !Number.isInteger(value) || value < low || value > high) throw Error('时间或端口超出范围');
  return value;
}

function hook(value:unknown, defaultMethod:Hook['method']): Hook {
  if (!value || typeof value !== 'object' || Array.isArray(value)) throw Error('请填写 HTTP 钩子');
  const row=value as Record<string,unknown>;
  const url=new URL(String(row.url??''));
  if (url.username || url.password || url.hash || url.href.length > 2048 ||
      (url.protocol !== 'https:' && !(url.protocol === 'http:' && isLoopback(url.hostname)))) {
    throw Error('钩子请使用 HTTPS，或本机回环 HTTP');
  }
  const method=row.method??defaultMethod;
  if (method!=='GET'&&method!=='POST'&&method!=='PUT') throw Error('此钩子仅支持 GET、POST 和 PUT');
  if (defaultMethod==='GET'&&method!=='GET') throw Error('就绪探测必须使用 GET');
  const headers:Record<string,string>={};
  const configured=row.headers??{};
  if (typeof configured!=='object'||!configured||Array.isArray(configured)||Object.keys(configured).length>20) throw Error('请求头格式不正确');
  for (const [key, val] of Object.entries(configured)) {
    if (!/^[A-Za-z0-9-]{1,64}$/.test(key) || /^(host|connection|content-length|transfer-encoding|x-hoshino-signature)$/i.test(key) ||
        typeof val!=='string'||val.length>2048||/[\r\n\x00]/.test(val)) throw Error('请求头格式不正确');
    headers[key]=val;
  }
  if (row.body!==undefined&&(method==='GET'||typeof row.body!=='string'||row.body.length>16_384)) throw Error('请求正文不适用于这个钩子');
  if (row.hmacKey!==undefined&&(typeof row.hmacKey!=='string'||row.hmacKey.length<16||row.hmacKey.length>512)) throw Error('签名密钥长度无效');
  if (row.contains!==undefined&&(typeof row.contains!=='string'||!row.contains||row.contains.length>512)) throw Error('响应匹配文本无效');
  const status=row.status===undefined ? undefined : numeric(row.status,100,599,200);
  return {url:url.href,method,headers,body:row.body as string|undefined,hmacKey:row.hmacKey as string|undefined,status,contains:row.contains as string|undefined};
}

export function wakeProfile(json:string): WakeProfile {
  if (json.length>32_768) throw Error('唤醒配置太大');
  const row=JSON.parse(json);
  if (!row||typeof row!=='object'||Array.isArray(row)) throw Error('唤醒配置必须是对象');
  if (!Array.isArray(row.wake)||row.wake.length>4) throw Error('最多可配置四种唤醒步骤');
  const wake:WakeStep[]=row.wake.map((step:Record<string,unknown>)=>{
    if (step?.kind==='hook') return {kind:'hook',hook:hook(step,'POST')};
    if (step?.kind==='wol'&&typeof step.mac==='string') {
      magicPacket(step.mac);
      const host=String(step.host??'255.255.255.255');
      if (!/^[a-z0-9.-]{1,253}$/i.test(host)) throw Error('唤醒目标必须是 IPv4 地址或主机名');
      return {kind:'wol',mac:step.mac,host,port:numeric(step.port,1,65535,9)};
    }
    throw Error('请选择网络魔术包或 HTTP 唤醒钩子');
  });
  const firstFrame=row.firstFrame===undefined ? undefined : String(row.firstFrame);
  if (firstFrame!==undefined&&(!firstFrame||firstFrame.length>2048)) throw Error('首帧资源地址无效');
  return {wake,health:row.health!==undefined?hook(row.health,'GET'):undefined,
    sleep:row.sleep!==undefined?hook(row.sleep,'POST'):undefined,
    idleMs:numeric(row.idleMs,30_000,86_400_000,300_000),
    deadlineMs:numeric(row.deadlineMs,5_000,180_000,90_000),firstFrame};
}

export function magicPacket(mac:string):Buffer {
  if (!/^(?:[A-Fa-f\d]{2}[:-]){5}[A-Fa-f\d]{2}$|^[A-Fa-f\d]{12}$/.test(mac)) throw Error('MAC 地址格式不正确');
  const bytes=Buffer.from(mac.replace(/[:-]/g,''),'hex');
  const packet=Buffer.alloc(102,0xff);
  for (let index=6;index<packet.length;index+=6) bytes.copy(packet,index);
  return packet;
}

async function sendWol(step:Extract<WakeStep,{kind:'wol'}>) {
  const socket=createSocket('udp4');
  try {
    await new Promise<void>((resolve,reject)=>{
      socket.once('error',reject);
      socket.bind(0,()=>{
        try {
          socket.setBroadcast(true);
          socket.send(magicPacket(step.mac),step.port,step.host,error=>error?reject(error):resolve());
        } catch(error) { reject(error); }
      });
    });
  } finally { socket.close(); }
}

async function check(h:Hook):Promise<boolean> {
  const headers={...h.headers};
  if (h.hmacKey) headers['X-Hoshino-Signature']='sha256='+createHmac('sha256',h.hmacKey).update(h.body??'').digest('hex');
  const response=await fetch(h.url,{method:h.method,headers,body:h.body,redirect:'error',signal:AbortSignal.timeout(5000)});
  const allowed=h.status===undefined ? response.ok : response.status===h.status;
  const body=response.body?.getReader();
  try {
    if (!allowed||!h.contains) return allowed;
    const decoder=new TextDecoder();
    let text='';
    while (body && text.length<16_384) {
      const chunk=await body.read();
      if(chunk.done)return (text+decoder.decode()).includes(h.contains);
      text+=decoder.decode(chunk.value.subarray(0,16_384-text.length),{stream:true});
      if(text.includes(h.contains))return true;
    }
    return false;
  } finally { await body?.cancel().catch(()=>{}); }
}

type Port = { connect:()=>Promise<void>; connected:()=>boolean; needsAuth:()=>boolean; disconnect:()=>Promise<void>; ready?:(uri:string)=>Promise<void>; changed?:(phase:Phase)=>void };

/** Owns power transitions for one server. A concurrent request never repeats a wake hook. */
export class McpLifecycle {
  private profile?: WakeProfile;
  private phase:Phase='idle';
  private since=performance.now();
  private wakeJob?:Promise<void>;
  private sleepJob?:Promise<void>;
  private timer?:NodeJS.Timeout;
  private users=0;
  private disposed=false;
  constructor(private readonly port:Port) {}
  status(){return {phase:this.phase,elapsedMs:Math.max(0,Math.round(performance.now()-this.since)),configured:!!this.profile};}
  configure(profile:WakeProfile|undefined) {
    this.profile=profile;
    clearTimeout(this.timer);
    if (!this.users && this.port.connected()) this.scheduleSleep();
  }
  get configured(){return this.profile!==undefined;}
  get canSleep(){return this.profile?.sleep!==undefined;}
  private set(phase:Phase){this.phase=phase;this.since=performance.now();this.port.changed?.(phase);}
  async run<T>(action:()=>Promise<T>) {
    clearTimeout(this.timer);
    this.users++;
    try { await this.ensureReady(); return await action(); }
    finally { if (--this.users===0) this.scheduleSleep(); }
  }
  async ensureReady(){
    await this.sleepJob;
    if (this.disposed) throw Error('这台服务器已关闭');
    if (this.port.connected()) return;
    if (!this.profile || this.port.needsAuth()) return this.port.connect();
    this.wakeJob??=this.wake(this.profile).finally(()=>{this.wakeJob=undefined;});
    return this.wakeJob;
  }
  private async wake(profile:WakeProfile) {
    const end=performance.now()+profile.deadlineMs;
    this.set('probing');
    try {
      const online=profile.health ? await check(profile.health).catch(()=>false) : await this.port.connect().then(()=>true,()=>false);
      if (this.port.needsAuth()) throw Error('需要先完成服务器授权');
      if (!online) {
        this.set('waking');
        for (const step of profile.wake) {
          if (this.disposed) throw Error('服务器已关闭');
          if (step.kind==='wol') await sendWol(step);
          else if (!await check(step.hook)) throw Error('服务器没有确认唤醒');
        }
        let pause=500;
        while (true) {
          if (this.disposed||performance.now()>=end) throw Error('等待服务器上线超时');
          const ready=profile.health ? await check(profile.health).catch(()=>false) : await this.port.connect().then(()=>true,()=>false);
          if (ready) break;
          if (this.port.needsAuth()) throw Error('需要先完成服务器授权');
          await wait(Math.min(pause,Math.max(0,end-performance.now())));
          pause=Math.min(8_000,pause*2);
        }
      }
      this.set('connecting');
      await this.port.connect();
      if(profile.firstFrame)await this.port.ready?.(profile.firstFrame).catch(()=>{});
      this.set('ready');
    } catch (error) {
      this.set('failed');
      throw error;
    }
  }
  private scheduleSleep() {
    clearTimeout(this.timer);
    if (this.disposed || !this.profile?.sleep || !this.port.connected()) return;
    this.timer=setTimeout(()=>void this.sleep().catch(()=>{}),this.profile.idleMs);
    this.timer.unref();
  }
  async sleep() {
    if(this.users||this.wakeJob)throw Error('服务器还有操作正在进行');
    if(this.phase==='asleep'&&!this.port.connected())return;
    if(!this.sleepJob){
      clearTimeout(this.timer);
      this.sleepJob=this.suspend().finally(()=>{this.sleepJob=undefined;});
    }
    return this.sleepJob;
  }
  private async suspend() {
    this.set('sleeping');
    try {
      if(this.profile?.sleep && !await check(this.profile.sleep))throw Error('服务器没有确认休眠');
      await this.port.disconnect();
      this.set('asleep');
    } catch(error){this.set('failed');throw error;}
  }
  dispose(){this.disposed=true;clearTimeout(this.timer);}
}
