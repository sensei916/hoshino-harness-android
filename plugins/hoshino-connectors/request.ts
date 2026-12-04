import {createHmac} from 'node:crypto';
import {setTimeout as wait} from 'node:timers/promises';
import {object,paramPattern,sensitive,type Connector,type Endpoint} from './definition.js';

export type Auth = {kind:'none'|'bearer'|'basic'|'header'|'query'|'hmac'; key?:string; value?:string};
export const readOnly=(endpoint:Endpoint)=>endpoint.method==='GET'||endpoint.method==='HEAD';

function mask(value:unknown,secret:string,depth=0):unknown {
  if(depth>12)return null;
  if(typeof value==='string') {
    const text=secret ? value.split(secret).join('已隐藏') : value;
    return text.slice(0,4000);
  }
  if(Array.isArray(value))return value.slice(0,80).map(v=>mask(v,secret,depth+1));
  if(object(value))return Object.fromEntries(Object.entries(value).slice(0,80).map(([key,item])=>[key,sensitive.test(key)?'已隐藏':mask(item,secret,depth+1)]));
  return value;
}

async function responseText(response:Response):Promise<{text:string;truncated:boolean}> {
  const reader=response.body?.getReader();
  if(!reader)return {text:'',truncated:false};
  const decoder=new TextDecoder();
  const limit=24_000;
  let consumed=0,text='';
  try {
    while(consumed<limit){
      const chunk=await reader.read();
      if(chunk.done)return {text:text+decoder.decode(),truncated:false};
      const bytes=chunk.value.subarray(0,limit-consumed);
      consumed+=bytes.length;
      text+=decoder.decode(bytes,{stream:true});
    }
    return {text:text+decoder.decode(),truncated:true};
  } finally { await reader.cancel().catch(()=>{}); }
}

export async function invokeEndpoint(connector:Connector,endpoint:Endpoint,args:Record<string,unknown>,auth:Auth,signal?:AbortSignal) {
  const path=endpoint.path.replace(/\{([A-Za-z_][A-Za-z0-9_-]*)\}/g,(_,key:string)=>{
    const value=object(args.path)?args.path[key]:undefined;
    if((typeof value!=='string'&&typeof value!=='number')||!String(value).length||String(value).length>256||/^\.{1,2}$/.test(String(value)))throw Error('请填写有效的路径参数');
    return encodeURIComponent(String(value));
  });
  const url=new URL(connector.base+path);
  const query=object(args.query)?args.query:{};
  for(const key of endpoint.query){
    const val=query[key];
    if(typeof val==='string'||typeof val==='number'||typeof val==='boolean')url.searchParams.set(key,String(val).slice(0,2048));
  }
  const payload=readOnly(endpoint)?undefined:args.body??endpoint.body;
  const body=payload===undefined?undefined:JSON.stringify(payload);
  if(body&&Buffer.byteLength(body)>48_000)throw Error('正文过大');
  const headers:Record<string,string>={'Accept':'application/json','User-Agent':'Hoshino-Harness'};
  if(body)headers['Content-Type']='application/json';
  const value=auth.value??'';
  const key=auth.key??'';
  if(auth.kind==='bearer')headers.Authorization='Bearer '+value;
  if(auth.kind==='basic')headers.Authorization='Basic '+Buffer.from(key+':'+value).toString('base64');
  if(auth.kind==='header'||auth.kind==='hmac'){
    if(!/^[A-Za-z0-9-]+$/.test(key)||/^(host|connection|content-length|transfer-encoding)$/i.test(key))throw Error('预设鉴权请求头无效');
    headers[key]=auth.kind==='hmac'?createHmac('sha256',value).update(body??'').digest('hex'):value;
  }
  if(auth.kind==='query'){
    if(!paramPattern.test(key))throw Error('预设鉴权参数无效');
    url.searchParams.set(key,value);
  }
  const deadline=AbortSignal.timeout(12_000);
  const operation=signal?AbortSignal.any([signal,deadline]):deadline;
  let response:Response;
  try{
    response=await fetch(url,{method:endpoint.method,headers,body,signal:operation,redirect:'error'});
    if(readOnly(endpoint)&&[502,503,504].includes(response.status)){
      await response.body?.cancel();
      await wait(400,undefined,{signal:operation});
      response=await fetch(url,{method:endpoint.method,headers,signal:operation,redirect:'error'});
    }
    const {text,truncated}=await responseText(response);
    let data:unknown=text;
    if(!truncated)try{data=JSON.parse(text);}catch{}
    return {ok:response.ok,status:response.status,truncated,data:mask(data,value)};
  }catch{
    signal?.throwIfAborted();
    throw Error('连接器未收到响应。请检查网络和服务地址，写入操作请先核对结果。');
  }
}
