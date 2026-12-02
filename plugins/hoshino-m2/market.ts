// Plugin market: reads DSH "format 1" plugin index files (the same files the desktop
// Plugins → Discover tab reads) and installs a listed version.
//
// m2.29：下载不再在内核里做。国内网络下 proot 里的 Node/npm/apk 直连 jsDelivr、registry.npmjs.org、
// dl-cdn.alpinelinux.org 经常超时或被重置，且报错只有一句「检查网络后重试」。现在：
//  - 索引与插件包都由 App（OkHttp，多源测速、断点续传、SHA-512 校验）下载到 config.root 下，再交给这里解析/安装；
//  - 安装 = 解压 tgz → 内核已自带的依赖（@deepseek-ai/*、schemastery、zod…）直接软链到内核那一份（同一个 cordis 实例），
//    只有内核没有的依赖才用 npm（App 选出的最快 registry；没有 npm 时用 App 选出的 Alpine 镜像装）；
//  - 每一步失败都带「步骤 + 来源 + 原因」，AI 工具与界面用同一条链路。
import {lstat,mkdir,rm,readFile,writeFile,rename,symlink,readdir} from 'node:fs/promises';
import {join,dirname} from 'node:path';
import {randomUUID} from 'node:crypto';
import {createRequire} from 'node:module';
import type {Context} from '../../node-host/src/platform.js';
import {installPlugin,command} from './operations.js';
import {atomic,type Configuration,type Data} from './config.js';

export const DSH_VERSION='0.2.2-alpha.2';
/** 内置索引源（用户可隐藏，不可删除；自定义源另存）。顺序即默认顺序。 */
export const BUILTIN_SOURCES=[
 {url:'https://cdn.jsdelivr.net/npm/dsh-plugin-catalog/index.json',title:'Awesome DSH Plugin'},
 {url:'https://api.dshfind.com/market/dsh-index.json',title:'dshfind'},
 {url:'https://dshopen.org/index.json',title:'开放插件市场'},
];
export const DEFAULT_SOURCES=BUILTIN_SOURCES.map(s=>({url:s.url}));
const MAX_BYTES=128*1024*1024;const TTL=30*60*1000;const TIMEOUT=20000;

type Version={version:string;publishTimestamp:number;source:Data;engines?:Data;prerelease:boolean;compatible:boolean|null;loose:boolean};
type Entry={name:string;title:string;description:string;icon:string;author:string;homepage:string;repository:string;category:string;labels:string[];keywords:string[];sortKeys:Record<string,number>;versions:Version[];recommended?:Version;latest:Version;haystack:string;order:number;web:boolean};
type Index={url:string;title:string;description:string;categories:{id:string;title:string}[];labels:{id:string;title:string}[];sortKeys:{id:string;title:string;order:string}[];plugins:Entry[];fetchedAt:number};

const cache=new Map<string,Index>();const inflight=new Map<string,Promise<Index>>();const errors=new Map<string,string>();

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

let semver:any;let semverTried=false;
async function loadSemver(){if(!semverTried){semverTried=true;try{semver=(await import('semver' as string)).default;}catch{semver=null;}}return semver;}
/** 兼容性判定，三种结果：'strict' 严格满足；'loose' 只在「同一补丁号的预发布线视为同一版本」时满足；false 不满足；null 无法判断。
 * 放宽的原因：内置 DSH 锁定 0.2.2-alpha.2，而 semver 里 alpha < rc，所以大量声明 `>=0.2.2-rc.1`、`^0.2.2-rc.1`、`0.2.2-rc.5`
 * 的插件会被判成「不兼容」，但它们与 alpha.2 同在 0.2.2 线上、实际用的是同一套 API。放宽只抹掉与 DSH 同为 0.2.2 的比较项上的预发布标签，
 * 再拿 0.2.2 去比；`>=0.2.3-alpha.2`、`0.2.0-rc.2` 这种跨补丁号的约束照旧判不兼容。 */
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

