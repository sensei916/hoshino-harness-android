/** pi-ai owns the API protocol; accept common copied endpoint URLs at its boundary. */
export function providerBaseURL(type: string, input: string): string {
  const url = new URL(input.trim());
  let path = url.pathname.replace(/\/+$/, '');
  if (type === 'anthropic') {
    path = path.replace(/\/messages$/, '').replace(/\/v1$/, '');
  } else if (type === 'gemini-native') {
    if (!['http:', 'https:'].includes(url.protocol) || url.username || url.password || url.search || url.hash) {
      throw new Error('Invalid Gemini endpoint');
    }
    path = path.replace(/\/models(?:\/[a-z0-9._-]+:(?:streamGenerateContent|generateContent))?$/i, '');
    if (/\/openai$/i.test(path)) throw new Error('Gemini native requires a native endpoint, not /openai');
    if (!/\/v1(?:beta|alpha)?$/i.test(path)) path += '/v1beta';
  } else {
    path = path.replace(type === 'openai-responses' ? /\/responses$/ : /\/chat\/completions$/, '');
    if (!path) path = '/v1';
  }
  url.pathname = path || '/';
  return url.toString().replace(/\/$/, '');
}
