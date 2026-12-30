// 287: GPT speed adaptation tests (wire boundary, prompt-cache stability, epoch folding, Turn-1 prompt delivery).

import { test } from 'node:test';
import assert from 'node:assert/strict';
import { once } from 'node:events';
import { adaptGptReasoning, gptFastStats, gradeImageDetail, isCleanPhoneContinuation,
  isCleanPhoneToolResult, resetGptFastState } from '../dist/plugins/android-api/gpt-fast.js';

export const listen = async server => { server.listen(0, '127.0.0.1'); await once(server, 'listening'); return server.address().port; };
export const phoneTools = [
  { type: 'function', name: 'phone_observe', parameters: { type: 'object', properties: {} } },
  { type: 'function', name: 'phone_do_steps', parameters: { type: 'object', properties: {} } },
];
export const richUpdateScreen = [
  '{"ok":true,"completed":true,"results":[{"i":0,"step":"tap e5","ok":true}],"effect":"done","tree_blind":false,"actionable_nodes":14,"unchanged_actions":0,"observation_id":"obs-2"}',
  'screen com.tencent.mm update: +3 -1 ~2, 12 unchanged (refs still valid)',
  '+ e21 input "搜索" @500,120 input focused',
  '+ e22 btn "联系人" @200,260 click',
  '+ e23 btn "聊天记录" @500,260 click',
  '~ e5 btn "取消" @910,120 click',
].join('\n');

test('isCleanPhoneToolResult distinguishes normal ScreenDiff updates from truly unchanged/stalled screens', () => {
  // CRITICAL regression: ScreenDiff.render() emits ", 12 unchanged (refs still valid)" on normal updates!
  assert.equal(isCleanPhoneToolResult(richUpdateScreen), true);
  assert.equal(isCleanPhoneToolResult('{"ok":true,"app":"com.tencent.mm"}\nscreen com.tencent.mm unchanged (15 items, refs still valid)'), false);
  assert.equal(isCleanPhoneToolResult('{"ok":false,"error":"tap failed"}'), false);
  assert.equal(isCleanPhoneToolResult('{"ok":true,"effect":"no_effect"}'), false);
  assert.equal(isCleanPhoneToolResult('{"ok":true,"tree_blind":true}'), false);
  assert.equal(isCleanPhoneToolResult('{"ok":true,"needs_user":{"reason":"captcha"}}'), false);
  assert.equal(isCleanPhoneToolResult('{"ok":true,"unchanged_actions":1}'), false);
  assert.equal(isCleanPhoneToolResult('Error: no_focus: tap the field first'), false);
});

