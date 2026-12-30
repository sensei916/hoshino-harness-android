// pi-ai may serialize text-only user input as typed parts or as a scalar.
export function wireText(row) {
  return typeof row.content === 'string' ? row.content
    : (row.content ?? []).filter(x => x.type === 'text').map(x => x.text).join('\n');
}
