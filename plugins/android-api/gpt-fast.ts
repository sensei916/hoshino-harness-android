/**
 * 288 backwards-compatible entry point: re-exports the protocol-first all-model fast layer from ./model-fast.ts
 * so existing callers/tests importing `./gpt-fast.js` keep working seamlessly without model-name regex lock-in.
 */
export * from './model-fast.js';
