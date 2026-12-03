/**
 * m2.31 MCP 客户端的纯逻辑（无 IO，node 测试直接 import）：
 * - 通用 `mcpServers` 配置（Claude Desktop / Cursor / VS Code 风格）→ 统一的 ServerConfig；
 * - 远程地址校验（只许 https 公网与 127.0.0.1/localhost，http 只许本机；禁局域网私有段与 .local）；
 * - MCP 工具 JSON Schema → dsh defineTool 的参数 DSL（object 一律 additionalProperties:true，不写 required:false）；
 * - 工具名 `mcp__<server>__<tool>`、配置/日志脱敏。
 * 规范出处：https://modelcontextprotocol.io/specification/2025-11-25/basic/transports （stdio / Streamable HTTP / 向后兼容 HTTP+SSE）。
 */
export type Data=Record<string,any>;
export type HttpMode='auto'|'streamable'|'sse';
export interface ServerConfig{
 name:string;
 transport:'stdio'|'http';
 command?:string;args?:string[];env?:Record<string,string>;cwd?:string;
 url?:string;headers?:Record<string,string>;mode?:HttpMode;
 enabled:boolean;trusted:boolean;disabledTools:string[];timeoutMs?:number;
 oauth?:{clientId?:string;clientSecret?:string;scope?:string};
}
const NAME=/[^A-Za-z0-9_-]+/g;
/** 服务器名：只留字母数字 _ -，最长 32；空名退回 server。 */
export function serverName(raw:unknown):string{const s=String(raw??'').trim().replace(NAME,'_').replace(/^_+|_+$/g,'').slice(0,32);return s||'server';}
function hash(text:string):string{let h=2166136261;for(let i=0;i<text.length;i++){h^=text.charCodeAt(i);h=Math.imul(h,16777619);}return (h>>>0).toString(36).slice(0,6);}
/** AI 可见的工具名：mcp__<server>__<tool>；超过 64 字符（多数模型接口上限）时截断并加短哈希保证唯一。 */
export function toolName(server:string,tool:string):string{
 const t=String(tool).replace(NAME,'_');const full=`mcp__${serverName(server)}__${t}`;
 if(full.length<=64)return full;const tail='_'+hash(tool);return full.slice(0,64-tail.length)+tail;
}
const strMap=(v:unknown):Record<string,string>|undefined=>{if(!v||typeof v!=='object'||Array.isArray(v))return undefined;const out:Record<string,string>={};for(const [k,x]of Object.entries(v as Data))if(x!==undefined&&x!==null)out[String(k)]=String(x);return Object.keys(out).length?out:undefined;};
function modeOf(type:unknown,transport:unknown):HttpMode{
 const t=String(type??transport??'').toLowerCase().replace(/[-_ ]/g,'');
 if(t==='sse')return 'sse';if(['http','streamablehttp','streamable','shttp'].includes(t))return 'streamable';return 'auto';
}
/** 单个服务器条目 → ServerConfig；不合法时抛中文原因。 */
export function normalizeServer(name:string,raw:Data):ServerConfig{
 if(!raw||typeof raw!=='object')throw Error(`服务器 ${name} 的配置不是对象`);
 const base={name:serverName(name),enabled:raw.disabled===true?false:raw.enabled!==false,trusted:raw.trusted===true,
  disabledTools:Array.isArray(raw.disabledTools)?raw.disabledTools.map(String):[],
  ...(Number.isFinite(Number(raw.timeoutMs??raw.timeout))&&Number(raw.timeoutMs??raw.timeout)>0?{timeoutMs:Math.min(600000,Number(raw.timeoutMs??raw.timeout))}:{})};
 const url=raw.url??raw.serverUrl??raw.httpUrl;
 if(typeof raw.command==='string'&&raw.command.trim()){
  const args=Array.isArray(raw.args)?raw.args.map(String):[];
  return {...base,transport:'stdio',command:raw.command.trim(),args,...(strMap(raw.env)?{env:strMap(raw.env)}:{}),...(typeof raw.cwd==='string'&&raw.cwd?{cwd:raw.cwd}:{})};
 }
 if(typeof url==='string'&&url.trim()){
  const problem=checkUrl(url.trim());if(problem)throw Error(`服务器 ${name}：${problem}`);
  const oauth=raw.oauth&&typeof raw.oauth==='object'?{...(raw.oauth.clientId?{clientId:String(raw.oauth.clientId)}:{}),...(raw.oauth.clientSecret?{clientSecret:String(raw.oauth.clientSecret)}:{}),...(raw.oauth.scope?{scope:String(raw.oauth.scope)}:{})}:undefined;
  return {...base,transport:'http',url:url.trim(),mode:modeOf(raw.type,raw.transport),...(strMap(raw.headers)?{headers:strMap(raw.headers)}:{}),...(oauth&&Object.keys(oauth).length?{oauth}:{})};
 }
 throw Error(`服务器 ${name} 既没有 command（本地 stdio）也没有 url（远程 HTTP）`);
}
/**
 * 导入通用配置：{mcpServers:{…}}（Claude Desktop / Cursor）、{servers:{…}}（VS Code）、{mcp:{servers}}、
 * 直接 {名字:{command|url}} 映射，或带 name 的单个条目 / 条目数组。
 */
