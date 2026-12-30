import type {} from '@deepseek-ai/dsh-client-connection';
import { randomBytes, timingSafeEqual } from 'node:crypto';
import type { ServerResponse } from 'node:http';
import type { Context } from '../../node-host/src/platform.js';

// The mobile client exchanges its one-shot launch secret for a process-scoped cookie.
// Both Mux and Fetch use DSH's admission service and see the same Peer.
export function registerMobilePeer(ctx:Context) {
  const cookie = randomBytes(32).toString('hex');
  const peer = ctx.connection.createPeer({principal:{kind:'owner'}, interactions:'none'});
  let live=false;
  ctx.connection.authentication.register({authenticate({headers}){
    if(!live) return;
    const raw=headers instanceof Headers ? headers.get('cookie') : headers.cookie;
    if(typeof raw!=='string') return;
    const value=raw.split(';').map(s=>s.trim()).find(s=>s.startsWith('harness_session='))?.slice(16);
    if(!value || !/^[a-f0-9]{64}$/.test(value)) return;
    if(timingSafeEqual(Buffer.from(value), Buffer.from(cookie))) return peer;
  }});
  ctx.effect(()=>async()=>{live=false;await peer.dispose()});
  return (res: ServerResponse)=>{
    live=true;
    res.writeHead(302,{'Set-Cookie':'harness_session='+cookie+'; Path=/; HttpOnly; SameSite=Strict',
      Location:'/', 'Cache-Control':'no-store','Referrer-Policy':'no-referrer'}).end();
  };
}