// Typo tolerance: bounded Damerau-Levenshtein (1 edit for short words, 2 for 7+ chars), adjacent swaps count once.
function dl(a:string,b:string,max:number):number{if(Math.abs(a.length-b.length)>max)return max+1;const d:number[][]=[];for(let i=0;i<=a.length;i++){d[i]=[i];}for(let j=0;j<=b.length;j++)d[0][j]=j;
 for(let i=1;i<=a.length;i++){let best=Infinity;for(let j=1;j<=b.length;j++){const cost=a[i-1]===b[j-1]?0:1;let v=Math.min(d[i-1][j]+1,d[i][j-1]+1,d[i-1][j-1]+cost);if(i>1&&j>1&&a[i-1]===b[j-2]&&a[i-2]===b[j-1])v=Math.min(v,d[i-2][j-2]+1);d[i][j]=v;if(v<best)best=v;}if(best>max)return max+1;}return d[a.length][b.length];}
function near(word:string,hay:string):boolean{if(hay.includes(word))return true;if(word.length<4)return false;const max=word.length>=7?2:1;for(const token of hay.split(/[^a-z0-9\u4e00-\u9fff]+/)){if(token&&dl(word,token,max)<=max)return true;}return false;}
function score(e:Entry,q:string[]):number{if(!q.length)return 1;const whole=q.join(' '),dash=q.join('-');let s=(e.name.toLowerCase().includes(dash)||e.title.toLowerCase().includes(whole))?60:0;for(const w of q){if(e.name.toLowerCase()===w||e.title.toLowerCase()===w)s+=100;else if(e.title.toLowerCase().includes(w)||e.name.toLowerCase().includes(w))s+=20;else if(e.haystack.includes(w))s+=5;else if(near(w,e.haystack))s+=1;else return 0;}return s;}

export function pluginId(name:string){return name.replace(/^@/,'').replace(/[^a-zA-Z0-9-]/g,'-').toLowerCase();}
export const NPM_NAME=/^(?:@[a-z0-9][a-z0-9._~-]*\/)?[a-z0-9][a-z0-9._~-]*$/i;
async function exists(p:string){return lstat(p).then(()=>true,()=>false);}
async function installedState(config:Configuration,name:string){const rec=config.get('market.json').installs?.[name];const present=await exists(join(config.root,'plugins',pluginId(name)));const p=await provided(name);return present?{installed:true,version:rec?.version??null,source:rec?.source??null,provided:p}:{installed:false,version:null,source:null,provided:p};}
// A package the DSH kernel itself ships (resolvable from the kernel's own node_modules) is "provided by DSH".
const providedCache=new Map<string,boolean>();
function kernelModule(name:string){return new URL('../../../node_modules/'+name+'/',import.meta.url).pathname;}
export async function provided(name:string){if(!NPM_NAME.test(name))return false;let hit=providedCache.get(name);if(hit===undefined){hit=await exists(kernelModule(name)+'package.json');providedCache.set(name,hit);}return hit;}

function popularKey(idx:Index):string|null{for(const k of ['recommended','downloads','downloads-week','github-stars','stars','stars-week'])if(idx.sortKeys.some(s=>s.id===k)||idx.plugins.some(p=>k in p.sortKeys))return k;return null;}
function card(e:Entry,state:{installed:boolean;version:string|null;provided:boolean}){const rec=e.recommended;return {name:e.name,title:e.title,description:e.description,icon:e.icon,author:e.author,category:e.category,labels:e.labels,recommended:rec?.version??null,latest:e.latest.version,compatible:!!rec,looseCompat:!!rec?.loose,requires:rec?null:e.latest.engines?.dsh??null,published:rec?.publishTimestamp??e.latest.publishTimestamp,web:e.web,
 status:state.provided&&!state.installed?'provided':state.installed?(state.version&&rec&&cmp(rec.version,state.version)>0?'update':'installed'):'available',installedVersion:state.version};}

