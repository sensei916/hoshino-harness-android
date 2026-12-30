import {randomUUID} from 'node:crypto';
import {join,dirname} from 'node:path';
import {lstat,realpath} from 'node:fs/promises';
import {Worktrees,ownedBy,privatePath,type Worktree} from './worktree.js';
import type {StudioRuntime} from './studio.js';

export const cleanPath=(p:string)=>{
  if(!p||p.length>512||p.startsWith('/')||p.split('/').some(x=>!x||x==='.'||x==='..'||x==='.git'||x==='hoshino-isolated')||
    /[\0-\x1f\\:*?[\]]/.test(p)||privatePath(p))throw Error('目录或测试路径无效');
  return p;
};
const overlaps=(a:string,b:string)=>a===b||a.startsWith(b+'/')||b.startsWith(a+'/');
export class WorktreeSwarm{
  private locks=new Map<string,Promise<any>>();
  constructor(readonly wt:Worktrees,private rt:StudioRuntime){}
  private serial<T>(base:string,job:()=>Promise<T>){
    const next=(this.locks.get(base)??Promise.resolve()).catch(()=>{}).then(job);
    this.locks.set(base,next);return next.finally(()=>{if(this.locks.get(base)===next)this.locks.delete(base);});
  }
  private async git(cwd:string,args:string[],signal?:AbortSignal){
    const command=['-c','user.name=Hoshino local','-c','user.email=worktree@localhost','-c','commit.gpgSign=false',...args];
    return (await this.rt.run('git',command,{cwd,signal,timeoutMs:90000})).stdout.toString().trimEnd();
  }
  private async stable(base:string){
    const head=await this.git(base,['rev-parse','--verify','HEAD']);
    const status=await this.git(base,['status','--porcelain=v1','--untracked-files=normal','--','.',':(exclude)hoshino-isolated']);
    if(status||!/^[a-f0-9]{40,64}$/.test(head))throw Error('快进合并模式需要已提交且干净的 Git 项目。未提交内容可使用独立副本。');
    return head;
  }
  create(base:string,task:string,owner:string[],contracts:string[],sid?:string,cohort?:string){
    return this.serial(base,async()=>{
      const head=await this.stable(base);
      if(!Array.isArray(owner)||!owner.length)throw Error('需要声明写入目录');
      const dirs=[...new Set(owner.map(cleanPath))],shared=[...new Set(contracts.map(cleanPath))];
      const existing=this.wt.list().filter(w=>w.base===base&&!w.merged&&!w.frozen&&w.owned&&!(cohort&&w.cohort===cohort));
      if(existing.some(w=>w.owned!.some(a=>dirs.some(b=>overlaps(a,b)))))throw Error('写入目录已被占用');
      for(const w of existing)if(JSON.stringify([...(w.contracts??[])].sort())!==JSON.stringify([...shared].sort()))
        throw Error('共享契约声明不一致');
      const w=await this.wt.create(base,task.slice(0,255));
      if(w.mode!=='git'||w.baseHead!==head){await this.wt.discard(w.id);throw Error('项目基线已变化');}
      w.owned=dirs;w.contracts=shared;w.cohort=cohort;
      try{
        if(sid)await this.wt.bind(w.id,sid);
        else await this.wt.checkpoint();
      }catch(e){await this.wt.discard(w.id);throw e;}
      const {manifest,...out}=w;return out;
    });
  }
  private async changes(w:Worktree,signal?:AbortSignal,empty=false){
    const status=await this.git(w.path,['status','--porcelain=v1','--untracked-files=all','--no-renames','-z'],signal);
    for(const row of status.split('\0').filter(Boolean)){
      const path=cleanPath(row.slice(3));
      if(!ownedBy(w,path))throw Error('写入越界或改动了共享契约 '+path);
      const st=await lstat(join(w.path,path)).catch((e:any)=>{if(e.code!=='ENOENT')throw e;return null;});
      if(st&&(!st.isFile()||await realpath(join(w.path,path))!==join(w.path,path)))throw Error('写入含链接或子模块');
    }
    if(status){
      await this.git(w.path,['add','--all','--',...w.owned!],signal);
      await this.git(w.path,['commit','-qm','work: '+w.id],signal);
    }
    const tip=await this.git(w.path,['rev-parse','HEAD'],signal);
    await this.git(w.path,['merge-base','--is-ancestor',w.baseHead!,tip],signal);
    const files=(await this.git(w.path,['diff','--no-renames','--name-only','-z',w.baseHead!,tip],signal)).split('\0').filter(Boolean);
    if(!files.length&&!empty)throw Error('子任务没有可合并的改动');
    for(const path of files)if(!ownedBy(w,cleanPath(path)))throw Error('提交越界或改动了共享契约 '+path);
    const modes=await this.git(w.path,['diff','--raw','--no-renames',w.baseHead!,tip],signal);
    if(modes.split('\n').some(s=>/^:\d+ (120000|160000)/.test(s)))throw Error('交集禁止新增链接或子模块');
    return {tip,files};
  }
  async checkpoint(id:string,signal?:AbortSignal){
    const w=this.wt.get(id);
    if(w.merged||w.frozen||!w.owned)throw Error('写入副本不可用');
    return this.serial(w.base,async()=> (await this.changes(w,signal,true)).tip);
  }
  async merge(ids:string[],tests:string[],signal?:AbortSignal){
    if(!ids.length||ids.length>32||new Set(ids).size!==ids.length)throw Error('写者列表无效');
    if(!tests?.length||tests.some(f=>!/\.(?:cjs|mjs|js)$/.test(cleanPath(f))))throw Error('必须选择交集 Node 测试');
    const rows=ids.map(id=>this.wt.get(id)),base=rows[0].base;
    return this.serial(base,async()=>{
      const head=await this.stable(base);
      if(rows.some(w=>w.merged||w.base!==base||!w.owned||w.baseHead!==head||w.frozen))throw Error('合并需要同一未变化的基线');
      const claims=new Set<string>(),commits:string[]=[];
      for(const w of rows){
        const c=await this.changes(w,signal);
        for(const f of c.files){
          if(claims.has(f))throw Error('并行文件交集冲突');
          claims.add(f);
        }
        commits.push(c.tip);
      }
      const path=join(dirname(rows[0].path),'integration-'+randomUUID());
      await this.git(base,['worktree','add','--detach',path,head],signal);
      try{
        for(const [i,tip] of commits.entries()){
          await this.git(path,['merge','--squash','--no-commit',tip],signal);
          await this.git(path,['commit','-qm','integrate: '+ids[i]],signal);
        }
        const merged=await this.git(path,['rev-parse','HEAD'],signal);
        for(const file of tests)await this.rt.file(path,file);
        const output=await this.rt.run(process.execPath,['--test','--test-reporter=tap',...tests.map(t=>'./'+t)],{cwd:path,signal,timeoutMs:180000});
        const text=output.stdout.toString(),pass=Number(text.match(/^# pass (\d+)$/m)?.[1]);
        if(!pass||!/^# fail 0$/m.test(text)||!/^# skipped 0$/m.test(text))throw Error('未取得交集测试的完整通过记录');
        if(await this.stable(base)!==head||await this.stable(path)!==merged)throw Error('测试期间项目变化，保留原始工作区');
        for(const [i,w] of rows.entries())if(await this.stable(w.path)!==commits[i])throw Error('写者在验证期间更新了代码');
        signal?.throwIfAborted();
        await this.git(base,['merge','--ff-only',merged]);
        await this.wt.markMerged(ids);
        return {merged:true,from:head,to:merged,changed:[...claims].sort(),tests,pass};
      }finally{await this.git(base,['worktree','remove','--force',path]).catch(()=>{});}
    });
  }
}
