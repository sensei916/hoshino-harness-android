import type { Context } from '../../node-host/src/platform.js';

// 0.4 exposes ranked results as a stream. Preserve 296's native HTTP contract
// for cached clients. The session controller owns indexing and ranking.
export function registerSearch(ctx: Context) {
  ctx.effect(() => ctx.webServer.register({
    kind: 'exact', path: '/api/session/search', auth: 'required',
    handler: async (req, res) => {
      if (req.method !== 'POST') { res.writeHead(405).end(); return; }
      const controller = new AbortController();
      res.once('close', () => controller.abort());
      const raw: Buffer[] = [];
      let size = 0;
      try {
        for await (const part of req) {
          if ((size += part.length) > 65536) { res.writeHead(413).end(); return; }
          raw.push(part);
        }
        const { rpcId, method, payload } = JSON.parse(Buffer.concat(raw).toString());
        const r = payload?.args?.request;
        if (method !== 'session/search' || typeof r?.query !== 'string' || typeof rpcId !== 'string')
          throw new Error('invalid search');
        const items = [];
        let summary = {};
        for await (const frame of ctx.sessionController.searchStream({
          query: r.query.trim(), archived: ['include','only'].includes(r.archived) ? r.archived : 'exclude',
          expanded: r.expanded === true,
        }, controller.signal)) {
          if (frame.type === 'matches') items.push(...frame.items);
          else summary = frame;
        }
        res.writeHead(200, { 'Content-Type': 'application/json', 'Cache-Control': 'no-store' })
          .end(JSON.stringify({type:'server-response',rpcId,result:{ok:true,value:{...summary,items}}}));
      } catch {
        if (!res.destroyed) res.writeHead(400).end('Invalid session search');
      }
    }
  }));
}
