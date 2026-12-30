export interface Handoff {
  goal:string;facts:string[];changed_files_sha:Record<string,string>;current_step:string;next_action:string;
}
const clean=(s:string)=>s.replace(/(?:Bearer\s+|sk-)[\w./+-]+|(?:token|password|api[_-]?key)\s*[:=]\s*\S+/gi,'[redacted]').slice(0,1500);
export function handoff5(task:Handoff): Handoff {
  return {goal:clean(task.goal),facts:task.facts.slice(-12).map(clean),changed_files_sha:Object.fromEntries(
    Object.entries(task.changed_files_sha).filter(([p,v])=>!/(?:^|\/)\.env|secret|credentials/i.test(p)&&/^[a-f0-9]{64}$/.test(v))),
    current_step:clean(task.current_step),next_action:clean(task.next_action)};
}
