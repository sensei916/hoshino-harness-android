import { CredentialProvider } from '@deepseek-ai/dsh-credentials';
import type { CredentialKey, CredentialRecord, CredentialRef } from '@deepseek-ai/dsh-credentials';
import type { Context } from '../../node-host/src/platform.js';
export const name = 'android-credentials';
export const inject = ['androidBridge'];
/** Browser signing records live only for this launch; API keys are resolved from Kotlin. */
export default class AndroidCredentials extends CredentialProvider {
  private records = new Map<CredentialKey, CredentialRecord>();
  constructor(ctx: Context) { super(ctx); }
  /**
   * m3.5-beta.3: when Android could not produce a credential and says why (ChatGPT sign-in expired, its token service
   * unreachable, an API key never saved), raise that reason instead of answering "not set". An empty answer makes pi-ai
   * list no models for the provider, and DSH then rejects the message with the generic "Select an available model before
   * sending a message." even though the model is configured — the real cause was lost. The reason text comes from Kotlin
   * and is already people-facing Chinese; it never carries a secret.
   */
  async resolve(ref: CredentialRef) {
    const hit = await this.lookup(ref);
    if (!hit?.value && typeof hit?.error === 'string' && hit.error.trim()) throw new Error(hit.error.trim().slice(0, 400));
    return hit;
  }
  async describe(ref: CredentialRef) { const hit = await this.lookup(ref); return { configured: !!hit?.value, source: 'android-keystore', writable: false }; }
  private lookup(ref: CredentialRef) { return this.ctx.androidBridge.call<{ value: string; source: string; error?: string } | undefined>('credential', { ref }); }
  async set(): Promise<void> { throw new Error('Edit credentials in Android settings'); }
  async unset(): Promise<void> { throw new Error('Edit credentials in Android settings'); }
  async readRecord(key: CredentialKey) { return this.records.get(key); }
  async describeRecord(key: CredentialKey) { const r = this.records.get(key); return { configured: !!r, kind: r?.kind, writable: true }; }
  async listRecords() { return [...this.records].map(([key, record]) => ({ key, kind: record.kind })); }
  async modifyRecord(key: CredentialKey, mutate: (value: CredentialRecord | undefined) => Promise<CredentialRecord | undefined>) {
    // Connection uses this for a process-local signing grant; no provider login writes are composed.
    const record = await mutate(this.records.get(key));
    if (record) this.records.set(key, record);
    return this.records.get(key);
  }
  async deleteRecord(key: CredentialKey) { this.records.delete(key); }
}
