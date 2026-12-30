import {watch,type FSWatcher,constants} from 'node:fs';
import {lstat,mkdir,open,readdir,realpath} from 'node:fs/promises';
import {join,matchesGlob,basename} from 'node:path';
import {createHash} from 'node:crypto';
import {parentPort,workerData} from 'node:worker_threads';
import {fileLanguage,parseFile} from './indexer.js';
import {SymbolDb,type GraphRequest} from './query.js';
import {cleanPath,textFile,MAX_FILE} from './workspace.js';
const skip=new Set(['node_modules','target','vendor','out','bin','cache','venv','Pods','generated','tmp','__pycache__']);
const sha=(x:string)=>createHash('sha256').update(x).digest('hex');
const fingerprint=(s:{mtimeMs:number;size:number;ino:number;ctimeMs:number})=>[s.ino,s.size,s.mtimeMs,s.ctimeMs].join(':');
async function exclusions(root:string){
  let patterns:string[]=[];
  try{
    const file=await open(join(root,'.hoshinoignore'),constants.O_RDONLY|constants.O_NOFOLLOW|constants.O_NONBLOCK);
    try{
      const meta=await file.stat();
      if(!meta.isFile()||meta.size>65536||meta.nlink!==1)throw Error('无效的 .hoshinoignore');
      patterns=(await file.readFile('utf8')).split(/\r?\n/).map(s=>s.trim())
        .filter(s=>s&&s[0]!=='#').map(s=>s.replace(/^\//,'').replace(/\/$/,''));
    }finally{await file.close();}
  }catch(e:any){if(e?.code!=='ENOENT')throw e;}
  return (path:string)=>{
    if(skip.has(basename(path))||basename(path).startsWith('.'))return true;
    try{cleanPath(path);}catch{return true;}
    let exclude=false;
    for(const raw of patterns){
      const pat=raw.replace(/^!/,'');
      if(matchesGlob(path,pat)||(!pat.includes('/')&&matchesGlob(basename(path),pat)))exclude=!raw.startsWith('!');
    }
    return exclude;
  };
}
export class GraphDaemon{
  private db!:SymbolDb;
  private watchers=new Map<string,FSWatcher>();
  private queue=Promise.resolve<void>(undefined);
  private dirty=new Set<string>();
  private timer?:NodeJS.Timeout;
  private poll?:NodeJS.Timeout;
  private closed=false;
  private valid=false;
  private ignored:(s:string)=>boolean=()=>false;
  revision=0;
  telemetry={parsed:0,skipped:0,truncated:false,mode:'inotify'};
  constructor(readonly root:string,readonly home:string){}
  async open(){
    if(await realpath(this.root)!==this.root)throw Error('工作区路径必须是规范路径');
    await mkdir(this.home,{mode:0o700,recursive:true});
    this.db=new SymbolDb(join(this.home,'graph-v1-'+sha(this.root)+'.db'));
    await this.rebuild();
  }
  private monitor(dir:string){
    if(this.watchers.has(dir))return;
    const degrade=()=>{
      this.watchers.get(dir)?.close();this.watchers.delete(dir);
      this.telemetry.mode='periodic';
      this.poll??=setInterval(()=>this.mark(''),15000).unref();
    };
    try{
      if(this.watchers.size>2048)return degrade();
      const w=watch(join(this.root,dir),{persistent:false},(_,f)=>{
        if(f?.startsWith('.')&&f!=='.hoshinoignore')return;
        this.mark(!f||f==='.hoshinoignore'?'':join(dir,String(f)));
      });
      this.watchers.set(dir,w);w.once('error',degrade);
    }catch{degrade();}
  }
  private mark(p:string){
    if(this.closed)return;
    this.dirty.add(p);
    this.timer??=setTimeout(()=>{
      this.timer=undefined;
      this.queue=this.queue.catch(()=>{}).then(()=>this.flush()).catch(()=>{this.valid=false;});
    },65).unref();
  }
  private async flush(){
    const list=[...this.dirty];this.dirty.clear();
    if(list.includes('')||list.length>75)return this.rebuild();
    for(const p of list){
      if(this.ignored(p))continue;
      const s=await lstat(join(this.root,p)).catch(()=>undefined);
      if(this.watchers.has(p)||s?.isDirectory())return this.rebuild();
      if(!fileLanguage(p))continue;
      if(!s||s.isSymbolicLink()||s.nlink!==1||!s.isFile()||s.size>MAX_FILE){this.db.remove(p);this.revision++;continue;}
      await this.index(p,fingerprint(s));
    }
  }
  private async index(p:string,fp:string){
    try{
      const {text}=await textFile(this.root,p);
      const data=await parseFile(p,text);
      this.db.put(p,{fingerprint:fp,bytes:Buffer.byteLength(text)},data);
      this.telemetry.parsed++;
    }catch{
      this.db.remove(p);this.telemetry.skipped++;
    }
    this.revision++;
  }
  async rebuild(){
    this.valid=false;
    this.ignored=await exclusions(this.root);
    const old=new Map(this.db.files().map(x=>[x.path,x.fingerprint]));
    const dirs=[''],seen=new Set<string>();
    let bytes=0,files=0;this.telemetry.truncated=false;this.telemetry.skipped=0;
    while(dirs.length&& !this.closed){
      const dir=dirs.shift()!;
      if(seen.size>9000){this.telemetry.truncated=true;break;}
      const base=join(this.root,dir);
      if(await realpath(base).catch(()=>null)!==base)continue;
      seen.add(dir);this.monitor(dir);
      for(const e of await readdir(base,{withFileTypes:true}).catch(()=>[])){
        const p=join(dir,e.name);
        if(e.isSymbolicLink()||this.ignored(p))continue;
        if(e.isDirectory()){dirs.push(p);continue;}
        if(!e.isFile()||!fileLanguage(p))continue;
        const s=await lstat(join(this.root,p)).catch(()=>null);
        if(!s||!s.isFile()||s.nlink!==1||s.size>MAX_FILE){this.telemetry.skipped++;continue;}
        if(++files>30000||(bytes+=s.size)>256*1024*1024){dirs.length=0;this.telemetry.truncated=true;break;}
        const fp=fingerprint(s);
        if(fp!==old.get(p))await this.index(p,fp);
        old.delete(p);
      }
    }
    for(const [dir,w] of this.watchers)if(!seen.has(dir)){w.close();this.watchers.delete(dir);}
    for(const p of old.keys())this.db.remove(p);
    this.valid=true;this.revision++;
  }
  async query(q:GraphRequest){
    await this.queue;
    if(q.refresh||!this.valid)await this.rebuild();
    if(this.dirty.size)await this.flush();
    return {revision:this.revision,...this.telemetry,rows:this.db.query(q)};
  }
  close(){
    this.closed=true;clearInterval(this.poll);clearTimeout(this.timer);
    this.watchers.forEach(w=>w.close());this.watchers.clear();this.db?.close();
  }
}
if(parentPort&&workerData?.codegraph===true){
  const port=parentPort,daemon=new GraphDaemon(workerData.root,workerData.home);
  const init=daemon.open();
  let pending=Promise.resolve();
  init.catch(()=>{});
  port.on('message',({id,q})=>{
    pending=pending.then(async()=>{
      try{
        await init;
        if(!q){daemon.close();port.close();return;}
        port.postMessage({id,value:await daemon.query(q)});
      }catch{port.postMessage({id,error:'图谱不可用，请检查项目目录与 .hoshinoignore'});}
    });
  });
}
