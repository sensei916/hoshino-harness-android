// Single-entry profile ZIP, never extracted to the filesystem. Check both directory records and all bounds before inflating.
import { deflateRawSync,inflateRawSync } from 'node:zlib';
import { randomUUID } from 'node:crypto';
import { groups,cleanCaps,profile,type Profile,type Ref } from './schema.js';
const NAME=Buffer.from('profile.json'), MAX=256*1024, EXPANDED=192*1024;
const crcTable=Array.from({length:256},(_,i)=>{let n=i;for(let k=0;k<8;k++)n=(n&1)?0xedb88320^(n>>>1):n>>>1;return n>>>0;});
function crc(b:Buffer){let n=0xffffffff;for(const x of b)n=crcTable[(n^x)&255]!^(n>>>8);return(n^0xffffffff)>>>0;}
function scrub(s:string){return s
 .replace(/-----BEGIN [^-]*(?:PRIVATE KEY|CERTIFICATE)-----[\s\S]*?-----END [^-]+-----/gi,'[已移除]')
 .replace(/(?:Bearer|Basic)\s+[A-Za-z0-9+/_.=-]{8,}/gi,'[已移除]')
 .replace(/\b(?:sk-(?:proj-)?[A-Za-z0-9_\-]{8,}|gh[pousr]_[A-Za-z0-9_]{12,}|github_pat_[A-Za-z0-9_]{10,}|AIza[\w-]{20,}|AKIA[A-Z0-9]{16}|xox[baprs]-[\w-]{10,}|eyJ[\w-]+\.eyJ[\w-]+\.[\w-]+)\b/g,'[已移除]')
 .replace(/((?:api[_-]?key|access[_-]?token|refresh[_-]?token|authorization|secret|password|client[_-]?secret|密码|密钥|令牌)["']?\s*[:=：]\s*)("[^"]*"|'[^']*'|[^\s,;}]+)/gi,'$1[已移除]')
 .replace(/(https?:\/\/)[^/\s:@]+:[^/\s@]+@/gi,'$1');}
function clean(p:Profile):Profile{
 // Portable model identifiers are metadata, not provider endpoints or credentials. Local triggers and data grants do not travel.
 const portable=(r:Ref)=>[r.providerId,r.modelId].every(x=>/^[a-z0-9_.-]+(?:[/:][a-z0-9_.-]+)*$/i.test(x)&&scrub(x)===x);
 const safe=profile({...p,id:'importable-agent',version:0,primary:p.primary&&portable(p.primary)?p.primary:null,fallback:p.fallback.filter(portable),triggerIds:[],mounts:[],memory:p.memory==='private'?'private':'none'});
 return profile({...safe,name:scrub(safe.name),description:scrub(safe.description),rules:[...new Set(safe.rules.map(scrub))],layers:safe.layers.map(l=>({...l,text:scrub(l.text)})),uiPreferences:[...new Set(safe.uiPreferences.map(scrub))]});
}
export function packProfile(p:Profile){const plain=Buffer.from(JSON.stringify({format:'hoshino-agent',schema:1,profile:clean(p)}));if(plain.length>EXPANDED)throw Error('角色包太大');const data=deflateRawSync(plain),check=crc(plain),lf=Buffer.alloc(30+NAME.length),cd=Buffer.alloc(46+NAME.length),end=Buffer.alloc(22);
 lf.writeUInt32LE(0x04034b50);lf.writeUInt16LE(20,4);lf.writeUInt16LE(8,8);lf.writeUInt32LE(check,14);lf.writeUInt32LE(data.length,18);lf.writeUInt32LE(plain.length,22);lf.writeUInt16LE(NAME.length,26);NAME.copy(lf,30);
 cd.writeUInt32LE(0x02014b50);cd.writeUInt16LE(20,4);cd.writeUInt16LE(20,6);cd.writeUInt16LE(8,10);cd.writeUInt32LE(check,16);cd.writeUInt32LE(data.length,20);cd.writeUInt32LE(plain.length,24);cd.writeUInt16LE(NAME.length,28);NAME.copy(cd,46);
 end.writeUInt32LE(0x06054b50);end.writeUInt16LE(1,8);end.writeUInt16LE(1,10);end.writeUInt32LE(cd.length,12);end.writeUInt32LE(lf.length+data.length,16);return Buffer.concat([lf,data,cd,end]);
}
export function unpackProfile(zip:Buffer){
 const bad=()=>{throw Error('无效角色胶囊：仅支持一个安全的 profile.json 条目');};
 if(zip.length<120||zip.length>MAX)return bad();const end=zip.length-22,cd=zip.readUInt32LE(end+16),cls=zip.readUInt32LE(end+12),fn=NAME.length;
 if(zip.readUInt32LE(end)!==0x06054b50||zip.readUInt16LE(end+20)!==0||zip.readUInt32LE(end+4)!==0||zip.readUInt16LE(end+8)!==1||zip.readUInt16LE(end+10)!==1||cd+cls!==end||cls!==46+fn||cd<30+fn)return bad();
 if(zip.readUInt32LE(cd)!==0x02014b50||zip.readUInt32LE(0)!==0x04034b50||zip.readUInt32LE(cd+42)!==0||zip.readUInt16LE(cd+34)!==0||zip.readUInt32LE(cd+38)!==0||zip.readUInt16LE(6)!==0||zip.readUInt16LE(cd+8)!==0)return bad();
 const n=zip.readUInt32LE(18),raw=zip.readUInt32LE(22),c=zip.readUInt32LE(14),method=zip.readUInt16LE(8);
 if(!raw||raw>EXPANDED||![0,8].includes(method)||zip.readUInt16LE(cd+10)!==method||zip.readUInt32LE(cd+16)!==c||zip.readUInt32LE(cd+20)!==n||zip.readUInt32LE(cd+24)!==raw||zip.readUInt16LE(26)!==fn||zip.readUInt16LE(28)!==0||zip.readUInt16LE(cd+28)!==fn||zip.readUInt16LE(cd+30)!==0||zip.readUInt16LE(cd+32)!==0||!NAME.equals(zip.subarray(30,30+fn))||!NAME.equals(zip.subarray(cd+46,cd+46+fn))||30+fn+n!==cd)return bad();
 const compressed=zip.subarray(30+fn,cd),plain=method===0?compressed:inflateRawSync(compressed,{maxOutputLength:EXPANDED});if(plain.length!==raw||crc(plain)!==c)return bad();
 const body=JSON.parse(new TextDecoder('utf-8',{fatal:true}).decode(plain));if(body?.format!=='hoshino-agent'||body?.schema!==1||Object.keys(body).sort().join(',')!=='format,profile,schema')return bad();const p=clean(profile(body.profile));p.id='ai-'+randomUUID();
 const defaults=cleanCaps();for(const g of groups){p.capabilities[g]=p.capabilities[g]==='off'?'off':defaults[g];}return p;
}
