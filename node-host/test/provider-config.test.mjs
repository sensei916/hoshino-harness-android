import { test } from 'node:test';
import assert from 'node:assert/strict';
import { providerBaseURL } from '../dist/plugins/android-api/provider-config.js';

test('native Anthropic and OpenAI SDK endpoint normalization', () => {
  assert.equal(providerBaseURL('anthropic','https://relay.example/api/v1/messages/'),'https://relay.example/api');
  assert.equal(providerBaseURL('anthropic','https://relay.example/v1'),'https://relay.example');
  assert.equal(providerBaseURL('openai-compatible','https://relay.example/v1/chat/completions'),'https://relay.example/v1');
  assert.equal(providerBaseURL('openai-compatible','http://127.0.0.1:11434/'),'http://127.0.0.1:11434/v1');
});

test('native Gemini normalizes API roots, not OpenAI-compatible routes or credential-bearing URLs', () => {
  assert.equal(providerBaseURL('gemini-native','https://gemini.example'), 'https://gemini.example/v1beta');
  assert.equal(providerBaseURL('gemini-native','https://relay.example/api/v1beta/models/'), 'https://relay.example/api/v1beta');
  assert.equal(providerBaseURL('gemini-native','https://relay.example/api/v1/models/gemini-fixture:streamGenerateContent/'), 'https://relay.example/api/v1');
  assert.throws(() => providerBaseURL('gemini-native','https://relay.example/v1beta/openai'));
  assert.throws(() => providerBaseURL('gemini-native','https://relay.example/v1beta?key=test'));
  assert.throws(() => providerBaseURL('gemini-native','ftp://relay.example/v1beta'));
});

test('native Gemini routes to Google GenerateContent only; compatible routes do not migrate', async () => {
  const {buildProviderRoutes} = await import('../dist/plugins/android-api/routes.js');
  const native = { id:'google', type:'gemini-native', apiKey:'KEY_TEST', baseURL:'https://relay.example', models:['gemini-2.5-flash'],
    metadata: { models:[{id:'gemini-2.5-flash',vision:true,reasoning:true,maxOutput:8000,contextLength:90000,webSearchMode:'on'}] } };
  const compat = {...native,id:'gemini',type:'openai-compatible',baseURL:'https://relay.example/v1beta/openai'};
  const {map,search} = buildProviderRoutes([native,compat]);
  assert.equal(map.google.api,undefined, 'pinned DSH resolves the installed google catalog API');
  assert.equal(map.google.baseURL,'https://relay.example/v1beta');
  assert.deepEqual(map.google.models[0].input,['text','image']);
  assert.equal(map.google.models[0].maxTokens,8000);
  assert.equal(map.google.models[0].contextWindow,90000);
  assert.ok(map.google.models[0].reasoningEfforts);
  assert.equal(map.gemini.api,'openai-completions');
  assert.deepEqual(search.map(route=>route.provider),['gemini']);
  assert.throws(() => buildProviderRoutes([{...native,models:['models/gemini-2.5-flash']}]));
});