export function parseServers(input:unknown):ServerConfig[]{
 let value:any=input;
 if(typeof value==='string'){const text=value.trim();if(!text)throw Error('配置为空');try{value=JSON.parse(text);}catch{throw Error('不是合法 JSON');}}
 if(Array.isArray(value))return value.map((row,i)=>normalizeServer(String(row?.name??`server${i+1}`),row));
 if(!value||typeof value!=='object')throw Error('配置必须是 JSON 对象');
 const map=value.mcpServers??value.servers??value.mcp?.servers??value.mcp?.mcpServers;
 if(map&&typeof map==='object'&&!Array.isArray(map))return Object.entries(map).map(([n,row])=>normalizeServer(n,row as Data));
 if(typeof value.command==='string'||typeof value.url==='string'||typeof value.serverUrl==='string')return [normalizeServer(String(value.name??'server'),value)];
 const rows=Object.entries(value).filter(([,row])=>row&&typeof row==='object'&&((row as Data).command||(row as Data).url||(row as Data).serverUrl));
 if(rows.length)return rows.map(([n,row])=>normalizeServer(n,row as Data));
 throw Error('没有找到 mcpServers / servers 配置');
}
// ---- 地址校验 ----
function ipv4(host:string):number[]|null{const m=host.match(/^(\d{1,3})\.(\d{1,3})\.(\d{1,3})\.(\d{1,3})$/);if(!m)return null;const p=m.slice(1).map(Number);return p.every(n=>n<=255)?p:null;}
/** 本机回环：127.0.0.1 / localhost / ::1 才算（其余 127.x 也是回环，一并接受）。 */
export function isLoopback(host:string):boolean{const h=host.toLowerCase().replace(/^\[|\]$/g,'');if(h==='localhost'||h==='::1')return true;const p=ipv4(h);return !!p&&p[0]===127;}
/** 局域网/链路本地/未指定等私有地址（IPv4 与 IPv6）。回环不算在内，由 isLoopback 单独处理。 */
export function isPrivateAddress(host:string):boolean{
 const h=host.toLowerCase().replace(/^\[|\]$/g,'');
 const p=ipv4(h);
 if(p){const [a,b]=p as [number,number];return a===10||(a===172&&b>=16&&b<=31)||(a===192&&b===168)||(a===169&&b===254)||a===0||(a===100&&b>=64&&b<=127);}
 if(h.includes(':')){
  if(h==='::'||h==='::1')return h==='::';
  const v4=h.match(/^::ffff:(\d+\.\d+\.\d+\.\d+)$/);if(v4)return isPrivateAddress(v4[1]!)||isLoopback(v4[1]!);
  return /^fe[89ab]/.test(h)||/^f[cd]/.test(h);
 }
 return false;
}
/**
 * 远程 MCP 地址规则（m2.31，与 AGENTS「不连局域网地址」一致）：
 * https → 公网主机或本机回环；http → 只许本机回环；拒绝 10/8、172.16/12、192.168/16、169.254/16、100.64/10、0/8、
 * IPv6 链路本地/唯一本地、`.local` / `.lan` / `.home` / 无点主机名。返回 null 表示允许，否则返回中文原因。
 */
