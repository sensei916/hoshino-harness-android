import {createRequire} from 'node:module';
import {readFileSync,readdirSync} from 'node:fs';
import {dirname,join,posix} from 'node:path';
import {fileURLToPath} from 'node:url';
import {Worker,isMainThread,parentPort,workerData} from 'node:worker_threads';
import {scan,cleanPath} from './workspace.js';
export type Request={operation:'diagnostics'|'symbols'|'definition'|'references'|'map';path?:string;line?:number;column?:number;query?:string};
type Diagnostic={path:string;line:number;column:number;code:string;message:string};
export type IntelResult={engine:string;available:boolean;complete:boolean;errors:Diagnostic[];items:any[];files:number;truncated:boolean;note?:string};
const require=createRequire(import.meta.url);
function sdk(){
  const local=fileURLToPath(new URL('./ts-runtime/',import.meta.url));
  try{return {ts:require(join(local,'typescript.cjs')),lib:local};}catch(e){if((e as NodeJS.ErrnoException).code!=='MODULE_NOT_FOUND')throw e;}
  // Resolve from trusted host installation only; never search the user's editable project node_modules.
  const file=require.resolve('typescript',{paths:[fileURLToPath(new URL('../../../node_modules/',import.meta.url))]});
  return {ts:require(file),lib:dirname(file)};
}
function lineCol(ts:any,source:any,offset:number){if(!source)return {line:1,column:1}; const p=ts.getLineAndCharacterOfPosition(source,offset);return {line:p.line+1,column:p.character+1};}
export async function inspectLocal(root:string,r:Request):Promise<IntelResult>{
  const inv=await scan(root),summary={files:inv.files.size,truncated:inv.truncated||inv.skipped>0};
  if(r.path)cleanPath(r.path);
  if(r.path && /\.(?:py|kt|kts)$/.test(r.path))return {engine:r.path.endsWith('.py')?'pyright':'kotlin-ls',available:false,complete:false,errors:[],items:[],...summary,note:'No host-verified, project-isolated language server is installed for this language. No diagnostics claimed.'};
  const {ts,lib}=sdk();const fs=new Map<string,string>();const P='/project/',S='/sdk/';
  for(const [p,v] of inv.files)fs.set(P+p,v);
  for(const p of readdirSync(lib))if(/^lib(?:\.[a-z0-9.-]+)?\.d\.ts$/i.test(p))fs.set(S+p,readFileSync(join(lib,p),'utf8'));
  const dirs=new Set<string>();for(const k of fs.keys()){let d=posix.dirname(k);while(d!=='/'){dirs.add(d);d=posix.dirname(d);}}
  const rootFiles=[...inv.files.keys()].filter(p=>!p.split('/').includes('node_modules') && /\.[cm]?[jt]sx?$/i.test(p)).map(p=>P+p);
  const errors:Diagnostic[]=[];
  const add=(d:any)=>{
    if(d.category!==ts.DiagnosticCategory.Error)return;const path=d.file?.fileName??'tsconfig.json',m=ts.flattenDiagnosticMessageText(d.messageText,'\n');
    errors.push({path:path.startsWith(P)?path.slice(P.length):path.startsWith(S)?'<lib>':path,...lineCol(ts,d.file,d.start??0),code:'TS'+d.code,message:m.slice(0,550)});
  };
  let options:any={allowJs:true,checkJs:true,noEmit:true,strict:true,skipLibCheck:true,target:ts.ScriptTarget.ES2022,module:ts.ModuleKind.ESNext,moduleResolution:ts.ModuleResolutionKind.Bundler,jsx:ts.JsxEmit.Preserve};
  let entries=rootFiles;const config=fs.get(P+'tsconfig.json')??fs.get(P+'jsconfig.json');
  if(config){
    const parsed=ts.parseConfigFileTextToJson(P+'tsconfig.json',config);if(parsed.error)add(parsed.error);
    // TypeScript's own glob, include/exclude, relative extends and path mapping on a sealed, read-only virtual filesystem.
    const configHost={useCaseSensitiveFileNames:true,fileExists:(p:string)=>fs.has(p),readFile:(p:string)=>fs.get(p),readDirectory:(p:string,extensions:string[],exclude:string[],include:string[],depth?:number)=>
      ts.matchFiles(p,extensions,exclude,include,true,P,depth,(d:string)=>({files:[...fs.keys()].filter(k=>posix.dirname(k)===d).map((v:string)=>posix.basename(v)),directories:[...dirs].filter(k=>posix.dirname(k)===d).map((v:string)=>posix.basename(v))}),(v:string)=>v)};
    if(parsed.config){const pp=ts.parseJsonConfigFileContent(parsed.config,configHost,P,undefined,P+'tsconfig.json');pp.errors.forEach(add);entries=pp.fileNames;options={...pp.options,noEmit:true,disableSourceOfProjectReferenceRedirect:true};if(pp.projectReferences?.length)errors.push({path:'tsconfig.json',line:1,column:1,code:'REFERENCES',message:'Multi-project references require the project build; single-project diagnostics alone cannot verify the graph.'});}
  }
  const covered=entries.filter(p=>fs.has(p)).length;
  const host={getCompilationSettings:()=>options,getScriptFileNames:()=>entries,getScriptVersion:()=> '1',getScriptSnapshot:(p:string)=>fs.has(p)?ts.ScriptSnapshot.fromString(fs.get(p)):undefined,getCurrentDirectory:()=>'/project',getDefaultLibFileName:(opts:any)=>S+ts.getDefaultLibFileName(opts),fileExists:(p:string)=>fs.has(p),directoryExists:(p:string)=>dirs.has(p),getDirectories:(p:string)=>[...dirs].filter(k=>posix.dirname(k)===p),readFile:(p:string)=>fs.get(p),useCaseSensitiveFileNames:()=>true,getNewLine:()=>'\n'};
  const service=ts.createLanguageService(host,ts.createDocumentRegistry(true,P));
  try{
    const program=service.getProgram(),items:any[]=[];const loc=(n:any)=>({path:n.fileName.slice(P.length),...lineCol(ts,program?.getSourceFile(n.fileName),n.textSpan.start)});
    if(r.operation==='diagnostics'&&program){
      program.getOptionsDiagnostics().forEach(add);program.getGlobalDiagnostics().forEach(add);
      const targets=r.path?[P+r.path]:entries.filter(f=>!f.includes('/node_modules/'));
      if(r.path&&!program.getSourceFile(P+r.path))throw Error('File outside active project or excluded by tsconfig');
      for(const path of targets){const f=program.getSourceFile(path);if(f){program.getSyntacticDiagnostics(f).forEach(add);program.getSemanticDiagnostics(f).forEach(add);}if(errors.length>=80)break;}
    } else if(r.operation==='definition'||r.operation==='references'){
      const f=program?.getSourceFile(P+(r.path??''));if(!f)throw Error('Expected indexed TS/JS source file');
      if(!Number.isInteger(r.line)||!Number.isInteger(r.column)||r.line!<1||r.column!<1)throw Error('Expected 1-based line and column');
      const starts=f.getLineStarts(),i=r.line!-1;if(i>=starts.length||r.column!-1>=(starts[i+1]??(f.text.length+1))-starts[i])throw Error('Position outside source');
      const offset=starts[i]+r.column!-1,itemsFound=r.operation==='definition'?service.getDefinitionAtPosition(f.fileName,offset):service.getReferencesAtPosition(f.fileName,offset);
      for(const n of (itemsFound??[]).filter((x:any)=>x.fileName.startsWith(P)&&!x.fileName.includes('/node_modules/')).slice(0,100))items.push(loc(n));
    } else if(r.operation==='symbols'){
      for(const n of service.getNavigateToItems((r.query??'').slice(0,100),160)||[]){if(!n.fileName.startsWith(P)||n.fileName.includes('/node_modules/'))continue;items.push({name:n.name,kind:n.kind,...loc(n)});}
    } else if(r.operation==='map'){
      const checker=program?.getTypeChecker();
      for(const path of inv.tree.slice(0,180)){const f=program?.getSourceFile(P+path),symbol=f&&checker?.getSymbolAtLocation(f);
        const exports=symbol?checker.getExportsOfModule(symbol).slice(0,14).map((sym:any)=>({name:sym.name,signature:checker.typeToString(checker.getTypeOfSymbolAtLocation(sym,sym.valueDeclaration??sym.declarations?.[0]??f)).slice(0,130)})):[];
        const routes:string[]=[];const walk=(n:any)=>{if(ts.isCallExpression(n)&&ts.isPropertyAccessExpression(n.expression)&&/^(?:app|router|server)$/.test(n.expression.expression.getText(f))&&/^(?:get|post|put|patch|delete|use)$/i.test(n.expression.name.text)&&n.arguments[0]&&ts.isStringLiteral(n.arguments[0]))routes.push(n.expression.name.text.toUpperCase()+' '+n.arguments[0].text.slice(0,140));if(routes.length<20)ts.forEachChild(n,walk);};
        if(f)walk(f);items.push({path,...(exports.length?{exports}:{}),...(routes.length?{routes}:{} )});
      }
    }
    return {engine:'TypeScript Language Service '+ts.version,available:true,complete:!summary.truncated&&covered>0,errors:errors.slice(0,80),items,...summary,...(!covered?{note:'No TS/JS project sources. Not a passing compiler check.'}:{})};
  }finally{service.dispose();}
}
export async function inspect(root:string,req:Request,signal?:AbortSignal):Promise<IntelResult>{
  signal?.throwIfAborted();
  return new Promise((resolve,reject)=>{
    const w=new Worker(new URL(import.meta.url),{workerData:{root,req},resourceLimits:{maxOldGenerationSizeMb:256,stackSizeMb:4},execArgv:[]});
    let settled=false;const onAbort=()=>finish(false,'Cancelled');
    const finish=(ok:boolean,value:unknown)=>{if(settled)return;settled=true;clearTimeout(timer);signal?.removeEventListener('abort',onAbort);void w.terminate();ok?resolve(value as IntelResult):reject(Error(String(value)));};
    const timer=setTimeout(()=>finish(false,'Code intelligence budget exceeded (45s)'),45000);
    w.once('message',v=>finish(v.ok,v.ok?v.value:v.error));w.once('error',e=>finish(false,e.message));w.once('exit',code=>{if(!settled)finish(false,'Language service exited '+code);});signal?.addEventListener('abort',onAbort,{once:true});if(signal?.aborted)onAbort();
  });
}
if(!isMainThread&&workerData?.req)inspectLocal(workerData.root,workerData.req).then(value=>parentPort!.postMessage({ok:true,value}),e=>parentPort!.postMessage({ok:false,error:String(e?.message??e)}));
