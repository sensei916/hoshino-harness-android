import {createRequire} from 'node:module';
import {createHash} from 'node:crypto';
const Ajv=createRequire(import.meta.url)('ajv');
export type Case={path:string;method?:'GET'|'POST'|'PUT'|'PATCH'|'DELETE';body?:string;
  status?:number;schema?:string;kind?:'normal'|'invalid'|'boundary'};
const validators=new Map<string,any>();
function compile(schema:string){
  if(schema.length>32768)throw Error('响应契约过大');
  if(validators.has(schema))return validators.get(schema);
  const parsed=JSON.parse(schema);
  if(!parsed||typeof parsed!=='object'||Array.isArray(parsed)||!Object.keys(parsed).length)throw Error('需要非空 JSON 契约');
  const ajv=new Ajv({strict:true,ownProperties:true,validateFormats:false,allErrors:false});
  const result=ajv.compile(parsed);
  if(validators.size>64)validators.delete(validators.keys().next().value!);
  validators.set(schema,result);
  return result;
}
export function assertLocal(a:Case){
  if(!a.path||a.path.length>2048||!/^\/(?!\/)/.test(a.path)||/[\x00-\x1f\\#]/.test(a.path))
    throw Error('需要当前服务的相对路径');
  if(!['GET','POST','PUT','PATCH','DELETE'].includes(a.method??'GET'))throw Error('不支持该方法');
  if(a.body!==undefined&&(a.method===undefined||a.method==='GET'||Buffer.byteLength(a.body)>131072))throw Error('请求体无效');
  const status=a.status??200;
  if(!Number.isInteger(status)||status<100||status>599)throw Error('状态码无效');
  if(a.kind==='invalid'&&(status<400||status>499))throw Error('无效输入用例应断言 4xx');
  if(a.kind==='normal'&&(status<200||status>299))throw Error('正常用例应断言 2xx');
}
export async function probe(port:number,a:Case,signal?:AbortSignal,timeout=3000){
  assertLocal(a);
  const source='http://127.0.0.1:'+port;
  const url=new URL(a.path,source);
  if(url.origin!==source||!Number.isInteger(port)||port<=0)throw Error('需要已启动的本地服务');
  const validator=a.schema?compile(a.schema):null;
  const start=performance.now();
  const deadline=AbortSignal.timeout(timeout);
  const response=await fetch(url,{method:a.method??'GET',body:a.body,redirect:'manual',
    headers:a.body!==undefined?{'content-type':'application/json'}:undefined,
    signal:signal?AbortSignal.any([deadline,signal]):deadline});
  const reader=response.body?.getReader();
  const parts:Uint8Array[]=[];let bytes=0;
  if(reader)while(true){
    const next=await reader.read();
    if(next.done)break;
    bytes+=next.value.length;
    if(bytes>2*1024*1024){await reader.cancel();throw Error('响应体超过 2 MiB');}
    parts.push(next.value);
  }
  const raw=Buffer.concat(parts);
  let valid:boolean|null=null;
  if(validator){
    try{valid=!!validator(JSON.parse(raw.toString()));}
    catch{valid=false;}
  }
  const result={kind:a.kind??'normal',status:response.status,expected:a.status??200,valid,
    durationMs:performance.now()-start,bytes,bodySha256:createHash('sha256').update(raw).digest('hex')};
  return {...result,pass:response.status===result.expected&&valid!==false};
}
