import { useEffect, useState } from 'react';
import { api, type AgentStep } from './types';
import { makeT, type Lang, type TFunction } from './i18n';
import { MATERIAL_VAR_KEYS, materialPalette, normalizeMaterialColor } from './material-color';

export type Page = 'chat' | 'code' | 'team' | 'settings' | 'agents' | 'automations' | 'study';
export type Mode = 'solo' | 'team';

/** Theme identifiers: OpenHarness, Claude, GPT and Material 3 identities, dark and light, plus the CLI terminal theme. */
export type ThemeId = 'dark' | 'light' | 'claude-dark' | 'claude-light' | 'gpt-dark' | 'gpt-light' | 'material-dark' | 'material-light' | 'cli';

const LANG_KEY = 'ui.language';
const THEME_KEY = 'ui.theme';
const AMOLED_KEY = 'ui.amoled';
const MATERIAL_COLOR_KEY = 'ui.materialColor';

export function useLang(data: any) {
  const [lang, setLangState] = useState<Lang>(() => {
    const stored = data?.settings?.[LANG_KEY];
    if (stored === 'en' || stored === 'fr') return stored;
    return navigator.language?.toLowerCase().startsWith('fr') ? 'fr' : 'en';
  });
  // The settings store loads asynchronously: re-sync once it arrives.
  useEffect(() => {
    const stored = data?.settings?.[LANG_KEY];
    if (stored === 'en' || stored === 'fr') setLangState(stored);
  }, [data?.settings?.[LANG_KEY]]);

  useEffect(() => {
    document.documentElement.lang = lang;
  }, [lang]);

  const setLang = async (next: Lang) => {
    setLangState(next);
    try { await api()('settings:set', { key: LANG_KEY, value: next }); } catch { /* keep in-memory value */ }
  };

  return { lang, setLang, t: makeT(lang) as TFunction };
}

export function useAppData() {
  const [data, setData] = useState({
    agents: [], connections: [], conversations: [], teams: [], vmes: [], endpoints: undefined, encryptionAvailable: true
  } as any);
  const [loadError, setLoadError] = useState('');
  const refresh = async () => {
    try { setData(await api()('app:init')); setLoadError(''); }
    catch (e) { setLoadError(String(e instanceof Error ? e.message : e)); }
  };
  useEffect(() => { void refresh(); }, []);
  return { data, loadError, refresh };
}

/**
 * Theme state: `dark` / `light` keep the OpenHarness look, `claude-dark` /
 * `claude-light` reproduce the Claude interface (colors, fonts, radii).
 * Persisted through the main-process settings store like the language.
 */
const THEME_IDS: ThemeId[] = ['dark', 'light', 'claude-dark', 'claude-light', 'gpt-dark', 'gpt-light', 'material-dark', 'material-light', 'cli'];
const isThemeId = (value: unknown): value is ThemeId => THEME_IDS.includes(value as ThemeId);

export function useTheme(data: any, amoled = false) {
  const [theme, setThemeState] = useState<ThemeId>(() => {
    const stored = data?.settings?.[THEME_KEY];
    return isThemeId(stored) ? stored : 'material-dark';
  });
  const [materialColor, setMaterialColorState] = useState(() => normalizeMaterialColor(data?.settings?.[MATERIAL_COLOR_KEY]));
  // The settings store loads asynchronously: re-sync once it arrives.
  useEffect(() => {
    const stored = data?.settings?.[THEME_KEY];
    if (isThemeId(stored)) setThemeState(stored);
  }, [data?.settings?.[THEME_KEY]]);
  useEffect(() => {
    setMaterialColorState(normalizeMaterialColor(data?.settings?.[MATERIAL_COLOR_KEY]));
  }, [data?.settings?.[MATERIAL_COLOR_KEY]]);
  useEffect(() => {
    const light = theme === 'light' || theme === 'claude-light' || theme === 'gpt-light' || theme === 'material-light';
    const claude = theme === 'claude-dark' || theme === 'claude-light';
    const gpt = theme === 'gpt-dark' || theme === 'gpt-light';
    const material = theme === 'material-dark' || theme === 'material-light';
    const cli = theme === 'cli';
    const root = document.documentElement;
    root.classList.toggle('light-root', light);
    root.classList.toggle('claude-root', claude);
    root.classList.toggle('gpt-root', gpt);
    root.classList.toggle('material-root', material);
    root.classList.toggle('cli-root', cli);
    // A chosen source colour rewrites the Material 3 roles inline; clearing it
    // removes the overrides so the baseline palette in style.css returns.
    const vars = material && materialColor ? materialPalette(materialColor, light, amoled) : null;
    for (const key of MATERIAL_VAR_KEYS) {
      if (vars) root.style.setProperty(key, vars[key]);
      else root.style.removeProperty(key);
    }
    const app = document.querySelector('.app');
    if (app) {
      app.classList.toggle('light', light);
      app.classList.toggle('claude', claude);
      app.classList.toggle('gpt', gpt);
      app.classList.toggle('material', material);
      app.classList.toggle('cli', cli);
    }
  }, [theme, materialColor, amoled]);
  const setTheme = async (next: ThemeId) => {
    setThemeState(next);
    try { await api()('settings:set', { key: THEME_KEY, value: next }); } catch { /* keep in-memory value */ }
  };
  const setMaterialColor = async (next: string) => {
    const clean = normalizeMaterialColor(next);
    setMaterialColorState(clean);
    try { await api()('settings:set', { key: MATERIAL_COLOR_KEY, value: clean }); } catch { /* keep in-memory value */ }
  };
  return {
    theme, setTheme, materialColor, setMaterialColor,
    light: theme === 'light' || theme === 'claude-light' || theme === 'gpt-light' || theme === 'material-light'
  };
}

