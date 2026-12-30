import postgres from 'postgres';
import {metadata,compose,type Projection,type Schema} from './sqlite.js';
import {redisSummary} from './redis.js';

export type Endpoint={dialect:'redis'|'postgres';port:number;user?:string;database?:string};
export type Analysis={dialect:'postgres';sql:string;queryExecuted:false;fullScan:boolean;steps:string[]};
export type Inspection=Schema|Analysis|Awaited<ReturnType<typeof redisSummary>>;
export function endpoint(q:Record<string,unknown>):Endpoint{
  const {port,dialect,user,database}=q;
  if(typeof port!=='number'||!Number.isSafeInteger(port)||port<1024||port>65535||
    ['host','password','key','token','url','uri','connection','socket'].some(k=>k in q))
    throw Error('只允许已在 127.0.0.1 转发并完成认证的开发数据库端口');
  if(dialect==='redis')return {dialect,port};
  if(dialect!=='postgres')throw Error('请选择 PostgreSQL 或 Redis');
  const word=(v:unknown)=>{
    if(typeof v!=='string'||!/^[a-zA-Z_][a-zA-Z0-9_.-]{0,62}$/.test(v))throw Error('请填写有效的数据库名称和只读角色');
    return v;
  };
  return {dialect,port,user:word(user),database:word(database)};
}
const tables=[
  'SELECT c.relname AS relation,a.attname AS name,pg_catalog.format_type(a.atttypid,a.atttypmod) AS type,',
  'NOT a.attnotnull AS nullable,EXISTS(SELECT 1 FROM pg_catalog.pg_index i WHERE i.indrelid=c.oid',
  'AND i.indisprimary AND a.attnum=ANY(i.indkey)) AS pk FROM pg_catalog.pg_attribute a',
  'JOIN pg_catalog.pg_class c ON c.oid=a.attrelid JOIN pg_catalog.pg_namespace n ON c.relnamespace=n.oid',
  "WHERE n.nspname='public' AND c.relkind IN ('r','p') AND a.attnum>0 AND NOT a.attisdropped",
  "AND pg_catalog.has_table_privilege(c.oid,'SELECT') ORDER BY c.relname,a.attnum LIMIT 2049"
].join(' ');
const edges=[
  'SELECT a.relname AS source,b.relname AS target,s.attname AS "column",t.attname AS other',
  'FROM pg_catalog.pg_constraint fk JOIN pg_catalog.pg_class a ON a.oid=fk.conrelid',
  'JOIN pg_catalog.pg_class b ON b.oid=fk.confrelid JOIN pg_catalog.pg_namespace n ON a.relnamespace=n.oid',
  'CROSS JOIN LATERAL pg_catalog.generate_subscripts(fk.conkey,1) k',
  'JOIN pg_catalog.pg_attribute s ON s.attrelid=a.oid AND s.attnum=fk.conkey[k]',
  'JOIN pg_catalog.pg_attribute t ON t.attrelid=b.oid AND t.attnum=fk.confkey[k]',
  "WHERE n.nspname='public' AND b.relnamespace=n.oid AND fk.contype='f'",
  "AND pg_catalog.has_table_privilege(a.oid,'SELECT') AND pg_catalog.has_table_privilege(b.oid,'SELECT')",
  'ORDER BY fk.oid,k LIMIT 257'
].join(' ');
function readable(input:unknown,stmt:string):Analysis{
  const rows=typeof input==='string'?JSON.parse(input):input;
  if(!Array.isArray(rows)||!rows[0]?.Plan)throw Error('查询没有返回可识别的计划');
  const steps:string[]=[];let fullScan=false;
  function walk(node:Record<string,any>,depth:number){
    if(depth>12||steps.length>=64)return;
    const label=String(node['Node Type']);
    const op=/^[a-zA-Z ]{1,48}$/.test(label)?label:'步骤';
    const count=Number(node['Plan Rows']),cost=Number(node['Total Cost']);
    if(op.includes('Seq Scan'))fullScan=true;
    steps.push('  '.repeat(depth)+op+' · 预计行数 '+(Number.isSafeInteger(count)?count:'?')+' · 成本 '+(Number.isFinite(cost)?cost:'?'));
    if(Array.isArray(node.Plans))for(const sub of node.Plans)walk(sub,depth+1);
  }
  walk(rows[0].Plan,0);
  return {dialect:'postgres',sql:stmt,queryExecuted:false,fullScan,steps};
}

/** Already authenticated development tunnels only. No connection URLs, fallbacks or arbitrary statements. */
export async function inspectLocal(target:Endpoint,q:Projection|undefined,signal:AbortSignal):Promise<Inspection>{
  signal.throwIfAborted();
  const e=endpoint({...target});
  if(e.dialect==='redis'){
    if(q)throw Error('Redis 只提供聚合信息，不支持 SQL');
    return redisSummary(e.port,signal);
  }
  const sql=postgres({host:'127.0.0.1',port:e.port,user:e.user,database:e.database,
    password:()=>{throw Error('请先在本地隧道完成认证');},require_auth:'none',ssl:false,
    max:1,min:0,onnotice:false,debug:false,prepare:false,fetch_types:false,connect_timeout:4,
    queue_timeout:4,query_timeout:4,cancel_timeout:1,backoff:false,
    connection:{application_name:'Harness DbStudio',default_transaction_read_only:true,
      search_path:'pg_catalog',statement_timeout:3000,lock_timeout:1200,idle_in_transaction_session_timeout:4000}});
  const cancel=()=>{void sql.end({timeout:0}).catch(()=>{});};
  signal.addEventListener('abort',cancel,{once:true});
  try{
    return await sql.begin('isolation level repeatable read read only',async tx=>{
      if((await tx.unsafe('SHOW transaction_read_only'))[0].transaction_read_only!=='on')throw Error('只读事务不可用');
      const rows=await tx.unsafe(tables);
      const data=metadata(rows.slice(0,2048),await tx.unsafe(edges),'postgres',rows.length>2048);
      signal.throwIfAborted();
      if(!q)return data;
      const stmt=compose(data,q);
      const plan=await tx.unsafe('EXPLAIN (FORMAT JSON) '+stmt);
      return readable(plan[0]?.['QUERY PLAN'],stmt);
    });
  }catch{signal.throwIfAborted();throw Error('PostgreSQL 只读检查未完成，请核对本机转发、角色和所选字段');}
  finally{signal.removeEventListener('abort',cancel);await sql.end({timeout:1}).catch(()=>{});}
}
