import {join,relative} from 'node:path';
import {mkdir,readFile,rename,rm,writeFile} from 'node:fs/promises';
import {randomUUID} from 'node:crypto';
import type {Evidence} from './types.js';
import type {StudioRuntime} from '../hoshino-unified/studio.js';
import {hash,readEvidence} from './io.js';

type Plate=Evidence&{name:string};
type Pair={kind:'repair'|'contest'|'single';at:number;label:string;left?:Plate;right:Plate;state:string};
export class Gallery {
  private queue:Promise<void>=Promise.resolve();
  constructor(private rt:StudioRuntime,private home:string){}
  private file(sid:string,root:string){return join(this.home,hash(JSON.stringify([sid,root]))+'.json');}
  private async read(sid:string,root:string):Promise<Pair[]>{
    try{
      const raw=await readFile(this.file(sid,root),'utf8');
      if(raw.length>128000)return [];
      const data=JSON.parse(raw);
      return Array.isArray(data)?data.slice(0,12):[];
    }catch{return [];}
  }
  save(sid:string,root:string,pair:Omit<Pair,'at'>){
    const write=this.queue.then(async()=>{
      const old=await this.read(sid,root),next=[{...pair,at:Date.now()},...old.filter(x=>x.right.sha256!==pair.right.sha256||
        x.kind!==pair.kind||x.label!==pair.label)].slice(0,12);
      await mkdir(this.home,{recursive:true,mode:0o700});
      const file=this.file(sid,root),temp=file+'.'+randomUUID();
      try{
        await writeFile(temp,JSON.stringify(next),{mode:0o600,flag:'wx'});await rename(temp,file);
      }finally{await rm(temp,{force:true});}
    });
    this.queue=write.catch(()=>{});return write;
  }
  async list(sid:string,root:string,base:string){
    await this.queue;
    const plate=async(v:Plate)=>{
      if(!/^hoshino-isolated\/inspections\/[a-f0-9-]+\/(?:r[0-3]\/)?[\w-]+\.jpg$/.test(v.path))throw Error('非检查图片');
      await readEvidence(this.rt,root,v);
      return {name:v.name,path:relative(base,join(root,v.path)),sha256:v.sha256,bytes:v.bytes};
    };
    const results=[];
    for(const q of await this.read(sid,root)){
      try{
        results.push({...q,left:q.left?await plate(q.left):undefined,right:await plate(q.right)});
      }catch{/* Never substitute another session's preview when files are moved. */}
    }
    return results;
  }
}