export async function sources(config:Configuration){
 const m=config.get('market.json');const hidden:string[]=Array.isArray(m.hidden)?m.hidden:[];
 const custom:Data[]=(Array.isArray(m.sources)?m.sources:[]).filter((s:Data)=>s&&typeof s.url==='string'&&!BUILTIN_SOURCES.some(b=>b.url===s.url));
 const rows=[...BUILTIN_SOURCES.filter(b=>!hidden.includes(b.url)).map(b=>({...b,builtin:true})),...custom.map(s=>({url:String(s.url),title:typeof s.title==='string'?s.title:'',builtin:false}))];
 return rows.map(s=>({url:s.url,title:cache.get(s.url)?.title??(s.title||new URL(s.url).host),builtin:s.builtin,count:cache.get(s.url)?.plugins.length??null,fetchedAt:cache.get(s.url)?.fetchedAt??null,error:errors.get(s.url)??null}));
}
async function saveCustom(config:Configuration,custom:Data[],hidden?:string[]){const m=config.get('market.json');await config.write('market.json',{...m,sources:custom.map(s=>({url:s.url,...(s.title?{title:s.title}:{})})),...(hidden?{hidden}:{})});}

/** 安装来源：App 按它去下载（npm 包 / git 提交的源码包）。 */
export function installSpec(e:Entry,v:Version){
 const base={name:e.name,version:v.version,title:e.title,engines:v.engines?.dsh??null,compatible:v.compatible};
 if(v.source.type==='npm')return {...base,kind:'npm',registry:typeof v.source.registry==='string'?v.source.registry:null};
 const sub=String(v.source.path??'').replace(/^\/+|\/+$/g,'');if(sub.split('/').includes('..'))throw Error('索引中的 path 无效');
 return {...base,kind:'git',git:{url:String(v.source.url).replace(/\/$/,'').replace(/\.git$/,''),commit:String(v.source.commit),path:sub}};
}

export type MarketHooks={fetchIndex?:(url:string)=>Promise<string|null>;fetchPackage?:(spec:Data)=>Promise<Data>;reload?:(id:string)=>Promise<void>;remove?:(id:string)=>Promise<void>};

