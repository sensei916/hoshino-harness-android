import { createHash } from 'node:crypto';

// ============================================================================ Schema 消毒
const NAME_OK = /^[a-zA-Z0-9_-]{1,64}$/;
const DROP_KEYS = new Set(['$schema', '$id', '$comment', 'examples', 'example', '$anchor', '$dynamicAnchor', '$vocabulary', 'deprecated', 'readOnly', 'writeOnly', 'contentMediaType', 'contentEncoding', 'unevaluatedProperties', 'unevaluatedItems', 'patternProperties', 'propertyNames', 'dependentSchemas', 'dependentRequired', 'if', 'then', 'else', 'not', 'const']);
export function safeToolName(name: string, taken: Set<string>): string {
  if (NAME_OK.test(name) && !taken.has(name)) return name;
  let base = String(name).replace(/[^a-zA-Z0-9_-]/g, '_').replace(/_+/g, '_') || 'tool';
  const hash = createHash('sha256').update(name).digest('hex').slice(0, 8);
  if (base.length > 64 || !NAME_OK.test(base) || taken.has(base)) base = `${base.slice(0, 55)}_${hash}`;
  let candidate = base; let n = 2;
  while (taken.has(candidate)) candidate = `${base.slice(0, 60)}_${n++}`;
  return candidate;
}
export type SchemaReport = { renamed: number; duplicates: number; keysDropped: number; unions: number; fixedObjects: number; refs: number };
export const emptySchemaReport = (): SchemaReport => ({ renamed: 0, duplicates: 0, keysDropped: 0, unions: 0, fixedObjects: 0, refs: 0 });
const isObj = (v: unknown): v is Record<string, any> => !!v && typeof v === 'object' && !Array.isArray(v);

export function sanitizeSchema(schema: unknown, opts: { strictGemini?: boolean } = {}, report = emptySchemaReport()): Record<string, any> {
  const root = isObj(schema) ? schema : {};
  const defs = { ...(isObj(root.$defs) ? root.$defs : {}), ...(isObj(root.definitions) ? root.definitions : {}) };
  const walk = (node: unknown, depth: number): any => {
    if (!isObj(node)) return node === true || node === undefined ? {} : node;
    if (depth > 12) { report.keysDropped++; return { type: 'string', description: '(结构过深，已简化)' }; }
    let n: Record<string, any> = { ...node };
    if (typeof n.$ref === 'string') {
      const m = /^#\/(\$defs|definitions)\/(.+)$/.exec(n.$ref); report.refs++;
      const target = m ? defs[decodeURIComponent(m[2]!)] : undefined;
      const { $ref: _r, ...rest } = n; n = { ...(isObj(target) && depth < 8 ? target : { type: 'object', properties: {} }), ...rest };
    }
    for (const k of Object.keys(n)) if (DROP_KEYS.has(k) || k === '$defs' || k === 'definitions' || (k.startsWith('x-'))) { delete n[k]; report.keysDropped++; }
    if (opts.strictGemini) { for (const k of ['additionalProperties', 'minProperties', 'maxProperties', 'default', 'title']) if (k in n) { delete n[k]; report.keysDropped++; } }
    else if ('additionalProperties' in n && typeof n.additionalProperties !== 'boolean') { delete n.additionalProperties; report.keysDropped++; }
    // allOf → 合并
    if (Array.isArray(n.allOf)) { const parts = n.allOf.map((p: any) => walk(p, depth + 1)); delete n.allOf; report.unions++; for (const p of parts) if (isObj(p)) { n = { ...p, ...n, properties: { ...(p.properties ?? {}), ...(n.properties ?? {}) }, required: [...new Set([...(p.required ?? []), ...(n.required ?? [])])] }; } }
    // anyOf / oneOf → 降级为单一 schema
    for (const key of ['anyOf', 'oneOf'] as const) {
      if (!Array.isArray(n[key])) continue;
      const branches = n[key].map((p: any) => walk(p, depth + 1)).filter((p: any) => !(isObj(p) && p.type === 'null'));
      delete n[key]; report.unions++;
      if (!branches.length) { n.type ??= 'string'; continue; }
      const objects = branches.filter((b: any) => isObj(b) && (b.type === 'object' || b.properties));
      let pick: any;
      if (objects.length === branches.length && objects.length > 1) pick = { type: 'object', properties: Object.assign({}, ...objects.map((o: any) => o.properties ?? {})) };
      else pick = branches[0];
      const others = branches.slice(1).map((b: any) => b?.type).filter(Boolean);
      n = { ...pick, ...Object.fromEntries(Object.entries(n).filter(([k]) => k !== 'type')) };
      if (others.length && objects.length !== branches.length) n.description = `${n.description ? n.description + ' ' : ''}(也可接受: ${[...new Set(others)].join('/')})`.trim();
    }
    if (Array.isArray(n.type)) { const t = n.type.filter((x: unknown) => x !== 'null'); n.type = t[0] ?? 'string'; report.unions++; }
    if (n.type === undefined && isObj(n.properties)) { n.type = 'object'; report.fixedObjects++; }
    if (n.type === 'object') {
      if (!isObj(n.properties)) { n.properties = {}; report.fixedObjects++; }
      n.properties = Object.fromEntries(Object.entries(n.properties).map(([k, v]) => [k, walk(v, depth + 1)]));
      if (Array.isArray(n.required)) { const req = n.required.filter((r: unknown) => typeof r === 'string' && r in n.properties); if (req.length !== n.required.length) report.fixedObjects++; if (req.length) n.required = [...new Set(req)]; else delete n.required; }
      else if ('required' in n) { delete n.required; report.fixedObjects++; }
    }
    if (n.type === 'array') {
      if (Array.isArray(n.items)) { n.items = n.items[0] ?? {}; report.unions++; }
      n.items = isObj(n.items) ? walk(n.items, depth + 1) : (opts.strictGemini ? { type: 'string' } : {});
    }
    if (Array.isArray(n.enum)) { n.enum = n.enum.filter((v: unknown) => v !== null); if (opts.strictGemini) n.enum = n.enum.map(String); if (!n.enum.length) delete n.enum; }
    return n;
  };
  const out = walk(root, 0);
  if (out.type !== 'object') { report.fixedObjects++; return { type: 'object', properties: { value: { ...out, description: out.description ?? 'value' } } }; }
  return out;
}

