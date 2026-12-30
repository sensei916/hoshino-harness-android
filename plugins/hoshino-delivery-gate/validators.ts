import {createServer,request,type Server} from 'node:http';
import {readFile,realpath,lstat,open} from 'node:fs/promises';
import {constants as FS} from 'node:fs';
import {resolve,relative,isAbsolute,dirname,join,basename} from 'node:path';
import {createHash} from 'node:crypto';
import {spawn} from 'node:child_process';
import {Script} from 'node:vm';
import type {CodeIntel} from '../hoshino-code-intel/index.js';
import type {Domain,Check} from './engine.js';
export type Receipt=(key:Check,ok:boolean,detail:string)=>void;
const short=(e:unknown)=>String(e instanceof Error?e.message:e).slice(0,1200);
export async function scoped(workspace:string,input:string) {
  const root=await realpath(workspace),p=await realpath(resolve(root,input)),r=relative(root,p);
  if(r==='..'||r.startsWith('../')||isAbsolute(r)||!(await lstat(p)).isDirectory())throw Error('Project is outside this workspace');
  return p;
}
async function readLimited(root:string,rel:string){
  if(!rel||rel.startsWith('.')||rel.split('/').some(x=>x.startsWith('.')||!x)||isAbsolute(rel)||rel.includes('\\'))throw Error('Invalid project-relative file');
  const p=resolve(root,rel);
  if(await realpath(p)!==p||relative(root,p).startsWith('..'))throw Error('Linked or outside file refused');
  const handle=await open(p,FS.O_RDONLY|FS.O_NOFOLLOW);try{
    const s=await handle.stat();if(!s.isFile()||s.nlink!==1||s.size>2097152)throw Error('Expected one regular project file ≤2 MiB');
    const buf=await handle.readFile();if(buf.length>2097152||buf.includes(0))throw Error('Expected bounded UTF-8 text');return new TextDecoder('utf-8',{fatal:true}).decode(buf);
  }finally{await handle.close();}
}
const httpRead=(port:number,path:string,signal:AbortSignal)=>new Promise<{status:number;text:string}>((ok,no)=>{
  const req=request({host:'127.0.0.1',port,path,method:'GET',agent:false,signal,timeout:3500,headers:{'Accept':'application/json,text/html,text/plain','Connection':'close'}},r=>{
    let size=0;const chunks:Buffer[]=[];r.on('data',b=>{size+=b.length;if(size>2097152)r.destroy(Error('HTTP response exceeds budget'));else chunks.push(b);});
    r.on('error',no);r.on('end',()=>ok({status:r.statusCode??0,text:Buffer.concat(chunks).toString('utf8')}));
  });req.on('error',no);req.on('timeout',()=>req.destroy(Error('Loopback timed out')));req.end();
});
export type ApiCase={path:string;status:number;json?:{field:string;equals:string|number|boolean|null};contains?:string};
const testCase=async(port:number,c:ApiCase,signal:AbortSignal)=>{
  if(!/^\/(?!\/)[A-Za-z0-9_/%?=&.,:+-]{0,400}$/.test(c.path)||!Number.isInteger(c.status)||c.status<100||c.status>599)throw Error('Invalid project test contract');
  const r=await httpRead(port,c.path,signal);
  if(r.status!==c.status)throw Error('GET '+c.path+' expected HTTP '+c.status+', got '+r.status);
  if(c.contains!==undefined&&!r.text.includes(c.contains))throw Error('GET '+c.path+' body assertion failed');
  if(c.json){const got=JSON.parse(r.text)[c.json.field];if(got!==c.json.equals)throw Error('GET '+c.path+' field '+c.json.field+' did not match');}
  return 'GET '+c.path+' → HTTP '+r.status+'; expected body matched';
};
export type ApiSuite={health:ApiCase;normal:ApiCase;invalid:ApiCase;boundary:ApiCase};
/** The hostname and port are NEVER model arguments. A trusted adapter supplies a just-created, explicitly
 * approved Node server before siting it. This validator controls bind/close and owns this single loopback port. */