// ------------------------------------------------------------------ 安装（App 已下载好的 tgz）
class StepError extends Error{constructor(readonly step:string,message:string,readonly detail=''){super(message);}}
async function readAlpineBranch(){const r=(await readFile('/etc/alpine-release','utf8').catch(()=>'')).trim().match(/^(\d+)\.(\d+)/);return r?`v${r[1]}.${r[2]}`:'latest-stable';}
export function apkArgs(mirror:string|null|undefined,branch:string):string[]{if(!mirror||!/^https:\/\/[a-z0-9.-]+(?:\/[\w.~-]+)*\/?$/i.test(mirror))return [];const m=mirror.replace(/\/$/,'');return ['--repositories-file','/dev/null','-X',`${m}/${branch}/main`,'-X',`${m}/${branch}/community`];}
async function ensureNpm(cwd:string,apkMirror:string|null){
 if((await command('npm',['--version'],cwd,15000).catch(()=>({code:1,output:''}))).code===0)return;
 const extra=apkArgs(apkMirror,await readAlpineBranch());
 const r=await command('apk',['add','--no-cache',...extra,'npm'],cwd,600000).catch(e=>({code:1,output:String(e)}));
 if(r.code)throw new StepError('准备 npm',`下载 npm 失败（${extra.length?new URL(apkMirror!).host:'dl-cdn.alpinelinux.org'}）`,r.output.slice(-1500));
}
/** 包入口：先按 CJS 解析（与旧版 installPlugin 一致），ESM-only 包按 exports/main 取。 */
async function entryOf(dir:string,name:string,pkg:Data):Promise<string>{
 try{return createRequire(join(dir,'node_modules','.hoshino-entry.cjs')).resolve(name);}catch{}
 const root=join(dir,'node_modules',name);const ex=pkg.exports;
 const pick=(v:any):string|null=>typeof v==='string'?v:v&&typeof v==='object'?pick(v['.']??v.import??v.default??v.node??null):null;
 const rel=pick(ex)??(typeof pkg.module==='string'?pkg.module:null)??(typeof pkg.main==='string'?pkg.main:null)??'index.js';
 const full=join(root,rel);if(!full.startsWith(root+'/'))throw new StepError('解析入口','入口路径越界');
 for(const cand of [full,full+'.js',join(full,'index.js')])if((await lstat(cand).then(s=>s.isFile(),()=>false)))return cand;
 throw new StepError('解析入口','包里找不到入口文件 '+rel);
}
export async function installArchive(config:Configuration,args:Data):Promise<Data>{
 const rel=String(args.file??'');if(!/^market-downloads\/[\w.@+-]+\.(?:tgz|tar\.gz)$/.test(rel))throw Error('安装包路径无效');
 const name=String(args.name??'');if(!NPM_NAME.test(name))throw Error('插件包名无效');const kind=args.kind==='git'?'git':'npm';
 const id=pluginId(name);const base=join(config.root,'market-packages');const stage=join(base,'.stage-'+randomUUID());const archive=join(config.root,rel);
 const registry=typeof args.registry==='string'&&/^https:\/\/[\w.-]+(?:\/[\w.~-]+)*\/?$/.test(args.registry)?args.registry:null;
 await mkdir(stage,{recursive:true});
 try{
  const x=await command('tar',['-xzf',archive,'-C',stage],stage,180000);
  if(x.code)throw new StepError('解压',`插件包解压失败（${rel.split('/').pop()}）`,x.output.slice(-800));
  let pkgDir=join(stage,'package');
  if(!await exists(join(pkgDir,'package.json'))){const kids=(await readdir(stage,{withFileTypes:true})).filter(e=>e.isDirectory()&&!e.name.startsWith('.'));if(kids.length!==1)throw new StepError('解压','包内目录结构无法识别');pkgDir=join(stage,kids[0].name);}
  const sub=String(args.path??'').replace(/^\/+|\/+$/g,'');if(sub){if(sub.split('/').includes('..'))throw new StepError('解压','path 无效');pkgDir=join(pkgDir,sub);}
  let pkg:Data;try{pkg=JSON.parse(await readFile(join(pkgDir,'package.json'),'utf8'));}catch{throw new StepError('读取 package.json','包里没有有效的 package.json');}
  if(kind==='npm'&&pkg.name!==name)throw new StepError('校验','包名不符：期望 '+name+'，实际 '+pkg.name);
  if(kind==='npm'&&args.version&&pkg.version!==args.version)throw new StepError('校验','版本不符：期望 '+args.version+'，实际 '+pkg.version);
  if(kind==='git'&&pkg.name!==name)pkg.name=name;
  const deps:Record<string,string>={...(pkg.optionalDependencies??{}),...(pkg.dependencies??{})};const peers:Record<string,string>=pkg.peerDependencies??{};
  const linked:string[]=[];const missing:string[]=[];const peerMissing:string[]=[];
  for(const dep of new Set([...Object.keys(deps),...Object.keys(peers)])){
   if(dep===name||!NPM_NAME.test(dep))continue;
   if(await provided(dep))linked.push(dep);
   else if(dep==='@hh/bridge'&&await exists(join(config.root,'plugin-packages','node_modules','@hh','bridge')))linked.push(dep);
   else if(dep in deps)missing.push(dep);else peerMissing.push(dep);
  }
  if(missing.length){
   await ensureNpm(pkgDir,typeof args.apkMirror==='string'?args.apkMirror:null);
   const original=await readFile(join(pkgDir,'package.json'),'utf8');
   const trimmed={...pkg,dependencies:Object.fromEntries(missing.map(d=>[d,deps[d]])),optionalDependencies:undefined,devDependencies:undefined,peerDependencies:undefined,workspaces:undefined};
   await writeFile(join(pkgDir,'package.json'),JSON.stringify(trimmed));
   const flags=['install','--omit=dev','--omit=peer','--no-audit','--no-fund','--no-package-lock','--legacy-peer-deps','--fetch-retries=3','--fetch-timeout=60000',...(registry?['--registry',registry]:[])];
   const r=await command('npm',flags,pkgDir,600000);
   await writeFile(join(pkgDir,'package.json'),original);
   if(r.code){const out=r.output;const why=/ETIMEDOUT|ESOCKETTIMEDOUT|network timeout/i.test(out)?'超时':/ECONNRESET/.test(out)?'连接被重置':/ENOTFOUND|EAI_AGAIN/.test(out)?'域名解析失败':/E404|404 Not Found/.test(out)?'依赖不存在（404）':/gyp|prebuild|node-pre-gyp|cmake/i.test(out)?'原生依赖需要编译（缺少 musl arm64 预编译包）':/EINTEGRITY/.test(out)?'依赖校验失败':'npm 退出码 '+r.code;
    throw new StepError('安装依赖',`npm 安装依赖失败：${why}（${registry?new URL(registry).host:'registry.npmjs.org'}；依赖 ${missing.slice(0,6).join('、')}${missing.length>6?' 等':''}）`,out.slice(-4000));}
  }
  // 原子替换：新目录就绪后才换掉旧版本（更新失败不丢旧版）。
  const dest=join(base,id);const next=join(stage,'out');const target=join(next,'node_modules',...name.split('/'));
  await mkdir(dirname(target),{recursive:true});await rename(pkgDir,target);
  for(const dep of linked){const link=join(next,'node_modules',...dep.split('/'));if(await exists(link))continue;await mkdir(dirname(link),{recursive:true});await symlink(dep==='@hh/bridge'?join(config.root,'plugin-packages','node_modules','@hh','bridge'):kernelModule(dep).replace(/\/$/,''),link,'dir');}
  const entry=await entryOf(next,name,pkg);
  const old=join(base,'.old-'+randomUUID());const had=await exists(dest);if(had)await rename(dest,old);
  try{await rename(next,dest);}catch(e){if(had)await rename(old,dest);throw new StepError('写入','无法写入插件目录：'+(e as Error).message);}
  if(had)await rm(old,{recursive:true,force:true});
  const finalEntry=entry.replace(next,dest);
  const pdir=join(config.root,'plugins',id);await mkdir(pdir,{recursive:true});
  await writeFile(join(pdir,'index.js'),`export * from ${JSON.stringify('file://'+finalEntry)};\n`);
  if(!await exists(join(pdir,'config.json')))await atomic(join(pdir,'config.json'),{});
  const m=config.get('market.json');
  await config.write('market.json',{...m,installs:{...(m.installs??{}),[name]:{version:String(pkg.version??args.version??''),source:typeof args.source==='string'?args.source:null,id,at:Date.now(),kind,integrity:typeof args.integrity==='string'?args.integrity.slice(0,120):null,from:typeof args.host==='string'?args.host.slice(0,80):null}}});
  return {ok:true,id,name,version:pkg.version,entry:finalEntry,dependencies:{linkedFromKernel:linked,installed:missing,peerMissing},...(peerMissing.length?{warning:'这些 peerDependencies 内核没有自带，插件可能无法激活：'+peerMissing.join('、')}:{})};
 }catch(e){
  if(e instanceof StepError)return {ok:false,step:e.step,error:e.message,detail:e.detail};
  throw e;
 }finally{await rm(stage,{recursive:true,force:true});await rm(archive,{force:true}).catch(()=>{});}
}

