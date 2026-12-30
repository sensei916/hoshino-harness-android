import {createHash} from 'node:crypto';
import {checkSteps,STEP_KINDS,type Data} from './steps.js';
const fields=new Set(['action','ref','target','resource_id','x','y','x2','y2','duration_ms','text','enter','direction','key','app','cold','expect']);
const code=(v:Data)=>STEP_KINDS.indexOf(v.action)+1;
const checksum=(b:Buffer)=>createHash('sha256').update(b).digest();
export function compile(steps:Data[]){
  const input=checkSteps(steps),parts:Buffer[]=[Buffer.from([72,52,77,1,input.length])];
  for(const s of input){
    const op=code(s);
    if(!op||Object.keys(s).some(k=>k!=='kind'&&!fields.has(k)))throw Error('未知的宏指令或参数');
    const {action,kind,...args}=s;
    for(const k of ['x','y','x2','y2'])if(args[k]!=null&&(!Number.isFinite(args[k])||args[k]<0||args[k]>999))throw Error('宏坐标应在 0–999');
    if(action==='open_app'&&!args.app)throw Error('启动应用缺少 app');
    if(action==='type'&&typeof args.text!=='string')throw Error('输入缺少 text');
    const b=Buffer.from(JSON.stringify(args));
    if(b.length>8192)throw Error('宏指令过长');
    const header=Buffer.alloc(3);header[0]=op;header.writeUInt16BE(b.length,1);
    parts.push(header,b);
  }
  const bytes=Buffer.concat(parts);
  if(bytes.length>65536)throw Error('宏超过 64 KiB');
  const sha=checksum(bytes);
  return {id:sha.toString('hex').slice(0,24),program:Buffer.concat([bytes,sha]).toString('base64'),count:input.length};
}
export function decode(program:string){
  const b=Buffer.from(program,'base64'),end=b.length-32;
  if(end<10||end>65536||b.readUInt32BE()!==0x48344d01||!checksum(b.subarray(0,end)).equals(b.subarray(end)))throw Error('宏校验失败');
  let p=5;
  const steps:Data[]=[];
  for(let n=0;n<b[4]!;n++){
    if(p+3>end)throw Error('宏长度错误');
    const op=b[p++]!,len=b.readUInt16BE(p);p+=2;
    if(p+len>end||op<1||op>STEP_KINDS.length)throw Error('宏指令错误');
    const args=JSON.parse(b.subarray(p,p+len).toString());p+=len;
    steps.push({...args,action:STEP_KINDS[op-1]});
  }
  if(p!==end)throw Error('宏尾部错误');
  return checkSteps(steps);
}
// Programs are deliberately session-local. No typed strings go to disk.
export class MacroBank{
  private sessions=new Map<string,Map<string,ReturnType<typeof compile>>>();
  remember(sid:string,steps:Data[],auto=false){
    if(auto&&(steps.length<2||steps.some(s=>s.action==='type'||s.text!=null)))return;
    const p=compile(steps),entries=this.sessions.get(sid)??new Map();
    entries.delete(p.id);entries.set(p.id,p);
    if(entries.size>32)entries.delete(entries.keys().next().value!);
    this.sessions.set(sid,entries);
    if(this.sessions.size>128)this.sessions.delete(this.sessions.keys().next().value!);
    return {id:p.id,count:p.count};
  }
  get(sid:string,id:string){
    const p=this.sessions.get(sid)?.get(id);
    if(!p)throw Error('当前会话没有这个宏');
    return p;
  }
  forget(sid:string){this.sessions.delete(sid);}
  list(sid:string){return [...(this.sessions.get(sid)?.values()??[])].map(({id,count})=>({id,count}));}
}
