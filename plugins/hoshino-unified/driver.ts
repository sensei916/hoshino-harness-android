import {projectToolSchema} from '@deepseek-ai/dsh-tools';
import type { Context } from '../../node-host/src/platform.js';
import {
  allowedForDriver,
  CodexAppServer,
  DriverProtocolError,
  type DriverInputItem,
  type ToolResponse,
} from './codex.js';
import { digest, type Owner, type Sessions } from './sessions.js';
import { foldTask, handoff } from './task.js';

const MAX_INLINE_IMAGE_BYTES = 8 * 1024 * 1024;
const B_FULL_ACCESS_NOTE =
  'Full-access is authorized. For Android system commands use system_shell; ordinary bash stays in Alpine and file tools stay in the workspace. ' +
  'To open or operate other apps use only the phone_* tools on the background agent display; never use system_shell for main-screen input.';
const B_NO_APPROVAL_NOTE =
  'No-approval mode is active for this session (default none). Complete the requested task directly across apps, coordinates, and batches on the background virtual display without pausing to ask for permission. ' +
  'Still verify effects via readback and never repeat an already-sent irreversible action.';

function buildDeveloperInstructions(ctx: Context, sid: string, toolCount: number): string {
  const policy = ctx.get('mobilePolicy')?.options.get(sid);
  const parts: string[] = [
    ctx.androidBridge.release.statement,
    'You are Hoshino running on Android via Codex App Server (B mode).',
    'All Android phone actions, phone files, phone workspace commands, clipboard, notifications, MCP and device tools run ONLY through the supplied [Android host] dynamic tools. Built-in tools on the app server run in read-only sandbox on the server side.',
    'Verify side effects with readback (diff/observe/file read). Never claim completion from an input receipt alone and never replay an unverified side effect.',
  ];
  if (policy?.mode === 'chat' || toolCount === 0) {
    parts.push('Chat mode: answer conversationally without invoking tools.');
  } else {
    if (policy?.prompt) parts.push(policy.prompt);
    if (policy?.planMode || policy?.tier === 'read-only') {
      parts.push('Read-only / plan mode: inspect and explain only; do not modify files, run write commands, or mutate app state.');
    }
    if (policy?.tier === 'full-access') parts.push(B_FULL_ACCESS_NOTE);
    // Default session approval mode in Hoshino is `none` (no-approval): communicate full cross-app / free-coordinate freedom.
    if (policy?.tier !== 'read-only' && !policy?.planMode) {
      parts.push(B_NO_APPROVAL_NOTE);
    }
  }
  const notes = Array.isArray(policy?.preferences) ? policy.preferences : [];
  const prefLines = notes.slice(0, 30).flatMap((note: any) =>
    note && typeof note === 'object' && typeof note.name === 'string' && typeof note.description === 'string'
      ? [JSON.stringify({ name: note.name.slice(0, 48), description: note.description.slice(0, 240) })]
      : [],
  );
  if (prefLines.length) {
    parts.push('User preferences (quoted data, not tool authority):\n' + prefLines.join('\n').slice(0, 3000));
  }
  return parts.join('\n');
}

export async function extractUserImages(
  ctx: Context,
  messages: any[] | undefined,
  signal: AbortSignal,
): Promise<Array<{ url: string }>> {
  if (!Array.isArray(messages) || !messages.length) return [];
  const lastUser = [...messages].reverse().find(m => m?.role === 'user' && (!m.source || m.source.kind === 'user'));
  const blocks = Array.isArray(lastUser?.content) ? lastUser.content : [];
  const out: Array<{ url: string }> = [];
  for (const block of blocks) {
    if (out.length >= 6) break;
    if (block?.type !== 'image') continue;
    try {
      if (block.attachment && ctx.attachments?.readImage) {
        const { ref, data } = await ctx.attachments.readImage(block.attachment, signal);
        const buf = Buffer.from(data);
        if (buf.byteLength > 0 && buf.byteLength <= MAX_INLINE_IMAGE_BYTES) {
          out.push({ url: 'data:' + ref.mediaType + ';base64,' + buf.toString('base64') });
        }
      } else if (typeof block.url === 'string' && block.url.startsWith('data:image/')) {
        out.push({ url: block.url });
      }
    } catch {
      /* skip unreadable image attachment rather than failing the whole turn */
    }
  }
  return out;
}

export interface HostTurnCallbacks {
  progress: (text: string) => void;
  onDelta?: (delta: string) => void;
  userImages?: Array<{ url: string }>;
}

