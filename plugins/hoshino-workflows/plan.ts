export type Json = null | boolean | number | string | Json[] | { [key: string]: Json };
export type Args = { [key: string]: Json };
export type Workflow = { id: string; title: string; steps: { id: string; tool: string; args: Args }[] };

const idPattern = /^[a-z][a-z0-9_-]{0,39}$/;
const valuePattern = /^\$\{(input|[a-z][a-z0-9_-]{0,39})\.([a-zA-Z0-9_-]+(?:\.[a-zA-Z0-9_-]+)*)\}$/;
const reserved = new Set(['__proto__', 'constructor', 'prototype']);
const allowed = new Set([
  'phone_observe','phone_query','phone_extract','phone_do_steps','phone_launch_app',
  'phone_device_status','phone_view','phone_intent','phone_data','tracker_list','tracker_read','tracker_record','mcp_resources','mcp_wake','mcp_health','virtual_screen_push_frame',
]);
export const knownTarget = (name: string) => allowed.has(name) || (/^(?:mcp|connector)__[a-z0-9_]+__[A-Za-z0-9_-]+$/.test(name) && name.length<=64);
export function record(value: unknown): value is Args {
  return value !== null && typeof value === 'object' && !Array.isArray(value);
}

function mapValue(value: Json, visit: (value: string) => Json, depth = 0): Json {
  if (depth > 12) throw Error('参数嵌套过深');
  if (typeof value === 'string') return visit(value);
  if (Array.isArray(value)) return value.map(item => mapValue(item, visit, depth + 1));
  if (!record(value)) return value;
  return Object.fromEntries(Object.entries(value).map(([key, item]) => {
    if (reserved.has(key) || /^(authorization|cookie|password|secret|api[_-]?key|(?:access|refresh)[_-]?token)$/i.test(key)) {
      throw Error('流程参数不能保存登录信息或密钥');
    }
    return [key, mapValue(item, visit, depth + 1)];
  }));
}

export function validateWorkflow(value: unknown): Workflow {
  if (!record(value) || Buffer.byteLength(JSON.stringify(value)) > 24000) throw Error('流程格式无效或超出大小限制');
  const {id, title, steps} = value;
  if (typeof id !== 'string' || !idPattern.test(id) || typeof title !== 'string' || !title.trim() || title.length > 80 ||
      !Array.isArray(steps) || steps.length < 1 || steps.length > 8) throw Error('请提供流程名、有效编号和 1 至 8 个步骤');
  const previous = new Set(['input']);
  const clean: Workflow['steps'] = [];
  for (const step of steps) {
    if (!record(step) || typeof step.id !== 'string' || !idPattern.test(step.id) || previous.has(step.id) ||
        typeof step.tool !== 'string' || !knownTarget(step.tool) || !record(step.args)) throw Error('步骤编号、工具或参数无效');
    mapValue(step.args, text => {
      if (/\bsk-[A-Za-z0-9_-]{10,}|Bearer\s+\S+/i.test(text)) throw Error('请移除密钥并使用服务器已有的凭据设置');
      const match = valuePattern.exec(text);
      if (text.startsWith('${') && (!match || !previous.has(match[1]!) || match[2]!.split('.').some(key => reserved.has(key)))) {
        throw Error('参数只能引用输入或已完成的上游步骤');
      }
      return text;
    });
    clean.push({id:step.id, tool:step.tool, args:step.args});
    previous.add(step.id);
  }
  return {id,title:title.trim(),steps:clean};
}

export async function executeWorkflow(
  workflow: Workflow, input: Args, signal: AbortSignal,
  invoke: (tool: string, args: Args) => Promise<{ok: boolean; value?: Json}>,
) {
  if (Buffer.byteLength(JSON.stringify(input)) > 24000) throw Error('流程输入过长');
  const outputs = new Map<string, Json>([['input', input]]);
  const steps: {id: string; tool: string; ok: boolean}[] = [];
  for (const step of workflow.steps) {
    signal.throwIfAborted();
    const args = mapValue(step.args, text => {
      const match = valuePattern.exec(text);
      if (!match) return text;
      let value = outputs.get(match[1]!);
      for (const key of match[2]!.split('.')) {
        if (value === null || typeof value !== 'object' || !Object.hasOwn(value, key)) throw Error('找不到步骤需要的输入');
        value = Object.getOwnPropertyDescriptor(value, key)?.value;
      }
      if (value === undefined) throw Error('找不到步骤需要的输入');
      return value;
    }) as Args;
    if ((step.tool === 'phone_data' && args.op !== 'calendar_add') ||
        (step.tool === 'phone_intent' && args.op !== 'calendar_event' && args.op !== 'sms' && args.op !== 'email')) {
      throw Error('流程只允许创建日历事件或打开短信、邮件草稿');
    }
    const result = await invoke(step.tool, args);
    steps.push({id:step.id, tool:step.tool, ok:result.ok});
    if (!result.ok) return {ok:false,steps};
    let value = result.value ?? null;
    if (typeof value === 'string') {
      const text = value;
      try {
        value = JSON.parse(text) as Json;
      } catch {
        const separator = step.tool.startsWith('phone_') ? text.indexOf('\n') : -1;
        try {
          if (separator < 0) throw Error('plain text');
          const header = JSON.parse(text.slice(0, separator)) as Json;
          value = record(header) ? {...header, screen:text.slice(separator + 1)} : {text};
        } catch { value = {text}; }
      }
    }
    if (record(value) && (value.ok === false || Boolean(value.needs_user) || Boolean(value.chooser) ||
        value.stopped_at != null || typeof value.error === 'string')) {
      steps[steps.length-1]!.ok = false;
      return {ok:false,steps};
    }
    if (Buffer.byteLength(JSON.stringify(value)) > 100_000) throw Error('工具返回的数据过大，请缩小这个步骤的输出');
    outputs.set(step.id,value);
  }
  return {ok:true,steps,result:outputs.get(workflow.steps.at(-1)!.id)};
}
