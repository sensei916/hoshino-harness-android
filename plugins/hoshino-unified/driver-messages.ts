import { FORBIDDEN_DRIVER_REQUESTS, type ItemSummary } from './driver-protocol.js';

export const forbiddenRequest = (method: string) => FORBIDDEN_DRIVER_REQUESTS.has(method) ||
  /requestApproval|requestPermissions|requestUserInput|elicitation/i.test(method);

export const labelOf = (s: ItemSummary) =>
  s.type === 'commandExecution' ? '运行命令 ' + (s.command ?? '').slice(0, 80)
    : s.type === 'fileChange' ? '修改文件 ' + (s.files ?? []).slice(0, 3).join('、')
      : s.type === 'agentMessage' ? '回复'
        : s.type || '步骤';

export const itemLabel = (it: any) => {
  const type = String(it?.type ?? '');
  if (type === 'dynamicToolCall') return '工具 ' + String(it?.tool ?? '');
  if (type === 'commandExecution') return '服务端只读命令 ' + (Array.isArray(it?.command) ? it.command.join(' ') : String(it?.command ?? '')).slice(0, 60);
  if (type === 'webSearch') return '搜索 ' + String(it?.query ?? '').slice(0, 60);
  if (type === 'reasoning') return '思考';
  if (type === 'mcpToolCall') return 'MCP ' + String(it?.tool ?? '');
  return type || '步骤';
};