/**
 * AMOLED switch: pure-black surfaces on dark themes, pure-white on light
 * themes, for every theme (OpenHarness and Claude alike). Persisted like the
 * theme and applied as a root class so the page background follows.
 */
export function useAmoled(data: any) {
  const [amoled, setAmoledState] = useState(() => data?.settings?.[AMOLED_KEY] === '1');
  useEffect(() => {
    const stored = data?.settings?.[AMOLED_KEY];
    if (stored === '1' || stored === '0') setAmoledState(stored === '1');
  }, [data?.settings?.[AMOLED_KEY]]);
  useEffect(() => {
    document.documentElement.classList.toggle('amoled-root', amoled);
  }, [amoled]);
  const setAmoled = async (next: boolean) => {
    setAmoledState(next);
    try { await api()('settings:set', { key: AMOLED_KEY, value: next ? '1' : '0' }); } catch { /* keep in-memory value */ }
  };
  return { amoled, setAmoled };
}

export type Activity = 'context' | 'sending' | 'thinking' | 'streaming' | 'reading' | 'writing' | 'creating' | 'deleting' | 'running' | 'vm' | 'web' | 'mcp' | 'skill' | 'queued' | 'idle';

export function useRealtime(
  onDelta: (d: any) => void,
  onChatError: (e: any) => void,
  onTeamTurn?: (d: any) => void,
  onTeamMessage?: (d: any) => void
) {
  const [missionId, setMissionId] = useState('');
  const [events, setEvents] = useState<any[]>([]);
  const [missionRunning, setMissionRunning] = useState(false);
  const [missionDone, setMissionDone] = useState('');
  // conversationId -> { agentId, activity } : what each thread's agent is doing.
  const [activities, setActivities] = useState<Record<string, { agentId?: string; activity: Activity }>>({});
  // conversationId -> ordered turn steps (thinking, web page, tool call…).
  const [steps, setSteps] = useState<Record<string, AgentStep[]>>({});
  useEffect(() => {
    const offs = [
      api().on('chat:delta', onDelta),
      api().on('chat:error', onChatError),
      // Team chat: one turn per participant, one event per finished answer, so
      // each bubble appears as soon as it is written instead of at the end.
      api().on('teamchat:turn', (x: any) => onTeamTurn?.(x)),
      api().on('teamchat:message', (x: any) => onTeamMessage?.(x)),
      api().on('mission:started', (x: any) => { setMissionId(x.missionId); setMissionRunning(true); }),
      api().on('mission:event', (x: any) => setEvents(prev => [...prev, x])),
      api().on('mission:done', (x: any) => { setMissionRunning(false); setMissionId(''); setMissionDone(x.status ?? 'completed'); }),
      api().on('agent:activity', (x: any) => {
        setActivities((prev) => {
          const next = { ...prev };
          if (!x.activity || x.activity === 'idle') delete next[x.conversationId];
          else next[x.conversationId] = { agentId: x.agentId, activity: x.activity };
          return next;
        });
      }),
      // Turn timeline: a step is emitted when it starts, then updated by id.
      api().on('agent:step', (x: any) => {
        if (!x?.conversationId || !x?.id) return;
        setSteps((prev) => {
          const list = [...(prev[x.conversationId] || [])];
          const index = list.findIndex((entry) => entry.id === x.id);
          const at = typeof x.at === 'number' ? x.at : Date.now();
          const previous = index === -1 ? undefined : list[index];
          const step = {
            id: x.id, kind: x.kind, detail: x.detail, text: x.text, status: x.status,
            startedAt: previous?.startedAt ?? at,
            endedAt: x.status === 'running' ? undefined : at
          } as AgentStep;
          if (index === -1) list.push(step); else list[index] = step;
          return { ...prev, [x.conversationId]: list.slice(-24) };
        });
      })
    ];
    return () => offs.forEach(off => off());
    // Handlers read live ids through refs, so a single subscription is enough.
  }, []);
  const clearSteps = (conversationId: string) => setSteps((prev) => {
    if (!conversationId || !prev[conversationId]) return prev;
    const next = { ...prev };
    delete next[conversationId];
    return next;
  });
  return { missionId, events, setEvents, missionRunning, missionDone, activities, steps, clearSteps };
}
