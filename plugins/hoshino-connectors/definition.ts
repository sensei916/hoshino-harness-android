export type Method = 'GET' | 'HEAD' | 'POST' | 'PUT' | 'PATCH' | 'DELETE';
export type Endpoint = {id:string; title:string; method:Method; path:string; query:string[]; body?:unknown};
export type Connector = {id:string; title:string; base:string; endpoints:Endpoint[]; requestsPerMinute:number};
const methods:readonly Method[]=['GET','HEAD','POST','PUT','PATCH','DELETE'];
const idPattern=/^[a-z][a-z0-9_]{0,31}$/;
export const sensitive=/authorization|password|secret|token|api[_-]?key|cookie|credential|signature/i;
const reserved=new Set(['__proto__','prototype','constructor']);
export const paramPattern=/^[A-Za-z_][A-Za-z0-9_-]{0,63}$/;
const pathPattern=/^\/(?!\/)(?:[A-Za-z0-9._~/-]|\{[A-Za-z_][A-Za-z0-9_-]{0,63}\})*$/;
export const object=(v:unknown):v is Record<string,any>=>v!==null&&typeof v==='object'&&!Array.isArray(v);

export function baseUrl(input:string) {
  const url=new URL(input);
  if(url.username||url.password||url.search||url.hash||input.length>2048||
     (url.protocol!=='https:'&&!(url.protocol==='http:'&&['127.0.0.1','localhost','[::1]'].includes(url.hostname)))) {
    throw Error('请输入 HTTPS 服务地址或本机回环 HTTP 地址。凭据请填在鉴权字段。');
  }
  return url.href.replace(/\/$/,'');
}

export function parseConnector(input:unknown):Connector {
  if(!object(input)||typeof input.id!=='string'||!idPattern.test(input.id)||typeof input.title!=='string'||!input.title.trim()||input.title.length>80||
     typeof input.base!=='string'||!Array.isArray(input.endpoints)||input.endpoints.length<1||input.endpoints.length>32) throw Error('连接器需要编号、名称、服务地址和 1 至 32 个端点');
  const ids=new Set<string>();
  const endpoints=input.endpoints.map((e:unknown):Endpoint=>{
    if(!object(e)||typeof e.id!=='string'||!idPattern.test(e.id)||input.id.length+e.id.length>51||ids.has(e.id)||!methods.includes(e.method)||typeof e.path!=='string'||
       e.path.length>512||!pathPattern.test(e.path)||e.path.split('/').some(part=>part==='.'||part==='..'))throw Error('端点编号、方法或路径无效');
    ids.add(e.id);
    const fields=e.query??[];
    if(!Array.isArray(fields)||fields.length>32||fields.some(key=>typeof key!=='string'||!paramPattern.test(key)||sensitive.test(key)||reserved.has(key)))throw Error('查询参数无效。请把凭据填在鉴权字段。');
    return {id:e.id,title:String(e.title??e.id).slice(0,100),method:e.method,path:e.path,query:[...new Set<string>(fields)],
      ...(e.body===undefined?{}:{body:e.body})};
  });
  const requestsPerMinute=input.requestsPerMinute??30;
  if(!Number.isInteger(requestsPerMinute)||requestsPerMinute<1||requestsPerMinute>120)throw Error('限流值范围为每分钟 1 到 120 次');
  return {id:input.id,title:input.title.trim(),base:baseUrl(input.base),endpoints,requestsPerMinute};
}

