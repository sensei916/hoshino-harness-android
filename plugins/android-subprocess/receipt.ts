import type { SubprocessCollectedOutputs, SubprocessOutcome, SubprocessOutputReader } from '@deepseek-ai/dsh-subprocess';

function summarize(reader?: SubprocessOutputReader) {
  const result = reader?.readFrom(0);
  if (!result) return null;
  return {
    text: result.text.slice(-2500),
    bytes: result.nextOffset,
    truncated: result.lossy || result.text.length > 2500,
    ...(result.spillPath ? { spillPath: result.spillPath } : {}),
  };
}

/** Explicit runner summaries are optional. A zero exit alone never proves tests ran. */
export function testSummary(output: string) {
  const clean = output.replace(/\x1b\[[\d;]*m/g, '');
  const lines = [...clean.matchAll(/^#\s+(tests|pass|fail|skipped)\s+(\d+)\s*$/gm)];
  const counts = Object.fromEntries(lines.map(match => [match[1], Number(match[2])]));
  if (counts.tests !== undefined && counts.pass !== undefined && counts.fail !== undefined && counts.pass + counts.fail <= counts.tests) {
    return { total: counts.tests, passed: counts.pass, failed: counts.fail, skipped: counts.skipped ?? 0 };
  }
  return undefined;
}

export function commandReceipt(cwd: string, outcome: SubprocessOutcome, output: SubprocessCollectedOutputs) {
  const stdout = summarize(output.stdout);
  const stderr = summarize(output.stderr);
  return { cwd, exitCode: outcome.exitCode, signal: outcome.signal, stdout, stderr, tests: testSummary(stdout?.text ?? '') };
}
