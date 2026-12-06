/**
 * Which tool calls need a human "allow?" before running.
 *
 * The goal is safety without friction: reading, editing and normal builds stay
 * automatic; destructive shell commands, deletions and commits ask first when
 * the user enabled approval gates.
 */

const DANGEROUS = [
  /\brm\s+-[a-z]*r[a-z]*f|\brm\s+-[a-z]*f[a-z]*r/i,
  /\bsudo\b|\bdoas\b/i,
  /\bgit\s+reset\s+--hard|\bgit\s+clean\s+-[a-z]*f|\bgit\s+push\b/i,
  /\bchmod\s+777|\bchown\b/i,
  /\bmkfs\b|\bdd\s+if=|\bdiskpart\b|\bformat\s+[a-z]:/i,
  /\b(curl|wget)\b[^|]*\|\s*(ba|z|da)?sh\b/i,
  /\bnpm\s+publish\b|\bpnpm\s+publish\b|\byarn\s+npm\s+publish\b/i,
  /\bshutdown\b|\breboot\b|\bpoweroff\b/i,
  /\bdel\s+\/[sq]\b|\brd\s+\/s\b/i,
  /:\(\)\s*\{.*\};\s*:/i
];

export function approvalReason(name: string, input: Record<string, unknown>): string {
  if (name === 'delete_path') return 'suppression de fichier ou de dossier';
  if (name === 'git_commit') return 'création d’un commit git';
  if (name === 'run_command') {
    const command = String(input.command ?? '');
    if (DANGEROUS.some((pattern) => pattern.test(command))) return 'commande potentiellement destructive';
  }
  return '';
}

/** Tools the user chose to always allow in this installation. */
export function parseAllowedTools(value: string): Set<string> {
  return new Set(value.split(',').map((entry) => entry.trim()).filter(Boolean));
}

export function allowedToolsValue(current: string, tool: string): string {
  const set = parseAllowedTools(current);
  set.add(tool);
  return [...set].join(',');
}
