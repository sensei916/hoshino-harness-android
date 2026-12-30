import {createSocket} from 'node:dgram';
import {networkInterfaces} from 'node:os';
import {once} from 'node:events';
import {setTimeout as sleep} from 'node:timers/promises';
import {peer,privateAddress,type Peer} from './transport.js';

const service='_hoshino-hive._tcp.local',group='224.0.0.251',port=5353;
const u16=(v:number)=>{const b=Buffer.alloc(2);b.writeUInt16BE(v);return b;};
const label=(text:string)=>{const b=Buffer.from(text);if(!b.length||b.length>250)throw Error('LABEL');return Buffer.concat([Buffer.of(b.length),b]);};
const name=(n:string)=>Buffer.concat([...n.split('.').map(label),Buffer.of(0)]);
function dnsName(b:Buffer,start:number){
  const labels:string[]=[];
  let i=start,next=-1;
  const seen=new Set<number>();
  while(i<b.length&&seen.size<32){
    if(seen.has(i))throw Error('DNS');seen.add(i);
    const n=b[i++];
    if(n===0)return {value:labels.join('.').toLowerCase(),next:next<0?i:next};
    if((n&192)===192){
      if(i>=b.length)throw Error('DNS');
      if(next<0)next=i+1;
      i=(n&63)*256+b[i];continue;
    }
    if(n>63||i+n>b.length)throw Error('DNS');
    labels.push(b.toString('ascii',i,i+n));i+=n;
  }
  throw Error('DNS');
}
const ttl=Buffer.from([0,0,0,90]);
function resource(host:string,kind:number,data:Buffer){
  return Buffer.concat([name(host),u16(kind),u16(kind===12?1:32769),ttl,u16(data.length),data]);
}
export function discoveryQuery(){
  const header=Buffer.alloc(12);header.writeUInt16BE(1,4);
  return Buffer.concat([header,name(service),u16(12),u16(32769)]);
}
function requested(b:Buffer){
  if(b.length<18||b.length>2048||b[2]&128||b.readUInt16BE(4)!==1)return false;
  const entry=dnsName(b,12);
  return entry.value===service&&b.readUInt16BE(entry.next)===12;
}
export type Role='handset'|'worker';
export function announcement(card:Peer,role:Role){
  const p=peer(card),head=Buffer.alloc(12);
  head.writeUInt16BE(0x8400,2);head.writeUInt16BE(1,6);head.writeUInt16BE(3,10);
  const id='hh-'+p.serverKey.slice(0,12),instance=id+'.'+service,host=id+'.local';
  return Buffer.concat([head,resource(service,12,name(instance)),resource(instance,33,
    Buffer.concat([Buffer.alloc(4),u16(p.port),name(host)])),resource(instance,16,
    Buffer.concat(['v=2','role='+role,'pin='+p.pin,'key='+p.serverKey].map(label))),
    resource(host,1,Buffer.from(p.host.split('.').map(Number)))]);
}
export function readOffer(b:Buffer,ip:string){
  if(!privateAddress(ip)||b.length<24||b.length>4096||!(b[2]&128)||b.readUInt16BE(4)>0)return;
  const count=b.readUInt16BE(6)+b.readUInt16BE(8)+b.readUInt16BE(10);
  if(count<4||count>12)return;
  let i=12,instance='',portNumber=0,target='',source='';
  const fields=new Map<string,string>();
  for(let n=0;n<count;n++){
    const owner=dnsName(b,i);i=owner.next;
    const t=b.readUInt16BE(i),size=b.readUInt16BE(i+8);i+=10;
    const end=i+size;if(end>b.length)throw Error('DNS');
    if(owner.value===service&&t===12)instance=dnsName(b,i).value;
    if(owner.value===instance&&t===33&&size>6){
      portNumber=b.readUInt16BE(i+4);target=dnsName(b,i+6).value;
    }
    if(owner.value===instance&&t===16){
      while(i<end){
        const len=b[i++];if(i+len>end)throw Error('DNS');
        const text=b.toString('utf8',i,i+len);i+=len;
        const cut=text.indexOf('=');if(cut>0)fields.set(text.slice(0,cut),text.slice(cut+1));
      }
    }
    if(owner.value===target&&t===1&&size===4)source=[...b.subarray(i,end)].join('.');
    i=end;
  }
  const serverKey=fields.get('key')??'',role=fields.get('role');
  if(source!==ip||fields.get('v')!=='2'||!['worker','handset'].includes(role??'')||
    instance!=='hh-'+serverKey.slice(0,12)+'.'+service)return;
  return {...peer({host:source,port:portNumber,pin:fields.get('pin')??'',serverKey}),role:role as Role};
}
/** Advertise our specifically enabled service only. An offer never authenticates a peer. */
export async function advertise(p:Peer,role:Role){
  const reply=announcement(p,role);
  const socket=createSocket({type:'udp4',reuseAddr:true});
  try{
    socket.bind(port,'0.0.0.0');await once(socket,'listening');
    socket.on('error',()=>{});socket.setMulticastTTL(1);
    socket.addMembership(group,p.host);
    let last=0;
    socket.on('message',(b,remote)=>{
      if(Date.now()-last<100||!privateAddress(remote.address))return;
      try{if(!requested(b))return;}catch{return;}
      last=Date.now();socket.send(reply,remote.port,remote.address,()=>{});
    });
    return ()=>socket.close();
  }catch(e){try{socket.close();}catch{}throw e;}
}
export function addresses(){
  let network:ReturnType<typeof networkInterfaces>;
  try{network=networkInterfaces();}catch{return [];}
  return [...new Set(Object.values(network).flat().filter(v=>v&&v.family==='IPv4'&&
    !v.internal&&privateAddress(v.address)).map(v=>v!.address))];
}
export async function discover(bind:string,timeout=1600){
  if(!privateAddress(bind))throw Error('请选择本机局域网接口');
  const socket=createSocket('udp4'),found=new Map<string,Peer&{role:Role}>();
  try{
    socket.bind(0,bind);await once(socket,'listening');
    socket.on('error',()=>{});socket.setMulticastTTL(1);socket.setMulticastInterface(bind);
    socket.on('message',(b,remote)=>{
      if(remote.port!==port||found.size>=16)return;
      try{const p=readOffer(b,remote.address);if(p)found.set(p.serverKey,p);}catch{}
    });
    socket.send(discoveryQuery(),port,group,()=>{});
    await sleep(Math.min(3500,Math.max(150,timeout)));
    return [...found.values()];
  }finally{try{socket.close();}catch{}}
}