async function forget(config:Configuration,name:string){
 const id=pluginId(name);await rm(join(config.root,'market-packages',id),{recursive:true,force:true});
 const m=config.get('market.json');const installs={...(m.installs??{})};delete installs[name];await config.write('market.json',{...m,installs});return {forgotten:name,id};
}

async function installedList(config:Configuration,hooks:MarketHooks){
 const m=config.get('market.json');const rows:Data[]=[];
 for(const [name,rec] of Object.entries((m.installs??{}) as Record<string,Data>)){
  const present=await exists(join(config.root,'plugins',pluginId(name)));if(!present)continue;
  let latest:string|null=null;let title=name;let description='';let icon='';let author='';let error:string|null=null;
  if(typeof rec.source==='string'){try{const idx=await loadIndex(rec.source,false,hooks.fetchIndex,config.root);const e=idx.plugins.find(p=>p.name===name);if(e){latest=e.recommended?.version??null;title=e.title;description=e.description;icon=e.icon;author=e.author;}}catch(err){error=(err as Error).message;}}
  rows.push({name,id:pluginId(name),title,description,icon,author,version:rec.version??null,latest,update:!!(latest&&rec.version&&cmp(latest,String(rec.version))>0),source:rec.source??null,installedAt:rec.at??null,error});
 }
 return {plugins:rows,updates:rows.filter(r=>r.update).length};
}

