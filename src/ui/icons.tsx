import type { ComponentType } from 'react';
import { Sparkles, Code, Search, Check, Globe, Pen, Lock, Tasks, Gears, Add, ArrowUp, User, TextBubble, Pause, Ghost } from '@getpapillon/papicons';

type GlyphProps = { size?: number; color?: string };

function StudyGlyph({ size = 18, color = 'currentColor' }: GlyphProps) {
  return (
    <svg width={size} height={size} viewBox="0 0 24 24" fill="none" aria-hidden="true">
      <path d="M3 8.4 12 4.2l9 4.2-9 4.2-9-4.2Z" stroke={color} strokeWidth="1.7" strokeLinejoin="round" />
      <path d="M6.6 10.6v4.2c1.3 1.3 3.2 2 5.4 2s4.1-.7 5.4-2v-4.2M21 8.4v5.2" stroke={color} strokeWidth="1.7" strokeLinecap="round" strokeLinejoin="round" />
    </svg>
  );
}

function QuizGlyph({ size = 18, color = 'currentColor' }: GlyphProps) {
  return (
    <svg width={size} height={size} viewBox="0 0 24 24" fill="none" aria-hidden="true">
      <rect x="4" y="3.5" width="16" height="17" rx="3" stroke={color} strokeWidth="1.7" />
      <path d="M8 8.5h8M8 12h5.5M8 15.5h3.5" stroke={color} strokeWidth="1.7" strokeLinecap="round" />
      <path d="m15.2 14.2.9.9 1.8-2" stroke={color} strokeWidth="1.6" strokeLinecap="round" strokeLinejoin="round" />
    </svg>
  );
}

function CardsGlyph({ size = 18, color = 'currentColor' }: GlyphProps) {
  return (
    <svg width={size} height={size} viewBox="0 0 24 24" fill="none" aria-hidden="true">
      <rect x="7" y="4" width="13" height="13" rx="2.5" stroke={color} strokeWidth="1.7" />
      <path d="M4 7.5v9A3.5 3.5 0 0 0 7.5 20h8" stroke={color} strokeWidth="1.7" strokeLinecap="round" />
      <path d="M10.5 10.5h6M10.5 13.5h4" stroke={color} strokeWidth="1.6" strokeLinecap="round" />
    </svg>
  );
}

function PlanGlyph({ size = 18, color = 'currentColor' }: GlyphProps) {
  return (
    <svg width={size} height={size} viewBox="0 0 24 24" fill="none" aria-hidden="true">
      <rect x="3.5" y="5" width="17" height="15" rx="3" stroke={color} strokeWidth="1.7" />
      <path d="M3.5 9.5h17M8 3.2v3.6M16 3.2v3.6" stroke={color} strokeWidth="1.7" strokeLinecap="round" />
      <path d="m8 14.2 1.7 1.7 3.3-3.6M15 14.2h2.5" stroke={color} strokeWidth="1.6" strokeLinecap="round" strokeLinejoin="round" />
    </svg>
  );
}

function CopyGlyph({ size = 18, color = 'currentColor' }: GlyphProps) {
  return (
    <svg width={size} height={size} viewBox="0 0 24 24" fill="none" aria-hidden="true">
      <rect x="8" y="8" width="12" height="12" rx="2.5" stroke={color} strokeWidth="1.7" />
      <path d="M16 8V6.5A2.5 2.5 0 0 0 13.5 4h-7A2.5 2.5 0 0 0 4 6.5v7A2.5 2.5 0 0 0 6.5 16H8" stroke={color} strokeWidth="1.7" strokeLinecap="round" />
    </svg>
  );
}

function DownloadGlyph({ size = 18, color = 'currentColor' }: GlyphProps) {
  return (
    <svg width={size} height={size} viewBox="0 0 24 24" fill="none" aria-hidden="true">
      <path d="M12 4v10.5m0 0 4-4m-4 4-4-4M5 19.5h14" stroke={color} strokeWidth="1.7" strokeLinecap="round" strokeLinejoin="round" />
    </svg>
  );
}

/** Verified against @getpapillon/papicons 0.2.3 exports; study glyphs are local SVG. */
const map = {
  sparkles: Sparkles, code: Code, search: Search, check: Check,
  globe: Globe, edit: Pen, shield: Lock, layers: Tasks,
  chart: Tasks, workflow: Tasks, settings: Gears, plus: Add,
  send: ArrowUp, users: User, chat: TextBubble, stop: Pause,
  monitor: Globe, ghost: Ghost,
  study: StudyGlyph, quiz: QuizGlyph, cards: CardsGlyph, plan: PlanGlyph,
  copy: CopyGlyph, download: DownloadGlyph
} as const;

export type IconName = keyof typeof map;

export function PapIcon({ name, size = 17, className }: { name: string; size?: number; className?: string }) {
  const Icon: ComponentType<GlyphProps> = (map as Record<string, ComponentType<GlyphProps>>)[name] ?? Sparkles;
  return (
    <span className={`pi ${className ?? ''}`}>
      <Icon size={size} color="currentColor" />
    </span>
  );
}

export function Logo({ size = 18 }: { size?: number }) {
  return (
    <svg width={size} height={size} viewBox="0 0 24 24" fill="none" aria-hidden="true">
      <path d="M7 5v14M17 5v14M7 12h10" stroke="#fff" strokeWidth="2.3" strokeLinecap="round" strokeLinejoin="round" />
    </svg>
  );
}
