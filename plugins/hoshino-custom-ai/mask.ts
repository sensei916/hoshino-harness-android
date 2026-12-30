import type {Profile,Group,Level} from './schema.js';
// Positive grants only; unfamiliar tools (and multiplexed tools whose action isn't provably read-only) are never silently treated as reads.
const PURE=new Set(['read','read_image','file_fingerprint','repo_map_snapshot','project_symbol_index','lsp_diagnostics','get_device_info','phone_apps','phone_device_status','phone_app_configure_preview','phone_device_security_audit','phone_workspace_share_status','audio_master_status','mcp_servers','mcp_catalog','mcp_resources','mcp_prompts','custom_ai_list','custom_ai_get','custom_ai_read_knowledge','custom_ai_propose_patch','render_interactive_ui','web_search','web_fetch']);
const FILE_READ=new Set(['read','read_image','file_fingerprint','repo_map_snapshot','project_symbol_index','lsp_diagnostics','custom_ai_read_knowledge']);
export const FILE_WRITE=new Set(['write','edit','apply_patch','ast_edit']);
export function groupOf(name:string):Group|null{
 if(FILE_READ.has(name)||FILE_WRITE.has(name))return'files';
 if(['web_search','web_fetch'].includes(name))return'network';
 if(name==='get_device_info'||/^phone_(?:apps|device_status|app_configure_preview|device_security_audit|workspace_share_status|volume_status|observe|launch_app)$/.test(name))return'device';
 if(/^mcp__[a-z\d_-]+__[a-z\d_-]+$/i.test(name)||['mcp_servers','mcp_catalog','mcp_resources','mcp_prompts'].includes(name))return'mcp';
 if(name.startsWith('audio_master_')||['custom_ai_get','custom_ai_list','custom_ai_propose_patch','custom_ai_memory','render_interactive_ui','pin_interactive_ui'].includes(name))return'plugins';
 return null;
}
export function levelFor(p:Profile,name:string):Level{const g=groupOf(name);return g?p.capabilities[g]:'off';}
export function allowed(p:Profile,name:string,trial=false){if(trial)return false;const lvl=levelFor(p,name);if(lvl==='off')return false;if(lvl==='read')return PURE.has(name);return true;}
export function hiddenTools(p:Profile,all:readonly string[],trial=false){return all.filter(n=>!allowed(p,n,trial));}