/** 一条龙安装（AI 工具与界面共用）：解析版本 → App 下载 → 解压安装 → 热加载。 */
async function fullInstall(config:Configuration,hooks:MarketHooks,url:string,name:string,version?:string,force=false):Promise<Data>{
 const idx=await loadIndex(url,false,hooks.fetchIndex,config.root);const e=idx.plugins.find(p=>p.name===name);if(!e)throw Error('索引中没有这个插件：'+name);
 const v=version?e.versions.find(x=>x.version===version):(e.recommended??(force?e.latest:undefined));
 if(!v)throw Error(`没有与当前 DSH ${DSH_VERSION} 兼容的版本（最新 ${e.latest.version} 需要 DSH ${e.latest.engines?.dsh??'?'}）；确认要装可传 force=true`);
 if(v.compatible===false&&!force)throw Error(`该版本要求 DSH ${v.engines?.dsh}，当前为 ${DSH_VERSION}；确认要装可传 force=true`);
 if(await provided(e.name))throw Error('该插件已由 DSH 内核自带，无需安装');
 if(!hooks.fetchPackage)throw Error('App 下载器不可用');
 const spec=installSpec(e,v);const got=await hooks.fetchPackage({...spec,source:idx.url});
 if(!got||typeof got.file!=='string')throw Error(String(got?.error??'下载失败'));
 const result=await installArchive(config,{...spec,...got,source:idx.url,name:e.name});
 if(result.ok&&hooks.reload){try{await hooks.reload(String(result.id));}catch(err){result.reloadError=(err as Error).message;}}
 return {...result,title:e.title};
}

