// Plugin market: reads DSH "format 1" plugin index files (the same files the desktop
// Plugins → Discover tab reads) and installs a listed version.
//
// m2.29：下载不再在内核里做。国内网络下 proot 里的 Node/npm/apk 直连 jsDelivr、registry.npmjs.org、
// dl-cdn.alpinelinux.org 经常超时或被重置，且报错只有一句「检查网络后重试」。现在：
//  - 索引与插件包都由 App（OkHttp，多源测速、断点续传、SHA-512 校验）下载到 config.root 下，再交给这里解析/安装；
//  - 安装 = 解压 tgz → 内核已自带的依赖（@deepseek-ai/*、schemastery、zod…）直接软链到内核那一份（同一个 cordis 实例），
//    只有内核没有的依赖才用 npm（App 选出的最快 registry；没有 npm 时用 App 选出的 Alpine 镜像装）；
//  - 每一步失败都带「步骤 + 来源 + 原因」，AI 工具与界面用同一条链路。

import { readFile } from 'node:fs/promises';
import { join } from 'node:path';
import { type Data } from './config.js';

export const DSH_VERSION='0.4.0-rc.1';
/** 内置索引源（用户可隐藏，不可删除；自定义源另存）。顺序即默认顺序。 */
export const BUILTIN_SOURCES=[
 {url:'https://cdn.jsdelivr.net/npm/dsh-plugin-catalog/index.json',title:'Awesome DSH Plugin'},
 {url:'https://api.dshfind.com/market/dsh-index.json',title:'dshfind'},
 {url:'https://dshopen.org/index.json',title:'开放插件市场'},
];
export const DEFAULT_SOURCES=BUILTIN_SOURCES.map(s=>({url:s.url}));
const MAX_BYTES=128*1024*1024;
const TTL=30*60*1000;
const TIMEOUT=20000;

export type Version={version:string;publishTimestamp:number;source:Data;engines?:Data;prerelease:boolean;compatible:boolean|null;loose:boolean};
export type Entry={name:string;title:string;description:string;icon:string;author:string;homepage:string;repository:string;category:string;labels:string[];keywords:string[];sortKeys:Record<string,number>;versions:Version[];recommended?:Version;latest:Version;haystack:string;order:number;web:boolean};
export type Index={url:string;title:string;description:string;categories:{id:string;title:string}[];labels:{id:string;title:string}[];sortKeys:{id:string;title:string;order:string}[];plugins:Entry[];fetchedAt:number};

export const cache=new Map<string,Index>();
const inflight=new Map<string,Promise<Index>>();
export const errors=new Map<string,string>();

function text(v:unknown,lang='zh'):string{if(typeof v==='string')return v;if(v&&typeof v==='object'){const o=v as Record<string,unknown>;const hit=o[lang]??o['zh-cn']??o['zh-hans']??o.en??Object.values(o)[0];return typeof hit==='string'?hit:'';}return '';}
/** 局域网 / 回环 / 链路本地 / mDNS 主机：索引地址与下载地址一律拒绝。 */
export function isPrivateHost(host:string):boolean{
 const h=host.toLowerCase().replace(/^\[|\]$/g,'');
 if(h==='localhost'||/\.(local|lan|home|internal|localdomain|arpa)$/.test(h)||!h.includes('.')&&!h.includes(':'))return true;
 const v4=h.match(/^(\d+)\.(\d+)\.(\d+)\.(\d+)$/);
 if(v4){const [a,b]=[Number(v4[1]),Number(v4[2])];return a===0||a===10||a===127||a===169&&b===254||a===172&&b>=16&&b<=31||a===192&&b===168||a===100&&b>=64&&b<=127||a>=224;}
 if(h.includes(':'))return h==='::'||h==='::1'||/^(fc|fd|fe8|fe9|fea|feb)/.test(h)||h.startsWith('::ffff:');
 return false;
}
export function checkUrl(raw:string){let u:URL;try{u=new URL(raw);}catch{throw Error('索引地址无效');}if(u.protocol!=='https:')throw Error('只支持 https 索引地址');if(u.username||u.password||u.hash)throw Error('索引地址不能包含用户名、密码或 # 片段');if(isPrivateHost(u.hostname))throw Error('不能使用局域网或本机地址');return u.toString();}
function resolveIcon(icon:unknown,base:string):string{if(typeof icon!=='string'||!icon)return '';if(icon.startsWith('data:'))return icon.length<=48*1024?icon:'';try{const u=new URL(icon,base);if(u.protocol!=='https:'||isPrivateHost(u.hostname))return '';return u.toString();}catch{return '';}}

let semver:any;
let semverTried=false;
async function loadSemver(){if(!semverTried){semverTried=true;try{semver=(await import('semver' as string)).default;}catch{semver=null;}}return semver;}
/** 兼容性判定，三种结果：'strict' 严格满足；'loose' 只在「同一补丁号的预发布线视为同一版本」时满足；false 不满足；null 无法判断。
 * 仅忽略完全相同补丁版本内预发行标记的差异。 */
