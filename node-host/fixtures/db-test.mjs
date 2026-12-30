import {spawn,execFileSync} from 'node:child_process';
import {createServer,connect} from 'node:net';
import {once} from 'node:events';
import {tmpdir} from 'node:os';
import {join} from 'node:path';
import {mkdtemp,rm,writeFile} from 'node:fs/promises';
import {setTimeout as sleep} from 'node:timers/promises';
import {DatabaseSync} from 'node:sqlite';

export const tools=process.env.HOSHINO_DB_TOOLS;
export const sample='CREATE TABLE author(id INTEGER PRIMARY KEY, name TEXT NOT NULL);'+
  'CREATE TABLE book(id INTEGER PRIMARY KEY, author_id INTEGER REFERENCES author(id), title TEXT NOT NULL);'+
  "INSERT INTO author VALUES(7,'ROW_VALUE_MUST_NOT_BE_RETURNED');"+
  "INSERT INTO book VALUES(8,7,'PRIVATE_TEST_LABEL');";
export function makeSample(path){
  const db=new DatabaseSync(path);
  try{db.exec(sample);}finally{db.close();}
}

async function port(){
  const s=createServer();s.listen(0,'127.0.0.1');await once(s,'listening');
  const n=s.address().port;await new Promise(r=>s.close(r));return n;
}
async function forward(t,path){
  const clients=new Set();
  const server=createServer(local=>{
    const upstream=connect(path,'127.0.0.1');
    for(const s of [local,upstream]){
      clients.add(s);
      s.on('error',()=>s.destroy());
      s.once('close',()=>{clients.delete(s);local.destroy();upstream.destroy();});
    }
    local.pipe(upstream);upstream.pipe(local);
  });
  server.listen(0,'127.0.0.1');
  await once(server,'listening');
  t.after(async()=>{for(const s of clients)s.destroy();await new Promise(r=>server.close(r));});
  return server.address().port;
}
async function start(t,command,args,path){
  const child=spawn(command,args,{stdio:['ignore','ignore','pipe']});
  let reason='';child.stderr.on('data',b=>{reason=(reason+b).slice(-1800);});
  const end=once(child,'exit');
  t.after(async()=>{
    if(child.exitCode===null&&child.signalCode===null){
      child.kill('SIGTERM');
      const timer=setTimeout(()=>child.kill('SIGKILL'),3500).unref();
      try{await end;}finally{clearTimeout(timer);}
    }
  });
  for(let i=0;i<175&&child.exitCode===null;i++){
    const c=connect(path,'127.0.0.1');
    try{await once(c,'connect');return;}catch{await sleep(45);}
    finally{c.destroy();}
  }
  throw Error('本地临时数据库未启动 '+(reason.split('\n').filter(x=>/bind|socket|permission|denied|FATAL:|lock file/i.test(x)).join(' ')??'请检查依赖'));
}

export async function services(t){
  const root=await mkdtemp(join(tmpdir(),'db-fixture-'));
  const cleanup=[],inner={after:fn=>cleanup.unshift(fn)};
  t.after(async()=>{for(const fn of cleanup)await fn();await rm(root,{recursive:true,force:true,maxRetries:4});});
  const bin=join(tools,'lib/postgresql/17/bin'),share=join(tools,'share/postgresql/17');
  const db=join(root,'pg'),pgSock=await port(),redisSock=await port();
  execFileSync(join(bin,'initdb'),['--no-locale','--encoding=UTF8','-L',share,'-U','harness','-D',db,
    '--auth-local=trust','--auth-host=reject','--no-sync'],{stdio:'pipe'});
  execFileSync(join(bin,'postgres'),['--single','-D',db,'-c','jit=off','postgres'],{
    input:sample+'\nCREATE ROLE studio LOGIN;\nGRANT SELECT ON author,book TO studio;\n',stdio:'pipe'});
  await writeFile(join(db,'pg_hba.conf'),'host postgres studio 127.0.0.1/32 trust\nhost all all 0.0.0.0/0 reject\n');
  await start(inner,join(bin,'postgres'),['-D',db,'-k','','-h','127.0.0.1','-p',String(pgSock),'-F','-c','jit=off',
    '-c','shared_buffers=12MB','-c','max_connections=12'],pgSock);
  await start(inner,join(tools,'bin/redis-server'),['--port',String(redisSock),'--bind','127.0.0.1','--save','','--appendonly','no','--dir',root],redisSock);
  const socket=connect(redisSock,'127.0.0.1');
  try{
    await once(socket,'connect');
    socket.write('SET temporary_test_key private_example_value EX 60\r\n');
    const [bytes]=await once(socket,'data');
    if(bytes.toString()!=='+OK\r\n')throw Error('测试数据准备失败');
  }finally{socket.destroy();}
  return {root,pg:{dialect:'postgres',port:await forward(inner,pgSock),user:'studio',database:'postgres'},
    redis:{dialect:'redis',port:await forward(inner,redisSock)}};
}
