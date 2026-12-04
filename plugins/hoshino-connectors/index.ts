import {defineTool} from '@deepseek-ai/dsh-tools';
import type {Context} from '../../node-host/src/platform.js';
import {githubTemplate,importCurl,importOpenApi,object,parseConnector,type Connector,type Endpoint} from './definition.js';
import {invokeEndpoint,readOnly,type Auth} from './request.js';

export const name='hoshino-connectors';
export const inject=['androidBridge','tools'];
type Data=Record<string,unknown>;
const output={schema:{type:'string'} as const,render:(_:unknown,value:string)=>[{type:'text' as const,text:value}]};
declare module '@deepseek-ai/cordis' {
  interface Context { hoshinoConnectors:{invoke:(op:string,args:Data)=>Promise<unknown>} }
}

export function apply(ctx:Context) {
  const bridge=ctx.androidBridge;
  const connectors=new Map<string,Connector>();
  const calls=new Map<string,number[]>();
  let release:(()=>void)[]=[];
  let disposed=false;
  let revision=0;

  async function call(connector:Connector,endpoint:Endpoint,args:Data,signal?:AbortSignal){
    const now=performance.now();
    const timestamps=(calls.get(connector.id)??[]).filter(time=>time>now-60_000);
    if(timestamps.length>=connector.requestsPerMinute)throw Error('已达到此连接器每分钟的请求上限');
    calls.set(connector.id,[...timestamps,now]);
    const credentials=await bridge.call<Auth>('connector-store',{op:'auth',id:connector.id},signal);
    return await invokeEndpoint(connector,endpoint,args,credentials,signal);
  }

  async function reload(){
    const epoch=++revision;
    const data=await bridge.call<{items:unknown[]}>('connector-store',{op:'list'});
    if(disposed||epoch!==revision)return;
    const rows=Array.isArray(data?.items)?data.items.map(parseConnector):[];
    for(const remove of release)remove();
    release=[];
    connectors.clear();
    for(const item of rows){
      connectors.set(item.id,item);
      for(const endpoint of item.endpoints){
        const name=`connector__${item.id}__${endpoint.id}`;
        const handle=ctx.tools.register(defineTool({
          name,description:`${item.title}: ${endpoint.title} (${endpoint.method} ${endpoint.path}).`,
          parameters:{path:{type:'json'},query:{type:'json'},body:{type:'json'}},output,
          async execute(args,exec){return JSON.stringify(await call(item,endpoint,args,exec.signal));},
        }));
        release.push(handle);
      }
    }
  }

  async function invoke(op:string,args:Data):Promise<unknown>{
    switch(op){
      case 'list': return {items:[...connectors.values()].map(row=>({...row,endpoints:row.endpoints.map(({body,...endpoint})=>endpoint)})),templates:[githubTemplate]};
      case 'reload': await reload();return {ok:true};
      case 'parse': {
        const text=String(args.text??'');
        if(!text||Buffer.byteLength(text)>98_000)throw Error('请选择少于 98 KB 的接口文档或 cURL 请求');
        const id=String(args.id??'');
        if(args.format==='curl')return importCurl(id,text);
        const value:unknown=JSON.parse(text);
        if(args.format==='openapi')return importOpenApi(id,value,typeof args.base==='string'&&args.base?args.base:undefined);
        return parseConnector(value);
      }
      case 'test': {
        const item=connectors.get(String(args.id));
        const endpoint=item?.endpoints.find(e=>e.id===args.endpoint);
        if(!item||!endpoint)throw Error('找不到连接器端点');
        if(!readOnly(endpoint))throw Error('连接测试只执行读取端点');
        return call(item,endpoint,object(args.input)?args.input:{});
      }
      default:throw Error('找不到这个连接器操作');
    }
  }

  ctx.provide('hoshinoConnectors',{invoke});
  ctx.tools.register(defineTool({
    name:'connector_prepare',description:'List or validate custom connectors for user review. Never include credentials.',
    parameters:{text:{type:'string'},id:{type:'string'},format:{type:'string',enum:['json','openapi','curl']}},
    output,async execute(args){return JSON.stringify(await invoke(args.text?'parse':'list',args));},
  }));
  void bridge.whenReady.then(()=>{if(!bridge.bootstrap.safeMode&&!disposed)return reload();}).catch(()=>ctx.logger.warn('Could not load saved custom connectors'));
  ctx.effect(()=>()=>{disposed=true;for(const remove of release)remove();release=[];connectors.clear();calls.clear();});
}
