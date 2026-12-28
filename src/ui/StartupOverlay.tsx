/**
 * OpenHarness · Le Pont — surcouche de démarrage (Electron / React).
 *
 * À copier dans src/ui/ avec startup-overlay.css et le dossier fonts/.
 * À monter une seule fois, au-dessus de l’app, dans une racine position: relative :
 *
 *   const [appReady, setAppReady] = useState(false);
 *   const [startupDone, setStartupDone] = useState(false);
 *   ...
 *   <div className="app-root">
 *     <App onFirstPaint={() => setAppReady(true)} />
 *     {!startupDone && (
 *       <StartupOverlay appReady={appReady} onFinished={() => setStartupDone(true)} />
 *     )}
 *   </div>
 *
 * Le fond de fenêtre Electron (backgroundColor #0c0d11) et le premier rendu de
 * cette surcouche sont identiques : aucun flash entre le natif et React.
 * Ne pas remonter le composant au changement de thème ou de route.
 */

import { useLayoutEffect, useRef } from 'react';
import './startup-overlay.css';

export type StartupOverlayProps = {
  /** true quand l’app a peint son premier écran. La sortie attend ce signal. */
  appReady: boolean;
  /** Appelé une seule fois, quand le fondu de sortie est terminé. Démonter alors la surcouche. */
  onFinished: () => void;
  /** null (défaut) : suit prefers-reduced-motion. true/false : force le mode. */
  forceReducedMotion?: boolean | null;
};

const CORE_MS = 1500;
const FADE_MS = 300;
const REDUCED_HOLD_MS = 250;
const REDUCED_FADE_MS = 150;
const WORD_TRAVEL_PX = 10;
const TAGLINE_TRAVEL_PX = 8;
const TAGLINE_PEAK_OPACITY = 0.62;

function cubicBezier(x1: number, y1: number, x2: number, y2: number): (x: number) => number {
  const cx = 3 * x1;
  const bx = 3 * (x2 - x1) - cx;
  const ax = 1 - cx - bx;
  const cy = 3 * y1;
  const by = 3 * (y2 - y1) - cy;
  const ay = 1 - cy - by;
  const sampleX = (t: number) => ((ax * t + bx) * t + cx) * t;
  const sampleY = (t: number) => ((ay * t + by) * t + cy) * t;
  const slopeX = (t: number) => (3 * ax * t + 2 * bx) * t + cx;
  return (x: number) => {
    if (x <= 0) return 0;
    if (x >= 1) return 1;
    let t = x;
    for (let i = 0; i < 10; i += 1) {
      const err = sampleX(t) - x;
      if (Math.abs(err) < 1e-6) break;
      const d = slopeX(t);
      if (Math.abs(d) < 1e-6) break;
      t -= err / d;
    }
    if (t < 0 || t > 1 || Number.isNaN(t)) {
      let lo = 0;
      let hi = 1;
      t = x;
      for (let i = 0; i < 18; i += 1) {
        if (sampleX(t) < x) lo = t;
        else hi = t;
        t = (lo + hi) / 2;
      }
    }
    return sampleY(t);
  };
}

const ENTER = cubicBezier(0.22, 1, 0.36, 1);
const TRACE = cubicBezier(0.65, 0, 0.35, 1);
const EXIT = cubicBezier(0.4, 0, 0.2, 1);

const clamp01 = (v: number) => Math.min(1, Math.max(0, v));
const ms = (v: number) => v.toFixed(3);
const px = (v: number) => `${v.toFixed(3)}px`;

