/** Normalize a delegate_task call into a bounded list of parallel tasks. */

export interface DelegationRequest {
  agentId?: string;
  tasks: string[];
}

export function normalizeDelegations(input: Record<string, unknown>): DelegationRequest {
  const agentId = typeof input.agent_id === 'string' ? input.agent_id.trim() : '';
  const single = typeof input.task === 'string' ? input.task.trim() : '';
  const list = Array.isArray(input.tasks)
    ? input.tasks.map((task) => (typeof task === 'string' ? task.trim() : '')).filter(Boolean)
    : [];
  const tasks = (list.length ? list : single ? [single] : []).slice(0, 4);
  return { agentId: agentId || undefined, tasks };
}

/** Pick the default delegate agent: Developer, then Assistant, then the first available. */
export function pickDefaultDelegationAgent<T extends { id: string }>(agents: T[]): T | undefined {
  return agents.find((agent) => agent.id === 'developer')
    ?? agents.find((agent) => agent.id === 'assistant')
    ?? agents[0];
}

/** Human-readable section for one sub-agent result. */
export function formatDelegationResults(tasks: string[], results: string[]): string {
  if (results.length === 1) return results[0];
  return results.map((result, index) => `## Sous-tâche ${index + 1} : ${tasks[index].slice(0, 80)}\n${result}`).join('\n\n');
}
