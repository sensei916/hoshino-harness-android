import {createConnection} from 'node:net';

/** Counters only, via an explicitly chosen, already authenticated local forwarding port. */
export async function redisSummary(port:number,signal:AbortSignal){
  signal.throwIfAborted();
  const conn=createConnection({host:'127.0.0.1',port,signal});
  try{
    return await new Promise<{dialect:'redis';total:number;keyspaces:{name:string;keys:number;expiring:number;avgTtlMs:number}[];partial:boolean}>((resolve,reject)=>{
      const fail=()=>reject(Error('未取得 Redis 聚合指标，请检查本机转发和只读权限'));
      let buf=Buffer.alloc(0);
      conn.setTimeout(3500,fail);
      conn.on('error',fail).on('close',fail);
      conn.once('connect',()=>conn.write('*2\r\n$4\r\nINFO\r\n$8\r\nkeyspace\r\n'));
      conn.on('data',(bytes:Buffer)=>{
        if(buf.length+bytes.length>64*1024)return fail();
        buf=Buffer.concat([buf,bytes]);
        const at=buf.indexOf('\r\n');
        if(at<0)return;
        const first=buf.subarray(0,at).toString('ascii');
        if(!/^\$\d{1,5}$/.test(first))return fail();
        const size=Number(first.slice(1));
        if(size>63*1024)return fail();
        if(buf.length<at+4+size)return;
        if(buf.length!==at+4+size||buf.readUInt16BE(buf.length-2)!==3338)return fail();
        const body=buf.subarray(at+2,at+2+size).toString('ascii');
        if(!body.startsWith('# Keyspace'))return fail();
        const all=[...body.matchAll(/^(db\d+):keys=(\d+),expires=(\d+),avg_ttl=(\d+)/gm)];
        const keyspaces=all.slice(0,128).map(m=>({name:m[1],keys:Number(m[2]),expiring:Number(m[3]),avgTtlMs:Number(m[4])}));
        resolve({dialect:'redis',total:all.reduce((sum,m)=>sum+Number(m[2]),0),keyspaces,partial:all.length>128});
      });
    });
  }finally{conn.destroy();}
}
