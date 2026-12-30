import {DatabaseSync,backup} from 'node:sqlite';
import {mkdtemp,rm,stat,writeFile,rename} from 'node:fs/promises';
import {tmpdir} from 'node:os';
import {dirname,join} from 'node:path';
import {createHash} from 'node:crypto';

export type Column={name:string;type:string;nullable:boolean;primary?:boolean};
export type Relation={name:string;columns:Column[];indexes?:string[];partial?:boolean};
export type Edge={source:string;column:string;target:string;other:string};
export type Schema={dialect:'sqlite'|'postgres';tables:Relation[];edges:Edge[];partial:boolean};
export type Filter={column:string;op:'eq'|'lt'|'gt'|'null'};
export type Projection={table:string;filter?:Filter;orderBy?:string;columns?:string[];limit?:number};
export type Migration={kind:'add_column'|'create_index'|'create_table';table:string;column:string;
  type?:'INTEGER'|'TEXT'|'REAL'|'BLOB';index?:string};
const valid=(s:unknown):s is string=>typeof s==='string'&&/^[\p{L}_][\p{L}\p{N}_]{0,62}$/u.test(s)&&
  !/^(?:sqlite_|pg_|__|information_schema|prototype$|constructor$)/i.test(s);
export function quoted(s:string){
  if(!valid(s))throw Error('标识符仅限字母、数字或下划线，不能以数字开头');
  return '"'+s+'"';
}
const rowType=(s:string)=>/^[A-Za-z0-9_\[\] (),]{1,50}$/.test(s)?s:'custom';
export function metadata(raw:any[],edges:any[],dialect:Schema['dialect'],more=false):Schema{
  const tables=new Map<string,Relation>();let omitted=more;
  for(const v of raw){
    if(!valid(v.relation)||!valid(v.name)){omitted=true;continue;}
    const name=String(v.relation);
    if(!tables.has(name)){
      if(tables.size>=80){omitted=true;continue;}
      tables.set(name,{name,columns:[]});
    }
    const table=tables.get(name)!;
    if(table.columns.length>=128){table.partial=true;omitted=true;continue;}
    table.columns.push({name:v.name,type:rowType(String(v.type||'ANY')),primary:!!v.pk,nullable:!!v.nullable&&!v.pk});
  }
  const links=edges.filter(e=>tables.has(e.source)&&tables.has(e.target)&&valid(e.column)&&(!e.other||valid(e.other)))
    .slice(0,256).map(e=>({source:e.source,column:e.column,target:e.target,other:e.other||'主键'}));
  return {dialect,tables:[...tables.values()],edges:links,partial:omitted||links.length!==edges.length};
}
function view(db:DatabaseSync):Schema{
  const tables=db.prepare("SELECT name FROM sqlite_schema WHERE type='table' AND name NOT LIKE 'sqlite_%' "+
    "AND upper(substr(ltrim(sql),1,14))!='CREATE VIRTUAL' ORDER BY name LIMIT 81").all();
  const fields=db.prepare("SELECT ? as relation,name,type,pk,NOT [notnull] AS nullable FROM pragma_table_info(?) LIMIT 129");
  const links=db.prepare("SELECT ? as source,[from] as [column],[table] as target,[to] as other FROM pragma_foreign_key_list(?) LIMIT 257");
  const indexes=db.prepare("SELECT name FROM pragma_index_list(?) ORDER BY name LIMIT 65");
  const schema=metadata(tables.slice(0,80).flatMap(({name})=>fields.all(name,name)),
    tables.slice(0,80).flatMap(({name})=>links.all(name,name)),'sqlite',tables.length>80);
  for(const t of schema.tables)t.indexes=indexes.all(t.name).map(r=>r.name).filter(valid).slice(0,64);
  return schema;
}
function readOnly(file:string){
  const db=new DatabaseSync(file,{readOnly:true,allowExtension:false,enableDoubleQuotedStringLiterals:false,timeout:1500});
  db.exec('PRAGMA query_only=ON; PRAGMA trusted_schema=OFF; PRAGMA temp_store=MEMORY;');
  return db;
}
export function inspect(file:string){const db=readOnly(file);try{return view(db);}finally{db.close();}}
/** The caller supplies a projection, not arbitrary SQL. The selected rows are never fetched. */
export function compose(schema:Schema,input:Projection){
  const t=schema.tables.find(t=>t.name===input.table);
  if(!t)throw Error('请使用结构页可见的表');
  const column=(k:string)=>{if(!t.columns.some(c=>c.name===k))throw Error('字段不存在');return quoted(k);};
  const columns=input.columns;
  if(columns&&(!Array.isArray(columns)||!columns.length||columns.length>25))throw Error('需要 1–25 个字段');
  const size=input.limit??100;
  if(!Number.isSafeInteger(size)||size<1||size>5000)throw Error('行数超出范围');
  let sql='SELECT '+(columns?columns.map(column).join(', '):'*')+' FROM '+(schema.dialect==='postgres'?'"public".':'')+quoted(t.name);
  if(input.filter){
    const f=input.filter,k=column(f.column),field=t.columns.find(c=>c.name===f.column)!;
    const value=/^(?:int(?:eger|[248])?|real|numeric|smallint|bigint|float|decimal|double)/i.test(field.type)?'1':"'example'";
    if(!['lt','eq','gt','null'].includes(f.op))throw Error('不支持此筛选条件');
    sql+=' WHERE '+k+' '+(f.op==='null'?'IS NULL':({eq:'=',lt:'<',gt:'>'}[f.op]+' '+value));
  }
  if(input.orderBy)sql+=' ORDER BY '+column(input.orderBy);
  return sql+' LIMIT '+size;
}
export function explain(file:string,q:Projection){
  const db=readOnly(file);
  try{
    const sql=compose(view(db),q),rows=db.prepare('EXPLAIN QUERY PLAN '+sql).all();
    const steps=rows.map(v=>String(v.detail).slice(0,440));
    return {dialect:'sqlite',sql,steps,queryExecuted:false,fullScan:steps.some(t=>/^SCAN\s/.test(t)&&!t.includes('USING'))};
  }finally{db.close();}
}
export function plan(q:Migration,dialect:Schema['dialect']='sqlite'){
  const t=quoted(q.table),col=quoted(q.column),type=q.type??'TEXT';
  if(!['TEXT','INTEGER','BLOB','REAL'].includes(type))throw Error('不支持的字段类型');
  const ty=type==='BLOB'&&dialect==='postgres'?'BYTEA':type;
  if(q.kind==='add_column')return {up:'ALTER TABLE '+t+' ADD COLUMN '+col+' '+ty+';',down:'ALTER TABLE '+t+' DROP COLUMN '+col+';'};
  if(q.kind==='create_index'){
    const index=quoted(q.index??('idx_'+q.table+'_'+q.column));
    return {up:'CREATE INDEX '+index+' ON '+t+'('+col+');',down:'DROP INDEX '+index+';'};
  }
  if(q.kind==='create_table')return {up:'CREATE TABLE '+t+' ('+col+' '+ty+' PRIMARY KEY);',down:'DROP TABLE '+t+';'};
  throw Error('仅可生成可逆的新增表、列或索引');
}
export async function dryRun(file:string,q:Migration,signal:AbortSignal){
  signal.throwIfAborted();
  const pair=plan(q);
  if((await stat(file)).size>96*1024*1024)throw Error('请用 96 MiB 以内的开发副本预演迁移');
  const tmp=await mkdtemp(join(tmpdir(),'hh-sqlite-'));
  try{
    const dest=join(tmp,'scratch.sqlite'),src=readOnly(file);
    try{await backup(src,dest,{rate:128,progress:()=>signal.throwIfAborted()});}
    finally{src.close();}
    const db=new DatabaseSync(dest,{allowExtension:false,timeout:2000});
    try{
      db.exec('PRAGMA foreign_keys=ON; PRAGMA trusted_schema=OFF; PRAGMA journal_mode=MEMORY; PRAGMA temp_store=MEMORY;');
      const signature=()=>createHash('sha256').update(JSON.stringify(view(db))).digest('hex');
      const begin=signature();
      db.exec('BEGIN IMMEDIATE;'+pair.up);
      const applied=signature();signal.throwIfAborted();
      db.exec(pair.down);
      const end=signature(),integrity=db.prepare('PRAGMA quick_check(1)').get();
      const bad=db.prepare('PRAGMA foreign_key_check').get();
      db.exec('ROLLBACK;');
      if(begin===applied||begin!==end||!integrity||Object.values(integrity)[0]!=='ok'||bad)throw Error('正反向预演不符合预期');
      return {...pair,verified:true,before:begin,applied,after:end,method:'临时副本',sourceChanged:false};
    }finally{db.close();}
  }finally{await rm(tmp,{recursive:true,force:true});}
}
export async function scripts(out:string,p:{up:string;down:string},signal:AbortSignal){
  try{await stat(out);throw Error('输出目录必须为新目录');}catch(e:any){if(e.code!=='ENOENT')throw e;}
  const tmp=await mkdtemp(join(dirname(out),'.migration-'));
  try{
    for(const action of ['up','down'] as const){
      signal.throwIfAborted();
      await writeFile(join(tmp,action+'.sql'),'-- 生成的迁移草案。请在副本中验证，执行回退会删除对应新增数据。\nBEGIN;\n'+p[action]+'\nCOMMIT;\n',
        {flag:'wx',mode:0o600});
    }
    signal.throwIfAborted();await rename(tmp,out);
  }finally{await rm(tmp,{recursive:true,force:true});}
}
