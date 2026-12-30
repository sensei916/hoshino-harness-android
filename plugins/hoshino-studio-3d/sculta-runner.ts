import {createRequire} from 'node:module';
import {parentPort,workerData,Worker} from 'node:worker_threads';
export async function sculta(code:string,signal?:AbortSignal):Promise<Buffer>{
  signal?.throwIfAborted();
  if(!code.trim()||code.length>32768)throw Error('Sculta 程序为空或过长');
  const worker=new Worker(new URL('./sculta-runner.js',import.meta.url),{workerData:{sculta:true,code},resourceLimits:{maxOldGenerationSizeMb:192}});
  return new Promise<Buffer>((resolve,reject)=>{
    const stop=()=>done(Error('Sculta 已停止或超时'));
    const timer=setTimeout(stop,30000);
    function done(error?:Error,b?:Uint8Array){
      signal?.removeEventListener('abort',stop);clearTimeout(timer);void worker.terminate();
      if(error)reject(error);else resolve(Buffer.from(b!));
    }
    worker.once('message',v=>v?.data?done(undefined,v.data):done(Error('Sculta 无法导出，请检查语法与拓扑')));
    worker.once('error',stop);worker.once('exit',stop);signal?.addEventListener('abort',stop,{once:true});
  });
}
if(parentPort&&workerData?.sculta){
  const {exportMesh}=createRequire(import.meta.url)('sculta-3d');
  const data=await exportMesh(workerData.code,'glb',{strict:true});
  parentPort.postMessage({data});
}
