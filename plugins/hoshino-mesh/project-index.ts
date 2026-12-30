import {lstat,readFile,realpath,writeFile} from 'node:fs/promises';
import {join} from 'node:path';
import {createHash} from 'node:crypto';
import {execute} from './jobs.js';

/** Index only tracked source names and declarations. Never export file bodies or literal values. */
export async function index(project:string,dir:string,signal:AbortSignal){
  if(await realpath(project)!==project)throw Error('PROJECT');
  const commit=(await execute('git',['rev-parse','--verify','HEAD'],project,signal)).trim();
  const paths=(await execute('git',['ls-files','-z'],project,signal,120000,32*1024*1024)).split('\0');
  const rows=[];let bytes=0,symbols=0,skipped=0;
  for(const path of paths){
    signal.throwIfAborted();
    if(!/\.(?:[cm]?[jt]sx?|kt|java|go|rs|py|rb|c|cc|cpp|cxx|cs|h|hpp|swift|dart)$/.test(path)||
      /(?:^|\/)(?:\.|secret|credentials|private|build\/|dist\/|node_modules\/)/i.test(path))continue;
    const p=join(project,path),s=await lstat(p).catch(()=>null);
    if(!s?.isFile()||s.nlink!==1||s.size>1024*1024||await realpath(p)!==p){skipped++;continue;}
    if(bytes+s.size>512*1024*1024||symbols>250000||rows.length>=80000)throw Error('INDEX_BUDGET');
    const b=await readFile(p);
    bytes+=b.length;
    const found=[];
    for(const [i,line] of b.toString('utf8').split('\n').entries()){
      const match=/^\s*(?:(?:pub|async|export|default|public|private|abstract|internal|static|final|suspend)\s+)*(?:class|interface|type|function|fn|fun|def|func|enum|struct|object|record)\s+([a-zA-Z_$][\w$]{0,100})\b/.exec(line.slice(0,300));
      if(match){found.push([i+1,match[1]]);symbols++;}
    }
    rows.push({path,sha256:createHash('sha256').update(b).digest('hex'),declarations:found});
  }
  if(commit!==(await execute('git',['rev-parse','--verify','HEAD'],project,signal)).trim())throw Error('HEAD_CHANGED');
  await writeFile(join(dir,'index.json'),JSON.stringify({commit,bytes,symbols,skipped,rows}),{mode:0o600,flag:'wx'});
  return 'tracked-source-v2';
}