export type ToolLike = { name: string; description: string; parameters: Record<string, unknown>; [k: string]: unknown };
/** 消毒一组工具；返回 forward(原名→发送名) 与 reverse(发送名→原名)。 */
export function sanitizeTools<T extends ToolLike>(tools: readonly T[], opts: { strictGemini?: boolean } = {}) {
  const report = emptySchemaReport();
  const taken = new Set<string>(); const forward = new Map<string, string>(); const reverse = new Map<string, string>();
  const out: T[] = [];
  for (const t of tools) {
    if (!t || typeof t.name !== 'string') { report.duplicates++; continue; }
    if (forward.has(t.name)) { report.duplicates++; continue; }
    const name = safeToolName(t.name, taken); taken.add(name);
    if (name !== t.name) report.renamed++;
    forward.set(t.name, name); reverse.set(name, t.name);
    out.push({ ...t, name, description: String(t.description ?? '').slice(0, 4000) || t.name, parameters: sanitizeSchema(t.parameters, opts, report) });
  }
  return { tools: out, forward, reverse, report };
}

// ============================================================================ 残缺 JSON 修复与字段纠正
export function repairJson(raw: string): { text: string; repaired: boolean } | null {
  try { JSON.parse(raw); return { text: raw, repaired: false }; } catch { /* repair */ }
  let s = String(raw ?? '').trim();
  const fence = /```(?:json)?\s*([\s\S]*?)(?:```|$)/i.exec(s); if (fence) s = fence[1]!.trim();
  if (!s) return { text: '{}', repaired: true };
  const start = s.search(/[{[]/); if (start < 0) return null; s = s.slice(start);
  // 截掉最后一个完整值之后的垃圾（多包代码块等）
  const tryParse = (t: string) => { try { JSON.parse(t); return true; } catch { return false; } };
  // 补齐：未闭合字符串、括号；去尾逗号
  const stack: string[] = []; let inStr = false; let esc = false; let end = s.length;
  for (let i = 0; i < s.length; i++) {
    const c = s[i]!;
    if (inStr) { if (esc) esc = false; else if (c === '\\') esc = true; else if (c === '"') inStr = false; continue; }
    if (c === '"') inStr = true; else if (c === '{' || c === '[') stack.push(c === '{' ? '}' : ']');
    else if (c === '}' || c === ']') { stack.pop(); if (!stack.length) { end = i + 1; break; } }
  }
  let t = s.slice(0, end);
  if (stack.length || inStr) {
    if (inStr) t += '"';
    t = t.replace(/[,:]\s*$/, '');
    t = t.replace(/,\s*"[^"]*"\s*$/, ''); // 半个键
    t += stack.reverse().join('');
  }
  t = t.replace(/,\s*([}\]])/g, '$1');
  if (tryParse(t)) return { text: t, repaired: true };
  const single = t.replace(/'([^'\\]*)'/g, '"$1"'); if (tryParse(single)) return { text: single, repaired: true };
  return null;
}
/**
 * 可选参数的「空」= 未提供（m3.5-beta.3）。不少模型（尤其按 strict 习惯给出全量参数的 GPT 系）会把每个声明过的可选参数都填上
 * `""`、`null` 或 `[]`；工具里「多选一 / 有就用」的判断看到的是「提供了」，于是 phone_do_steps 报「Supply one of steps,
 * script or goal」、空 resource_id 被当成目标。这里按工具自己的 JSON Schema，把**不在 required 里**的属性值为 `""`、`null`、
 * `[]` 的键删掉；对象与「元素为对象的数组」逐层递归（元素 schema 的 required 照样生效）。required 参数一律原样保留——
 * 空串对必填参数可能有意义（如 edit 的 new_string），也由工具自己报错。
 */
