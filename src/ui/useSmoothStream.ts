import { useEffect, useRef, useState } from 'react';

/**
 * Reveals streamed text at a steady pace instead of in network chunks.
 * The reveal catches up automatically when the provider sends a big burst,
 * so the answer never lags behind the stream.
 */
export function useSmoothStream(text: string): string {
  const [shown, setShown] = useState(text);
  const held = useRef(text);
  const target = useRef(text);
  const frame = useRef<number | null>(null);
  const reduced = typeof window !== 'undefined'
    && typeof window.matchMedia === 'function'
    && window.matchMedia('(prefers-reduced-motion: reduce)').matches;

  useEffect(() => {
    target.current = text;
    if (reduced) { held.current = text; setShown(text); return; }
    // New message, reset or edited history: snap instead of replaying.
    if (!text.startsWith(held.current) || text.length < held.current.length) {
      held.current = text;
      setShown(text);
      return;
    }
    if (held.current === text) return;

    const tick = () => {
      const current = held.current;
      const remaining = target.current.length - current.length;
      if (remaining <= 0) {
        frame.current = null;
        return;
      }
      // ~60fps: a sixth of the backlog per frame, at least two characters.
      const step = Math.max(2, Math.ceil(remaining / 6));
      held.current = target.current.slice(0, current.length + step);
      setShown(held.current);
      frame.current = requestAnimationFrame(tick);
    };
    if (frame.current === null) frame.current = requestAnimationFrame(tick);
    return () => {
      if (frame.current !== null) { cancelAnimationFrame(frame.current); frame.current = null; }
    };
  }, [text, reduced]);

  return shown;
}