export function compatOf(range:unknown,dsh:string=DSH_VERSION,s:any=semver):'strict'|'loose'|false|null{
 if(range===undefined||range===null||range==='')return 'strict';if(typeof range!=='string'||!s)return null;
 let R:any;try{R=new s.Range(range,{includePrerelease:true});}catch{return null;}
 if(R.test(dsh))return 'strict';
 const b=s.parse(dsh);if(!b||!b.prerelease.length)return false;
 const same=(v:any)=>v.major===b.major&&v.minor===b.minor&&v.patch===b.patch;
 const rel=`${b.major}.${b.minor}.${b.patch}`;
 const loose=R.set.map((cs:any[])=>cs.map((c:any)=>c.semver===s.Comparator.ANY?'*':c.operator+(same(c.semver)&&c.semver.prerelease.length?rel:c.semver.version)).join(' ')).join(' || ');
 try{return s.satisfies(rel,loose,{includePrerelease:true})?'loose':false;}catch{return false;}
}
async function satisfies(range:unknown):Promise<{compatible:boolean|null;loose:boolean}>{const s=await loadSemver();const r=compatOf(range,DSH_VERSION,s);return {compatible:r===null?null:r!==false,loose:r==='loose'};}
export function cmp(a:string,b:string):number{if(semver){try{return semver.compare(a,b);}catch{}}const pa=a.split(/[.+-]/),pb=b.split(/[.+-]/);for(let i=0;i<Math.max(pa.length,pb.length);i++){const x=pa[i]??'',y=pb[i]??'';const nx=Number(x),ny=Number(y);if(!isNaN(nx)&&!isNaN(ny)&&x!==''&&y!==''){if(nx!==ny)return nx-ny;}else if(x!==y)return x<y?-1:1;}return 0;}

// 仅改 DSH 网页端界面（或是独立客户端）的插件：Hoshino 是原生界面，装了也看不到效果（参考 DSH Go 的同名判断）。
const WEB_CATEGORY=new Set(['ui','skin','skins','theme','themes','client','clients','web','webui','web-ui','appearance','interface']);
const WEB_NAME=/(?:client-ui|web-ui|webui|(?:^|[-/])(?:themes?|skins?)(?:-|$))/;
export function isWebOnly(name:string,category:string):boolean{return WEB_CATEGORY.has(category.toLowerCase())||WEB_NAME.test(name);}

// jsDelivr 在国内经常 DNS 污染/被重置（cdn. 子域尤甚），兄弟 CDN 同内容；App 侧还有 unpkg / npmmirror 包回退。
function mirrors(url:string):string[]{const u=new URL(url);if(u.host==='cdn.jsdelivr.net')return ['fastly.jsdelivr.net','gcore.jsdelivr.net','testingcf.jsdelivr.net'].map(h=>{const m=new URL(url);m.host=h;return m.toString();});return [];}
export function reason(e:unknown):string{const err=e as Error&{cause?:{code?:string;message?:string}};if(err?.name==='AbortError'||err?.name==='TimeoutError')return '超时';const c=err?.cause;const code=c?.code??'';const map:Record<string,string>={ENOTFOUND:'域名解析失败',EAI_AGAIN:'域名解析失败',ECONNREFUSED:'连接被拒绝',ECONNRESET:'连接被重置',ETIMEDOUT:'连接超时',UND_ERR_CONNECT_TIMEOUT:'连接超时',CERT_HAS_EXPIRED:'证书错误',UNABLE_TO_VERIFY_LEAF_SIGNATURE:'证书错误'};return [err?.message,map[code]??code??c?.message].filter(Boolean).join(': ');}
async function fetchOne(url:string):Promise<any>{
 let current=url;
 for(let hop=0;hop<5;hop++){
  const res=await fetch(current,{redirect:'manual',signal:AbortSignal.timeout(TIMEOUT),headers:{accept:'application/json','user-agent':'Hoshino-Harness/0.2 (DSH plugin market)'}});
  if(res.status>=300&&res.status<400&&res.headers.get('location')){const next=new URL(res.headers.get('location')!,current);if(next.protocol!=='https:')throw Error('拒绝跳转到非 https 地址');if(isPrivateHost(next.hostname))throw Error('拒绝跳转到局域网地址');current=next.toString();continue;}
  if(res.status<200||res.status>=300)throw Error('HTTP '+res.status);
  const reader=res.body?.getReader();if(!reader)throw Error('空响应');const parts:Uint8Array[]=[];let total=0;
  for(;;){const {done,value}=await reader.read();if(done)break;total+=value.byteLength;if(total>MAX_BYTES)throw Error('索引超过 128 MiB');parts.push(value);}
  return JSON.parse(Buffer.concat(parts).toString('utf8'));
 }
 throw Error('跳转次数过多');
}
async function download(url:string):Promise<any>{
 const tried:string[]=[];
 for(const candidate of [url,...mirrors(url)]){try{return await fetchOne(candidate);}catch(e){tried.push(new URL(candidate).host+' '+reason(e));}}
 throw Error('索引读取失败（'+tried.join('；')+'）');
}