export function StartupOverlay({ appReady, onFinished, forceReducedMotion = null }: StartupOverlayProps) {
  const rootRef = useRef<HTMLDivElement>(null);
  const appReadyRef = useRef(appReady);
  const onFinishedRef = useRef(onFinished);
  appReadyRef.current = appReady;
  onFinishedRef.current = onFinished;

  useLayoutEffect(() => {
    const root = rootRef.current;
    if (!root) return;
    const icon = root.querySelector<SVGSVGElement>('.oh-startup__icon');
    if (!icon) return;
    const stems = Array.from(root.querySelectorAll<SVGPathElement>('.oh-startup__stem'));
    const arch = root.querySelector<SVGPathElement>('.oh-startup__arch');
    const halo = root.querySelector<SVGCircleElement>('.oh-startup__halo');
    const open = root.querySelector<HTMLSpanElement>('.oh-startup__open');
    const harness = root.querySelector<HTMLSpanElement>('.oh-startup__harness');
    const tagline = root.querySelector<HTMLParagraphElement>('.oh-startup__tagline');

    const reduced = forceReducedMotion !== null
      ? forceReducedMotion
      : window.matchMedia('(prefers-reduced-motion: reduce)').matches;
    const fadeMs = reduced ? REDUCED_FADE_MS : FADE_MS;
    const holdMs = reduced ? REDUCED_HOLD_MS : CORE_MS;
    root.classList.toggle('oh-startup--reduced', reduced);

    const drawWord = (t: number) => {
      if (open) {
        const p = reduced ? 1 : ENTER(clamp01((t - 930) / 270));
        open.style.opacity = ms(p);
        open.style.transform = `translateY(${px((1 - p) * WORD_TRAVEL_PX)})`;
      }
      if (harness) {
        const p = reduced ? 1 : ENTER(clamp01((t - 1000) / 270));
        harness.style.opacity = ms(p);
        harness.style.transform = `translateY(${px((1 - p) * WORD_TRAVEL_PX)})`;
      }
      if (tagline) {
        const p = reduced ? 1 : ENTER(clamp01((t - 1230) / 220));
        tagline.style.opacity = ms(p * TAGLINE_PEAK_OPACITY);
        tagline.style.transform = `translateY(${px((1 - p) * TAGLINE_TRAVEL_PX)})`;
      }
    };

    const draw = (t: number, readyAt: number | null) => {
      if (reduced) {
        icon.style.opacity = '1';
        icon.style.transform = 'scale(1)';
        stems.forEach((el) => { el.style.strokeDashoffset = '0'; });
        if (arch) arch.style.strokeDashoffset = '0';
        if (halo) {
          halo.style.opacity = '0';
          halo.style.transform = 'scale(0.5)';
        }
        drawWord(t);
      } else {
        // 80 → 300 ms : la tuile entre (opacité 0 → 1, échelle 0,94 → 1).
        const tile = ENTER(clamp01((t - 80) / 220));
        icon.style.opacity = ms(tile);
        icon.style.transform = `scale(${(0.94 + 0.06 * tile).toFixed(4)})`;

        // 160 → 480 ms : les deux montants, en parallèle.
        const stemsP = TRACE(clamp01((t - 160) / 320));
        stems.forEach((el) => { el.style.strokeDashoffset = (1 - stemsP).toFixed(4); });

        // 480 → 820 ms : l’arche, de gauche à droite.
        const archP = TRACE(clamp01((t - 480) / 340));
        if (arch) arch.style.strokeDashoffset = (1 - archP).toFixed(4);

        // 800 → 1120 ms : halo au sommet de l’arche.
        if (halo) {
          const hp = clamp01((t - 800) / 320);
          const hs = 0.5 + 0.9 * ENTER(clamp01(hp * 1.25));
          const ho = (1 - hp) * ENTER(clamp01(hp * 6)) * 0.85;
          halo.style.opacity = ms(ho);
          halo.style.transform = `scale(${hs.toFixed(3)})`;
        }

        // 930 → 1200 ms « Open », 1000 → 1270 ms « Harness », 1230 → 1450 ms le slogan.
        drawWord(t);
      }

      // Sortie : elle ne démarre qu’une fois l’app prête, jamais avant 1450/1500 ms.
      // Si appReady arrive après, la surcouche tient l’état final puis s’efface.
      const fadeStart = readyAt === null ? Infinity : Math.max(holdMs, readyAt);
      const out = Number.isFinite(fadeStart) ? EXIT(clamp01((t - fadeStart) / fadeMs)) : 0;
      root.style.opacity = ms(1 - out);
    };

    // Le premier timestamp rAF sert d’origine : robuste même dans une iframe
    // où requestAnimationFrame et performance.now() peuvent diverger.
    let start: number | null = null;
    let readyAt: number | null = null;
    let finished = false;
    let raf = 0;

    const finish = () => {
      if (finished) return;
      finished = true;
      root.style.opacity = '0';
      root.classList.add('oh-startup--done');
      onFinishedRef.current();
    };

    const tick = (now: number) => {
      if (finished) return;
      if (start === null) start = now;
      const t = Math.max(0, now - start);
      if (appReadyRef.current && readyAt === null) readyAt = t;
      draw(t, readyAt);
      const fadeStart = readyAt === null ? Infinity : Math.max(holdMs, readyAt);
      if (Number.isFinite(fadeStart) && t >= fadeStart + fadeMs) {
        finish();
        return;
      }
      raf = requestAnimationFrame(tick);
    };

    draw(0, null);
    raf = requestAnimationFrame(tick);
    return () => {
      finished = true;
      cancelAnimationFrame(raf);
    };
    // Le minuteur démarre une seule fois au montage. appReady et onFinished passent par des refs.
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [forceReducedMotion]);

  return (
    <div ref={rootRef} className="oh-startup" aria-hidden="true">
      <div className="oh-startup__lockup">
        <svg className="oh-startup__icon" viewBox="0 0 512 512" focusable="false">
          <defs>
            <linearGradient id="oh-startup-tile" x1="0" y1="0" x2="1" y2="1">
              <stop offset="0" stopColor="#F6F3FF" />
              <stop offset="1" stopColor="#E6EBFF" />
            </linearGradient>
            <linearGradient id="oh-startup-arch" x1="0" y1="0" x2="1" y2="1">
              <stop offset="0" stopColor="#5A4BDB" />
              <stop offset="1" stopColor="#E45873" />
            </linearGradient>
          </defs>
          <rect width="512" height="512" rx="116" fill="url(#oh-startup-tile)" />
          <path className="oh-startup__stem oh-startup__stem--left" pathLength={1} d="M180 112 V400" fill="none" stroke="#FFFFFF" strokeWidth={56} strokeLinecap="round" />
          <path className="oh-startup__stem oh-startup__stem--right" pathLength={1} d="M332 112 V400" fill="none" stroke="#FFFFFF" strokeWidth={56} strokeLinecap="round" />
          <path className="oh-startup__arch" pathLength={1} d="M180 288 Q256 196 332 288" fill="none" stroke="url(#oh-startup-arch)" strokeWidth={48} strokeLinecap="round" />
          <circle className="oh-startup__halo" cx={256} cy={242} r={26} fill="#FFFFFF" />
        </svg>
        <div className="oh-startup__word" role="img" aria-label="OpenHarness">
          <span className="oh-startup__open">Open</span>
          <span className="oh-startup__harness">Harness</span>
        </div>
        <p className="oh-startup__tagline">One Platform. Multiple AI Agents.</p>
      </div>
    </div>
  );
}

export default StartupOverlay;
