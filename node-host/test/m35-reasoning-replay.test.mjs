// M3.5 layer 2: native reasoning artefacts are replayed byte for byte across seven provider families.
import { test, beforeEach } from 'node:test';
import assert from 'node:assert/strict';
import { replayFamily, ReplyRecorder, restoreReasoning, resetReasoningReplay, replayStoreSize, replayStats, addCacheControl, installReasoningReplayFetch, scopedReasoningStream, setNoCacheControlBases } from '../dist/plugins/android-api/reasoning-replay.js';

const sse = events => events.map(e => `data: ${JSON.stringify(e)}\n\n`).join('') + 'data: [DONE]\n\n';
const record = (family, text, split = 7) => { const r = new ReplyRecorder(family); for (let i = 0; i < text.length; i += split) r.pushSse(text.slice(i, i + split)); r.commit(); };
beforeEach(() => resetReasoningReplay());

test('family detection from URL and model', () => {
  assert.equal(replayFamily('https://generativelanguage.googleapis.com/v1beta/openai/chat/completions', { model: 'gemini-2.5-pro' }), 'gemini');
  assert.equal(replayFamily('https://generativelanguage.googleapis.com/v1beta/models/gemini-2.5-pro:streamGenerateContent', {}), 'gemini-native');
  assert.equal(replayFamily('https://relay.example/v1/chat/completions', { model: 'google/gemini-3-pro' }), 'gemini');
  assert.equal(replayFamily('https://api.anthropic.com/v1/messages', {}), 'anthropic');
  assert.equal(replayFamily('https://api.openai.com/v1/responses', {}), 'responses');
  assert.equal(replayFamily('https://api.deepseek.com/chat/completions', { model: 'deepseek-reasoner' }), 'deepseek');
  assert.equal(replayFamily('https://open.bigmodel.cn/api/paas/v4/chat/completions', { model: 'glm-4.6' }), 'glm');
  assert.equal(replayFamily('https://dashscope.aliyuncs.com/compatible-mode/v1/chat/completions', { model: 'qwen3-max' }), 'qwen');
  assert.equal(replayFamily('http://127.0.0.1:11434/v1/chat/completions', { model: 'llama3' }), 'ollama');
  assert.equal(replayFamily('http://192.168.1.5:11434/api/chat', { model: 'qwen3' }), 'ollama');
  assert.equal(replayFamily('https://api.example.com/v1/models', {}), null);
});

test('Gemini (OpenAI-compatible): thought_signature on tool calls comes back unchanged', () => {
  const sig = { google: { thought_signature: 'CiQBVKhc7+opaque/sig==' } };
  record('gemini', sse([
    { choices: [{ index: 0, delta: { role: 'assistant', tool_calls: [{ index: 0, id: 'call_1', type: 'function', function: { name: 'read', arguments: '' }, extra_content: sig }] } }] },
    { choices: [{ index: 0, delta: { tool_calls: [{ index: 0, function: { arguments: '{"path":"a"}' } }] }, finish_reason: 'tool_calls' }] },
  ]));
  const body = { model: 'gemini-2.5-pro', messages: [{ role: 'user', content: 'hi' }, { role: 'assistant', content: null, tool_calls: [{ id: 'call_1', type: 'function', function: { name: 'read', arguments: '{"path":"a"}' } }] }, { role: 'tool', tool_call_id: 'call_1', content: 'x' }] };
  assert.equal(restoreReasoning('gemini', body), 1);
  assert.deepEqual(body.messages[1].tool_calls[0].extra_content, sig);
  // An existing signature is never overwritten.
  body.messages[1].tool_calls[0].extra_content = { google: { thought_signature: 'other' } };
  assert.equal(restoreReasoning('gemini', body), 0);
  assert.equal(body.messages[1].tool_calls[0].extra_content.google.thought_signature, 'other');
});

