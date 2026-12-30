import {Worker} from 'node:worker_threads';
import type {GraphRequest} from './query.js';
import type {Context} from '../../node-host/src/platform.js';
import {defineTool} from '@deepseek-ai/dsh-tools';
import {join} from 'node:path';

export class CodegraphClient{
  private child:Worker;
  private id=0;
  private pending=new Map<number,(e:unknown,value?:any)=>void>();
  closed=false;
  get busy(){return this.pending.size>0;}
  constructor(root:string,home:string){
    this.child=new Worker(new URL('./daemon.js',import.meta.url),{name:'codegraphd',workerData:{root,home,codegraph:true}});
    this.child.on('message',({id,error,value})=>this.pending.get(id)?.(error?Error(error):null,value));
    const stop=()=>{this.closed=true;for(const f of this.pending.values())f(Error('索引服务已退出'));};
    this.child.once('error',stop);this.child.once('exit',stop);
    this.child.unref();
  }
  query(q:GraphRequest,signal=AbortSignal.timeout(120000)):Promise<any>{
    signal.throwIfAborted();if(this.closed)throw Error('图谱进程已停止');
    return new Promise((resolve,reject)=>{
      const id=++this.id;
      const abort=()=>done(signal.reason);
      const done=(err:unknown,result?:any)=>{
        this.pending.delete(id);signal.removeEventListener('abort',abort);
        if(!this.busy)this.child.unref();
        if(err)reject(err);else resolve(result);
      };
      this.pending.set(id,done);signal.addEventListener('abort',abort,{once:true});this.child.ref();
      this.child.postMessage({id,q});
    });
  }
  close(){
    if(!this.closed){this.closed=true;this.child.postMessage({});this.child.unref();}
  }
}
export function registerGraph(ctx:Context,rootOf:(exec:any,project?:string)=>Promise<string>){
  const b=ctx.androidBridge.bootstrap;
  const home=join(b.selfHome??join(b.home,'hoshino'),'indexes');
  const graphs=new Map<string,CodegraphClient>();
  function graph(root:string){
    let c=graphs.get(root);
    if(!c||c.closed){
      if(graphs.size>=4)for(const [k,other] of graphs)if(!other.busy){other.close();graphs.delete(k);break;}
      c=new CodegraphClient(root,home);
    }
    graphs.delete(root);graphs.set(root,c);return c;
  }
  ctx.effect(()=>()=>{graphs.forEach(v=>v.close());graphs.clear();});
  if(!b.safeMode&&!process.argv.includes('--self-document-only')){
    ctx.fiber.task(async()=>{try{await graph(b.workspace).query({operation:'stats'},ctx.fiber.signal);}catch{}});
  }
  const output={schema:{type:'string'},render:(_:unknown,v:string)=>[{type:'text',text:v}]};
  for(const [name,description,operation] of [
    ['codegraph_query','Project Tree-sitter definitions, prefix search, syntactic callers/callees, file symbols or stats. Verify overloads against source.',null],
    ['codegraph_refresh','Refresh a project symbol graph from disk and return indexed totals plus skips and syntax warnings.','stats']
  ] as const){
    ctx.tools.register(defineTool({name,description,parameters:{
      project:{type:'string'},...(!operation?{operation:{type:'string',required:true,enum:['definition','search','callers','callees','file','stats']},
        query:{type:'string'},limit:{type:'number'}}:{})
    },output,async execute(a:any,e:any){
      const root=await rootOf(e,a.project);
      return JSON.stringify(await graph(root).query({operation:operation??a.operation,query:a.query,limit:a.limit,refresh:!!operation},e.signal));
    }} as any));
  }
}
