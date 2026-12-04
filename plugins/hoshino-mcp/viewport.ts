import type {Data} from './core.js';

export type ViewFrame =
  | { kind: 'image'; mime: 'image/png' | 'image/jpeg' | 'image/webp'; data: string }
  | { kind: 'text'; text: string };

const maxEncodedImage = 1_400_000;

export function previewFrame(parts: unknown): ViewFrame | undefined {
  if (!Array.isArray(parts)) return;
  const blocks: Data[] = parts.filter(a => a && typeof a === 'object');
  for (const part of blocks) {
    const payload = part.type === 'resource' ? part.resource : part;
    if (!payload) continue;
    const mime = payload.mimeType;
    const data = payload.blob ?? payload.data;
    if ((mime === 'image/png' || mime === 'image/jpeg' || mime === 'image/webp') &&
        typeof data === 'string' && data.length > 0 && data.length <= maxEncodedImage &&
        /^[A-Za-z0-9+/]+={0,2}$/.test(data)) {
      return {kind:'image',mime,data};
    }
  }
  const text=blocks.map(block => block.type === 'resource' ? block.resource?.text : block.text)
    .filter((value): value is string => typeof value === 'string' && value.length > 0)
    .join('\n').slice(0,24000);
  return text ? {kind:'text',text} : undefined;
}

export const viewportInputTool = 'hoshino_viewport_input';
const leaseMs = 45_000;

export class ViewportControl {
  private readonly owners = new Map<string, {uri: string; token: string; expires: number}>();
  private readonly calls = new Map<string, number>();

  constructor(private readonly now = Date.now) {}

  active(server: string) {
    const owner = this.owners.get(server);
    if (owner && owner.expires > this.now()) return owner;
    this.owners.delete(server);
  }

  claim(server: string, uri: string, token: string) {
    if (this.active(server) || this.calls.has(server)) throw Error('请等当前操作结束后再接管');
    this.owners.set(server, {uri,token,expires:this.now() + leaseMs});
  }

  keep(server: string, uri: string, token: string) {
    const owner = this.active(server);
    if (!owner || uri !== owner.uri || token !== owner.token) throw Error('接管已结束，请重新接管');
    owner.expires = this.now() + leaseMs;
  }

  release(server: string, token: string) {
    if (this.active(server)?.token === token) this.owners.delete(server);
  }

  async waitForUser(server: string, signal?: AbortSignal) {
    const {setTimeout} = await import('node:timers/promises');
    while (this.active(server)) await setTimeout(400, undefined, {signal});
  }

  async run<T>(server: string, manual: boolean, invoke: () => Promise<T>): Promise<T> {
    const count = this.calls.get(server) ?? 0;
    if ((!manual && this.active(server)) || (manual && count > 0)) throw Error('MCP 画面正在由用户操作');
    this.calls.set(server, count + 1);
    try { return await invoke(); }
    finally {
      const remaining = (this.calls.get(server) ?? 1) - 1;
      if (remaining > 0) this.calls.set(server, remaining);
      else this.calls.delete(server);
    }
  }
}

export function viewportEvent(input: Data): Data {
  const coordinate = (raw: unknown) => typeof raw === 'number' && Number.isFinite(raw) && raw >= 0 && raw <= 1;
  switch (input.event) {
    case 'tap':
    case 'double_tap':
    case 'secondary':
      if (coordinate(input.x) && coordinate(input.y)) {
        const {pixelX,pixelY,frameWidth,frameHeight}=input;
        const result={event:input.event,x:input.x,y:input.y};
        if ([pixelX,pixelY,frameWidth,frameHeight].every(Number.isInteger) &&
            frameWidth >= 1 && frameWidth <= 8192 && frameHeight >= 1 && frameHeight <= 8192 &&
            pixelX >= 0 && pixelX < frameWidth && pixelY >= 0 && pixelY < frameHeight) {
          return {...result,pixelX,pixelY,frameWidth,frameHeight};
        }
        return result;
      }
      break;
    case 'drag':
      if ([input.x,input.y,input.endX,input.endY].every(coordinate)) {
        return {event:'drag',x:input.x,y:input.y,endX:input.endX,endY:input.endY,
          durationMs: Math.min(4000, Math.max(100, Number(input.durationMs)||400))};
      }
      break;
    case 'scroll':
      if (typeof input.dy === 'number' && Number.isInteger(input.dy) && input.dy !== 0 && Math.abs(input.dy) <= 1600)
        return {event:'scroll',dy:input.dy};
      break;
    case 'text':
      if (typeof input.text === 'string' && input.text.length > 0 && input.text.length <= 1024 &&
          !/[\u0000-\u001f\u007f]/.test(input.text)) return {event:'text',text:input.text};
      break;
    case 'key':
      if (input.key === 'Enter' || input.key === 'Escape' || input.key === 'Tab') return {event:'key',key:input.key};
  }
  throw Error('画面操作参数无效');
}
