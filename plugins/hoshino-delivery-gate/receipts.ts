import {createHash} from 'node:crypto';
import {relative,resolve,dirname} from 'node:path';
import type {StudioRuntime} from '../hoshino-unified/studio.js';
import {matrix,type Check,type DeliveryLedger,type Ticket} from './engine.js';

const hash=(s:unknown)=>createHash('sha256').update(JSON.stringify(s)).digest('hex');
type Active={ticket:Ticket;id:string;path:string;digest:string;cases:Map<string,string>};
export class StudioReceipts{
  private services=new Map<string,Active>();
  private media=new Map<string,{ticket:Ticket;path:string;sha:string}>();
  constructor(private l:DeliveryLedger){}
  forget(sid:string){
    this.services.delete(sid);this.media.delete(sid);
  }
  async checkFiles(rt:StudioRuntime,t:Ticket){
    const snapshot=this.l.snapshot(t.session,t.turn);
    const claims=new Map<string,string>();
    for(const row of Object.values(snapshot.proof))if(row?.ok&&row.source&&row.sha256)claims.set(row.source,row.sha256);
    for(const [path,sha] of claims){
      let ok=false;
      try{ok=await rt.hash(await rt.file(t.subject,relative(t.subject,path)))===sha;}catch{}
      if(!ok)this.l.invalidate(t.session,t.turn,path);
    }
  }
  async accept(rt:StudioRuntime,t:Ticket,name:string,a:any,r:any){
    const sid=t.session;
    const say=(key:Check,pass:unknown,detail:string)=>this.l.record(t,key,pass===true,detail);
    const seal=async(path:string,target:string,keys:readonly Check[])=>{
      const p=await rt.file(t.subject,path);
      const digest=await rt.hash(p);
      if(target!==digest){for(const k of keys)say(k,false,'目标内容已变化');return;}
      this.l.seal(t,keys,p,digest);
    };
    if(name==='browser_verify'){
      if(!t.source||!a.path||!r.reports)return;
      const reports:any[]=r.reports;
      const mapped=[390,844,1280].map(w=>reports.find(v=>v.width===w));
      const issueCount=reports.reduce((n,v)=>n+v.issues.length,0);
      say('console_zero_err',reports.length===3&&issueCount===0,'错误数 '+issueCount);
      for(const [i,w] of [390,844,1280].entries()){
        const v=mapped[i];
        let ok=v?.viewport&&v?.touch&&!v.overflow&&!v.covered.length&&v.shots.length>=1;
        if(ok)for(const shot of v.shots){
          const p=await rt.file(t.subject,shot.path);
          ok=ok&&(await rt.hash(p)===shot.sha256);
        }
        say(('viewport_'+w) as Check,ok,'viewport '+w+' · '+(v?.engine??'未采集'));
      }
      say('interaction_live',mapped.every(v=>v?.interaction===true&&v.before!==v.after&&v.post?.sha256),'三视口触控后可访问性树变化');
      say('anim_multiframe',mapped.every(v=>v?.animation===true&&v.diffs.length===2&&v.diffs.every((d:any)=>d.pixels>0)&&
        v.shots.map((s:any)=>s.targetMs).join(',')==='0,400,900'),'0/400/900ms · '+hash(mapped.map(v=>v?.diffs)));
      await seal(a.path,r.entrySha256,matrix.web.slice(2));
    }else if(name==='model3d_turntable'||name==='model3d_qa'||name==='model3d_build'){
      for(const key of matrix['3d'])say(key,r.checks?.[key]===true&&(key!=='render_4view'||!!r.plateSha),
        key==='render_4view'?'四视图 '+(r.plateSha??'待渲染'):`${r.faces} faces · ${r.nonmanifoldEdges} nonmanifold edges`);
      await seal(r.path,r.sha256,matrix['3d']);
    }else if(name==='media_cut_compose'){
      this.media.set(sid,{ticket:t,path:r.out,sha:r.sha256});
      for(const k of matrix.media)say(k,false,'等待成片质检 '+r.out);
    }else if(name==='media_qa_frames'){
      const prior=this.media.get(sid);
      const cut=prior?.ticket.turn===t.turn&&prior.ticket.subject===t.subject&&prior.ticket.revision===t.revision?prior:undefined;
      if(cut&&(cut.path!==r.path||cut.sha!==r.sha256)){
        for(const k of matrix.media)say(k,false,'被检查文件与最新剪辑输出不一致');
        return;
      }
      const q=r.checks;
      say('ffprobe_codec',q?.codec&&!!r.media.audio&&['High','Main','Constrained Baseline','Baseline'].includes(r.media.video?.profile),
        'H.264/'+String(r.media?.audio?.codec_name));
      say('bt709_mobile_compat',q?.bt709,'BT.709 · 颜色矩阵、传递和原色');
      say('av_sync',q?.sync,'A/V Δ '+r.media?.avDelta+' s');
      say('no_black_freeze',r.frames===9&&r.jpegBytes<=120000&&r.black?.length===0&&r.freeze?.length===0&&r.silence?.length===0,
        '九宫格 '+r.gridSha);
      say('loudness_norm',q?.sound,'LUFS '+r.audio?.lufs+' · dBTP '+r.audio?.truePeak);
      await seal(r.path,r.sha256,matrix.media);
    }else if(name==='service_launch'){
      this.services.set(sid,{ticket:t,id:r.id,path:r.entry,digest:r.entrySha256,cases:new Map()});
      for(const key of matrix.api.slice(4))say(key,false,'等待本次服务回执');
      say('cold_start',r.pgid>1&&r.port>0,`进程组独立 · ${Math.round(r.coldStartMs)} ms`);
      say('health_probe',r.health?.pass,'HTTP '+r.health?.status);
      await seal(r.entry,r.entrySha256,['cold_start','health_probe']);
    }else if(name==='service_probe'||name==='service_teardown'){
      const active=this.services.get(sid);
      if(!active||active.id!==a.id||active.ticket.revision!==t.revision||active.ticket.subject!==t.subject||active.ticket.turn!==t.turn)return;
      let k:Check;
      if(name==='service_probe'){
        if(!['normal','invalid','boundary'].includes(r.kind))return;
        k=('api_'+r.kind) as Check;
        const sig=hash([a.method??'GET',a.path,a.body]);
        const dup=[...active.cases].some(([other,v])=>other!==r.kind&&v===sig);
        active.cases.set(r.kind,sig);
        say(k,r.pass&&r.valid===true&&!dup&&r.status<500,(dup?'重复用例 · ':'')+'HTTP '+r.status+' · '+r.bodySha256);
      }else{
        this.services.delete(sid);
        k='process_cleanup';say(k,r.groupGone&&r.portFree,'进程组退出及端口可再绑定');
      }
      await seal(active.path,active.digest,[k]);
    }
  }
}
