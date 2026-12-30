import {type FSWatcher,watch} from 'node:fs';
import {lstat,readdir,realpath} from 'node:fs/promises';
import {join} from 'node:path';
import {createHash} from 'node:crypto';

type Entry={stale:boolean;watchers:FSWatcher[];hash?:string;time:number;pending?:Promise<string|undefined>};
const ignore=new Set(['node_modules','.git','.gradle','__pycache__','.venv','.cache','dist','coverage','build','target']);
/**
 * Metadata tree revision for observing reads only. No hashing file contents outside a requested read.
 * Includes root identity, inode, ctime(ns), mtime(ns), size and path in byte order. A separate digest
 * of the complete fresh tool result is mandatory even on an unchanged revision.
 */
export class WorkspaceTrees{
  private entries=new Map<string,Entry>();
  private close(entry:Entry){
    entry.stale=true;
    for(const w of entry.watchers.splice(0))w.close();
  }
  invalidate(root?:string){
    for(const [p,e] of this.entries)if(!root||p===root){this.close(e);this.entries.delete(p);}
  }
  private async inspect(root:string,e:Entry){
    const hash=createHash('sha256').update(root+'\0');
    const changed=()=>this.close(e);
    const paths=[''];
    let seen=0;
    const start=performance.now();
    try{
      if(await realpath(root)!==root)throw Error();
      while(paths.length){
        if(e.stale||e.watchers.length>=120||performance.now()-start>140)throw Error();
        const rel=paths.shift()!,dir=join(root,rel);
        if(await realpath(dir)!==dir)throw Error();
        const w=watch(dir,{persistent:false},(_,name)=>{if(!name||!ignore.has(String(name)))changed();});
        w.on('error',changed);e.watchers.push(w);
        const rows=(await readdir(dir)).filter(s=>!ignore.has(s)).sort();
        seen+=rows.length;
        if(seen>4096)throw Error();
        for(let offset=0;offset<rows.length;offset+=32){
          if(e.stale||performance.now()-start>140)throw Error();
          const names=rows.slice(offset,offset+32);
          const stats=await Promise.all(names.map(n=>lstat(join(dir,n),{bigint:true})));
          for(let i=0;i<stats.length;i++){
            const p=join(rel,names[i]),s=stats[i];
            if(s.isSymbolicLink())continue;
            if(s.isDirectory()){paths.push(p);continue;}
            hash.update([p,s.ino,s.ctimeNs,s.mtimeNs,s.size].join('\0')+'\0');
          }
        }
      }
      if(e.stale)throw Error();
      return e.hash=hash.digest('hex');
    }catch{this.close(e);return undefined;}
  }
  async revision(root:string){
    if(!root)return;
    const old=this.entries.get(root),now=Date.now();
    if(old&&!old.stale&&now-old.time<60000)return old.hash??old.pending;
    if(old?.stale&&!old.hash&&now-old.time<5000)return;
    this.invalidate(root);
    while(this.entries.size>=6)this.invalidate(this.entries.keys().next().value!);
    const current:Entry={stale:false,watchers:[],time:now};
    this.entries.set(root,current);
    return current.pending=this.inspect(root,current);
  }
}
