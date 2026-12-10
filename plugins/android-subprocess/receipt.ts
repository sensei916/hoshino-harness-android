import type { SubprocessCollectedOutputs, SubprocessOutcome, SubprocessOutputReader } from '@deepseek-ai/dsh-subprocess';

function summarize(reader?: SubprocessOutputReader) {
  const result = reader?.readFrom(0);
  if (!result) return null;
  return {
    preview: {
      text: result.text.slice(-2500),
      bytes: result.nextOffset,
      truncated: result.lossy || result.text.length > 2500,
      ...(result.spillPath ? { spillPath: result.spillPath } : {}),
    },
    tests: !result.lossy && result.nextOffset <= 256 * 1024 ? testSummary(result.text) : undefined,
  };
}

type Counts = { total: number; passed: number; failed: number; skipped: number };
const valid = (counts: Counts): boolean =>
  Object.values(counts).every(n => Number.isSafeInteger(n) && n >= 0) &&
  counts.total === counts.passed + counts.failed + counts.skipped;

function nodeTests(lines: string[]): Counts | undefined {
  const totals: Record<string, number> = {};
  for (const line of lines) {
    const match = /^(?:#|ℹ) (tests|pass|fail|cancelled|skipped|todo)\s+(\d+)\s*$/.exec(line);
    if (!match) continue;
    const key = match[1]!;
    if (Object.hasOwn(totals, key)) return;
    totals[key] = Number(match[2]);
  }
  if (totals.tests === undefined || totals.pass === undefined || totals.fail === undefined) return;
  return { total: totals.tests, passed: totals.pass, failed: totals.fail + (totals.cancelled ?? 0),
    skipped: (totals.skipped ?? 0) + (totals.todo ?? 0) };
}

function cargoTests(lines: string[]): Counts | undefined {
  const totals = { total: 0, passed: 0, failed: 0, skipped: 0 };
  let found = false;
  for (const line of lines) {
    if (!line.startsWith('test result: ')) continue;
    const m = /^test result: (ok|FAILED)\. (\d+) passed; (\d+) failed; (\d+) ignored; \d+ measured; \d+ filtered out(?:; finished in [\d.]+s)?$/.exec(line);
    if (!m || (m[1] === 'ok') !== (m[3] === '0')) return;
    found = true;
    totals.passed += Number(m[2]); totals.failed += Number(m[3]); totals.skipped += Number(m[4]);
  }
  totals.total = totals.passed + totals.failed + totals.skipped;
  return found ? totals : undefined;
}

function testTotals(line: string): Counts | undefined {
  // Jest/Vitest: only the explicit Tests row, never the Test Suites or Test Files row.
  const js = /^\s*Tests:\s*(.*),\s*(\d+) total(?:\s*\(.*\))?\s*$/.exec(line)
    ?? /^\s*Tests\s+(.*?)\s+\((\d+)\)\s*$/.exec(line);
  // Pytest: terminal aggregate (not a collected-items line or a per-file status row).
  const py = /^={3,}\s+(.+?)\s+in [\d.]+s(?:\s+\([^()]+\))?\s+={3,}$/.exec(line);
  if (!js && !py) return;
  const values: Record<string, number> = {};
  for (const item of (js?.[1] ?? py?.[1] ?? '').split(/,|\s*\|\s*/)) {
    const m = /^\s*(\d+) (passed|failed|skipped|todo|pending|deselected|xfailed|xpassed|errors?|warnings?)\s*$/.exec(item);
    if (!m || Object.hasOwn(values, m[2]!)) return;
    values[m[2]!] = Number(m[1]);
  }
  const passed = values.passed ?? 0;
  const failed = (values.failed ?? 0) + (values.error ?? 0) + (values.errors ?? 0) + (values.xpassed ?? 0);
  const skipped = (values.skipped ?? 0) + (values.todo ?? 0) + (values.pending ?? 0) + (values.xfailed ?? 0);
  return { total: js ? Number(js[2]) : passed + failed + skipped, passed, failed, skipped };
}

/** Never infer a test pass from exit zero, a suite count, or a truncated/ambiguous aggregate. */
export function testSummary(output: string): Counts | undefined {
  const lines = output.replace(/\x1b\[[\d;]*m/g, '').split(/\r?\n/);
  const candidates = [nodeTests(lines), cargoTests(lines), ...lines.map(testTotals)].filter((value): value is Counts => value !== undefined);
  return candidates.length === 1 && valid(candidates[0]!) ? candidates[0] : undefined;
}

export function commandReceipt(cwd: string, outcome: SubprocessOutcome, output: SubprocessCollectedOutputs) {
  const stdout = summarize(output.stdout);
  const stderr = summarize(output.stderr);
  // Prefer one complete stream's evidence; mixed or partial runner reports remain unverified.
  const outTests = stdout?.tests;
  const errTests = stderr?.tests;
  const tests = outTests && errTests ? undefined : outTests ?? errTests;
  const testStatus = !tests ? 'unverified'
    : tests.failed > 0 || (outcome.exitCode !== null && outcome.exitCode !== 0) || outcome.signal ? 'failed'
    : outcome.exitCode === 0 && tests.passed > 0 ? 'passed' : 'unverified';
  return { cwd, exitCode: outcome.exitCode, signal: outcome.signal, stdout: stdout?.preview ?? null, stderr: stderr?.preview ?? null, tests, testStatus };
}
