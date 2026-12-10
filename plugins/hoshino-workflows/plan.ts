export type Json = null | boolean | number | string | Json[] | { [key: string]: Json };
export type Args = { [key: string]: Json };
export type Workflow = { id: string; title: string; steps: { id: string; tool: string; args: Args }[] };

const idPattern = /^[a-z][a-z0-9_-]{0,39}$/;
const valuePattern = /^\$\{(input|[a-z][a-z0-9_-]{0,39})\.([a-zA-Z0-9_-]+(?:\.[a-zA-Z0-9_-]+)*)\}$/;
const packagePattern = /^[a-zA-Z][a-zA-Z0-9_]*(?:\.[a-zA-Z][a-zA-Z0-9_]*)+$/;
const secretText = /\bsk-[A-Za-z0-9_-]{10,}|Bearer\s+\S+/i;
const reserved = new Set(['__proto__', 'constructor', 'prototype']);
export const capabilityGroups = {
  屏幕: ['phone_observe','phone_query','phone_extract','phone_do_steps','phone_launch_app','phone_view','virtual_screen_push_frame'],
  连接器: ['mcp_resources','mcp_wake','mcp_health'],
  设备: ['get_device_info','phone_status','phone_device_status','phone_apps','phone_intent','phone_data'],
  文件与预览: ['file_fingerprint','inspect_render','deliver_file'],
  本地记录: ['tracker_list','tracker_read','tracker_record'],
} as const;
const allowed = new Set<string>(Object.values(capabilityGroups).flat());
export const knownTarget = (name: string) => allowed.has(name) || (/^(?:mcp|connector)__[a-z0-9_]+__[A-Za-z0-9_-]+$/.test(name) && name.length<=64);

type ArtifactRef = { kind: 'workspace-file'; path: string; sha256?: string };
function workspaceFileRef(path: Json | undefined, hash?: Json): ArtifactRef | undefined {
  // Metadata only. The receiving tool still checks the actual workspace path and performs its usual approval.
  if (typeof path !== 'string' || !path || path.length > 1024 || /[\u0000-\u001f]/.test(path)) return;
  return { kind: 'workspace-file', path, ...(typeof hash === 'string' && /^[a-f0-9]{64}$/i.test(hash) ? { sha256: hash } : {}) };
}

/** Workflow-only metadata; the ordinary tool results and native schemas do not change. */
function attachRefs(tool: string, args: Args, value: Json): Json | undefined {
  if (tool === 'get_device_info') {
    if (!record(value) || typeof value.battery !== 'number' || !Number.isInteger(value.battery) ||
        value.battery < 0 || value.battery > 100) return;
    return { ...value, sample: {kind:'device-battery', percent:value.battery} };
  }
  if (tool === 'phone_apps') {
    if (!record(value) || typeof value.total !== 'number' || !Number.isSafeInteger(value.total) ||
        !Array.isArray(value.apps) || value.shown !== value.apps.length || value.total < value.apps.length) return;
    const {selected: _untrustedSelection, ...inventory} = value;
    const item = value.apps[0];
    if (value.total !== 1 || value.apps.length !== 1 || !record(item)) return inventory;
    if (typeof item.package !== 'string' || !packagePattern.test(item.package) || typeof item.label !== 'string' ||
        !Array.isArray(item.state) || !item.state.every(state=>typeof state === 'string')) return;
    // Empty state means enabled; auto_freeze is only membership in the list, not a disable state.
    if (item.package !== args.query || item.state.some(state=>state!=='auto_freeze')) return inventory;
    return {...inventory, selected:{kind:'android-app',package:item.package,label:item.label}};
  }
  if (tool === 'phone_launch_app') {
    if (!record(value) || value.ok !== true || value.completed !== true || !Array.isArray(value.results) ||
        value.results.length !== 1 || !record(value.results[0]) || value.results[0].ok !== true) return;
    const requested = record(args.expect) ? args.expect.app : undefined;
    if (typeof requested === 'string' && value.app !== requested) return;
    return value;
  }
  if (tool === 'phone_intent') {
    if (!record(value) || value.ok !== true || value.op !== args.op) return;
    // Android only confirms that it opened the target activity. It cannot confirm a send/save.
    return { ...value, handoff: {kind:'native-draft', operation:args.op!, awaitingUser:true} };
  }
  if (tool === 'tracker_record') {
    if (!record(value) || value.saved !== true || typeof value.id !== 'string' || !value.id ||
        typeof args.id !== 'string' || !args.id) return;
    return { ...value, receipt: {kind:'local-tracker-entry', trackerId:args.id, entryId:value.id} };
  }

  if (!record(value)) return value;
  if (tool === 'file_fingerprint') {
    const ref = workspaceFileRef(value.path, value.sha256);
    if (ref?.sha256) return { ...value, artifact: ref };
  }
  if (tool === 'inspect_render') {
    const withFrame = (view: Args): Args => {
      const ref = workspaceFileRef(view.screenshot);
      return ref ? { ...view, artifact: ref } : view;
    };
    if (!record(value.views)) return withFrame(value);
    const views: Args = { ...value.views };
    for (const name of ['phone','desktop']) if (record(views[name])) views[name] = withFrame(views[name]);
    return { ...value, views };
  }
  return value;
}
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
    if (step.tool === 'phone_intent' && clean.length !== steps.length - 1) {
      throw Error('打开短信、邮件或日历草稿必须是流程的最后一步');
    }
    const args = mapValue(step.args, text => {
      if (secretText.test(text)) throw Error('请移除密钥并使用服务器已有的凭据设置');
      const match = valuePattern.exec(text);
      if (text.startsWith('${') && (!match || !previous.has(match[1]!) || match[2]!.split('.').some(key => reserved.has(key)))) {
        throw Error('参数只能引用输入或已完成的上游步骤');
      }
      return text;
    });
    clean.push({id:step.id, tool:step.tool, args:args as Args});
    previous.add(step.id);
  }
  return {id,title:title.trim(),steps:clean};
}