export async function ownedApi(server:Server,suite:ApiSuite,record:Receipt,signal:AbortSignal){
  if(server.listening||!server.listenerCount('request'))throw Error('Expected a fresh project server with an HTTP handler');
  if(suite.health.status<200||suite.health.status>=300||suite.normal.status<200||suite.normal.status>=300||suite.invalid.status<400||suite.invalid.status>=500||suite.boundary.status>=500||new Set([suite.normal.path,suite.invalid.path,suite.boundary.path]).size!==3)throw Error('API contract requires distinct normal, invalid (4xx) and boundary cases');
  if(!suite.normal.json&&!suite.normal.contains||!suite.boundary.json&&!suite.boundary.contains)throw Error('Normal and boundary require actual response assertions');
  let bound=false;
  try{
    await new Promise<void>((yes,no)=>{server.once('error',no);server.listen({port:0,host:'127.0.0.1',signal},()=>{server.off('error',no);yes();});});
    bound=true;const addr=server.address();if(!addr||typeof addr==='string'||addr.address!=='127.0.0.1')throw Error('No verified private listener');const port=addr.port;
    for(const [k,c] of [['cold-start',suite.health],['api-normal',suite.normal],['api-invalid',suite.invalid],['api-boundary',suite.boundary]] as const){
      const receipt=(ok:boolean,d:string)=>{
        record(k,ok,d);
        record(k.replace('-','_') as Check,ok,d);
        if(k==='cold-start')record('health_probe',ok,d);
      };
      try{receipt(true,await testCase(port,c,signal));}catch(e){receipt(false,short(e));}
    }
  }finally{if(bound){await new Promise<void>((y,n)=>{server.close(e=>e&&(e as NodeJS.ErrnoException).code!=='ERR_SERVER_NOT_RUNNING'?n(e):y());server.closeAllConnections();});record('process_cleanup',!server.listening,'Dedicated in-process listener closed');record('cleanup',!server.listening,'Owned project listener closed');}}
}
export async function verifyStaticServer(src:string,record:Receipt,signal:AbortSignal,entry:string){
  const bytes=Buffer.from(src);const srv=createServer((rq,rs)=>{if(rq.method!=='GET'||rq.url!=='/'){rs.writeHead(404).end();return;}rs.writeHead(200,{'Content-Type':'text/html; charset=utf-8','Cache-Control':'no-store'});rs.end(bytes);});
  try{
    await new Promise<void>((y,n)=>{srv.once('error',n);srv.listen({port:0,host:'127.0.0.1',signal},()=>y());});
    const a=srv.address();if(!a||typeof a==='string')throw Error('No owned loopback listener');
    const body=await httpRead(a.port,'/',signal),same=body.status===200&&body.text===src;
    record('server',same,entry+': transient loopback HTTP '+body.status+'; bytes='+bytes.length+'; sha256='+createHash('sha256').update(bytes).digest('hex'));
  }catch(e){record('server',false,short(e));}finally{await new Promise<void>(y=>{srv.close(()=>y());srv.closeAllConnections();});}
}
async function staticScript(program:'python'|'sh',text:string,signal:AbortSignal){
 const exe=program==='python'?'/usr/bin/python3':'/bin/sh';
 const args=program==='python'?['-I','-S','-c','import ast,sys; ast.parse(sys.stdin.read(), filename="project-file")']:['-n'];
 return new Promise<string>((y,n)=>{const ch=spawn(exe,args,{shell:false,stdio:['pipe','ignore','pipe'],env:{LANG:'C',PATH:'/usr/bin:/bin'},signal,timeout:8000,killSignal:'SIGKILL'});let err='';
   ch.stderr.on('data',b=>{if(err.length<1800)err+=String(b).slice(0,1800-err.length);});ch.on('error',n);ch.on('close',c=>c===0?y(exe+' syntax check exit 0'):n(Error(err||'Syntax check exit '+c)));ch.stdin.on('error',n);ch.stdin.end(text);});
}
export async function verifyLocal(root:string,domains:Domain[],entry:string|undefined,ci:CodeIntel,record:Receipt,signal:AbortSignal){
  const bounded=AbortSignal.any([signal,AbortSignal.timeout(60000)]);
  if(!domains.some(x=>['web','api','script'].includes(x)))return;
  let file=entry,html:string|undefined;
  if(!file&&domains.includes('web'))try{await lstat(join(root,'index.html'));file='index.html';}catch{}
  const isHtml=file&&/\.html?$/.test(file);
  if(isHtml){try{html=await readLimited(root,file!);await verifyStaticServer(html,record,bounded,file!);}catch(e){record('server',false,short(e));}}
  try{
    if(file&&/\.(?:sh|py)$/.test(file)){const src=await readLimited(root,file);record('static',true,await staticScript(file.endsWith('.py')?'python':'sh',src,bounded));}
    else{
      const r=await ci.inspect(root,{operation:'diagnostics'},bounded);
      if(r.available&&r.complete)record('static',!r.errors.length,r.errors.length?r.errors.slice(0,8).map(e=>e.path+':'+e.line+':'+e.column+' '+e.code+' '+e.message).join('\n'):r.engine+'; zero diagnostics ('+r.files+' indexed files)');
      else if(html&&!r.truncated&&!r.errors.length&&r.note?.startsWith('No TS/JS')){
        if(!/<(?:html|body|main|svg|canvas|section|div)\b/i.test(html))throw Error('No HTML/SVG content found in '+file);
        const scripts=[...html.matchAll(/<script\b([^>]*)>([\s\S]*?)<\/script\s*>/gi)];
        for(const [,attrs,body] of scripts){if(/\bsrc\s*=/.test(attrs)||/\btype\s*=\s*['"]module/i.test(attrs))throw Error('External/module script build not verified by static HTML check');
          if(!/\btype\s*=|\btype\s*=\s*['"](?:text|application)\/javascript/i.test(attrs)||/\btype\s*=\s*['"](?:text|application)\/javascript/i.test(attrs))new Script(body,{filename:file});}
        record('static',true,file+': HTML entry and '+scripts.length+' inline script tag(s) checked without executing page scripts');
      }else record('static',false,r.note||'No complete compiler result or input budget exceeded');
    }
  }catch(e){record('static',false,short(e));}
  if(domains.includes('script')||domains.includes('api'))try{
    const raw=await readLimited(root,'package.json');const pkg=JSON.parse(raw);const deps=Object.keys(pkg.dependencies??{});if(deps.length>200)throw Error('Dependency inventory exceeds 200');
    for(const n of deps){if(!/^(?:@[a-z0-9._-]+\/)?[a-z0-9._-]+$/i.test(n)||n.startsWith('.'))throw Error('Invalid dependency name');
      const dep=JSON.parse(await readLimited(root,'node_modules/'+n+'/package.json'));if(dep.name!==n||!dep.version)throw Error('Missing/inconsistent dependency '+n);}
    record('deps',true,'Installed package manifests present for '+deps.length+' declared runtime dependencies');
  }catch(e){record('deps',false,short(e));}
}