export function checkUrl(raw:string):string|null{
 let u:URL;try{u=new URL(raw);}catch{return '地址格式不对';}
 if(u.protocol!=='https:'&&u.protocol!=='http:')return '只支持 http(s) 地址';
 if(u.username||u.password)return '地址里不要带用户名密码，请改用请求头';
 const host=u.hostname.toLowerCase();
 if(isLoopback(host))return null;
 if(u.protocol==='http:')return 'http 只允许本机（127.0.0.1 / localhost）；远程服务器请用 https';
 if(isPrivateAddress(host))return '不允许连接局域网/私有地址';
 const bare=host.replace(/^\[|\]$/g,'');
 if(!bare.includes('.')&&!bare.includes(':'))return '不允许无域名后缀的局域网主机名';
 if(/\.(local|lan|home|internal|localdomain|home\.arpa)$/.test(bare))return '不允许 .local 等局域网域名';
 return null;
}
// ---- JSON Schema → dsh 参数 DSL ----
const SCALARS=new Set(['string','number','integer','boolean','null']);
const isJson=(v:unknown):boolean=>{try{return JSON.stringify(v)!==undefined;}catch{return false;}};
function annotate(src:Data,dst:Data){
 if(typeof src.description==='string'&&src.description)dst.description=src.description.slice(0,1000);
 if(typeof src.title==='string'&&src.title)dst.title=src.title.slice(0,200);
 if(src.default!==undefined&&isJson(src.default))dst.default=src.default;
 if(Array.isArray(src.examples)&&src.examples.length&&isJson(src.examples))dst.examples=src.examples.slice(0,5);
 return dst;
}
/** 单个节点；depth 防御过深/循环的 schema（超过 8 层一律退成 json）。 */
export function convertNode(node:unknown,depth=0):Data{
 if(!node||typeof node!=='object'||Array.isArray(node)||depth>8)return {type:'json'};
 const n=node as Data;
 let type=n.type;
 // [X, "null"] 与 anyOf/oneOf [X, {type:null}] 收成 X（可空在 JSON 里由模型自己省略）。
 if(Array.isArray(type)){const rest=type.filter(t=>t!=='null');type=rest.length===1?rest[0]:undefined;if(type===undefined)return annotate(n,{type:'json'});}
 for(const key of ['anyOf','oneOf']){const branches=n[key];if(type===undefined&&Array.isArray(branches)){const rest=branches.filter((b:Data)=>!(b&&b.type==='null'));if(rest.length===1)return annotate(n,convertNode({...rest[0],...(n.description?{description:n.description}:{})},depth+1));return annotate(n,{type:'json'});}}
 if(type===undefined&&Array.isArray(n.enum)&&n.enum.length&&n.enum.every((v:unknown)=>typeof v==='string'))type='string';
 if(type===undefined&&n.properties&&typeof n.properties==='object')type='object';
 if(type===undefined&&n.items)type='array';
 if(type==='object'){
  const out=annotate(n,{type:'object',additionalProperties:true});
  if(n.properties&&typeof n.properties==='object'&&!Array.isArray(n.properties)&&Object.keys(n.properties).length)out.properties=convertProperties(n.properties,n.required,depth+1);
  return out;
 }
 if(type==='array'){const out=annotate(n,{type:'array'});if(n.items&&typeof n.items==='object'&&!Array.isArray(n.items))out.items=convertNode(n.items,depth+1);return out;}
 if(typeof type==='string'&&SCALARS.has(type)){
  const out=annotate(n,{type});
  if(Array.isArray(n.enum)&&n.enum.length&&n.enum.every((v:unknown)=>v===null||['string','number','boolean'].includes(typeof v)))out.enum=n.enum.filter((v:unknown)=>v!==null||type==='null');
  if(out.enum&&!out.enum.length)delete out.enum;
  if(n.const!==undefined&&(n.const===null||['string','number','boolean'].includes(typeof n.const)))out.const=n.const;
  return out;
 }
 return annotate(n,{type:'json'});
}
/** properties + required → DSL 属性表（必填写 required:true，选填不写 required）。 */
export function convertProperties(properties:Data,required:unknown,depth=0):Data{
 const need=new Set(Array.isArray(required)?required.map(String):[]);const out:Data={};
 for(const [key,value]of Object.entries(properties??{})){const node=convertNode(value,depth);if(need.has(key))node.required=true;Object.defineProperty(out,key,{value:node,enumerable:true,configurable:true,writable:true});}
 return out;
}
/** MCP Tool.inputSchema → defineTool parameters。 */
export function toolParameters(inputSchema:unknown):Data{
 const s=(inputSchema&&typeof inputSchema==='object'?inputSchema:{}) as Data;
 return s.properties&&typeof s.properties==='object'?convertProperties(s.properties,s.required):{};
}
/** 退路：schema 转换被 dsh 拒绝时，每个参数都当 json（保留必填）。 */
export function looseParameters(inputSchema:unknown):Data{
 const s=(inputSchema&&typeof inputSchema==='object'?inputSchema:{}) as Data;const need=new Set(Array.isArray(s.required)?s.required.map(String):[]);const out:Data={};
 for(const key of Object.keys(s.properties??{})){const d=s.properties[key]?.description;out[key]={type:'json',...(typeof d==='string'?{description:d.slice(0,1000)}:{}),...(need.has(key)?{required:true}:{})};}
 return out;
}
// ---- 脱敏 ----
const SECRET_KEY=/key|token|secret|pass|auth|cookie|session|credential|bearer/i;
/** 给 AI / 日志看的配置：请求头值、像密钥的环境变量值、OAuth 密钥都打码。 */
export function redactConfig(c:ServerConfig):Data{
 const mask=(m?:Record<string,string>,all=false)=>m?Object.fromEntries(Object.entries(m).map(([k,v])=>[k,all||SECRET_KEY.test(k)?(v?'***':''):v])):undefined;
 return {name:c.name,transport:c.transport,...(c.command?{command:c.command,args:c.args??[]}:{}),...(c.env?{env:mask(c.env)}:{}),...(c.cwd?{cwd:c.cwd}:{}),
  ...(c.url?{url:c.url,mode:c.mode??'auto'}:{}),...(c.headers?{headers:mask(c.headers,true)}:{}),enabled:c.enabled,trusted:c.trusted,disabledTools:c.disabledTools,...(c.oauth?{oauth:{...(c.oauth.clientId?{clientId:c.oauth.clientId}:{}),...(c.oauth.scope?{scope:c.oauth.scope}:{}),...(c.oauth.clientSecret?{clientSecret:'***'}:{})}}:{})};
}
/** 这台服务器的所有秘密值（≥4 字符），日志写入前逐个替换。 */
export function secretsOf(c:ServerConfig):string[]{
 const out=new Set<string>();
 for(const [k,v]of Object.entries(c.headers??{})){if(v.length>=4){out.add(v);const m=v.match(/^(?:Bearer|Basic|Token)\s+(.+)$/i);if(m&&m[1]!.length>=4)out.add(m[1]!);}}
 for(const [k,v]of Object.entries(c.env??{}))if(SECRET_KEY.test(k)&&v.length>=4)out.add(v);
 if(c.oauth?.clientSecret&&c.oauth.clientSecret.length>=4)out.add(c.oauth.clientSecret);
 return [...out].sort((a,b)=>b.length-a.length);
}
export function redactText(text:string,secrets:string[]):string{
 let s=text;for(const v of secrets)s=s.split(v).join('***');
 return s.replace(/Bearer\s+[A-Za-z0-9._~+\/=-]{8,}/gi,'Bearer ***').replace(/\bsk-[A-Za-z0-9_-]{8,}/g,'sk-***').replace(/\b(gh[pousr]_[A-Za-z0-9]{10,})/g,'gh*_***');
}
/** MCP CallToolResult → 给模型的文本。图片/音频只报类型与大小（不塞进上下文）。 */
export function renderContent(result:Data):{text:string;isError:boolean}{
 const parts:string[]=[];
 for(const block of Array.isArray(result?.content)?result.content:[]){
  if(block?.type==='text')parts.push(String(block.text??''));
  else if(block?.type==='image'||block?.type==='audio')parts.push(`[${block.type} ${block.mimeType??''} ${Math.round(String(block.data??'').length*3/4)} 字节]`);
  else if(block?.type==='resource'){const r=block.resource??{};parts.push(typeof r.text==='string'?`[资源 ${r.uri??''}]\n${r.text}`:`[资源 ${r.uri??''} ${r.mimeType??''} 二进制]`);}
  else if(block?.type==='resource_link')parts.push(`[资源链接 ${block.name??''} ${block.uri??''}]`);
  else parts.push(JSON.stringify(block));
 }
 if(result?.structuredContent!==undefined&&!parts.length)parts.push(JSON.stringify(result.structuredContent));
 if(result?.toolResult!==undefined&&!parts.length)parts.push(JSON.stringify(result.toolResult));
 const text=parts.join('\n').slice(0,200000);
 return {text:text||'(空结果)',isError:result?.isError===true};
}
/** 自动重启的节流：窗口内超过上限就不再自动拉起。 */
export function restartAllowed(history:number[],now:number,limit=5,windowMs=600000):boolean{return history.filter(t=>now-t<windowMs).length<limit;}
export function backoffMs(attempt:number):number{return Math.min(30000,1000*2**Math.max(0,attempt));}