export async function executeWorkflow(
  workflow: Workflow, input: Args, signal: AbortSignal,
  invoke: (tool: string, args: Args) => Promise<{ok: boolean; value?: Json}>,
) {
  const plan = validateWorkflow(workflow);
  if (Buffer.byteLength(JSON.stringify(input)) > 24000) throw Error('流程输入过长');
  const outputs = new Map<string, Json>([['input', input]]);
  const steps: {id: string; tool: string; ok: boolean}[] = [];
  for (const step of plan.steps) {
    signal.throwIfAborted();
    const resolved = mapValue(step.args, text => {
      const match = valuePattern.exec(text);
      if (!match) return text;
      let value = outputs.get(match[1]!);
      for (const key of match[2]!.split('.')) {
        if (value === null || typeof value !== 'object' || !Object.hasOwn(value, key)) throw Error('找不到步骤需要的输入');
        value = Object.getOwnPropertyDescriptor(value, key)?.value;
      }
      if (value === undefined) throw Error('找不到步骤需要的输入');
      return value;
    });
    // A whole-object reference may introduce keys that were absent from the saved template.
    const args = mapValue(resolved, text => {
      if (secretText.test(text)) throw Error('步骤输入包含登录信息或密钥，请通过服务器的凭据设置使用');
      return text;
    }) as Args;
    if (Buffer.byteLength(JSON.stringify(args)) > 100_000) throw Error('步骤输入过大，请缩小上一步传回的数据');
    if ((step.tool === 'phone_data' && args.op !== 'calendar_add') ||
        (step.tool === 'phone_intent' && args.op !== 'calendar_event' && args.op !== 'sms' && args.op !== 'email')) {
      throw Error('流程只允许创建日历事件或打开短信、邮件草稿');
    }
    if (step.tool === 'tracker_record' &&
        (typeof args.id !== 'string' || !args.id.trim() || typeof args.value !== 'number' ||
         !Number.isFinite(args.value) || args.value <= 0 || args.value > 1e9)) {
      steps.push({id:step.id,tool:step.tool,ok:false});
      return {ok:false,steps};
    }
    if (step.tool === 'inspect_render' && args.deliver_preview === undefined) args.deliver_preview = false;
    const result = await invoke(step.tool, args);
    signal.throwIfAborted();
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
        value.stopped_at != null || (step.tool.startsWith('phone_') && value.secure === true) || (step.tool.startsWith('connector__') && value.truncated === true) || typeof value.error === 'string')) {
      steps[steps.length-1]!.ok = false;
      return {ok:false,steps};
    }
    const linked = attachRefs(step.tool, args, value);
    if (linked === undefined) {
      // The callback may already have performed its action. Do not continue or retry on an unconfirmed receipt.
      steps[steps.length-1]!.ok = false;
      return {ok:false,steps};
    }
    if (Buffer.byteLength(JSON.stringify(linked)) > 100_000) throw Error('工具返回的数据过大，请缩小这个步骤的输出');
    outputs.set(step.id,linked);
  }
  return {ok:true,steps,result:outputs.get(plan.steps.at(-1)!.id)};
}
