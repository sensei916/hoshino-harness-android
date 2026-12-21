// Rendering a model-free fallback must never turn "a draft exists" into "I sent it".
// Only the named tools' matched, successful native return values qualify. Do not
// display paths, draft tails, file contents, internal ids, or command output.
type Data = Record<string, unknown>;
const idOK = (v: unknown): v is string => typeof v === 'string' &&
  /^[a-f\d]{8}(?:-[a-f\d]{4}){3}-[a-f\d]{12}$/i.test(v);
const shaOK = (v: unknown) => typeof v === 'string' && /^[a-f\d]{64}$/i.test(v);
const label = (name: unknown): string | undefined => {
  if (typeof name !== 'string' || name.length > 1024) return;
  const last = name.split(/[\\/]/).at(-1);
  if (last && last !== '.' && last !== '..' && /^[\p{L}\p{N}._ -]{1,100}$/u.test(last)) return last;
};
type Draft = { file?: string; chunks: number };
export class FileFacts {
  private drafts = new Map<string, Draft>();
  private cards = new Set<string>();
  private published = new Set<string>();
  private anonymousCards = 0;
  observe(tool: string, raw: string, value: Data) {
    if (tool !== 'artifact' && tool !== 'deliver_file') return;
    let a: Data; try { a = JSON.parse(raw); } catch { return; }
    if (!a || typeof a !== 'object' || Array.isArray(a)) return;
    if (tool === 'deliver_file') {
      // File card record written by Android M2Runtime.file.deliver. A generic
      // {"ok":true}, stdout from another tool, or an upload path is not a card.
      if (value.delivered !== true || !idOK(value.id) || !Number.isSafeInteger(value.bytes) ||
          (value.bytes as number) < 0 || typeof a.path !== 'string' || typeof value.name !== 'string') return;
      const expected = typeof a.name === 'string' ? a.name.slice(0, 180) : a.path.split('/').at(-1);
      if (value.name !== expected) return;
      const file = label(value.name);
      if (file) this.cards.add(file); else this.anonymousCards++;
      return;
    }
    const id = a.draft_id;
    if (a.action === 'begin' && idOK(value.draft_id) && value.next_seq === 0 && typeof a.path === 'string' &&
        typeof value.target === 'string' && label(value.target) === label(a.path)) {
      this.drafts.set(value.draft_id, { file: label(value.target), chunks: 0 }); return;
    }
    if (!idOK(id)) return;
    if (a.action === 'discard' && value.discarded === id) { this.drafts.delete(id); return; }
    if (a.action === 'publish' && typeof value.published === 'string' && (shaOK(value.sha256) || value.already === true)) {
      this.drafts.delete(id);
      const file = label(value.published); if (file && shaOK(value.sha256)) this.published.add(file);
      return;
    }
    if (a.action === 'append' && value.draft_id === id && Number.isSafeInteger(a.seq) && value.seq === a.seq && Number.isSafeInteger(value.next_seq) &&
        (value.next_seq as number) > (value.seq as number) && (value.next_seq as number) <= 256) {
      const previous = this.drafts.get(id);
      this.drafts.set(id, { file: previous?.file, chunks: value.next_seq as number }); return;
    }
    if (a.action === 'resume' && value.id === id && value.published === false && (value.publication === undefined || value.publication === 'draft') && Number.isSafeInteger(value.nextSeq) && (value.nextSeq as number) >= 0 && (value.nextSeq as number) <= 256) {
      this.drafts.set(id, { file: label(value.target), chunks: value.nextSeq as number });
    }
  }
  lines(english: boolean): string[] {
    const names = (s: Set<string>) => [...s].slice(0, 4).map(file => '`' + file + '`').join(english ? ', ' : '、');
    const parts: string[] = [], cards = names(this.cards), written = names(new Set([...this.published].filter(x => !this.cards.has(x))));
    if (cards || this.anonymousCards) parts.push(english ? `The file card is in this chat${cards ? ': ' + cards : ''}.` : `文件卡片已发到这条对话${cards ? '：' + cards : ''}。`);
    if (written) parts.push(english ? `Saved to the workspace: ${written}. No file card for it was confirmed.` : `${written} 已保存在工作区，还没有确认发成文件卡片。`);
    const draft = [...this.drafts.values()].filter(d=>d.chunks>0).at(-1);
    if (draft) parts.push(english ? `${draft.file ? '`' + draft.file + '`' : 'A draft'} has ${draft.chunks} saved chunk(s). It can be continued without starting over.` : `${draft.file ? '`' + draft.file + '` 的草稿' : '草稿'}已保存 ${draft.chunks} 段，可以接着写，不必从头重来。`);
    return parts;
  }
}