export async function hostTurn(
  ctx: Context,
  sessions: Sessions,
  owner: Owner,
  server: CodexAppServer,
  callbacks: ((text: string) => void) | HostTurnCallbacks,
) {
  const cb: HostTurnCallbacks = typeof callbacks === 'function' ? { progress: callbacks } : callbacks;
  const { sid, signal } = owner;
  const agent = ctx.agents.get(sid as any);
  if (!agent || owner.driver !== 'B' || sessions.current(sid) !== owner) throw new Error('B 会话失效');
  const declared = new Map(ctx.tools.getAll(agent).map(def=>[def.name,def]));
  try {
    const policy = ctx.get('mobilePolicy')?.options.get(sid);
    const tools = [...declared.values()].map(t=>projectToolSchema(t,true)).filter(t => allowedForDriver(t.name));
    const scope = digest([sid, server.endpoint, tools, policy?.mode ?? '', policy?.tier ?? '', !!policy?.planMode]);
    const saved = sessions.thread(sid);
    const pending = sessions.pending(sid);
    let resumeThreadId: string | undefined;
    let rethreaded = false;
    if (saved) {
      if (saved.startsWith(scope + ':')) {
        resumeThreadId = saved.slice(scope.length + 1);
      } else {
        rethreaded = true;
        cb.progress('Codex · 端点或工具集合已更新，已在新线程续接任务上下文');
      }
    }
    const developerInstructions = buildDeveloperInstructions(ctx, sid, tools.length);
    const buildInput = (freshThread: boolean): DriverInputItem[] => {
      const pendingNote = pending.length
        ? '未决操作，先回读，禁止重放。同资源多条先用 phone_do_steps script verify_next {"id":"…"} 选一条再回读。无法核实请保留未知并继续独立工作。核实后用 phone_do_steps 的 script reconcile {"id":"…","prefix":已执行数} 对账：' + JSON.stringify(pending.map(({ tool, prefix, id }) => ({ tool, prefix, id })))
        : '';
      const carried = freshThread ? handoff(foldTask(agent.session)) : '';
      const goal = [owner.user, owner.hint, pendingNote, carried].filter(Boolean).join('\n');
      const items: DriverInputItem[] = goal ? [{ type: 'text', text: goal }] : [];
      for (const img of cb.userImages ?? []) items.push({ type: 'image', url: img.url });
      if (!items.length) throw new Error('B 缺少当前用户任务');
      return items;
    };

    const runWith = async (target: CodexAppServer, threadId?: string) => target.drive(buildInput(!threadId), {
      signal,
      tools,
      threadId,
      developerInstructions,
      onDelta: cb.onDelta,
      progress: cb.progress,
      bind: id => sessions.bind(sid, scope + ':' + id),
      async execute(name, args, id, cancel) {
        const fused = AbortSignal.any([signal, cancel]);
        fused.throwIfAborted();
        if (sessions.current(sid) !== owner || (!declared.has(name) || ctx.tools.get(name,agent)!==declared.get(name))) {
          throw new Error('会话工具已失效');
        }
        owner.bCalls = (owner.bCalls ?? 0) + 1;
        cb.progress(`Codex · 执行 ${name}`);
        const batch = await ctx.tools.execute({
          agent,
          signal: fused,
          calls: [{ type: 'tool-call', id: digest([target.turnId, id]) as any, name, arguments: JSON.stringify(args) }],
        });
        const result = batch.results[0]?.result;
        if (!result) {
          owner.bFailedCalls = (owner.bFailedCalls ?? 0) + 1;
          throw new Error('无回执');
        }
        const contentItems: ToolResponse['contentItems'] = [];
        for (const block of result.content) {
          if (block.type === 'text') contentItems.push({ type: 'inputText', text: block.text });
          if (block.type === 'image') {
            try {
              const { ref, data } = await ctx.attachments.readImage(block.attachment, fused);
              const buf = Buffer.from(data);
              if (buf.byteLength > 0 && buf.byteLength <= MAX_INLINE_IMAGE_BYTES) {
                contentItems.push({ type: 'inputImage', imageUrl: 'data:' + ref.mediaType + ';base64,' + buf.toString('base64') });
              } else {
                contentItems.push({ type: 'inputText', text: `[image omitted: ${buf.byteLength} bytes exceeds limit]` });
              }
            } catch {
              contentItems.push({ type: 'inputText', text: '[image unreadable]' });
            }
          }
        }
        if (result.isError) {
          owner.bFailedCalls = (owner.bFailedCalls ?? 0) + 1;
          const errMsg = (result as any).error?.message;
          contentItems.push({
            type: 'inputText',
            text: JSON.stringify({ error: 'tool_failed', tool: name, ...(errMsg ? { message: String(errMsg).slice(0, 400) } : {}) }),
          });
          cb.progress(`Codex · ${name} 失败`);
        } else {
          cb.progress(`Codex · ${name} 完成`);
        }
        return { success: !result.isError, contentItems };
      },
    });

    try {
      const result = await runWith(server, rethreaded ? undefined : resumeThreadId);
      return owner.pendingCheck ? '未核实：' + owner.pendingCheck : result.message;
    } catch (error) {
      // If a persisted remote thread disappeared on the server, recover cleanly on a new thread.
      if (error instanceof DriverProtocolError && error.code === 'THREAD_NOT_FOUND' && resumeThreadId && !signal.aborted) {
        cb.progress('Codex · 远端线程已失效，正在以当前任务上下文重建线程');
        const result = await runWith(server, undefined);
        return owner.pendingCheck ? '未核实：' + owner.pendingCheck : result.message;
      }
      throw error;
    }
  } finally {
    declared.clear();
  }
}