export async function parse(url:string,raw:any):Promise<Index>{
 if(!raw||typeof raw!=='object'||raw.format!==1)throw Error('不是 format 1 插件索引');
 if(!Array.isArray(raw.plugins))throw Error('索引缺少 plugins');
 await loadSemver();
 const meta=raw.metadata??{};const list=(o:unknown)=>o&&typeof o==='object'&&!Array.isArray(o)?Object.entries(o as Data):[];
 const plugins:Entry[]=[];const seen=new Set<string>();
 for(const [i,p] of (raw.plugins as Data[]).entries()){
  if(!p||typeof p.name!=='string'||!p.name||seen.has(p.name)||!Array.isArray(p.versions)||!p.versions.length)continue;
  const versions:Version[]=[];
  for(const v of p.versions as Data[]){
   if(!v||typeof v.version!=='string'||!v.source||!['npm','git'].includes(v.source.type))continue;
   if(v.source.type==='git'&&(typeof v.source.url!=='string'||!/^https:\/\//.test(v.source.url)||!/^[0-9a-f]{40}$/.test(String(v.source.commit))))continue;
   if(v.source.type==='npm'&&v.source.registry!==undefined&&(typeof v.source.registry!=='string'||!/^https:\/\//.test(v.source.registry)))continue;
   versions.push({version:v.version,publishTimestamp:Number(v.publishTimestamp)||0,source:v.source,engines:v.engines,prerelease:/-/.test(v.version.split('+')[0]),...await satisfies(v.engines?.dsh)});
  }
  if(!versions.length)continue;seen.add(p.name);versions.sort((a,b)=>cmp(b.version,a.version));
  const ok=versions.filter(v=>v.compatible!==false);const strict=ok.filter(v=>!v.loose);
  // 推荐：先找严格兼容的正式版，再严格兼容的预发布，最后才用放宽判定的版本（仍是同一补丁线，可装但不当首选）。
  const recommended=strict.find(v=>!v.prerelease)??strict[0]??ok.find(v=>!v.prerelease)??ok[0];
  const title=text(p.title)||p.name;const description=text(p.description).replace(/^★\s*[\d,]+\s*│\s*/,'');const md=p.metadata&&typeof p.metadata==='object'?p.metadata:{};
  const category=typeof md.category==='string'?md.category:'';
  const allText=[p.name,typeof p.author==='string'?p.author:p.author?.name,...(Array.isArray(md.keywords)?md.keywords:[]),p.title,p.description].map(x=>typeof x==='object'&&x?Object.values(x).join(' '):String(x??'')).join(' ').toLowerCase();
  const sortKeys:Record<string,number>={};if(md.sortKeys&&typeof md.sortKeys==='object')for(const [k,n] of Object.entries(md.sortKeys))if(typeof n==='number'&&isFinite(n))sortKeys[k]=n;
  plugins.push({name:p.name,title,description,icon:resolveIcon(p.icon,url),author:typeof p.author==='string'?p.author:text(p.author?.name??''),homepage:typeof p.homepage==='string'&&/^https:\/\//.test(p.homepage)?p.homepage:'',repository:typeof p.repository?.url==='string'?p.repository.url:typeof p.repository==='string'?p.repository:'',category,
   labels:Array.isArray(md.labels)?md.labels.filter((x:unknown)=>typeof x==='string'):[],keywords:Array.isArray(md.keywords)?md.keywords.filter((x:unknown)=>typeof x==='string').slice(0,12):[],sortKeys,versions,recommended,latest:versions[0],haystack:allText,order:i,web:isWebOnly(p.name,category)});
 }
 return {url,title:text(raw.title)||new URL(url).host,description:text(raw.description),
  categories:list(meta.categories).map(([id,v])=>({id,title:text(v?.title)||id})),labels:list(meta.labels).map(([id,v])=>({id,title:text(v?.title)||id})),
  sortKeys:list(meta.sortKeys).map(([id,v])=>({id,title:text(v?.title)||id,order:v?.order==='asc'?'asc':'desc'})),plugins,fetchedAt:Date.now()};
}

export async function loadIndexFile(url:string,path:string):Promise<Index>{url=checkUrl(url);const idx=await parse(url,JSON.parse(await readFile(path,'utf8')));cache.set(url,idx);errors.delete(url);return idx;}
/** fetcher：先让 App 下载（多源测速、离线缓存），失败再由内核直连。force=刷新。 */
export async function loadIndex(url:string,force=false,fetcher?:(url:string)=>Promise<string|null>,root?:string):Promise<Index>{
 url=checkUrl(url);const hit=cache.get(url);if(hit&&!force&&Date.now()-hit.fetchedAt<TTL)return hit;
 const running=inflight.get(url);if(running)return running;
 const job=(async()=>{
  try{
   if(fetcher&&root){try{const rel=await fetcher(url);if(rel&&/^market-cache\/[a-f0-9]{64}\.json$/.test(rel))return await loadIndexFile(url,join(root,rel));}catch(e){errors.set(url,(e as Error).message);}}
   const idx=await parse(url,await download(url));cache.set(url,idx);errors.delete(url);return idx;
  }catch(e){errors.set(url,(e as Error).message);if(hit)return hit;throw e;}finally{inflight.delete(url);}
 })();
 inflight.set(url,job);return job;
}
