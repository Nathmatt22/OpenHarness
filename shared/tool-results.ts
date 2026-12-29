/**
 * Tool-result plumbing shared by the main process and the renderer.
 *
 * Action results (web pages, file reads, MCP tools, skills, runs) must stay in
 * the provider history: they are stored as a `user` message after the agent's
 * action lines. That message is plumbing, not speech, so the renderer hides it
 * and shows one compact, expandable activity row per result instead of the raw
 * page/file text.
 */

export const TOOL_RESULTS_PREFIX = 'Résultats des actions demandées';

export type ToolKind = 'web' | 'mcp' | 'skill' | 'file' | 'write' | 'create' | 'delete' | 'run' | 'vm' | 'other';

/**
 * One step of an agent turn: real phases of the model exchange (context
 * preparation, waiting for the response, optional reasoning, writing) and each
 * executed action. `thinking` is only emitted when the model really reasons.
 */
export type StepKind = 'context' | 'waiting' | 'thinking' | 'writing' | ToolKind;

export type StepStatus = 'running' | 'done' | 'failed';

export interface ToolEntry {
  kind: ToolKind;
  /** Optional caller tag echoed by the agent (`[t1]`). */
  tag: string;
  /** URL, path, tool name or summary taken from the result header. */
  detail: string;
  /** Result payload (page text, file content, command output…). */
  body: string;
  ok: boolean;
}

const KINDS: Record<string, ToolKind> = {
  WEB_CONTENT: 'web',
  MCP_RESULT: 'mcp',
  SKILL_CONTENT: 'skill',
  FILE_CONTENT: 'file',
  WRITE_RESULT: 'write',
  MKDIR_RESULT: 'create',
  DELETE_RESULT: 'delete',
  RUN_RESULT: 'run',
  ACTION_RESULT: 'other'
};

/** Result headers written by the main process, e.g. `WEB_CONTENT <url>`. */
const HEADER = /^(WEB_CONTENT|MCP_RESULT|SKILL_CONTENT|ACTION_RESULT|FILE_CONTENT|WRITE_RESULT|DELETE_RESULT|MKDIR_RESULT|RUN_RESULT|VM_[A-Z_]+)(?:\s*\[([^\]]{0,64})\])?(?:\s+(.*))?$/;

function kindOf(token: string): ToolKind {
  return KINDS[token] ?? (token.startsWith('VM_') ? 'vm' : 'other');
}

/** True for the internal result message the agent needs and the user does not. */
export function isToolResultsMessage(content: string): boolean {
  return typeof content === 'string' && content.startsWith(TOOL_RESULTS_PREFIX);
}

/** Split one stored result message into its individual results. */
export function parseToolResults(content: string): ToolEntry[] {
  if (!isToolResultsMessage(content)) return [];
  // The trailing "Continue à partir…" instruction belongs to no result.
  const body = content.split(/\n\s*Continue à partir de ces résultats/)[0];
  const entries: ToolEntry[] = [];
  let current: { token: string; tag: string; detail: string; lines: string[] } | null = null;
  const flush = () => {
    if (!current) return;
    const text = current.lines.join('\n').trim();
    entries.push({
      kind: kindOf(current.token),
      tag: current.tag,
      detail: current.detail,
      body: text,
      ok: !/(?:^|—\s*)(?:impossible|refus[ée]|échec|error)\b/i.test(current.detail)
    });
  };
  for (const line of body.split('\n')) {
    const header = HEADER.exec(line);
    if (header) {
      flush();
      current = { token: header[1], tag: header[2] ?? '', detail: (header[3] ?? '').trim(), lines: [] };
      continue;
    }
    if (current) current.lines.push(line);
  }
  flush();
  return entries;
}

/**
 * Blank out fenced code blocks (``` … ```) so code the model writes is never
 * mistaken for action markers or stripped from the visible answer. Fence lines
 * themselves are kept.
 */
export function maskFencedCode(content: string): string {
  let fenced = false;
  return String(content ?? '').split('\n').map((line) => {
    if (/^\s*```/.test(line)) { fenced = !fenced; return line; }
    return fenced ? '' : line;
  }).join('\n');
}

/** The model's own words in a round, without the action markers it emitted. */
export function stripActionLines(content: string): string {
  const source = String(content ?? '');
  let fenced = false;
  const kept = source.split('\n').flatMap((line) => {
    if (/^\s*```/.test(line)) { fenced = !fenced; return [line]; }
    if (fenced) return [line];
    return /^[ \t]*(WEB_SEARCH|WEB_READ|MTOOL|MSKILL|VM_[A-Z_]+|READ|WRITE|DELETE|MKDIR|RUN_WAIT|RUN)[ \t]*[:：].*$/i.test(line)
      ? [''] : [line];
  });
  return kept.join('\n').replace(/\n{3,}/g, '\n\n').trim();
}
