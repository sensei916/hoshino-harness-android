import assert from 'node:assert/strict';
import {once} from 'node:events';
import {createServer} from 'node:http';
import {test} from 'node:test';
import {setTimeout as wait} from 'node:timers/promises';
import {importCurl,importOpenApi,parseConnector} from '../dist/plugins/hoshino-connectors/definition.js';
import {invokeEndpoint} from '../dist/plugins/hoshino-connectors/request.js';
import {McpLifecycle,magicPacket,wakeProfile} from '../dist/plugins/hoshino-mcp/lifecycle.js';
import {viewportEvent} from '../dist/plugins/hoshino-mcp/viewport.js';

async function listen(t, handler) {
  const server = createServer(handler);
  server.listen(0, '127.0.0.1');
  t.after(() => { server.closeAllConnections(); server.close(); });
  await once(server, 'listening');
  return `http://127.0.0.1:${server.address().port}`;
}

test('wake shares one hook and one reconnect across pending operations', async t => {
  let awake = false, connected = false, wakes = 0, sleeps = 0, frames = 0;
  const origin = await listen(t, (request, response) => {
    if (request.url === '/health') response.writeHead(awake ? 200 : 503).end();
    else if (request.url === '/wake') {
      wakes++;
      awake = true;
      assert.equal(request.headers.authorization, 'Bearer wake-only-key');
      assert.match(request.headers['x-hoshino-signature'], /^sha256=[a-f0-9]{64}$/);
      response.writeHead(202).end();
    } else if (request.url === '/sleep') { sleeps++; awake = false; response.writeHead(200).end(); }
    else response.writeHead(404).end();
  });
  const engine = new McpLifecycle({
    connect: async () => { if (!awake) throw Error('asleep'); connected = true; },
    connected: () => connected,
    needsAuth: () => false,
    disconnect: async () => { connected = false; },
    ready: async uri => { assert.equal(uri, 'screen://desktop'); frames++; },
  });
  t.after(() => engine.dispose());
  engine.configure(wakeProfile(JSON.stringify({
    wake: [{kind:'hook',url:origin+'/wake', headers:{Authorization:'Bearer wake-only-key'},hmacKey:'local-secret-signature',status:202}],
    health: {url:origin+'/health'}, sleep:{url:origin+'/sleep'}, firstFrame:'screen://desktop',
  })));
  const first = engine.run(async () => { await wait(20); return 1; });
  const second = engine.run(async () => 2);
  await assert.rejects(engine.sleep(), /还有操作/);
  assert.deepEqual(await Promise.all([first, second]), [1,2]);
  assert.equal(wakes, 1);
  assert.equal(frames, 1);
  assert.equal(engine.status().phase,'ready');
  await engine.sleep();
  assert.equal(sleeps, 1);
  assert.equal(engine.status().phase,'asleep');
  await engine.run(async () => {});
  assert.equal(wakes, 2);
});

test('WoL emits the standard repeated bytes and profile rejects unsafe hook credentials', () => {
  const packet=magicPacket('12:34:56:78:9a:bc');
  assert.equal(packet.toString('hex'),'ff'.repeat(6)+'123456789abc'.repeat(16));
  assert.throws(()=>magicPacket('not-a-mac'));
  assert.throws(()=>wakeProfile(JSON.stringify({wake:[{kind:'hook',url:'https://uname:pass@example.com/wake'}]})));
  assert.throws(()=>wakeProfile(JSON.stringify({wake:[],health:{url:'https://example.com/start',method:'POST'}})));
});

test('native canvas events preserve original image coordinates with bounded values', () => {
  assert.deepEqual(viewportEvent({event:'tap',x:0.3,y:0.2,pixelX:192,pixelY:108,frameWidth:640,frameHeight:540}),
    {event:'tap',x:0.3,y:0.2,pixelX:192,pixelY:108,frameWidth:640,frameHeight:540});
  assert.deepEqual(viewportEvent({event:'secondary',x:1,y:0,pixelX:640,pixelY:0,frameWidth:640,frameHeight:540}),
    {event:'secondary',x:1,y:0});
  assert.throws(()=>viewportEvent({event:'tap', x:-1,y:0}));
});

test('connector import turns definitions into fixed endpoints and rejects shell execution and credentials', () => {
  const api=importOpenApi('example',{openapi:'3.1.0',info:{title:'Sample'},servers:[{url:'https://example.com/api'}],paths:{
    '/items/{item}':{get:{operationId:'find',parameters:[{in:'query',name:'limit'},{in:'query',name:'token'}]}},
  }});
  assert.deepEqual(api.endpoints[0],{id:'find',title:'find',method:'GET',path:'/items/{item}',query:['limit']});
  const curl=importCurl('local',`curl -X POST -H 'Content-Type: application/json' -d '{"name":"a"}' 'https://example.com/items'`);
  assert.equal(curl.endpoints[0].method,'POST');
  assert.deepEqual(curl.endpoints[0].body,{name:'a'});
  assert.throws(()=>importCurl('local',"curl 'https://example.com/' ; rm -rf some-file"));
  assert.throws(()=>importCurl('local',"curl -H 'Authorization: Bearer secret' 'https://example.com/'"));
});

test('connector preserves origin, filters credentials and retries reads only', async t => {
  let reads=0,writes=0;
  const origin=await listen(t,(request,response)=>{
    assert.equal(request.headers.authorization,'Bearer connector-key');
    if(request.method==='POST'){writes++;response.writeHead(503).end();return;}
    assert.equal(request.url,'/repo/valid%2Fpart?limit=3');
    if (++reads === 1) { response.writeHead(503).end(); return; }
    response.setHeader('Content-Type','application/json');
    response.end(JSON.stringify({access_token:'opaque',details:'safe connector-key'}));
  });
  const connector=parseConnector({id:'local',title:'Local',base:origin,endpoints:[
    {id:'read',method:'GET',path:'/repo/{id}',query:['limit']},
    {id:'write',method:'POST',path:'/repo/{id}'},
  ]});
  const auth={kind:'bearer',value:'connector-key'};
  const result=await invokeEndpoint(connector,connector.endpoints[0],{path:{id:'valid/part'},query:{limit:3,unknown:true}},auth);
  assert.deepEqual(result.data,{access_token:'已隐藏',details:'safe 已隐藏'});
  assert.equal(reads,2);
  assert.equal((await invokeEndpoint(connector,connector.endpoints[1],{path:{id:'id'}},auth)).ok,false);
  assert.equal(writes,1);
  await assert.rejects(invokeEndpoint(connector,connector.endpoints[0],{path:{id:'..'}},auth));
});
