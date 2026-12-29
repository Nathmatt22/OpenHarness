/** Monotonic guard: only the most recently started async action may update UI. */
export function createLatestGuard(): { begin: () => number; isCurrent: (token: number) => boolean } {
  let current = 0;
  return {
    begin: () => {
      current += 1;
      return current;
    },
    isCurrent: (token: number) => token === current
  };
}
