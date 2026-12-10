import {test} from 'node:test';
import assert from 'node:assert/strict';
import {executeWorkflow, validateWorkflow} from '../dist/plugins/hoshino-workflows/plan.js';
import {previewFrame} from '../dist/plugins/hoshino-mcp/viewport.js';
import {parseStepScript} from '../dist/plugins/android-phone/steps.js';

const plan = steps => validateWorkflow({id:'chain', title:'Test chain', steps});
const signal = () => new AbortController().signal;
const step = (id, tool, args = {}) => ({id, tool, args});

test('a workflow forwards typed input and previous outputs to MCP and native tools', async () => {
  const workflow = plan([
    step('lookup', 'mcp__demo__lookup', {query:'${input.query}'}),
    step('record', 'tracker_record', {id:'tracker',value:'${lookup.count}', words:['${lookup.items.0.name}']}),
  ]);
  const calls = [];
  const result = await executeWorkflow(workflow, {query:'flowers'}, signal(), async (tool, args) => {
    calls.push({tool,args});
    return tool.startsWith('mcp__') ? {ok:true,value:'{"count":5,"items":[{"name":"iris"}]}'} : {ok:true,value:{saved:true,id:'entry'}};
  });
  assert.deepEqual(calls, [
    {tool:'mcp__demo__lookup',args:{query:'flowers'}},
    {tool:'tracker_record',args:{id:'tracker',value:5,words:['iris']}},
  ]);
  assert.deepEqual(result.steps.map(row => row.ok), [true,true]);
});

test('invalid targets, future outputs and credentials cannot be saved', () => {
  for (const invalid of [
    step('a', 'bash'),
    step('a', 'm3_workflow_run'),
    step('input', 'phone_observe'),
    step('a', 'phone_observe', {value:'${later.text}'}),
    step('a', 'phone_observe', {value:'${input.__proto__}'}),
    step('a', 'phone_observe', {value:[{password:'fixture'}]}),
    step('a', 'phone_observe', JSON.parse('{"constructor":"bad"}')),
  ]) assert.throws(() => plan([invalid]));
});

test('failed, denied and handed-off steps never start later steps', async () => {
  const workflow = plan([step('first','phone_do_steps'),step('next','tracker_record')]);
  for (const failure of [
    {ok:false},
    {ok:true,value:'{"ok":false,"stopped_at":0}\n[e1] visible text'},
    {ok:true,value:'{"ok":true,"needs_user":true}\n[e1] handoff'},
    {ok:true,value:{ok:true,chooser:true}},
    {ok:true,value:'{"ok":true,"secure":true}\nprotected screen'},
  ]) {
    const calls = [];
    const result = await executeWorkflow(workflow, {}, signal(), async tool => (calls.push(tool), failure));
    assert.equal(result.ok,false);
    assert.deepEqual(calls,['phone_do_steps']);
    assert.equal(result.steps[0].ok,false);
  }
});

test('cancellation between steps prevents the second invocation', async () => {
  const abort = new AbortController();
  const workflow = plan([step('first','phone_observe'),step('second','tracker_record')]);
  const calls = [];
  await assert.rejects(executeWorkflow(workflow, {}, abort.signal, async tool => {
    calls.push(tool);
    abort.abort();
    return {ok:true};
  }), {name:'AbortError'});
  assert.deepEqual(calls,['phone_observe']);
});

test('viewport accepts bounded images and text and rejects SVG/oversized images', () => {
  assert.deepEqual(previewFrame([{type:'resource',resource:{mimeType:'image/png',blob:'AA=='}}]),
    {kind:'image',mime:'image/png',data:'AA=='});
  assert.equal(previewFrame([{type:'image',mimeType:'image/svg+xml',data:'AA=='}]),undefined);
  assert.deepEqual(previewFrame([{type:'image',mimeType:'image/png',data:'A'.repeat(1_400_001)},{type:'text',text:'status'}]),
    {kind:'text',text:'status'});
  assert.equal(previewFrame([{type:'text',text:'a'.repeat(24001)}]).text.length,24000);
});

test('short phone syntax uses the same validated step list', () => {
  assert.deepEqual(parseStepScript('  tap {"ref":"e1"} \n type {"text":"hello"}\nback'),
    [{action:'tap',ref:'e1'},{action:'type',text:'hello'},{action:'back'}]);
  assert.throws(() => parseStepScript('execute {"command":"bad"}'), /unknown action/);
  assert.throws(() => parseStepScript('tap {"action":"back"}'), /JSON object/);
  assert.throws(() => parseStepScript('back\n'.repeat(21)), /1\.\.20/);
});

test('the workflow snapshots validated inputs and revalidates stored plans at runtime', async () => {
  const raw = { id:'chain', title:'Example', steps: [step('first','phone_observe',{options:{size:12}})] };
  const workflow = validateWorkflow(raw);
  raw.steps[0].args.options.size = 999;
  await executeWorkflow(workflow, {}, signal(), async (_tool,args) => {
    assert.equal(args.options.size, 12);
    return {ok:true};
  });
  workflow.steps[0].tool='bash';
  await assert.rejects(executeWorkflow(workflow, {}, signal(), async () => assert.fail('unapproved tool dispatched')), /步骤编号、工具或参数无效/);
});