test('Gemini native: thoughtSignature on parts (function call and text)', () => {
  const r = new ReplyRecorder('gemini-native');
  r.pushSse(sse([{ candidates: [{ content: { role: 'model', parts: [{ text: 'thinking…', thought: true }, { functionCall: { name: 'read', args: { path: 'a' } }, thoughtSignature: 'SIG_FC' }] } }] }]));
  r.commit();
  const body = { contents: [{ role: 'user', parts: [{ text: 'q' }] }, { role: 'model', parts: [{ functionCall: { name: 'read', args: { path: 'a' } } }] }] };
  assert.equal(restoreReasoning('gemini-native', body), 1);
  assert.equal(body.contents[1].parts[0].thoughtSignature, 'SIG_FC');
});

test('Claude: signed thinking blocks are re-attached in order; unsigned copies get their signature', () => {
  record('anthropic', [
    'event: content_block_start\ndata: {"type":"content_block_start","index":0,"content_block":{"type":"thinking","thinking":""}}\n\n',
    'event: content_block_delta\ndata: {"type":"content_block_delta","index":0,"delta":{"type":"thinking_delta","thinking":"Let me read."}}\n\n',
    'event: content_block_delta\ndata: {"type":"content_block_delta","index":0,"delta":{"type":"signature_delta","signature":"EqQBsig"}}\n\n',
    'event: content_block_start\ndata: {"type":"content_block_start","index":1,"content_block":{"type":"redacted_thinking","data":"ENCRYPTED"}}\n\n',
    'event: content_block_start\ndata: {"type":"content_block_start","index":2,"content_block":{"type":"tool_use","id":"toolu_1","name":"read","input":{}}}\n\n',
  ].join(''));
  const body = { system: 'You are Hoshino.', messages: [{ role: 'user', content: 'q' }, { role: 'assistant', content: [{ type: 'tool_use', id: 'toolu_1', name: 'read', input: { path: 'a' } }] }] };
  assert.equal(restoreReasoning('anthropic', body), 1);
  assert.deepEqual(body.messages[1].content.map(b => b.type), ['thinking', 'redacted_thinking', 'tool_use']);
  assert.equal(body.messages[1].content[0].signature, 'EqQBsig');
  assert.equal(body.messages[1].content[0].thinking, 'Let me read.');
  assert.equal(body.messages[1].content[1].data, 'ENCRYPTED');
  assert.deepEqual(body.system, [{ type: 'text', text: 'You are Hoshino.', cache_control: { type: 'ephemeral' } }]);
  const unsigned = { messages: [{ role: 'assistant', content: [{ type: 'thinking', thinking: 'Let me read.' }, { type: 'tool_use', id: 'toolu_1', name: 'read', input: {} }] }] };
  assert.equal(restoreReasoning('anthropic', unsigned), 1);
  assert.equal(unsigned.messages[0].content[0].signature, 'EqQBsig');
});

test('Claude cache_control: added once, never duplicated', () => {
  const body = { system: [{ type: 'text', text: 'a' }, { type: 'text', text: 'b' }], messages: [] };
  assert.equal(addCacheControl(body), true);
  assert.equal(body.system[1].cache_control.type, 'ephemeral');
  assert.equal(addCacheControl(body), false);
  assert.equal(addCacheControl({ system: [{ type: 'text', text: 'x' }], messages: [{ role: 'user', content: [{ type: 'text', text: 'y', cache_control: { type: 'ephemeral' } }] }] }), false);
});

test('OpenAI Responses: encrypted_content restored by reasoning item id', () => {
  record('responses', sse([
    { type: 'response.output_item.done', item: { type: 'reasoning', id: 'rs_1', summary: [], encrypted_content: 'gAAAA-encrypted' } },
    { type: 'response.completed', response: { output: [] } },
  ]));
  const body = { input: [{ role: 'user', content: 'q' }, { type: 'reasoning', id: 'rs_1', summary: [] }, { type: 'function_call', call_id: 'c1', name: 'read', arguments: '{}' }] };
  assert.equal(restoreReasoning('responses', body), 1);
  assert.equal(body.input[1].encrypted_content, 'gAAAA-encrypted');
});

