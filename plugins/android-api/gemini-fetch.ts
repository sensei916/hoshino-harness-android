import { sendWithOutputCapacity } from './wire-capacity.js';
let installed = false;

/** Fetch only strips standard auth headers on cross-origin redirects, not x-goog-api-key. */
export function installGeminiRedirectGuard() {
  if (installed) return;
  installed = true;
  const next = globalThis.fetch.bind(globalThis);
  globalThis.fetch = (input, init) => {
    const headers = new Headers(init?.headers ?? (input instanceof Request ? input.headers : undefined));
    // Return the unfollowed 3xx. A thrown Fetch error is treated as transient by DSH and resubmits.
    if (!headers.has('x-goog-api-key')) return next(input, init);
    const safeInit = { ...init, redirect: 'manual' as const };
    const endpoint = typeof input === 'string' ? input : input instanceof URL ? input.href : input.url;
    if (typeof init?.body !== 'string' || String(init.method).toUpperCase() !== 'POST' ||
        !/\/models\/[a-z0-9._-]+:(?:streamGenerateContent|generateContent)(?:[?#]|$)/i.test(endpoint)) return next(input, safeInit);
    let body; try { body = JSON.parse(init.body); } catch { return next(input, safeInit); }
    headers.delete('content-length');
    return sendWithOutputCapacity('gemini-native', endpoint, headers, body, init.signal ?? undefined,
      value => next(input, { ...safeInit, headers, body: JSON.stringify(value) }));
  };
}