export async function marketInvoke(ctx:Context,config:Configuration,op:string,args:Data,hooks:MarketHooks={}):Promise<any>{
 switch(op){
  case 'sources':return {sources:await sources(config)};
  case 'load-file':{const rel=String(args.file);if(!/^market-cache\/[a-f0-9]{64}\.json$/.test(rel))throw Error('Invalid index cache file');const idx=await loadIndexFile(String(args.url),join(config.root,rel));return {title:idx.title,count:idx.plugins.length};}
  case 'source-add':{const url=checkUrl(String(args.url));const idx=await loadIndex(url,false,hooks.fetchIndex,config.root);const m=config.get('market.json');const hidden=(Array.isArray(m.hidden)?m.hidden:[]).filter((u:string)=>u!==url);
   if(!BUILTIN_SOURCES.some(b=>b.url===url)){const custom=(await sources(config)).filter(s=>!s.builtin&&s.url!==url);custom.push({url,title:idx.title,builtin:false,count:null,fetchedAt:null,error:null});await saveCustom(config,custom,hidden);}else await saveCustom(config,(await sources(config)).filter(s=>!s.builtin),hidden);
   return {sources:await sources(config)};}
  case 'source-remove':{const url=String(args.url);const m=config.get('market.json');const hidden=Array.isArray(m.hidden)?[...m.hidden]:[];if(BUILTIN_SOURCES.some(b=>b.url===url)&&!hidden.includes(url))hidden.push(url);
   await saveCustom(config,(await sources(config)).filter(s=>!s.builtin&&s.url!==url),hidden);cache.delete(url);errors.delete(url);return {sources:await sources(config)};}
  case 'source-reset':{await config.write('market.json',{...config.get('market.json'),sources:[],hidden:[]});return {sources:await sources(config)};}
  case 'query':{
   const idx=await loadIndex(String(args.url),!!args.refresh,hooks.fetchIndex,config.root);const q=String(args.q??'').toLowerCase().trim().split(/\s+/).filter(Boolean);
   let rows=idx.plugins.map(e=>({e,s:score(e,q)})).filter(r=>r.s>0);
   if(args.category)rows=rows.filter(r=>r.e.category===args.category);
   if(args.label)rows=rows.filter(r=>r.e.labels.includes(String(args.label)));
   const hiddenWeb=args.hideWeb===true?rows.filter(r=>r.e.web).length:0;if(args.hideWeb===true)rows=rows.filter(r=>!r.e.web);
   if(args.compatibleOnly===true)rows=rows.filter(r=>!!r.e.recommended);
   let sort=String(args.sort??'');if(sort==='popular')sort=popularKey(idx)??'';
   if(sort==='publish'||sort==='latest')rows.sort((a,b)=>(b.e.latest.publishTimestamp)-(a.e.latest.publishTimestamp));
   else if(sort==='name')rows.sort((a,b)=>a.e.title.localeCompare(b.e.title));
   else if(sort&&(idx.sortKeys.some(k=>k.id===sort)||rows.some(r=>sort in r.e.sortKeys))){const dir=(args.order??idx.sortKeys.find(k=>k.id===sort)?.order??'desc')==='asc'?1:-1;rows.sort((a,b)=>dir*((a.e.sortKeys[sort]??(dir>0?Infinity:-Infinity))-(b.e.sortKeys[sort]??(dir>0?Infinity:-Infinity)))||a.e.order-b.e.order);}
   else if(q.length)rows.sort((a,b)=>b.s-a.s||a.e.order-b.e.order);
   const offset=Math.max(0,Number(args.offset)||0);const limit=Math.min(60,Math.max(1,Number(args.limit)||30));const page=rows.slice(offset,offset+limit);
   const counts:Record<string,number>={};for(const p of idx.plugins)if(p.category&&!(args.hideWeb===true&&p.web))counts[p.category]=(counts[p.category]??0)+1;
   return {title:idx.title,total:rows.length,offset,hiddenWeb,fetchedAt:idx.fetchedAt,categories:idx.categories.map(c=>({...c,count:counts[c.id]??0})).filter(c=>c.count>0),labels:idx.labels,sortKeys:idx.sortKeys,popular:popularKey(idx),error:errors.get(idx.url)??null,
    plugins:await Promise.all(page.map(async r=>card(r.e,await installedState(config,r.e.name))))};
  }
  case 'plugin':{
   const idx=await loadIndex(String(args.url),false,hooks.fetchIndex,config.root);const e=idx.plugins.find(p=>p.name===args.name);if(!e)throw Error('索引中没有这个插件');const state=await installedState(config,e.name);
   return {...card(e,state),homepage:e.homepage,repository:e.repository,keywords:e.keywords,sourceTitle:idx.title,sourceUrl:idx.url,categoryTitle:idx.categories.find(c=>c.id===e.category)?.title??'',versions:e.versions.slice(0,30).map(v=>({version:v.version,published:v.publishTimestamp,prerelease:v.prerelease,compatible:v.compatible,loose:v.loose,engines:v.engines?.dsh??null,source:describe(e.name,v)}))};
  }
  case 'resolve':{
   const idx=await loadIndex(String(args.url),false,hooks.fetchIndex,config.root);const e=idx.plugins.find(p=>p.name===args.name);if(!e)throw Error('索引中没有这个插件：'+String(args.name));
   const v=args.version?e.versions.find(x=>x.version===args.version):(e.recommended??(args.force?e.latest:undefined));
   if(!v)throw Error(`没有与当前 DSH ${DSH_VERSION} 兼容的版本（最新 ${e.latest.version} 需要 DSH ${e.latest.engines?.dsh??'?'}）`);
   if(v.compatible===false&&!args.force)throw Error(`该版本要求 DSH ${v.engines?.dsh}，当前为 ${DSH_VERSION}`);
   if(await provided(e.name))throw Error('该插件已由 DSH 内核自带，无需安装');
   return {...installSpec(e,v),source:idx.url};
  }
  case 'install-archive':return installArchive(config,args);
  case 'installed':return installedList(config,hooks);
  case 'forget':return forget(config,String(args.name));
  // ---- AI 工具（App 下载 + 内核安装 + 热加载）
  case 'agent-install':return fullInstall(config,hooks,await pickSource(config,args,hooks),String(args.name),args.version?String(args.version):undefined,args.force===true);
  case 'agent-update':{
   const list=(await installedList(config,hooks)).plugins.filter(p=>p.update&&(args.all===true||p.name===args.name));
   if(!list.length)return {updated:[],note:args.name?'已是最新或不是从市场安装的':'没有可更新的插件'};
   const out:Data[]=[];for(const p of list){try{out.push({name:p.name,from:p.version,...(await fullInstall(config,hooks,String(p.source),String(p.name)))});}catch(err){out.push({name:p.name,ok:false,error:(err as Error).message});}}
   return {updated:out};
  }
  case 'agent-uninstall':{
   const name=String(args.name);const rec=config.get('market.json').installs?.[name];const id=pluginId(name);
   if(!rec&&!await exists(join(config.root,'plugins',id)))throw Error('没有安装这个插件：'+name);
   if(hooks.remove)await hooks.remove(id);else await rm(join(config.root,'plugins',id),{recursive:true,force:true});
   return {...(await forget(config,name)),ok:true};
  }
  // 旧链路：内核里直接 npm/git（保留给 plugin_install 与没有 App 下载器时）。
  case 'install':{
   const idx=await loadIndex(String(args.url),false,hooks.fetchIndex,config.root);const e=idx.plugins.find(p=>p.name===args.name);if(!e)throw Error('索引中没有这个插件');
   const v=args.version?e.versions.find(x=>x.version===args.version):e.recommended;if(!v)throw Error('没有与当前 DSH '+DSH_VERSION+' 兼容的版本');if(v.compatible===false)throw Error('该版本要求 DSH '+v.engines?.dsh+'，当前为 '+DSH_VERSION);
   if(await provided(e.name))throw Error('该插件已由 DSH 内核提供');
   const registry=typeof args.registry==='string'&&/^https:\/\//.test(args.registry)?args.registry:typeof v.source.registry==='string'&&/^https?:\/\//.test(v.source.registry)?v.source.registry:null;
   if(v.source.type!=='npm')throw Error('git 来源请用 App 下载安装');
   const result=await installPlugin(ctx,config,e.name+'@'+v.version,registry?['--registry',registry]:[]);
   if((result as Data).ok){const m=config.get('market.json');await config.write('market.json',{...m,installs:{...(m.installs??{}),[e.name]:{version:v.version,source:idx.url,id:(result as Data).id,at:Date.now(),kind:'npm-legacy'}}});}
   return result;
  }
 }
 throw Error('Unknown market operation '+op);
}
async function pickSource(config:Configuration,args:Data,hooks:MarketHooks):Promise<string>{
 if(typeof args.source==='string'&&args.source)return checkUrl(args.source);
 const list=await sources(config);if(!list.length)throw Error('没有配置索引源');
 const name=String(args.name??'');
 for(const s of list){try{const idx=await loadIndex(s.url,false,hooks.fetchIndex,config.root);if(idx.plugins.some(p=>p.name===name))return s.url;}catch{}}
 throw Error('所有索引源里都找不到这个插件：'+name);
}
function describe(name:string,v:Version){return v.source.type==='npm'?`npm ${name}@${v.version}`+(v.source.registry?` · ${new URL(v.source.registry).host}`:''):`git ${v.source.url} @ ${String(v.source.commit).slice(0,12)}`+(v.source.path?` · ${v.source.path}`:'');}

