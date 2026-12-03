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
    step('record', 'tracker_record', {value:'${lookup.count}', words:['${lookup.items.0.name}']}),
  ]);
  const calls = [];
  const result = await executeWorkflow(workflow, {query:'flowers'}, signal(), async (tool, args) => {
    calls.push({tool,args});
    return tool.startsWith('mcp__') ? {ok:true,value:'{"count":5,"items":[{"name":"iris"}]}'} : {ok:true,value:{ok:true}};
  });
  assert.deepEqual(calls, [
    {tool:'mcp__demo__lookup',args:{query:'flowers'}},
    {tool:'tracker_record',args:{value:5,words:['iris']}},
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
