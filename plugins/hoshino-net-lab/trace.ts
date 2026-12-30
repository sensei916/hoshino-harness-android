/** Only structural data may enter this buffer. Bodies, headers, cookies, query strings and frame payloads are never recorded. */
export type Protocol='http1'|'h2'|'grpc'|'ws';
export type Failure='ok'|'drop'|'malformed'|'429'|'502'|'503';
export type Frame={size:number;compressed?:boolean;type?:'binary'|'text'};
export type Shape={type:string;properties?:Record<string,Shape>;items?:Shape};
export type Sample={n:number;at:number;ms:number;method:string;route:string;protocol:Protocol;status:number;
  requestBytes:number;responseBytes:number;input?:Shape;output?:Shape;sent?:Frame[];received?:Frame[];valid?:boolean;grpcStatus?:string};
type Redact=(s:string)=>string;
const sensitive=/auth|cookie|credit|secret|token|private|key|bank|signature|bearer|password|passcode|passwd|salt|session|sid|email|mail|phone|mobile|gps|address|device|contact|user|identity|account|access|login|name|nonce|credential|refresh/i;
export const isMethod=(s:string)=>['GET','HEAD','POST','PUT','PATCH','DELETE','OPTIONS'].includes(s);
export function validPath(v:unknown):v is string{
  return typeof v==='string'&&v.length>0&&v.length<=2048&&/^\/(?!\/)/.test(v)&&
    !/[\x00-\x20\\#]|%(?:0a|0d|00|2e|2f|5c)|(?:^|\/)\.\.?(?:\/|$|\?)/i.test(v);
}
// Public route names are intentionally conservative, unknown IDs and free text are parameters.
const terms=/^(?:v\d{1,2}|api|health|healthz|status|test|ready|echo|create|update|delete|list|add|items?|tasks?|version|ping|files?|work|orders?|products?|users?|search|read|mock|events?|ws|rpc|data|check|stream|messages?|posts?|cart|checkout|todo|todos|sample|qa)$/i;
export function routeName(v:string,redact:Redact){
  if(!validPath(v))throw Error('测试路径无效');
  return v.split('?')[0].split('/').slice(0,12).map((s,i)=>!s||terms.test(s)&&s===redact(s)?s:'{arg'+i+'}').join('/');
}
const field=/^(?:id|ok|success|status|error|code|detail|message|reason|errors|warnings|type|title|text|body|description|content|data|items|item|result|value|values|amount|price|total|count|qty|quantity|size|length|width|height|page|limit|offset|cursor|next|timestamp|time|at|version|enabled|valid|statusCode|color|label|visible|done|features|action|createdAt|updatedAt|index|info|name|list|kind|duration|latency|score|echo|role|state|request|response)$/;
export function structure(b:Buffer,redact:Redact){
  if(!b.length||b.length>262144)return;
  let budget=72;
  function shape(x:unknown,level:number):Shape{
    if(--budget<0||level>5)return {type:'object'};
    if(x===null)return {type:'null'};
    if(Array.isArray(x))return {type:'array',...(x.length?{items:shape(x[0],level+1)}:{})};
    if(typeof x!=='object')return {type:typeof x==='number'&&Number.isInteger(x)?'integer':typeof x};
    const properties:Record<string,Shape>=Object.create(null);
    for(const k of Object.keys(x).slice(0,50)){
      if(budget<=0)break;
      if(!field.test(k)||sensitive.test(k)||redact(k)!==k)continue;
      properties[k]=shape((x as any)[k],level+1);
    }
    return {type:'object',properties};
  }
  try{return shape(JSON.parse(b.toString()),0);}catch{return;}
}
export function frames(buf:Buffer){
  let offset=0;const result:Frame[]=[];
  while(offset<buf.length){
    if(offset+5>buf.length||buf[offset]>1||result.length>=128)throw Error('gRPC 帧结构异常');
    const size=buf.readUInt32BE(offset+1);
    if(size>1024*1024||offset+5+size>buf.length)throw Error('gRPC 长度不符');
    result.push({size,compressed:buf[offset]===1});
    offset+=5+size;
  }
  return result;
}
export function synthetic(shape?:Shape):any{
  if(!shape)return undefined;
  switch(shape.type){
    case 'boolean':return false;
    case 'integer':case 'number':return 1;
    case 'string':return 'example';
    case 'object':return Object.fromEntries(Object.entries(shape.properties??{}).map(([k,v])=>[k,synthetic(v)]));
    case 'array':return shape.items?[synthetic(shape.items)]:[];
    default:return null;
  }
}
export const samplePath=(s:string)=>s.replace(/\{arg\d+\}/g,'1');
const jsonContent=(s:Shape)=>({'application/json':{schema:s}});
export function openapi(rows:Sample[],service?:string){
  const paths:Record<string,any>=Object.create(null),commands:string[]=[],probes:Record<string,unknown>[]=[];
  const protocols:Record<string,number>={};
  for(const r of rows.slice(-96)){
    protocols[r.protocol]=(protocols[r.protocol]??0)+1;
    if(!r.status||r.protocol==='ws'||r.protocol==='grpc')continue;
    const set=paths[r.route]??=Object.create(null),method=r.method.toLowerCase();
    const params=[...r.route.matchAll(/\{(arg\d+)\}/g)].map(m=>({name:m[1],in:'path',required:true,schema:{type:'string'}}));
    const o=set[method]??={responses:{},...(params.length?{parameters:params}:{})};
    if(r.input&&r.method!=='GET'&&r.method!=='HEAD')o.requestBody={content:jsonContent(r.input)};
    o.responses[r.status]={description:'HTTP '+r.status,...(r.output?{content:jsonContent(r.output)}:{})};
  }
  for(const [url,ops] of Object.entries(paths)){
    for(const [key,o] of Object.entries<any>(ops)){
      const method=key.toUpperCase(),path=samplePath(url),body=synthetic(o.requestBody?.content['application/json'].schema);
      if(commands.length>=24)continue;
      const arg=body!==undefined?" -H 'Content-Type: application/json' --data-raw '"+JSON.stringify(body)+"'":'';
      commands.push('curl --noproxy "*" --max-time 8 -X '+method+arg+' "http://127.0.0.1:$PORT'+path+'"');
      if(service&&['GET','POST','PUT','PATCH','DELETE'].includes(method))
        probes.push({id:service,path,method,status:Number(Object.keys(o.responses)[0]),...(body!==undefined?{body:JSON.stringify(body)}:{})});
    }
  }
  return {api:{openapi:'3.1.0',info:{title:'本机调试摘要',version:'1.0'},paths},curl:commands,service_probe:probes,protocols};
}
export class Trace{
  private seq=0;
  readonly records:Sample[]=[];
  constructor(private redact:Redact){}
  append(sample:Omit<Sample,'n'|'at'|'route'|'input'|'output'>,path:string,req?:Buffer,res?:Buffer){
    if(!isMethod(sample.method))throw Error('仅支持常见测试方法');
    const structured=sample.protocol!=='grpc'&&sample.protocol!=='ws';
    const row={...sample,n:++this.seq,route:routeName(path,this.redact),at:Date.now(),
      input:structured&&req?structure(req,this.redact):undefined,output:structured&&res?structure(res,this.redact):undefined};
    this.records.push(row);
    if(this.records.length>96)this.records.shift();
    return row;
  }
  get(n:number){const row=this.records.find(r=>r.n===n);if(!row)throw Error('样本不存在或已过期');return row;}
  total(){return this.seq;}
  report(service?:string,details=10){
    if(!Number.isInteger(details)||details<0||details>96)throw Error('详情条数应在 0–96');
    const r=this.records;
    const meta=openapi(r,service);
    const rawBytes=r.reduce((n,s)=>n+s.requestBytes+s.responseBytes,0),summaryBytes=Buffer.byteLength(JSON.stringify(meta));
    return {seen:this.total(),retained:r.length,rawBytes,summaryBytes,...meta,records:details?r.slice(-details):[]};
  }
}
