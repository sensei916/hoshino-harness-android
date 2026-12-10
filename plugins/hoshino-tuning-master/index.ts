import type { Context } from '../../node-host/src/platform.js';
import { defineTool } from '@deepseek-ai/dsh-tools';

export const name = 'hoshino-tuning-master';
export const inject = ['tools', 'androidBridge'];
const output = { schema: { type: 'string' } as const, render: (_: unknown, value: string) => [{ type: 'text' as const, text: value }] };
const number = { type: 'number' } as const;
const requiredNumber = { ...number, required: true } as const;

export function apply(ctx: Context) {
  ctx.tools.register(defineTool({
    name: 'audio_master_status',
    description: 'Read local Tuning Master state, configured volume anchors and available output types. Attachment does not guarantee that all other apps use the effect.',
    parameters: {}, output,
    async execute(_, exec) { return JSON.stringify(await ctx.androidBridge.call('tuning-master', { action: 'status' }, exec.signal)); },
  }));
  ctx.tools.register(defineTool({
    name: 'audio_master_set_volume_curve',
    description: 'Save 2–8 ordered volume anchors with audio-only user delegation or a one-time native confirmation. Each anchor supplies ten EQ gains in dB at the frequencies returned by status, nonpositive preamp, compressor ratio and threshold, limiter ceiling, and left/right attenuation balance. Cannot activate an audio session or change system volume.',
    parameters: {
      anchors: { type: 'array', required: true, items: {
        type: 'object', properties: {
          volume: requiredNumber, eq: { type: 'array', items: number, required: true }, preamp: requiredNumber,
          ratio: requiredNumber, threshold: requiredNumber, ceiling: requiredNumber, balance: requiredNumber,
        }, additionalProperties: false,
      } },
    }, output,
    async execute(args, exec) {
      if (!exec.agent?.id) throw new Error('调音需要有用户会话');
      return JSON.stringify(await ctx.androidBridge.call('tuning-master', {
        action: 'set_curve', sessionId: exec.agent.id, anchors: args.anchors,
      }, exec.signal));
    },
  }));
  ctx.tools.register(defineTool({
    name: 'audio_master_apply_eq',
    description: 'Change one zero-based volume anchor’s ten EQ bands, optionally preamp and left/right attenuation. Other anchors and dynamics are unchanged. Uses audio-only delegation when enabled; otherwise requires confirmation.',
    parameters: { anchor: requiredNumber, eq: { type: 'array', items: number, required: true }, preamp: number, balance: number }, output,
    async execute(args, exec) {
      if (!exec.agent?.id) throw new Error('调音需要有用户会话');
      return JSON.stringify(await ctx.androidBridge.call('tuning-master', {
        action: 'set_eq', sessionId: exec.agent.id, anchor: args.anchor, eq: args.eq, preamp: args.preamp, balance: args.balance,
      }, exec.signal));
    },
  }));
  ctx.tools.register(defineTool({
    name: 'audio_master_set_dynamics',
    description: 'Change one zero-based volume anchor’s compressor ratio and threshold and limiter ceiling. Other anchors and EQ are unchanged. Uses audio-only delegation when enabled; otherwise requires confirmation.',
    parameters: { anchor: requiredNumber, ratio: requiredNumber, threshold: requiredNumber, ceiling: requiredNumber }, output,
    async execute(args, exec) {
      if (!exec.agent?.id) throw new Error('调音需要有用户会话');
      return JSON.stringify(await ctx.androidBridge.call('tuning-master', {
        action: 'set_dynamics', sessionId: exec.agent.id, anchor: args.anchor, ratio: args.ratio,
        threshold: args.threshold, ceiling: args.ceiling,
      }, exec.signal));
    },
  }));
  ctx.tools.register(defineTool({
    name: 'audio_master_switch_profile',
    description: 'Choose a local Tuning Master preset with audio-only user delegation or a one-time confirmation; flat, quiet (low-volume detail), or soft (warmer highs).',
    parameters: { profile: { type: 'string', required: true, enum: ['flat','quiet','soft'] } }, output,
    async execute(args, exec) {
      if (!exec.agent?.id) throw new Error('调音需要有用户会话');
      return JSON.stringify(await ctx.androidBridge.call('tuning-master', {
        action: 'preset', sessionId: exec.agent.id, profile: args.profile,
      }, exec.signal));
    },
  }));
  ctx.tools.register(defineTool({
    name: 'audio_master_rollback',
    description: 'Restore the prior saved curve with audio-only user delegation or a new one-time confirmation. Does not change system volume or other apps’ effects.',
    parameters: {}, output,
    async execute(_, exec) {
      if (!exec.agent?.id) throw new Error('调音需要有用户会话');
      return JSON.stringify(await ctx.androidBridge.call('tuning-master', {
        action: 'rollback', sessionId: exec.agent.id,
      }, exec.signal));
    },
  }));
}
