import {constants} from 'node:fs';
import {open, opendir, type FileHandle} from 'node:fs/promises';
import {createHash} from 'node:crypto';

export const MAX_FILES=256, MAX_LEVELS=8, MAX_FILE=2*1024*1024, MAX_TOTAL=8*1024*1024;
export interface Item { bytes: Buffer | null; modified: number; tag: string; dirty: boolean }
export type Tree = Map<string,Item>;
export const dirItem=(dirty=false):Item=>({bytes:null,modified:Date.now(),tag:'',dirty});
export const fileItem=(bytes:Buffer,dirty:boolean,modified=Date.now()):Item=>({bytes,dirty,modified,tag:'"'+createHash('sha256').update(bytes).digest('hex')+'"'});
// Deliberately narrower than Linux filenames, to keep XML, URI and ZIP interpretations identical.
export function validSegment(s:string):boolean {
  return s.length>0 && Buffer.byteLength(s)<=160 && !s.startsWith('.') && !s.endsWith('.') && !s.endsWith(' ')
    && !/[\\/:%?#<>"|*\x00-\x1f\x7f]/.test(s) && !/[\u202a-\u202e\u2066-\u2069]/u.test(s)
    && !/^(?:con|prn|aux|nul|com[1-9]|lpt[1-9])(?:\.|$)/i.test(s)
    && !/^(?:sessions?|credentials?|secrets?|tokens?|dsh-home|node_modules|id_rsa|id_ed25519|local\.properties|keystore\.properties)$/i.test(s)
    && !/\.(?:keystore|jks|p12|pfx|pem|key)$/i.test(s);
}
export function parts(s:string):string[] {
  const p=s.split('/');
  if(!p.length || p.length>MAX_LEVELS || !p.every(validSegment)) throw Error('Invalid share path');
  return p;
}
const flags=constants.O_RDONLY|constants.O_NOFOLLOW|constants.O_NONBLOCK;
function fdpath(f:FileHandle,n?:string){return '/proc/self/fd/'+f.fd+(n?'/'+n:'');}
/** All child opens are relative to a pinned directory descriptor; never follow an entry symlink.
 * If directory descriptors are unavailable under PRoot the entire share fails closed.
 * Network handlers can access only this detached, bounded in-memory copy. */
export async function snapshot(base:string,relative:string):Promise<Tree>{
  const segments=parts(relative);
  const out:Tree=new Map([['',dirItem()]]);let entries=0,total=0;
  let root=await open(base,flags|constants.O_DIRECTORY);
  const device=(await root.stat()).dev;
  try {
    for(const name of segments){
      const next=await open(fdpath(root,name),flags|constants.O_DIRECTORY);
      await root.close();root=next;
      if((await root.stat()).dev!==device)throw Error('Different filesystem');
    }
    const initial=await root.stat({bigint:true});
    async function capture(dir:FileHandle,prefix:string,depth:number){
      if(depth>MAX_LEVELS)throw Error('Snapshot too deep');
      const before=await dir.stat({bigint:true});
      const iter=await opendir(fdpath(dir));
      for await(const entry of iter){
        if(++entries>MAX_FILES)throw Error('Snapshot too large');
        if(!validSegment(entry.name)) continue; // never include protected files
        const key=prefix?prefix+'/'+entry.name:entry.name;
        if(entry.isSymbolicLink() || (!entry.isDirectory()&&!entry.isFile()))throw Error('Unsafe file type');
        const f=await open(fdpath(dir,entry.name),flags|(entry.isDirectory()?constants.O_DIRECTORY:0));
        try {
          const st=await f.stat();
          if(st.dev!==device)throw Error('Different filesystem');
          if(entry.isDirectory()&&st.isDirectory()){out.set(key,dirItem());await capture(f,key,depth+1);continue;}
          if(!entry.isFile()||!st.isFile()||st.nlink!==1||st.size>MAX_FILE||total+st.size>MAX_TOTAL)throw Error('Unsupported or oversized file');
          // Do not read an unbounded file if a writer grows it after fstat.
          const buf=Buffer.alloc(st.size);let off=0;
          while(off<buf.length){const {bytesRead}=await f.read(buf,off,buf.length-off,off);if(!bytesRead)throw Error('Snapshot changed');off+=bytesRead;}
          const after=await f.stat();if(after.size!==st.size||after.mtimeMs!==st.mtimeMs||after.ctimeMs!==st.ctimeMs||after.nlink!==1)throw Error('Snapshot changed');
          out.set(key,fileItem(buf,false,st.mtimeMs));total+=buf.length;
        }finally{await f.close();}
      }
      const after=await dir.stat({bigint:true});
      if(before.ctimeNs!==after.ctimeNs||before.mtimeNs!==after.mtimeNs)throw Error('Directory changed during copy');
    }
    await capture(root,'',1);
    // Confirm the chosen location still resolves to the exact directory whose descriptor
    // we pinned; fail rather than publishing a copy after a move/replacement.
    let check=await open(base,flags|constants.O_DIRECTORY);
    try{
      for(const name of segments){const next=await open(fdpath(check,name),flags|constants.O_DIRECTORY);await check.close();check=next;}
      const final=await check.stat({bigint:true});
      if(initial.ino!==final.ino||initial.dev!==final.dev||initial.ctimeNs!==final.ctimeNs)throw Error('Share source changed');
    }finally{await check.close();}
    return out;
  }finally{await root.close();}
}