export function dropEmptyOptionals(args: unknown, schema: any, depth = 0): { value: unknown; dropped: number } {
  let dropped = 0;
  if (!isObj(args) || !isObj(schema) || depth > 6) return { value: args, dropped };
  const props = isObj(schema.properties) ? schema.properties as Record<string, any> : {};
  const required = new Set(Array.isArray(schema.required) ? schema.required.filter((k: unknown) => typeof k === 'string') : []);
  const out: Record<string, unknown> = {};
  for (const [k, v] of Object.entries(args)) {
    const def = props[k];
    if (!required.has(k) && (v === null || v === '' || (Array.isArray(v) && v.length === 0))) { dropped++; continue; }
    if (isObj(v) && isObj(def)) { const r = dropEmptyOptionals(v, def, depth + 1); dropped += r.dropped; out[k] = r.value; continue; }
    if (Array.isArray(v) && isObj(def) && isObj(def.items)) {
      out[k] = v.map(item => { if (!isObj(item)) return item; const r = dropEmptyOptionals(item, def.items, depth + 1); dropped += r.dropped; return r.value; });
      continue;
    }
    out[k] = v;
  }
  return { value: out, dropped };
}
/** 工具调用参数文本 → 规范化后的文本；没有可删的空可选参数（或不是 JSON 对象 / 没有 schema）时返回 undefined，原文不动。 */
export function normalizeToolArguments(raw: string, schema: unknown): string | undefined {
  if (!isObj(schema)) return undefined;
  let parsed: unknown; try { parsed = JSON.parse(raw); } catch { return undefined; }
  if (!isObj(parsed)) return undefined;
  const r = dropEmptyOptionals(parsed, schema);
  return r.dropped ? JSON.stringify(r.value) : undefined;
}
/** 按 schema 把字符串数字/布尔/JSON 纠正成声明的类型（只顶层与一层嵌套）。 */
export function coerceArgs(args: unknown, schema: any, depth = 0): { value: unknown; changed: number } {
  let changed = 0;
  if (!isObj(args) || !isObj(schema) || !isObj(schema.properties) || depth > 2) return { value: args, changed };
  const out: Record<string, unknown> = { ...args };
  for (const [k, def] of Object.entries(schema.properties as Record<string, any>)) {
    const v = out[k]; if (v === undefined || !isObj(def)) continue;
    const type = Array.isArray(def.type) ? def.type.find((x: string) => x !== 'null') : def.type;
    if ((type === 'number' || type === 'integer') && typeof v === 'string' && /^\s*-?\d+(\.\d+)?\s*$/.test(v)) { out[k] = Number(v); changed++; }
    else if (type === 'boolean' && typeof v === 'string' && /^(true|false)$/i.test(v.trim())) { out[k] = v.trim().toLowerCase() === 'true'; changed++; }
    else if ((type === 'array' || type === 'object') && typeof v === 'string' && /^\s*[[{]/.test(v)) { try { const p = JSON.parse(v); if (type === 'array' ? Array.isArray(p) : isObj(p)) { out[k] = p; changed++; } } catch { /* keep */ } }
    else if (type === 'string' && (typeof v === 'number' || typeof v === 'boolean')) { out[k] = String(v); changed++; }
    else if (type === 'object' && isObj(v)) { const r = coerceArgs(v, def, depth + 1); if (r.changed) { out[k] = r.value; changed += r.changed; } }
  }
  return { value: out, changed };
}
/** 模型编造/写错大小写的工具名：唯一近似匹配才纠正。 */
export function nearestToolName(name: string, known: readonly string[]): string | null {
  if (known.includes(name)) return name;
  const norm = (s: string) => s.toLowerCase().replace(/[-_.\s]/g, '');
  const hits = known.filter(k => norm(k) === norm(name) || k.endsWith('__' + name));
  return hits.length === 1 ? hits[0]! : null;
}