for (const [family, url, model] of [['deepseek', 'https://api.deepseek.com/chat/completions', 'deepseek-reasoner'], ['qwen', 'https://dashscope.aliyuncs.com/compatible-mode/v1/chat/completions', 'qwen3-max'], ['glm', 'https://open.bigmodel.cn/api/paas/v4/chat/completions', 'glm-4.6']]) {
  test(`${family}: reasoning_content replayed on the tool-call turn`, () => {
    assert.equal(replayFamily(url, { model }), family);
    record(family, sse([
      { choices: [{ index: 0, delta: { role: 'assistant', reasoning_content: '先看文件，' } }] },
      { choices: [{ index: 0, delta: { reasoning_content: '再回答。' } }] },
      { choices: [{ index: 0, delta: { tool_calls: [{ index: 0, id: 'call_9', type: 'function', function: { name: 'read', arguments: '{}' } }] }, finish_reason: 'tool_calls' }] },
    ]));
    const body = { model, messages: [{ role: 'user', content: 'q' }, { role: 'assistant', content: '', tool_calls: [{ id: 'call_9', type: 'function', function: { name: 'read', arguments: '{}' } }] }] };
    assert.equal(restoreReasoning(family, body), 1);
    assert.equal(body.messages[1].reasoning_content, '先看文件，再回答。');
    assert.equal(restoreReasoning(family, body), 0, 'present reasoning is left alone');
  });
}

test('Ollama: OpenAI-compatible `reasoning` and native NDJSON `thinking` keep their own field', () => {
  record('ollama', sse([{ choices: [{ index: 0, delta: { reasoning: 'hmm ' } }] }, { choices: [{ index: 0, delta: { content: 'Answer A' }, finish_reason: 'stop' }] }]));
  const a = { messages: [{ role: 'assistant', content: 'Answer A' }] };
  assert.equal(restoreReasoning('ollama', a), 1);
  assert.equal(a.messages[0].reasoning, 'hmm ');
  const r = new ReplyRecorder('ollama');
  r.pushSse('{"message":{"role":"assistant","thinking":"step 1"}}\n{"message":{"role":"assistant","content":"Answer B"}}\n{"done":true}');
  r.commit();
  const b = { messages: [{ role: 'assistant', content: 'Answer B' }] };
  assert.equal(restoreReasoning('ollama', b), 1);
  assert.equal(b.messages[0].thinking, 'step 1');
});

test('generic OpenAI-compatible routes never receive invented reasoning fields', () => {
  record('chat', sse([{ choices: [{ index: 0, delta: { reasoning_content: 'x', content: 'Hello' }, finish_reason: 'stop' }] }]));
  const body = { messages: [{ role: 'assistant', content: 'Hello' }] };
  assert.equal(restoreReasoning('chat', body), 0);
  assert.equal(body.messages[0].reasoning_content, undefined);
});

test('fetch wrapper: replay is confined to session, model, endpoint and credentials; unscoped calls never replay', async () => {
  const seen = [];
  const original = globalThis.fetch;
  const deepseek='https://api.deepseek.com/chat/completions';
  const reply=sse([{choices:[{index:0,delta:{reasoning_content:'R',tool_calls:[{index:0,id:'c1',type:'function',function:{name:'f',arguments:'{}'}}]},finish_reason:'tool_calls'}]}]);
  globalThis.fetch = async (url, init) => {
    seen.push({ url: String(url), body: JSON.parse(init.body) });
    return seen.length===1 ? new Response(reply,{headers:{'content-type':'text/event-stream'}})
      : new Response('{}',{headers:{'content-type':'application/json'}});
  };
  const options={sessionId:'session-a',provider:'deepseek',model:'deepseek-chat'};
  const body=()=>({model:'deepseek-chat',messages:[{role:'assistant',content:'',tool_calls:[{id:'c1',type:'function',function:{name:'f',arguments:'{}'}}]}]});
  const post=(url,body,credential='fixture')=>fetch(url,{method:'POST',headers:{Authorization:'Bearer '+credential},body:JSON.stringify(body)});
  const call=async (scope,url,body,credential)=>{
    let value;
    for await(const item of scopedReasoningStream(scope,async function*(){yield await (await post(url,body,credential)).text();}))value=item;
    return value;
  };
  try {
    installReasoningReplayFetch();
    setNoCacheControlBases(['https://relay.example/anthropic']);
    assert.equal(await call(options,deepseek,{model:'deepseek-chat',messages:[]}),reply,'wrapper preserves original response bytes');
    await call({...options,sessionId:'other'},deepseek,body());
    await call({...options,model:'another'},deepseek,body());
    await call({...options,provider:'other'},deepseek,body());
    await call(options,'https://other.example/chat/completions',body());
    await call(options,deepseek,body(),'rotated');
    await call({...options,purpose:'auxiliary'},deepseek,body());
    await post(deepseek,body());
    for(const req of seen.slice(1))assert.equal(req.body.messages[0].reasoning_content,undefined);
    await call(options,deepseek,body());
    assert.equal(seen.at(-1).body.messages[0].reasoning_content,'R');
    await post('https://relay.example/anthropic/v1/messages',{system:'S',messages:[]});
    assert.equal(JSON.stringify(seen.at(-1).body).includes('cache_control'),false);
    assert.equal(replayStats.byFamily.deepseek.restored,1);
  } finally { globalThis.fetch = original; }
});