test('resolved objects cannot forward secret keys to a later workflow step', async () => {
  const workflow = plan([step('first','phone_observe'),step('second','tracker_record',{meta:'${first.item}'})]);
  const calls = [];
  await assert.rejects(executeWorkflow(workflow, {}, signal(), async tool => {
    calls.push(tool);
    return {ok:true,value:{item:{nested:{password:'fixture'}}}};
  }), /登录信息或密钥/);
  assert.deepEqual(calls,['phone_observe']);
});

test('a cancel while the final step is returning is never reported as a completed run', async () => {
  const abort = new AbortController();
  await assert.rejects(executeWorkflow(plan([step('first','phone_observe')]), {}, abort.signal, async () => {
    abort.abort();
    return {ok:true,value:{ok:true}};
  }), {name:'AbortError'});
});

test('a file fingerprint, responsive inspector, and delivery share typed local references', async () => {
  const fingerprint = 'b'.repeat(64);
  const workflow=plan([
    step('file','file_fingerprint',{file_path:'${input.path}'}),
    step('check','inspect_render',{path:'${file.artifact.path}',responsive:true}),
    step('hand_back','deliver_file',{path:'${check.views.phone.artifact.path}',name:'Mobile.png'}),
  ]);
  const calls = [];
  const outputs = [
    {path:'demo.html',sha256:fingerprint},
    {views:{phone:{screenshot:'/root/workspace/web-captures/mobile.png'},desktop:{screenshot:'/root/workspace/web-captures/wide.png'}}},
    {ok:true},
  ];
  const result=await executeWorkflow(workflow,{path:'demo.html'},signal(),async (tool,args)=>{
    calls.push([tool,args]);
    return {ok:true,value:JSON.stringify(outputs[calls.length-1])};
  });
  assert.equal(result.ok,true);
  assert.deepEqual(calls, [
    ['file_fingerprint',{file_path:'demo.html'}],
    ['inspect_render',{path:'demo.html',responsive:true,deliver_preview:false}],
    ['deliver_file',{path:'/root/workspace/web-captures/mobile.png',name:'Mobile.png'}],
  ]);
});

test('battery readings and workbench receipts are typed and stop the workflow when unconfirmed', async () => {
  const workflow = plan([
    step('device','get_device_info'),
    step('record','tracker_record',{id:'${input.trackerId}',value:'${device.sample.percent}'}),
    step('summary','tracker_read',{id:'${record.receipt.trackerId}'}),
  ]);
  for (const [battery, receipt, expectedCalls] of [
    [-1, {saved:true,id:'entry'},1],
    [101, {saved:true,id:'entry'},1],
    [65, {id:'unconfirmed'},2],
    [65, {saved:true,id:'entry'},3],
  ]) {
    const calls = [];
    const result = await executeWorkflow(workflow,{trackerId:'chosen-tracker'},signal(),async (tool,args)=>{
      calls.push([tool,args]);
      const value = tool==='get_device_info' ? {battery} : tool==='tracker_record' ? receipt : {days:[],recent:[]};
      return {ok:true,value};
    });
    assert.equal(result.ok,expectedCalls===3);
    assert.equal(calls.length,expectedCalls);
    if (expectedCalls>1) assert.deepEqual(calls[1],['tracker_record',{id:'chosen-tracker',value:65}]);
    if (expectedCalls===3) assert.deepEqual(calls[2],['tracker_read',{id:'chosen-tracker'}]);
  }
});

test('native draft is terminal and the receipt does not claim it was sent or saved', async () => {
  const args={op:'sms',number:'123456',text:'Draft only'};
  assert.throws(()=> plan([step('draft','phone_intent',args),step('next','phone_do_steps')]),/最后一步/);
  const workflow=plan([step('draft','phone_intent',args)]);
  const invoke=async()=>({ok:true,value:{ok:true,op:'sms'}});
  assert.deepEqual((await executeWorkflow(workflow,{},signal(),invoke)).result, {
    ok:true,op:'sms',handoff:{kind:'native-draft',operation:'sms',awaitingUser:true},
  });
  const mismatch=await executeWorkflow(workflow,{},signal(),async()=>({ok:true,value:{ok:true,op:'email'}}));
  assert.deepEqual(mismatch,{ok:false,steps:[{id:'draft',tool:'phone_intent',ok:false}]});
});

test('workflow validates resolved tracker quantity before the approval/tool boundary', async () => {
  const workflow=plan([step('record','tracker_record',{id:'tracker',value:'${input.quantity}'})]);
  for(const quantity of [0,-1,1e9+1,'72',null]) {
    const result=await executeWorkflow(workflow,{quantity},signal(),async()=>assert.fail('invalid write reached approval'));
    assert.equal(result.ok,false);
  }
});