test('adaptGptReasoning: keeps full effort on step 1 & recovery, steps down clean phone continuations and strips summary', () => {
  resetGptFastState();
  // Step 1 (right after user message): planning step -> keep medium + summary.
  const step1 = {
    model: 'gpt-6.1-terra',
    tools: phoneTools,
    reasoning: { effort: 'medium', summary: 'auto' },
    input: [{ role: 'user', content: [{ type: 'input_text', text: '打开微信给张三发你好' }] }],
  };
  assert.equal(isCleanPhoneContinuation('responses', step1), false);
  assert.equal(adaptGptReasoning('responses', step1), false);
  assert.deepEqual(step1.reasoning, { effort: 'medium', summary: 'auto' });

  // Step 2 (clean phone diff output): downgrade medium -> low & drop summary.
  const step2 = {
    model: 'gpt-6.3-astra',
    tools: phoneTools,
    reasoning: { effort: 'high', summary: 'auto' },
    input: [
      { role: 'user', content: [{ type: 'input_text', text: '打开微信' }] },
      { type: 'function_call', call_id: 'c1', name: 'phone_do_steps', arguments: '{}' },
      { type: 'function_call_output', call_id: 'c1', output: richUpdateScreen },
    ],
  };
  assert.equal(adaptGptReasoning('responses', step2), true);
  assert.deepEqual(step2.reasoning, { effort: 'low' });
  assert.equal(gptFastStats.reasoningDowngraded, 1);
  assert.equal(gptFastStats.summaryStripped, 1);

  // Already at low effort with summary='auto': still strips summary on clean mechanical step.
  const alreadyLow = {
    model: 'gpt-6.1-terra',
    tools: phoneTools,
    reasoning: { effort: 'low', summary: 'auto' },
    input: step2.input,
  };
  assert.equal(adaptGptReasoning('responses', alreadyLow), true);
  assert.deepEqual(alreadyLow.reasoning, { effort: 'low' });
  assert.equal(gptFastStats.summaryStripped, 2);

  // Recovery step (no_effect): keep full user effort!
  const recovery = {
    model: 'gpt-6.1-terra',
    tools: phoneTools,
    reasoning: { effort: 'high', summary: 'auto' },
    input: [
      { role: 'user', content: [{ type: 'input_text', text: '打开微信' }] },
      { type: 'function_call', call_id: 'c1', name: 'phone_do_steps', arguments: '{}' },
      { type: 'function_call_output', call_id: 'c1', output: '{"ok":true,"effect":"no_effect"}\nscreen com.tencent.mm unchanged (10 items, refs still valid)' },
    ],
  };
  assert.equal(adaptGptReasoning('responses', recovery), false);
  assert.deepEqual(recovery.reasoning, { effort: 'high', summary: 'auto' });

  // Chat Completions reasoning_effort downgrade on GPT-6.x, never touching non-GPT models.
  const chatReq = {
    model: 'openai/gpt-6.1-sol',
    tools: [{ type: 'function', function: { name: 'phone_do_steps' } }],
    reasoning_effort: 'medium',
    messages: [
      { role: 'user', content: '打开设置' },
      { role: 'assistant', tool_calls: [{ id: 'tc1', type: 'function', function: { name: 'phone_do_steps', arguments: '{}' } }] },
      { role: 'tool', tool_call_id: 'tc1', content: richUpdateScreen },
    ],
  };
  assert.equal(adaptGptReasoning('chat', chatReq), true);
  assert.equal(chatReq.reasoning_effort, 'low');

  // 288: protocol-first — non-GPT models and arbitrary aliases with reasoning_effort also step down on clean mechanical steps.
  const nonGpt = { ...chatReq, model: 'deepseek-reasoner', reasoning_effort: 'high' };
  assert.equal(adaptGptReasoning('chat', nonGpt), true);
  assert.equal(nonGpt.reasoning_effort, 'low');
});

test('gradeImageDetail sets detail=low only when same tool output already carries a rich native UI tree', () => {
  resetGptFastState();
  const req = {
    model: 'gpt-6.1-terra',
    input: [
      {
        type: 'function_call_output',
        call_id: 'c1',
        output: [
          { type: 'input_text', text: richUpdateScreen },
          { type: 'input_image', detail: 'auto', image_url: 'data:image/jpeg;base64,AAA' },
        ],
      },
      {
        type: 'function_call_output',
        call_id: 'c2',
        output: [
          { type: 'input_text', text: '{"ok":true,"ocr":true,"actionable_nodes":1}\nscreen com.game 1080x2400 · 1 items · ocr' },
          { type: 'input_image', detail: 'auto', image_url: 'data:image/jpeg;base64,BBB' },
        ],
      },
      {
        type: 'function_call_output',
        call_id: 'c3',
        output: [
          { type: 'input_text', text: '{"ok":true,"actionable_nodes":8}\nvisual_evidence={"kind":"crop","frame_seq":4}' },
          { type: 'input_image', detail: 'auto', image_url: 'data:image/jpeg;base64,CCC' },
        ],
      },
    ],
  };
  assert.equal(gradeImageDetail('responses', req), 1);
  assert.equal(req.input[0].output[1].detail, 'low');
  assert.equal(req.input[1].output[1].detail, 'auto');
  assert.equal(req.input[2].output[1].detail, 'auto');
});
