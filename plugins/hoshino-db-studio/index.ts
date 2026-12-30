import type {Context} from '../../node-host/src/platform.js';
import type {} from '../hoshino-unified/studio.js';
import {DbStudio} from './studio.js';

export const name='hoshino-db-studio';
export const inject=['tools','agents','studioRuntime','hoshinoUnified'];
declare module '@deepseek-ai/cordis'{interface Context{hoshinoDb:{control(sid:string,q:Record<string,unknown>):Promise<unknown>}}}
export function apply(ctx:Context){
  const rt=ctx.studioRuntime,db=new DbStudio(rt);
  ctx.provide('hoshinoDb',{async control(sid:string,q:Record<string,unknown>){
    const agent=ctx.agents.get(sid as never);
    if(!agent)throw Error('本机会话未就绪');
    const root=await rt.root({agent,signal:AbortSignal.timeout(4000)});
    return db.control(sid,root,q);
  }});
  ctx.effect(()=>ctx.hoshinoUnified.component('db-studio','executors','开发数据库的结构、执行计划与可逆迁移预演',
    ['plugins/hoshino-db-studio/index.ts','plugins/hoshino-db-studio/sqlite.ts']));
  ctx.on('agent/disposed',({agent})=>{db.close(agent.id);});
  ctx.effect(()=>rt.onStop(sid=>{db.close(sid);}));
  ctx.effect(()=>()=>{db.close();});
  const text={type:'string'},source={path:text,tunnel:text};
  rt.register(ctx,{name:'db_schema',description:'读取工作区 SQLite 结构与外键，或用户已在调试页连接的 PostgreSQL 结构、Redis 聚合计数。省略 path 和 tunnel 列出本会话已连接通道。无数据行。',
    parameters:source,readOnly:true,run:async(a,e,root)=>a.path||a.tunnel?db.read(e.agent.id,root,a,e.signal):db.status(e.agent.id)});
  rt.register(ctx,{name:'db_explain',description:'SQLite 或 PostgreSQL 只读执行计划。query 是 {table, columns?:string[], filter?:{column,op:"eq"|"lt"|"gt"|"null"},orderBy?,limit?}。用合成比较值，不执行数据查询。',
    parameters:{...source,query:{type:'json',required:true}},readOnly:true,
    run:(a,e,root)=>db.read(e.agent.id,root,a,e.signal,a.query)});
  rt.register(ctx,{name:'db_migration',description:'生成 up/down 脚本草案。change 是 {kind:"add_column"|"create_index"|"create_table",table,column,type?:"INTEGER"|"REAL"|"TEXT"|"BLOB",index?}。SQLite 在临时副本预演后回滚。PostgreSQL 只生成。可指定工作区新目录 output。',
    parameters:{...source,change:{type:'json',required:true},output:text},run:(a,e,root)=>db.migration(e.agent.id,root,a,a.change,e.signal,a.output)});
}
