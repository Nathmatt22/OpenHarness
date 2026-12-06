/** Minimal unified diff for checkpoint review (line-based, bounded). */

const MAX_LINES = 4000;

export interface DiffLine {
  kind: ' ' | '+' | '-';
  text: string;
}

function split(text: string): string[] {
  if (!String(text ?? '').length) return [];
  const lines = String(text ?? '').replace(/\r\n/g, '\n').split('\n');
  return lines.length > MAX_LINES ? [...lines.slice(0, MAX_LINES), '… (fichier tronqué)'] : lines;
}

/** Longest-common-subsequence table, bounded so huge files stay cheap. */
function lcs(a: string[], b: string[]): number[][] {
  const table = Array.from({ length: a.length + 1 }, () => new Array<number>(b.length + 1).fill(0));
  for (let i = a.length - 1; i >= 0; i -= 1) {
    for (let j = b.length - 1; j >= 0; j -= 1) {
      table[i][j] = a[i] === b[j] ? table[i + 1][j + 1] + 1 : Math.max(table[i + 1][j], table[i][j + 1]);
    }
  }
  return table;
}

export function diffLines(before: string, after: string): DiffLine[] {
  const a = split(before);
  const b = split(after);
  const table = lcs(a, b);
  const out: DiffLine[] = [];
  let i = 0;
  let j = 0;
  while (i < a.length && j < b.length) {
    if (a[i] === b[j]) {
      out.push({ kind: ' ', text: a[i] });
      i += 1; j += 1;
    } else if (table[i + 1][j] >= table[i][j + 1]) {
      out.push({ kind: '-', text: a[i] });
      i += 1;
    } else {
      out.push({ kind: '+', text: b[j] });
      j += 1;
    }
  }
  while (i < a.length) { out.push({ kind: '-', text: a[i] }); i += 1; }
  while (j < b.length) { out.push({ kind: '+', text: b[j] }); j += 1; }
  return out;
}

/** Unified diff text with a ---/+++ header (no hunk headers). */
export function unifiedDiff(before: string, after: string, label = 'file'): string {
  const lines = diffLines(before, after);
  const changed = lines.some((line) => line.kind !== ' ');
  if (!changed) return `${label} : aucune différence.`;
  return [`--- ${label}`, `+++ ${label}`, ...lines.map((line) => `${line.kind}${line.text}`)].join('\n');
}

export function diffStat(before: string, after: string): { added: number; removed: number } {
  let added = 0;
  let removed = 0;
  for (const line of diffLines(before, after)) {
    if (line.kind === '+') added += 1;
    else if (line.kind === '-') removed += 1;
  }
  return { added, removed };
}