export function importOpenApi(id:string, spec:unknown, override?:string):Connector {
  if(!object(spec)||!object(spec.paths)||!/^3\.|^2\.0$/.test(String(spec.openapi??spec.swagger)))throw Error('请选择 OpenAPI 3.x 或 Swagger 2.0 JSON');
  const base=override??spec.servers?.[0]?.url??(spec.host?`https://${spec.host}${spec.basePath??''}`:'');
  const endpoints:Endpoint[]=[];
  for(const [path,operations] of Object.entries(spec.paths)) {
    if(!object(operations))continue;
    for(const method of methods) {
      const op=operations[method.toLowerCase()];
      if(!object(op))continue;
      if(endpoints.length>=32)throw Error('接口文档超过 32 个端点，请先保留需要接入的端点');
      const ident=String(op.operationId??`${method}_${path}`).toLowerCase().replace(/[^a-z0-9]+/g,'_').replace(/_+$/,'').slice(0,28);
      const candidate=/^[a-z]/.test(ident)?ident:`${method.toLowerCase()}_${endpoints.length+1}`;
      const query=[...(Array.isArray(operations.parameters)?operations.parameters:[]),...(Array.isArray(op.parameters)?op.parameters:[])]
        .filter(parameter=>object(parameter)&&parameter.in==='query'&&typeof parameter.name==='string'&&!sensitive.test(parameter.name))
        .map(parameter=>parameter.name as string);
      endpoints.push({id:endpoints.some(e=>e.id===candidate)?`${candidate}_${endpoints.length+1}`:candidate,
        title:String(op.summary??candidate).slice(0,100),method,path,query});
    }
  }
  return parseConnector({id,title:spec.info?.title??id,base,endpoints});
}

function words(input:string):string[] {
  const args:string[]=[];
  let current='',quote='',escaped=false,started=false;
  for(const char of input) {
    if(escaped){if(char!=='\n')current+=char;escaped=false;started=true;continue;}
    if(char==='\\'&&quote!=="'"){escaped=true;continue;}
    if(quote){if(char===quote)quote='';else current+=char;continue;}
    if(char==="'"||char==='"'){quote=char;started=true;continue;}
    if(/\s/.test(char)){if(started){args.push(current);current='';started=false;}continue;}
    if(/[|;&`<>]/.test(char))throw Error('请只粘贴一条 cURL 请求');
    current+=char;started=true;
  }
  if(quote||escaped)throw Error('cURL 引号或续行不完整');
  if(started)args.push(current);
  return args;
}

export function importCurl(id:string,input:string):Connector {
  const argv=words(input);
  if(argv.shift()!=='curl')throw Error('请选择一条 cURL 命令');
  let method:Method='GET',address='',body:unknown;
  let explicit=false;
  for(let index=0;index<argv.length;index++){
    const arg=argv[index]!;
    if(arg==='-X'||arg==='--request'){method=String(argv[++index]).toUpperCase() as Method;explicit=true;}
    else if(arg==='-d'||arg==='--data'||arg==='--data-raw'||arg==='--json') {
      body=JSON.parse(argv[++index]??'');
      if(!explicit)method='POST';
    } else if(arg==='--url')address=argv[++index]??'';
    else if(arg==='-H'||arg==='--header') {
      const head=argv[++index]??'';
      if(!/^(?:accept|content-type):/i.test(head))throw Error('导入时请移除请求头或密钥，保存后单独设置鉴权');
    } else if(!arg.startsWith('-')&&!address)address=arg;
    else throw Error('这条 cURL 使用了尚不能导入的参数');
  }
  const url=new URL(address);
  if(url.username||url.password||url.hash)throw Error('请从 cURL 地址中移除凭据和片段');
  return parseConnector({id,title:id,base:url.origin,endpoints:[
    {id:'request',title:'cURL 请求',method,path:url.pathname,query:[...url.searchParams.keys()],body},
  ]});
}

export const githubTemplate:Connector=parseConnector({id:'github',title:'GitHub',base:'https://api.github.com',endpoints:[
  {id:'repo',title:'读取仓库',method:'GET',path:'/repos/{owner}/{repo}'},
  {id:'issues',title:'列出 Issues',method:'GET',path:'/repos/{owner}/{repo}/issues',query:['state','page','per_page']},
  {id:'pulls',title:'列出 Pull Requests',method:'GET',path:'/repos/{owner}/{repo}/pulls',query:['state','page','per_page']},
  {id:'commits',title:'列出提交',method:'GET',path:'/repos/{owner}/{repo}/commits',query:['sha','page','per_page']},
  {id:'runs',title:'读取 Actions 状态',method:'GET',path:'/repos/{owner}/{repo}/actions/runs',query:['status','page','per_page']},
  {id:'comment_issue',title:'回复 Issue 或 PR',method:'POST',path:'/repos/{owner}/{repo}/issues/{number}/comments'},
  {id:'dispatch',title:'触发工作流',method:'POST',path:'/repos/{owner}/{repo}/actions/workflows/{workflow}/dispatches'},
]});
