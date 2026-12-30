import {onceOnly,runWriter,type Policy} from './writer.js';
import {advertise} from './mdns.js';
import type {Identity} from './transport.js';
import {createServer,type TLSSocket} from 'node:tls';
import {mkdir,readFile,mkdtemp,rm,writeFile,chmod,stat,rename} from 'node:fs/promises';
import {join} from 'node:path';
import {randomUUID} from 'node:crypto';
import {accept,newIdentity,privateAddress,packIdentity,unpackIdentity,pin} from './transport.js';
import {Cas,check,type Manifest} from './cas-sync.js';
import {execute,capabilities,job,type Operator,type Topic} from './jobs.js';

async function initialize(home:string,vault?:Identity){
  await mkdir(home,{recursive:true,mode:0o700});await chmod(home,0o700);
  const cert=join(home,'server.crt'),key=join(home,'server.key'),id=join(home,'mesh.identity');
  let packed:string;
  try{packed=vault?packIdentity(vault):await readFile(id,'utf8');}
  catch(e:any){
    if(e.code!=='ENOENT')throw e;
    packed=packIdentity(newIdentity());await writeFile(id,packed,{mode:0o600,flag:'wx'});
  }
  try{await stat(cert);}
  catch(e:any){
    if(e.code!=='ENOENT')throw e;
    await execute('openssl',['req','-x509','-newkey','ec','-pkeyopt','ec_paramgen_curve:P-256','-nodes','-days','365',
      '-keyout',key,'-out',cert,'-subj','/CN=Hoshino Local Worker'],home,AbortSignal.timeout(10000));
    await chmod(key,0o600);
  }
  return {key:await readFile(key),cert:await readFile(cert),identity:unpackIdentity(packed)};
}
export type Features={
  mdns?:boolean;writer?:Policy;identity?:Identity;
  handset?:(q:{intent:string;slot:number;operation:string},signal:AbortSignal)=>Promise<{ok:boolean;slot:number;ms:number;receipt:string}>;
};
export async function startWorker(home:string,host:string,port:number,allowed:string[],config:Operator={},features:Features={}){
  if(!privateAddress(host)||!allowed.length||allowed.some(x=>!/^[a-f0-9]{64}$/.test(x)))throw Error('PAIR_FIRST');
  const {key,cert,identity}=await initialize(home,features.identity);
  const controller=new AbortController(),sockets=new Set<TLSSocket>();
  const role=features.handset?'handset' as const:'worker' as const;
  const caps=features.handset?{tasks:[] as Topic[],versions:{},hardware4k:false}:await capabilities(config,home,controller.signal);
  const catalog={...caps,role,version:2,drivers:Object.keys(features.writer?.drivers??{}),slots:features.handset?3:0};
  const busy=new Set<string>();
  const serve=async(s:TLSSocket)=>{
    const abort=new AbortController();
    s.once('close',()=>{abort.abort();sockets.delete(s);});
    sockets.add(s);
    const {link,pub}=await accept(s,identity,p=>allowed.includes(p));
    const dir=join(home,'clients',pub),cas=new Cas(join(dir,'blocks'));
    await mkdir(dir,{recursive:true,mode:0o700});
    let expected:Manifest|undefined;
    const downloads=new Set<string>();
    const handle=async(q:any)=>{
      if(q.op==='status')return catalog;
      if(features.handset){
        if(q.op!=='handset'||!Number.isInteger(q.slot)||q.slot<1||q.slot>3||typeof q.intent!=='string'||
          !q.intent.trim()||q.intent.length>512||!q.operation)throw Error('LANE');
        const key='mobile-'+q.slot;
        if(busy.has(key))throw Error('BUSY');
        busy.add(key);link.timeout(300000);
        try{
          const run=features.handset;
          return await onceOnly(dir,q.operation,q,()=>run({slot:q.slot,intent:q.intent,operation:q.operation},abort.signal));
        }finally{busy.delete(key);link.timeout(60000);}
      }
      if(q.op==='writer'&&features.writer){
        const cfg=features.writer;
        const name=pub+'-'+q.operation;
        if(busy.has(name)||busy.size>=3)throw Error('BUSY');
        busy.add(name);link.timeout(1860000);
        try{
          const result=await onceOnly(dir,q.operation,q,async()=>{
            const tmp=await mkdtemp(join(dir,'draft-'));
            try{return await runWriter(cfg,q,cas,tmp,abort.signal);}
            finally{await rm(tmp,{force:true,recursive:true});}
          });
          downloads.clear();
          for(const entry of result.changes)for(const block of entry.file?.blocks??[])downloads.add(block);
          return result;
        }finally{busy.delete(name);link.timeout(60000);}
      }
      if(q.op==='need'){
        expected=check(q.m);
        return cas.missing(expected);
      }
      if(q.op==='put'&&expected?.blocks.includes(q.id)){
        await cas.put(q.id,Buffer.from(q.data,'base64'));return true;
      }
      if(q.op==='get'&&downloads.has(q.id))return (await cas.get(q.id)).toString('base64');
      if(q.op!=='run'||!catalog.tasks.includes(q.task))throw Error('UNAVAILABLE');
      const task:Topic=q.task;
      if(['verify','blender','transcode'].includes(task)?!expected||q.sha!==expected.sha256:expected!==undefined)
        throw Error('MANIFEST');
      if(busy.has(pub))throw Error('BUSY');
      busy.add(pub);link.timeout(3610000);
      const tmp=await mkdtemp(join(dir,'task-'));
      try{
        const result=await job(task,cas,tmp,expected,q.frames,config,abort.signal);
        downloads.clear();
        for(const out of result.outputs)for(const id of out.file.blocks)downloads.add(id);
        const record=join(dir,'last.json');
        const part=record+'.'+randomUUID();
        await writeFile(part,JSON.stringify(result),{mode:0o600});await rename(part,record);
        return result;
      }finally{
        busy.delete(pub);await rm(tmp,{force:true,recursive:true});link.timeout(60000);
      }
    };
    while(!s.destroyed){
      const q=await link.read();
      try{await link.send({ok:true,value:await handle(q)});}
      catch(e:any){
        const code=/^[A-Z_]{2,35}$/.test(e.message)?e.message:'INVALID';
        await link.send({ok:false,code});return s.end();
      }
    }
  };
  const server=createServer({key,cert,minVersion:'TLSv1.3',handshakeTimeout:6000},s=>{void serve(s).catch(()=>s.destroy());});
  server.maxConnections=12;
  await new Promise<void>((ok,fail)=>{server.once('error',fail);server.listen(port,host,()=>ok());});
  const addr=server.address();
  if(!addr||typeof addr==='string')throw Error('UNAVAILABLE');
  const card={host,port:addr.port,pin:pin(cert),serverKey:identity.publicKey.toString('hex')};
  const stopAd=features.mdns?await advertise(card,role).catch(()=>undefined):undefined;
  return {catalog,peer:card,advertising:!!stopAd,
    close(){if(!controller.signal.aborted)stopAd?.();controller.abort();for(const socket of sockets)socket.destroy();return new Promise<void>(ok=>server.close(()=>ok()));}};
}