/** plugin_market 工具：搜索/详情/已安装，跨全部索引源。 */
export async function agentQuery(ctx:Context,config:Configuration,args:Data,hooks:MarketHooks){
 if(args.installed===true)return marketInvoke(ctx,config,'installed',{},hooks);
 const list=args.source?[{url:checkUrl(String(args.source))}]:await sources(config);if(!list.length)throw Error('没有配置索引源');
 if(args.name){for(const s of list){try{return await marketInvoke(ctx,config,'plugin',{url:s.url,name:args.name},hooks);}catch{}}throw Error('所有索引源里都找不到这个插件：'+String(args.name));}
 const out:Data[]=[];const errs:string[]=[];
 for(const s of list){try{const r=await marketInvoke(ctx,config,'query',{url:s.url,q:args.query??'',limit:args.limit??10,category:args.category,sort:args.sort,hideWeb:args.include_web===true?false:true},hooks);out.push({source:s.url,title:r.title,total:r.total,plugins:r.plugins.map((p:Data)=>({name:p.name,title:p.title,description:String(p.description).slice(0,160),author:p.author,version:p.recommended??p.latest,status:p.status,compatible:p.compatible,...(p.looseCompat?{compatNote:'声明的 DSH 版本是同一 0.2.2 预发布线上更晚的标签，按兼容处理'}:{}),...(p.requires?{requires:'DSH '+p.requires}:{})}))});}catch(e){errs.push(new URL(s.url).host+'：'+(e as Error).message);}}
 return {results:out,...(errs.length?{errors:errs}:{}),hint:'安装用 plugin_market_install（name + 可选 source/version）；已装列表用 plugin_market installed=true。'};
}