test('the replay cache skips ambiguous identifiers and no longer matches a shared 400-character text prefix',()=>{
  const chunk=(id,reasoning,content='')=>({choices:[{index:0,message:{reasoning_content:reasoning,content,tool_calls:id?[{id}]:[]}}]});
  for(const value of [chunk('same','first'),chunk('same','second'),chunk(null,'long','a'.repeat(400)+'x')]){
    const recorder=new ReplyRecorder('deepseek');
    recorder.absorb(value);recorder.commit();
  }
  const body={messages:[
    {role:'assistant',tool_calls:[{id:'same'}]},
    {role:'assistant',content:'a'.repeat(400)+'y'},
    {role:'assistant',content:'a'.repeat(400)+'x'},
  ]};
  assert.equal(restoreReasoning('deepseek',body),1);
  assert.equal(body.messages[0].reasoning_content,undefined);
  assert.equal(body.messages[1].reasoning_content,undefined);
  assert.equal(body.messages[2].reasoning_content,'long');
});

test('native Gemini keeps per-part signatures distinct without signing unrelated text',()=>{
  const recorder=new ReplyRecorder('gemini-native');
  recorder.absorb({candidates:[{content:{parts:[
    {text:'reason',thought:true,thoughtSignature:'SIGN_THOUGHT'},
    {text:'answer',thoughtSignature:'SIGN_ANSWER'},
    {functionCall:{name:'read',id:'first',args:{b:2,a:1}},thoughtSignature:'SIGN_FIRST'},
    {functionCall:{name:'read',id:'second',args:{a:1,b:2}},thoughtSignature:'SIGN_SECOND'},
  ]}}]});
  recorder.commit();
  const parts=[
    {text:'reason',thought:true},{text:'reason'},{text:'answer'},
    {functionCall:{name:'read',id:'first',args:{a:1,b:2}}},
    {functionCall:{name:'read',id:'second',args:{b:2,a:1}}},
    {functionCall:{name:'read',id:'third',args:{a:1,b:2}}},
  ];
  assert.equal(restoreReasoning('gemini-native',{contents:[{role:'model',parts}]}),4);
  assert.deepEqual(parts.map(p=>p.thoughtSignature),['SIGN_THOUGHT',undefined,'SIGN_ANSWER','SIGN_FIRST','SIGN_SECOND',undefined]);
});

test('the replay store evicts old large entries instead of crowding out Android memory',()=>{
  for(let i=0;i<50;i++){
    const recorder=new ReplyRecorder('deepseek');
    recorder.absorb({choices:[{message:{reasoning_content:'r'.repeat(100_000),tool_calls:[{id:'tool_'+i}]}}]});
    recorder.commit();
  }
  assert.ok(replayStoreSize()<=41);
  const body={messages:[{role:'assistant',tool_calls:[{id:'tool_0'}]},{role:'assistant',tool_calls:[{id:'tool_49'}]}]};
  assert.equal(restoreReasoning('deepseek',body),1);
  assert.equal(body.messages[0].reasoning_content,undefined);
  assert.equal(body.messages[1].reasoning_content.length,100_000);
});
