import {createServer, type IncomingMessage, type ServerResponse} from 'node:http';
import {timingSafeEqual} from 'node:crypto';
import {type Socket} from 'node:net';
import {dirItem,fileItem, validSegment, MAX_FILE, MAX_FILES, MAX_LEVELS, MAX_TOTAL, type Item,type Tree} from './paths.js';

const readonly='OPTIONS, PROPFIND, GET, HEAD', writable=readonly+', PUT, MKCOL';
const xml=(s:string)=>s.replace(/[<>&"'\u0000-\u0008\u000b\u000c\u000e-\u001f]/g,c=>({'<':'&lt;','>':'&gt;','&':'&amp;','"':'&quot;',"'":'&apos;'}[c]??''));
const childOf=(path:string,parent:string)=>path!==''&&path.split('/').slice(0,-1).join('/')===parent;
const total=(t:Tree)=>[...t.values()].reduce((n,x)=>n+(x.bytes?.length??0),0);
export function parseTarget(raw:string):string {
  if(raw==='/' || raw==='')return '';
  if(!raw.startsWith('/')||raw.startsWith('//')||/[?#]/.test(raw))throw Error();
  const segments=raw.slice(1).replace(/\/$/,'').split('/').map(s=>decodeURIComponent(s));
  if(segments.length>MAX_LEVELS||!segments.every(validSegment))throw Error();
  return segments.join('/');
}
function response(path:string,item:Item):string{
  const href='/'+path.split('/').map(encodeURIComponent).join('/')+(path&&item.bytes===null?'/':'');
  const fields='<d:displayname>'+xml(path.split('/').at(-1)||'Workspace')+'</d:displayname>'+
    '<d:resourcetype>'+(item.bytes===null?'<d:collection/>':'')+'</d:resourcetype>'+
    '<d:getlastmodified>'+new Date(item.modified).toUTCString()+'</d:getlastmodified>'+
    (item.bytes!==null?'<d:getcontentlength>'+item.bytes.length+'</d:getcontentlength><d:getcontenttype>application/octet-stream</d:getcontenttype><d:getetag>'+xml(item.tag)+'</d:getetag>':'');
  return '<d:response><d:href>'+xml(href)+'</d:href><d:propstat><d:prop>'+fields+'</d:prop><d:status>HTTP/1.1 200 OK</d:status></d:propstat></d:response>';
}
class HttpError extends Error {constructor(readonly status:number){super('Request rejected');}}
async function body(req:IncomingMessage,limit:number):Promise<Buffer>{
  if(Number(req.headers['content-length']??0)>limit)throw new HttpError(413);
  const chunks:Buffer[]=[];let n=0;
  for await(const piece of req){const b=Buffer.isBuffer(piece)?piece:Buffer.from(piece);n+=b.length;if(n>limit)throw new HttpError(413);chunks.push(b);}
  return Buffer.concat(chunks,n);
}
export interface Mount {port:number;close():void;changes():{path:string,data:string|null}[]; count():number}
export async function listenSnapshot(tree:Tree,password:string,write:boolean,live:()=>boolean,active:()=>Promise<boolean>):Promise<Mount>{
  let closed=false,port=0; const sockets=new Set<Socket>();
  if(!/^[a-zA-Z0-9_-]{40,64}$/.test(password))throw Error('Invalid share credential');
  const expected=Buffer.from('Basic '+Buffer.from('hoshino:'+password).toString('base64'));
  const checkActive=async()=>{if(closed||!live()||!await active()||closed||!live())throw new HttpError(410);};
  const server=createServer({maxHeaderSize:12288,headersTimeout:5000,requestTimeout:10000},async(req,res)=>{
    const fail=(s:number)=>{res.writeHead(s).end();};
    res.setHeader('Cache-Control','no-store');res.setHeader('X-Content-Type-Options','nosniff');
    res.setHeader('Content-Security-Policy',"default-src 'none'; frame-ancestors 'none'");
    res.setHeader('Connection','close');
    try{
      if(req.socket.remoteAddress!=='127.0.0.1'||req.headers.host!=='127.0.0.1:'+port||req.headers.origin!==undefined||req.headers['sec-fetch-mode']==='navigate')return fail(403);
      if(closed||!live())return fail(410);
      const provided=Buffer.from(req.headers.authorization??'');
      if(provided.length!==expected.length||!timingSafeEqual(provided,expected)){res.setHeader('WWW-Authenticate','Basic realm="Hoshino workspace", charset="UTF-8"');return fail(401);}
      await checkActive();
      const method=req.method??'';
      let key:string;try{key=parseTarget(req.url??'/');}catch{return fail(400);}
      const existing=tree.get(key);
      if(method==='OPTIONS'){res.setHeader('Allow',write?writable:readonly);res.setHeader('DAV','1');return fail(200);}
      if(method==='PROPFIND'){
        if(!existing)return fail(404); const depth=req.headers.depth??'1';
        if(depth!=='0'&&depth!=='1')return fail(403);
        // Never parse user XML, expand entities, run XSLT or resolve external resources.
        const payload=await body(req,8192);if(/<!DOCTYPE|<!ENTITY/i.test(payload.toString('utf8')))return fail(400);
        await checkActive();
        const items=[[key,existing] as [string,Item],...(depth==='1'&&existing.bytes===null?[...tree].filter(([p])=>childOf(p,key)):[])];
        res.writeHead(207,{'Content-Type':'application/xml; charset=UTF-8','DAV':'1'}).end('<?xml version="1.0" encoding="UTF-8"?><d:multistatus xmlns:d="DAV:">'+items.map(([p,e])=>response(p,e)).join('')+'</d:multistatus>');return;
      }
      if(method==='GET'||method==='HEAD'){
        if(!existing||existing.bytes===null)return fail(404);
        res.writeHead(200,{'Content-Type':'application/octet-stream','Content-Disposition':'attachment','Content-Length':existing.bytes.length,ETag:existing.tag,'Last-Modified':new Date(existing.modified).toUTCString()}).end(method==='GET'?existing.bytes:undefined);return;
      }
      if(!write||!['PUT','MKCOL'].includes(method)){res.setHeader('Allow',write?writable:readonly);return fail(405);}
      if(!key)return fail(403);
      const parent=key.split('/').slice(0,-1).join('/');
      if(tree.get(parent)?.bytes!==null)return fail(409);
      if(method==='MKCOL'){
        if(existing)return fail(405);if((await body(req,0)).length) return fail(415);
        await checkActive(); if(tree.has(key))return fail(409);if(tree.size>MAX_FILES)return fail(507);
        tree.set(key,dirItem(true));return fail(201);
      }
      if(existing?.bytes===null)return fail(409);
      const data=await body(req,MAX_FILE);
      await checkActive();
      const current=tree.get(key);
      if(current!==existing)return fail(409); // another PUT/MKCOL finished while this request uploaded
      if(req.headers['if-none-match']==='*'&&current || req.headers['if-match'] && (req.headers['if-match']==='*'?!current:req.headers['if-match']!==current?.tag))return fail(412);
      if((!current&&tree.size>MAX_FILES) || total(tree)-(current?.bytes?.length??0)+data.length>MAX_TOTAL)return fail(507);
      const item=fileItem(data,true);tree.set(key,item);res.setHeader('ETag',item.tag);return fail(current?204:201);
    }catch(e){if(!res.headersSent&&!res.destroyed)fail(e instanceof HttpError?e.status:503);}
  });
  server.maxConnections=8;server.keepAliveTimeout=1000;
  server.on('connection',s=>{sockets.add(s);s.setTimeout(10000,()=>s.destroy());s.once('close',()=>sockets.delete(s));});
  await new Promise<void>((resolve,reject)=>{server.once('error',reject);server.listen(0,'127.0.0.1',()=>{server.off('error',reject);resolve();});});
  const a=server.address();if(!a||typeof a==='string'||a.address!=='127.0.0.1'){server.close();throw Error('Share unavailable');}port=a.port;
  return {port,close(){closed=true;server.close();for(const s of sockets)s.destroy();tree.clear();expected.fill(0);},
    count:()=>tree.size-1,
    changes(){return [...tree].filter(([,v])=>v.dirty).map(([path,v])=>({path,data:v.bytes?.toString('base64')??null}));}};
}
