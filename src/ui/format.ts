const lang = () => (typeof document !== 'undefined' && document.documentElement.lang === 'en' ? 'en' : 'fr');

/** Compact duration: "840 ms", "3,2 s", "2 min 5 s". */
export function formatDuration(ms: number): string {
  if (ms < 1000) return `${Math.round(ms)} ms`;
  if (ms < 59_950) return `${new Intl.NumberFormat(lang(), { maximumFractionDigits: 1 }).format(ms / 1000)} s`;
  const totalSeconds = Math.round(ms / 1000);
  const minutes = Math.floor(totalSeconds / 60);
  const rest = totalSeconds % 60;
  return `${minutes} min ${rest} s`;
}
