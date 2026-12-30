import {mkdir, open, rename, rm, realpath, chmod} from 'node:fs/promises';
import {join, isAbsolute} from 'node:path';
import {randomUUID} from 'node:crypto';

export type Policy = 'none' | 'manual' | 'read-only';
export interface BootstrapOptions {
  home: string; workspace: string; model: string; reviewModel?: string; port: number;
  policy: Policy; node?: string; mcp?: string;
}
function quote(s: string) {
  if (!s || /[\u0000-\u001f\u007f]/.test(s)) throw Error('配置值包含非法字符');
  return JSON.stringify(s);
}
export function config(o: BootstrapOptions) {
  if (!isAbsolute(o.workspace) || !Number.isInteger(o.port) || o.port < 1 || o.port > 65535) throw Error('无效的工作区或网关端口');
  const full = o.policy === 'none';
  const base = 'http://127.0.0.1:'+o.port+'/codex-v1';
  return `# Managed by Hoshino Harness M4. Never store provider credentials here.
model_provider = "hoshino_gateway"
model = ${quote(o.model)}
review_model = ${quote(o.reviewModel ?? o.model)}
approval_policy = "${full?'never':'on-request'}"
sandbox_mode = "${full?'danger-full-access':'read-only'}"
allow_login_shell = true
web_search = "live"
tool_output_token_limit = 12000
check_for_update_on_startup = false
project_doc_max_bytes = 65536
project_doc_fallback_filenames = ["AGENTS.md", "CLAUDE.md", "PLAN.md"]

[analytics]
enabled = false
[feedback]
enabled = false
[notice]
hide_full_access_warning = ${full}
hide_world_writable_warning = ${full}
hide_rate_limit_model_nudge = true
[features]
multi_agent = true
shell_tool = true
shell_snapshot = true
enable_request_compression = true
mcp_lazy_stdio_startup = true
[shell_environment_policy]
exclude = ["HOSHINO_INTERNAL_GATEWAY_TOKEN", "HOSHINO_MCP_*", "OPENAI_API_KEY", "CODEX_API_KEY"]

[model_providers.hoshino_gateway]
name = "Hoshino Unified Quota Gateway"
base_url = "${base}"
wire_api = "responses"
model_catalog_url = "${base}/models.json"
env_key = "HOSHINO_INTERNAL_GATEWAY_TOKEN"
stream_idle_timeout_ms = 300000
request_max_retries = 0
stream_max_retries = 0
[model_providers.hoshino_gateway.capabilities]
remote_compaction = "unsupported"

[mcp_servers.hoshino_native]
enabled = true
required = true
command = ${quote(o.node ?? '/usr/bin/node')}
args = [${quote(o.mcp ?? '/opt/hoshino/node-host/dist/codex-native-mcp.js')}]
env_vars = ["HOSHINO_MCP_ENDPOINT", "HOSHINO_MCP_TOKEN"]
startup_timeout_sec = 5.0
tool_timeout_sec = 300.0
supports_parallel_tool_calls = true
startup_readiness = "catalog"

[projects.${quote(o.workspace)}]
trust_level = "trusted"
`;
}

export async function bootstrap(o: BootstrapOptions) {
  const contents = config({...o, workspace: await realpath(o.workspace)});
  await mkdir(o.home,{recursive:true,mode:0o700});
  await chmod(o.home,0o700);
  const dest=join(o.home,'config.toml'), tmp=dest+'.'+randomUUID();
  try {
    const out=await open(tmp,'wx',0o600);
    try {await out.writeFile(contents); await out.sync();} finally {await out.close();}
    await rename(tmp,dest);
  } finally {await rm(tmp,{force:true});}
  return dest;
}
