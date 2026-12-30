import {createRequire} from 'node:module';
import {readFile} from 'node:fs/promises';
import {randomBytes} from 'node:crypto';
import {hash} from './io.js';
import type {Format,Issue} from './types.js';
import type {Tokens} from 'marked';

const esc=(s:string)=>s.replaceAll('&','&amp;').replaceAll('<','&lt;').replaceAll('>','&gt;').replaceAll('"','&quot;');
const cols=(line:string)=>line.trim().replace(/^\||(?<!\\)\|$/g,'').replace(/\\\||`[^`]*`/g,'x').split('|');
const separator=(line:string)=>line.includes('|')&&cols(line).every(x=>/^\s*:?-{1,}:?\s*$/.test(x));
export function lintTables(text:string):Issue[]{
  const lines=text.split(/\r?\n/),issues:Issue[]=[];
  let fence='';
  for(let i=0;i<lines.length;i++){
    const line=lines[i],token=line.trimStart().match(/^(`{3,}|~{3,})/)?.[0];
    if(fence){if(token?.startsWith(fence))fence='';continue;}
    if(token){fence=token;continue;}
    if(!separator(line))continue;
    const n=cols(line).length;
    for(let j=Math.max(i-1,0);j<lines.length;j++){
      if(j>i&&(!lines[j].includes('|')||!lines[j].trim()))break;
      if(j!==i&&cols(lines[j]).length!==n)issues.push({code:'table-width',part:'L'+(j+1),severity:'P0',detail:n});
      if(issues.length>=40)return issues;
    }
    if(!i||separator(lines[i-1]))issues.push({code:'table-header',part:'L'+(i+1),severity:'P0'});
  }
  if(fence)issues.push({code:'unclosed-fence',severity:'P0'});
  return issues;
}
let encoded:string|undefined;
async function bundle(){
  if(encoded)return encoded;
  const gz=await readFile(new URL('./assets/mermaid-13.0.0.js.gz',import.meta.url));
  if(hash(gz)!=='065b952e9ff43e42070d89660adcb0a45b6c9e733d43b8cd5b674a405fb81cb2')throw Error('图表组件校验未通过');
  return encoded=gz.toString('base64');
}
const css='*{box-sizing:border-box}body{margin:0;background:#fff;color:#16263c;font:16px/1.72 system-ui,sans-serif;'+
  'overflow-wrap:anywhere;padding:clamp(15px,4vw,48px);max-width:1020px;margin:auto}h1,h2,h3,h4{line-height:1.3;letter-spacing:-.015em}'+
  'h1{font-size:1.9em}h2{font-size:1.42em;color:#124965}table{border-collapse:collapse;width:100%;table-layout:fixed}'+
  'th,td{padding:.55em;border:1px solid #cbd7e6;text-align:left}th,pre{background:#edf4f8}pre{white-space:pre-wrap;padding:1em}'+
  'figure{margin:1em 0;text-align:center}figure svg{max-width:100%;height:auto}a{color:#075f9b}output{font-size:13px;color:#476279}';
export async function documentPage(text:string,rawDiagram=false):Promise<Format>{
  if(Buffer.byteLength(text)>256*1024)throw Error('单次检查的文档应在 256 KiB 以内');
  const {Marked,Renderer}=createRequire(import.meta.url)('marked') as typeof import('marked');
  const renderer=new Renderer(),issues=rawDiagram?[]:lintTables(text),headings:number[]=[],local:string[]=[];
  const diagrams:string[]=[];
  let tables=0,links=0,remote=0;
  const code=renderer.code.bind(renderer),table=renderer.table.bind(renderer),heading=renderer.heading.bind(renderer);
  const add=(str:string)=>{
    if(diagrams.length>=12||str.length>24000)throw Error('单次最多检查 12 个图，每图最多 24000 字符');
    if(/%%\s*\{|^---|^\s*(?:click|linkStyle\s+default\s+url)\s/im.test(str))issues.push({code:'diagram-configuration',severity:'P0'});
    diagrams.push(str);
    return '<figure id="diagram-'+(diagrams.length-1)+'"></figure>';
  };
  renderer.code=(t:Tokens.Code)=>t.lang?.split(/\s/)[0]==='mermaid'?add(t.text):code(t);
  renderer.html=t=>esc(t.text);
  renderer.image=t=>esc(t.text);
  renderer.heading=t=>{
    const prev=headings.at(-1)??0;
    if(t.depth>prev+1)issues.push({code:'heading-skip',detail:t.depth,severity:'P1'});
    headings.push(t.depth);
    return heading(t);
  };
  renderer.link=t=>{
    links++;
    if(/^https?:\/\//i.test(t.href)){
      try{const u=new URL(t.href);if(u.username||u.password)throw Error();remote++;}
      catch{issues.push({code:'broken-link',severity:'P0'});}
    }else if(!t.href.startsWith('#'))local.push(t.href.split('#')[0]);
    return '<a>'+esc(t.text)+'</a>';
  };
  renderer.table=t=>{tables++;return table(t);};
  const content=rawDiagram?add(text):new Marked().parse(text,{renderer,gfm:true,async:false});
  if(!rawDiagram&&!headings.length)issues.push({code:'no-heading',severity:'P1'});
  const nonce=randomBytes(16).toString('hex');
  const source=diagrams.length?await bundle():'';
  const script=!source?'':'<script nonce="'+nonce+'">(async()=>{const label=document.querySelector("output");let n=0;try{'+
    'const stream=new Blob([Uint8Array.from(atob("'+source+'"),x=>x.charCodeAt(0))]).stream().pipeThrough(new DecompressionStream("gzip"));'+
    'const url=URL.createObjectURL(await new Response(stream,{headers:{"Content-Type":"application/javascript"}}).blob());'+
    'try{await new Promise((resolve,reject)=>{const s=document.createElement("script");s.onload=resolve;s.onerror=reject;s.src=url;document.head.append(s)})}finally{URL.revokeObjectURL(url)}'+
    'mermaid.initialize({startOnLoad:false,securityLevel:"strict",suppressErrorRendering:true,htmlLabels:false,theme:"neutral",maxTextSize:24000});'+
    'const inputs='+JSON.stringify(diagrams).replaceAll('<','\\u003c')+';for(const [i,input] of inputs.entries()){try{'+
    'const p=document.getElementById("diagram-"+i),r=await mermaid.render("inspect"+i,input);p.innerHTML=r.svg;'+
    'const svg=p.querySelector("svg");if(svg&&svg.getBBox().width>0&&svg.getBBox().height>0&&!p.querySelector(".error-icon"))n++;'+
    '}catch{document.getElementById("diagram-"+i).textContent="图表 "+(i+1)+" 未通过解析"}}'+
    'await document.fonts.ready;label.textContent="图表 "+n+"/"+inputs.length+" 已检查";'+
    '}catch{label.textContent="图表引擎未就绪"}})()</script>';
  const csp="default-src 'none';style-src 'unsafe-inline';img-src data:;font-src data:;script-src 'nonce-"+nonce+"' blob:;base-uri 'none';form-action 'none'";
  const html='<!doctype html><html><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">'+
    '<meta http-equiv="Content-Security-Policy" content="'+csp+'"><style>'+css+'</style></head><body>'+
    (source?'<output>正在检查图表</output>':'')+content+script+'</body></html>';
  if(Buffer.byteLength(html)>2*1024*1024)throw Error('图表预览超过浏览器预算，请拆分章节');
  return {html,document:{tables,diagrams:diagrams.length,links,remote,local,headings,issues}};
}
