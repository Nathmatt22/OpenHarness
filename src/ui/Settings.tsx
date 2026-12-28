import { useEffect, useRef, useState } from 'react';
import { PapIcon } from './icons';
import { Agent, Connection, DebugLogInfo, DesktopUpdate, Endpoints, Team, Vme, McpStatus, SkillInfo, SearchConfig, BrowserStatus, SiteAccount, UsageSummary, api } from './types';
import { parseFolderFlags, encodeFolderFlags, reencodeEditedFolders } from '../../shared/workspace-flags';
import { MATERIAL_SEEDS } from './material-color';
import type { Lang, TFunction } from './i18n';

const SETTINGS_SECTIONS = [
  'appearance', 'connections', 'teams', 'vme', 'mcp', 'skills',
  'agent', 'websearch', 'browser', 'accounts', 'usage', 'logs', 'feedback', 'update'
] as const;
type SettingsSection = typeof SETTINGS_SECTIONS[number];

const CONNECTION_DEFAULT_BASE_URL = 'http://localhost:11434/v1';

function modelsOf(connection: Connection): string[] {
  if (connection.models?.length) return connection.models;
  return connection.model ? [connection.model] : [];
}

export function SettingsPage({ data, refresh, notice, setNotice, lang, onLangChange, t, theme, onThemeChange, showUsage, onShowUsageChange, amoled, onAmoledChange, materialColor, onMaterialColorChange, anchor, onBack }: {
  data: any; refresh: () => Promise<void>; notice: string; setNotice: (n: string) => void;
  lang: Lang; onLangChange: (l: Lang) => void; t: TFunction;
  theme?: string; onThemeChange?: (theme: 'dark' | 'light' | 'claude-dark' | 'claude-light' | 'gpt-dark' | 'gpt-light' | 'material-dark' | 'material-light' | 'cli') => void;
  showUsage?: boolean; onShowUsageChange?: (next: boolean) => void;
  amoled?: boolean; onAmoledChange?: (next: boolean) => void;
  materialColor?: string; onMaterialColorChange?: (next: string) => void;
  anchor?: string;
  /** Return to the view the user was on before opening Settings. */
  onBack?: () => void;
}) {
  const [testing, setTesting] = useState('');
  const [section, setSection] = useState<SettingsSection>('appearance');
  // Editing an existing row prefills its form; saving then updates in place.
  const [editingConnection, setEditingConnection] = useState<Connection | null>(null);
  // Provider form: type, base URL and the full model list (one provider, many models).
  const [connType, setConnType] = useState<'claude' | 'openai' | 'custom'>('claude');
  const [connBaseUrl, setConnBaseUrl] = useState('');
  const [connModels, setConnModels] = useState<string[]>([]);
  const [connModelDraft, setConnModelDraft] = useState('');
  const [editingMcp, setEditingMcp] = useState<McpStatus | null>(null);
  // Desktop update card: latest GitHub release, download then install.
  const [updateInfo, setUpdateInfo] = useState<DesktopUpdate | null>(null);
  const [updateState, setUpdateState] = useState<'idle' | 'checking' | 'uptodate' | 'available' | 'downloading' | 'ready' | 'error'>('idle');
  const [updatePercent, setUpdatePercent] = useState(0);
  const [updateError, setUpdateError] = useState('');
  const [updateResult, setUpdateResult] = useState('');
  const [testResult, setTestResult] = useState<Record<string, 'ok' | 'err'>>({});
  const [teamFolders, setTeamFolders] = useState<string[]>([]);
  const [teamAllowRun, setTeamAllowRun] = useState(false);
  const [teamVme, setTeamVme] = useState('');
  const [teamVmRun, setTeamVmRun] = useState(false);
  const [editingTeam, setEditingTeam] = useState<Team | null>(null);
  const [teamAgents, setTeamAgents] = useState<string[]>([]);
  const [mcpServers, setMcpServers] = useState<McpStatus[]>([]);
  const [mcpBusy, setMcpBusy] = useState('');
  const [skills, setSkills] = useState<SkillInfo[]>([]);
  const [skillSources, setSkillSources] = useState<{ source: string; dir: string; exists: boolean }[]>([]);
  const [skillPreview, setSkillPreview] = useState<{ name: string; body: string } | null>(null);
  const [skillsOn, setSkillsOn] = useState(data?.settings?.['skills.enabled'] !== '0');
  const [logsOn, setLogsOn] = useState(data?.settings?.['debug.logging'] === '1');
  const [logInfo, setLogInfo] = useState<DebugLogInfo | null>(null);
  const [logTail, setLogTail] = useState('');
  const [logBusy, setLogBusy] = useState(false);
  const [debugExplain, setDebugExplain] = useState('');
  const [debugExplainBusy, setDebugExplainBusy] = useState(false);
  // Optional web-search API (provider + encrypted key kept in the main process).
  const [searchCfg, setSearchCfg] = useState<SearchConfig | null>(null);
  const [searchProvider, setSearchProvider] = useState('');
  const [searchKey, setSearchKey] = useState('');
  const [searchBusy, setSearchBusy] = useState('');
  const [searchResult, setSearchResult] = useState('');
  // Agent browser: window state and “show while navigating” preference.
  const [browserInfo, setBrowserInfo] = useState<BrowserStatus | null>(null);
  // Saved site accounts the agent may use to log in (passwords never come back here).
  const [siteAccounts, setSiteAccounts] = useState<SiteAccount[]>([]);
  const [editingAccount, setEditingAccount] = useState<SiteAccount | null>(null);
  const accountFormRef = useRef<HTMLFormElement>(null);
  const [usage, setUsage] = useState<UsageSummary | null>(null);
  // In-app feedback: category + message, technical fields filled by the main process.
  const [feedbackCfg, setFeedbackCfg] = useState<{ configured: boolean; version: string; platform: string } | null>(null);
  const [feedbackCategory, setFeedbackCategory] = useState<'' | 'bug' | 'suggestion'>('');
  const [feedbackMessage, setFeedbackMessage] = useState('');
  const [feedbackBusy, setFeedbackBusy] = useState(false);
  const [feedbackResult, setFeedbackResult] = useState<{ ok: boolean; text: string } | null>(null);
  const [browserHeaded, setBrowserHeaded] = useState(data?.settings?.['browser.headed'] !== '0');
  const [browserDomains, setBrowserDomains] = useState(data?.settings?.['browser.domains'] ?? '');
  const endpoints: Endpoints | undefined = data.endpoints;
  const connectionFormRef = useRef<HTMLFormElement>(null);
  const teamFormRef = useRef<HTMLFormElement>(null);
  const vmeFormRef = useRef<HTMLFormElement>(null);
  const mcpFormRef = useRef<HTMLFormElement>(null);
  const noticeType = notice.startsWith('✓') ? '' : 'error';

  // The sidebar's “Paramètres” entry opens this page; anchors target a section.
  useEffect(() => {
    if (!anchor) return;
    const mapped = anchor.replace(/^set-/, '') as SettingsSection;
    if ((SETTINGS_SECTIONS as readonly string[]).includes(mapped)) setSection(mapped);
  }, [anchor]);

  useEffect(() => {
    setLogsOn(data?.settings?.['debug.logging'] === '1');
  }, [data?.settings?.['debug.logging']]);

  // Initial read is silent: the Android companion has no IPC bridge.
  useEffect(() => { void refreshLogs(false, true); }, []);

  useEffect(() => {
    void (async () => {
      try {
        const config = await api()('search:config');
        setSearchCfg(config);
        setSearchProvider(config.provider || '');
      } catch { /* no IPC (mobile companion) */ }
    })();
  }, []);

  useEffect(() => { setBrowserHeaded(data?.settings?.['browser.headed'] !== '0'); }, [data?.settings?.['browser.headed']]);

  useEffect(() => {
    void (async () => {
      try { setFeedbackCfg(await api()('feedback:config')); } catch { /* no IPC (mobile companion) */ }
    })();
  }, []);

  const feedbackErrorText = (err: unknown) => {
    const raw = String(err instanceof Error ? err.message : err);
    if (raw.includes('FEEDBACK_NOT_CONFIGURED')) return t('feedback.errNotConfigured');
    if (raw.includes('FEEDBACK_CATEGORY_REQUIRED')) return t('feedback.errCategory');
    if (raw.includes('FEEDBACK_MESSAGE_REQUIRED')) return t('feedback.errMessage');
    if (raw.includes('FEEDBACK_MESSAGE_TOO_LONG')) return t('feedback.errTooLong');
    if (raw.includes('FEEDBACK_NETWORK') || raw.includes('FEEDBACK_HTTP')) return t('feedback.errSend');
    return raw;
  };

  const sendFeedback = async () => {
    if (feedbackCategory !== 'bug' && feedbackCategory !== 'suggestion') {
      setFeedbackResult({ ok: false, text: t('feedback.errCategory') });
      return;
    }
    const message = feedbackMessage.trim();
    if (!message) {
      setFeedbackResult({ ok: false, text: t('feedback.errMessage') });
      return;
    }
    if (feedbackCfg && !feedbackCfg.configured) {
      setFeedbackResult({ ok: false, text: t('feedback.errNotConfigured') });
      return;
    }
    setFeedbackBusy(true);
    setFeedbackResult(null);
    try {
      await api()('feedback:send', { category: feedbackCategory, message });
      setFeedbackMessage('');
      setFeedbackResult({ ok: true, text: t('feedback.sent') });
    } catch (err) {
      setFeedbackResult({ ok: false, text: feedbackErrorText(err) });
    } finally {
      setFeedbackBusy(false);
    }
  };

  const refreshUsage = async () => {
    try { setUsage(await api()('usage:summary')); } catch { /* no IPC */ }
  };

  useEffect(() => { void refreshUsage(); }, []);

  const refreshAccounts = async () => {
    try { setSiteAccounts(await api()('accounts:list')); } catch { /* no IPC (mobile companion) */ }
  };

  useEffect(() => { void refreshAccounts(); }, []);

  const saveAccount = async (e: React.FormEvent<HTMLFormElement>) => {
    e.preventDefault();
    const f = new FormData(e.currentTarget);
    try {
      await api()('accounts:save', {
        id: editingAccount?.id,
        name: String(f.get('name') || ''),
        site: String(f.get('site') || ''),
        loginUrl: String(f.get('loginUrl') || ''),
        username: String(f.get('username') || ''),
        password: String(f.get('password') || ''),
        notes: String(f.get('notes') || '')
      });
      setEditingAccount(null);
      accountFormRef.current?.reset();
      await refreshAccounts();
      setNotice(t('set.accountSaved'));
    } catch (err) { setNotice(String(err instanceof Error ? err.message : err)); }
  };

  const deleteAccount = async (id: string) => {
    try {
      await api()('accounts:delete', { id });
      if (editingAccount?.id === id) setEditingAccount(null);
      await refreshAccounts();
    } catch (err) { setNotice(String(err instanceof Error ? err.message : err)); }
  };

  const refreshBrowser = async () => {
    try { setBrowserInfo(await api()('browser:status')); } catch { /* no IPC */ }
  };

  const toggleBrowserHeaded = async (next: boolean) => {
    setBrowserHeaded(next);
    try { await api()('settings:set', { key: 'browser.headed', value: next ? '1' : '0' }); } catch { /* keep in-memory */ }
  };

  const saveBrowserDomains = async (value: string) => {
    setBrowserDomains(value);
    try { await api()('settings:set', { key: 'browser.domains', value }); } catch { /* keep in-memory */ }
  };

  const saveAgentSettings = async (e: React.FormEvent<HTMLFormElement>) => {
    e.preventDefault();
    const f = new FormData(e.currentTarget);
    const values: [string, string][] = [
      ['agent.maxTokens', String(f.get('maxTokens') || '8192')],
      ['agent.maxRounds', String(f.get('maxRounds') || '16')],
      ['agent.verifyCommand', String(f.get('verifyCommand') || '')],
      ['agent.nativeTools', f.get('nativeTools') ? '1' : '0'],
      ['agent.sandbox', String(f.get('sandbox') || 'auto')],
      ['agent.approvals', f.get('approvals') ? '1' : '0'],
      ['agent.fallbackConnection', String(f.get('fallbackConnection') || '')],
      ['agent.contextBudget', String(f.get('contextBudget') || '120000')]
    ];
    try {
      for (const [key, value] of values) await api()('settings:set', { key, value });
      await refresh();
      setNotice(t('set.agentSaved'));
    } catch (err) { setNotice(String(err instanceof Error ? err.message : err)); }
  };

  const saveSearch = async () => {
    setSearchBusy('save');
    try {
      const next = await api()('search:save', { provider: searchProvider, apiKey: searchKey || undefined });
      setSearchCfg((current) => current ? { ...current, provider: next.provider, hasKey: next.hasKey } : current);
      setSearchKey('');
      setNotice(t('set.searchSaved'));
    } catch (err) { setNotice(String(err instanceof Error ? err.message : err)); }
    finally { setSearchBusy(''); }
  };

  const testSearch = async () => {
    setSearchBusy('test'); setSearchResult('');
    try {
      await api()('search:test', { provider: searchProvider, apiKey: searchKey || undefined });
      setSearchResult(t('set.searchOk'));
    } catch (err) { setSearchResult(String(err instanceof Error ? err.message : err)); }
    finally { setSearchBusy(''); }
  };

  const clearSearchKey = async () => {
    setSearchBusy('clear');
    try {
      const next = await api()('search:save', { provider: searchProvider, clearKey: true });
      setSearchCfg((current) => current ? { ...current, provider: next.provider, hasKey: next.hasKey } : current);
    } catch (err) { setNotice(String(err instanceof Error ? err.message : err)); }
    finally { setSearchBusy(''); }
  };

  /** Add one or several model IDs (comma or newline separated) to the provider. */
  const addConnModels = (raw = connModelDraft) => {
    const parts = raw.split(/[\n,]/).map((value) => value.trim()).filter(Boolean);
    if (!parts.length) return;
    setConnModels((prev) => [...new Set([...prev, ...parts])].slice(0, 100));
    setConnModelDraft('');
  };

  const removeConnModel = (model: string) => setConnModels((prev) => prev.filter((value) => value !== model));

  const makeConnDefault = (model: string) => setConnModels((prev) => [model, ...prev.filter((value) => value !== model)]);

  const changeConnType = (next: 'claude' | 'openai' | 'custom') => {
    setConnType(next);
    if (next === 'custom') {
      // OpenAI-compatible endpoint: prefill editable defaults (Ollama-style).
      setConnBaseUrl((prev) => (prev.trim() ? prev : CONNECTION_DEFAULT_BASE_URL));
      setConnModels((prev) => (prev.length ? prev : ['llama3.2']));
    } else {
      setConnBaseUrl('');
    }
  };

  const startEditConnection = (c: Connection) => {
    setEditingConnection(c);
    setConnType((['claude', 'openai', 'custom'].includes(c.type) ? c.type : 'claude') as 'claude' | 'openai' | 'custom');
    setConnBaseUrl(c.base_url || '');
    setConnModels(modelsOf(c));
    setConnModelDraft('');
    setSection('connections');
  };

  const cancelEditConnection = () => {
    setEditingConnection(null);
    setConnType('claude');
    setConnBaseUrl('');
    setConnModels([]);
    setConnModelDraft('');
  };

  const save = async (e: React.FormEvent<HTMLFormElement>) => {
    e.preventDefault();
    const form = e.currentTarget;
    const f = new FormData(form);
    const pending = connModelDraft.trim();
    const models = [...new Set([...connModels, ...pending.split(/[\n,]/).map((v) => v.trim()).filter(Boolean)])].slice(0, 100);
    if (!models.length) { setNotice(t('set.modelsEmpty')); return; }
    const payload = {
      name: String(f.get('name') || ''), type: connType,
      baseUrl: connType === 'custom' ? connBaseUrl : '', apiKey: String(f.get('apiKey') || ''),
      model: models[0], models
    };
    try {
      await api()('connection:save', { ...payload, id: editingConnection?.id });
      cancelEditConnection();
      connectionFormRef.current?.reset();
      await refresh();
      setNotice(t('set.savedConnection'));
    } catch (err) { setNotice(String(err instanceof Error ? err.message : err)); }
  };

  const test = async (payload: any, key: string) => {
    setTesting(key); setNotice('');
    try {
      await api()('connection:test', payload);
      setTestResult((prev) => ({ ...prev, [key]: 'ok' }));
    } catch (err) {
      setTestResult((prev) => ({ ...prev, [key]: 'err' }));
      setNotice(String(err instanceof Error ? err.message : err));
    } finally { setTesting(''); }
  };

  const saveTeam = async (e: React.FormEvent<HTMLFormElement>) => {
    e.preventDefault();
    const form = e.currentTarget;
    const f = new FormData(form);
    try {
      const originalFolders = editingTeam ? (JSON.parse(editingTeam.folders || '[]') as string[]) : [];
      const folders = editingTeam ? reencodeEditedFolders(originalFolders, teamFolders) : teamFolders;
      await api()('team:save', {
        id: editingTeam?.id,
        name: String(f.get('name') || ''), agentIds: teamAgents, folders, allowRun: teamAllowRun,
        virtualMachineId: teamVme || undefined, vmAllowRun: teamVmRun
      });
      setEditingTeam(null);
      teamFormRef.current?.reset();
      setTeamAgents([]);
      setTeamFolders([]);
      setTeamAllowRun(false);
      setTeamVme('');
      setTeamVmRun(false);
      await refresh();
      setNotice(t('set.savedTeam'));
    } catch (err) { setNotice(String(err instanceof Error ? err.message : err)); }
  };

  /** Load an existing team into the form (name, agents, folders, switches). */
  const startEditTeam = (team: Team) => {
    setEditingTeam(team);
    setTeamAgents(JSON.parse(team.agent_ids) as string[]);
    setTeamFolders(decodeFolders(team.folders));
    setTeamAllowRun(team.allow_run === 1);
    setTeamVme(team.virtual_machine || '');
    setTeamVmRun(team.vm_allow_run === 1);
    document.getElementById('set-teams')?.scrollIntoView({ behavior: 'smooth', block: 'start' });
  };

  const cancelEditTeam = () => {
    setEditingTeam(null);
    setTeamAgents([]);
    setTeamFolders([]);
    setTeamAllowRun(false);
    setTeamVme('');
    setTeamVmRun(false);
  };

  /** Create a virtual environment from the settings form. */
  const createVme = async (e: React.FormEvent<HTMLFormElement>) => {
    e.preventDefault();
    const form = e.currentTarget;
    const f = new FormData(form);
    const pages = String(f.get('pages') || '').split('\n').map((l) => l.trim()).filter(Boolean);
    try {
      await api()('vme:create', { name: String(f.get('name') || ''), pages });
      vmeFormRef.current?.reset();
      await refresh();
      setNotice(t('set.savedVme'));
    } catch (err) { setNotice(String(err instanceof Error ? err.message : err)); }
  };

  /** Rebind a team's virtual environment (settings list, one click). */
  const setTeamVmeAssignment = async (teamId: string, virtualMachineId: string | null) => {
    try {
      const team = data.teams.find((t_: any) => t_.id === teamId);
      if (!team) return;
      await api()('team:save', {
        id: team.id, name: team.name,
        agentIds: JSON.parse(team.agent_ids) as string[],
        folders: encodeFolderFlags(decodeFolders(team.folders), decodeWritable(team.folders)),
        allowRun: team.allow_run === 1,
        virtualMachineId: virtualMachineId || undefined,
        vmAllowRun: team.vm_allow_run === 1
      });
      await refresh();
    } catch (err) { setNotice(String(err instanceof Error ? err.message : err)); }
  };

  const toggleTeamVmRun = async (teamId: string) => {
    try {
      const team = data.teams.find((t_: any) => t_.id === teamId);
      if (!team) return;
      await api()('team:save', {
        id: team.id, name: team.name,
        agentIds: JSON.parse(team.agent_ids) as string[],
        folders: encodeFolderFlags(decodeFolders(team.folders), decodeWritable(team.folders)),
        allowRun: team.allow_run === 1,
        virtualMachineId: team.virtual_machine || undefined,
        vmAllowRun: team.vm_allow_run !== 1
      });
      await refresh();
    } catch (err) { setNotice(String(err instanceof Error ? err.message : err)); }
  };

  const openVme = async (id: string, page?: number) => {
    try { await api()('vme:open', { id, page }); }
    catch (err) { setNotice(String(err instanceof Error ? err.message : err)); }
  };

  /** Refresh the MCP server list (statuses, tools, errors). */
  const refreshMcp = async () => {
    try { setMcpServers(await api()('mcp:list')); }
    catch (err) { setNotice(String(err instanceof Error ? err.message : err)); }
  };

  const saveMcp = async (e: React.FormEvent<HTMLFormElement>) => {
    e.preventDefault();
    const form = e.currentTarget;
    const f = new FormData(form);
    const name = String(f.get('name') || '').trim();
    let config: any = {};
    try { config = JSON.parse(String(f.get('config') || '{}')); }
    catch { setNotice('Configuration MCP invalide (JSON attendu).'); return; }
    try {
      await api()('mcp:save', { name, config });
      setEditingMcp(null);
      mcpFormRef.current?.reset();
      setNotice(t('set.mcpSaved'));
      await refreshMcp();
    } catch (err) { setNotice(String(err instanceof Error ? err.message : err)); }
  };

  const connectMcp = async (name: string) => {
    setMcpBusy(name); setNotice('');
    try {
      const status: McpStatus = await api()('mcp:connect', { name });
      setNotice(t('set.mcpConnected').replace('{name}', status.name));
      await refreshMcp();
    } catch (err) {
      setNotice(String(err instanceof Error ? err.message : err));
      await refreshMcp();
    } finally { setMcpBusy(''); }
  };

  const disconnectMcp = async (name: string) => {
    try { await api()('mcp:disconnect', { name }); await refreshMcp(); }
    catch (err) { setNotice(String(err instanceof Error ? err.message : err)); }
  };

  const deleteMcp = async (name: string) => {
    try { await api()('mcp:delete', { name }); await refreshMcp(); }
    catch (err) { setNotice(String(err instanceof Error ? err.message : err)); }
  };

  /** Refresh the skill catalog (Claude / Codex / OpenHarness / project). */
  const refreshSkills = async () => {
    try {
      const listing = await api()('skills:list');
      setSkills(listing.skills);
      setSkillSources(listing.sources);
    } catch (err) { setNotice(String(err instanceof Error ? err.message : err)); }
  };

  const previewSkill = async (id: string) => {
    try {
      const skill = await api()('skills:read', { id });
      setSkillPreview({ name: skill.name, body: skill.body });
    } catch (err) { setNotice(String(err instanceof Error ? err.message : err)); }
  };

  const formatBytes = (size: number): string => {
    if (size < 1024) return `${size} o`;
    if (size < 1024 * 1024) return `${(size / 1024).toFixed(1)} Ko`;
    return `${(size / 1024 / 1024).toFixed(2)} Mo`;
  };

  /** Read the journal metadata, and optionally its latest entries. */
  const refreshLogs = async (withTail = true, silent = false) => {
    setLogBusy(true);
    try {
      setLogInfo(await api()('logs:info'));
      if (withTail) setLogTail(await api()('logs:tail', { maxBytes: 220_000 }));
    } catch (err) {
      if (!silent) setNotice(String(err instanceof Error ? err.message : err));
    } finally { setLogBusy(false); }
  };

  const toggleLogs = async (next: boolean) => {
    setLogsOn(next);
    try {
      await api()('settings:set', { key: 'debug.logging', value: next ? '1' : '0' });
      setNotice(next ? t('set.logsOn') : t('set.logsOff'));
      await refreshLogs(next);
    } catch (err) {
      setLogsOn(!next);
      setNotice(String(err instanceof Error ? err.message : err));
    }
  };

  const explainLogs = async () => {
    setDebugExplainBusy(true);
    setDebugExplain('');
    try {
      const result = await api()('debug:explain', {});
      setDebugExplain(result.text || t('set.debugExplainEmpty'));
    } catch (err) {
      setDebugExplain(String(err instanceof Error ? err.message : err));
    } finally {
      setDebugExplainBusy(false);
    }
  };

  const exportDiagnostic = async () => {
    try {
      const result = await api()('debug:export');
      if (!result.canceled && result.path) setNotice(`${t('set.debugExported')} ${result.path}`);
    } catch (err) {
      setNotice(String(err instanceof Error ? err.message : err));
    }
  };

  const clearLogs = async () => {
    try {
      setLogInfo(await api()('logs:clear'));
      setLogTail('');
      setNotice(t('set.logsCleared'));
    } catch (err) { setNotice(String(err instanceof Error ? err.message : err)); }
  };

  const revealLogs = async () => {
    try { await api()('logs:reveal'); }
    catch (err) { setNotice(String(err instanceof Error ? err.message : err)); }
  };

  /** Ask GitHub for the newest release; the main process caches the result. */
  const checkUpdate = async (silent = false) => {
    setUpdateState('checking');
    setUpdateError('');
    setUpdateResult('');
    try {
      const info = await api()('update:check');
      setUpdateInfo(info);
      setUpdateState(info ? 'available' : 'uptodate');
    } catch (err) {
      if (silent) { setUpdateState('idle'); return; }
      setUpdateState('error');
      setUpdateError(String(err instanceof Error ? err.message : err));
    }
  };

  const downloadUpdate = async () => {
    if (!updateInfo) return;
    setUpdateState('downloading');
    setUpdatePercent(0);
    setUpdateError('');
    try {
      await api()('update:download', { info: updateInfo });
      setUpdateState('ready');
    } catch (err) {
      setUpdateState('error');
      setUpdateError(String(err instanceof Error ? err.message : err));
    }
  };

  const installUpdateNow = async () => {
    try {
      const result = await api()('update:install');
      setUpdateResult(
        result === 'dmg' ? t('set.updateDmgOpened')
          : result === 'folder' ? t('set.updateFolderOpened')
          : t('set.updateRestarting')
      );
    } catch (err) {
      setUpdateState('error');
      setUpdateError(String(err instanceof Error ? err.message : err));
    }
  };

  // A quiet check when the page opens, then live download progress.
  useEffect(() => { void checkUpdate(true); }, []);
  useEffect(() => api().on('update:progress', (payload: any) => {
    setUpdatePercent(Number(payload?.percent) || 0);
  }), []);

  const pickTeamFolder = async () => {
    try {
      const folder = await api()('team:pickFolder');
      if (folder) setTeamFolders((prev) => (prev.includes(folder) ? prev : [...prev, folder]));
    } catch (err) { setNotice(String(err instanceof Error ? err.message : err)); }
  };

  const decodeFolders = (raw: string | null | undefined): string[] =>
    parseFolderFlags(raw ? (JSON.parse(raw) as string[]) : []).folders;

  const decodeWritable = (raw: string | null | undefined): Set<string> => {
    const { writable } = parseFolderFlags(raw ? (JSON.parse(raw) as string[]) : []);
    return writable;
  };

  const saveTeamFolders = async (teamId: string, folders: string[], writable: Set<string>) => {
    const team = data.teams.find((t: any) => t.id === teamId);
    if (!team) return;
    // Capability is stored in the entry itself: `path [WRITABLE]` grants write
    // access during missions; plain entries stay read-only.
    const stored = encodeFolderFlags(folders, writable);
    await api()('team:save', {
      id: team.id, name: team.name,
      agentIds: JSON.parse(team.agent_ids) as string[], folders: stored,
      allowRun: team.allow_run === 1,
      virtualMachineId: team.virtual_machine || undefined,
      vmAllowRun: team.vm_allow_run === 1
    });
    await refresh();
  };

  const assignFolderToTeam = async (teamId: string) => {
    try {
      const folder = await api()('team:pickFolder');
      if (!folder) return;
      const folders: string[] = decodeFolders(data.teams.find((t: any) => t.id === teamId)?.folders);
      if (!folders.includes(folder)) folders.push(folder);
      await saveTeamFolders(teamId, folders, decodeWritable(data.teams.find((t: any) => t.id === teamId)?.folders));
      setNotice(t('set.savedFolder'));
    } catch (err) { setNotice(String(err instanceof Error ? err.message : err)); }
  };

  const removeFolderFromTeam = async (teamId: string, folder: string) => {
    try {
      const team = data.teams.find((t: any) => t.id === teamId);
      if (!team) return;
      const writable = decodeWritable(team.folders);
      const folders = decodeFolders(team.folders).filter((f: string) => f !== folder);
      writable.delete(folder);
      await saveTeamFolders(teamId, folders, writable);
    } catch (err) { setNotice(String(err instanceof Error ? err.message : err)); }
  };

  const toggleFolderWritable = async (teamId: string, folder: string) => {
    try {
      const team = data.teams.find((t: any) => t.id === teamId);
      if (!team) return;
      const folders = decodeFolders(team.folders);
      const writable = decodeWritable(team.folders);
      if (writable.has(folder)) writable.delete(folder); else writable.add(folder);
      await saveTeamFolders(teamId, folders, writable);
    } catch (err) { setNotice(String(err instanceof Error ? err.message : err)); }
  };

  const toggleTeamRun = async (teamId: string) => {
    try {
      const team = data.teams.find((t: any) => t.id === teamId);
      if (!team) return;
      await api()('team:save', {
        id: team.id, name: team.name,
        agentIds: JSON.parse(team.agent_ids) as string[],
        folders: encodeFolderFlags(decodeFolders(team.folders), decodeWritable(team.folders)),
        allowRun: team.allow_run !== 1,
        virtualMachineId: team.virtual_machine || undefined,
        vmAllowRun: team.vm_allow_run === 1
      });
      await refresh();
    } catch (err) { setNotice(String(err instanceof Error ? err.message : err)); }
  };

  const navItems: [SettingsSection, string, string][] = [
    ['appearance', t('set.appearance'), 'sparkles'],
    ['connections', t('set.connections'), 'settings'],
    ['teams', t('set.teams'), 'users'],
    ['vme', t('set.vme'), 'monitor'],
    ['mcp', t('set.mcp'), 'workflow'],
    ['skills', t('set.skills'), 'layers'],
    ['agent', t('set.agent'), 'code'],
    ['websearch', t('set.websearch'), 'globe'],
    ['browser', t('browser.settings'), 'search'],
    ['accounts', t('set.accounts'), 'shield'],
    ['usage', t('set.usage'), 'chart'],
    ['logs', t('set.logs'), 'edit'],
    ['feedback', t('feedback.title'), 'chat'],
    ['update', t('set.update'), 'clock']
  ];

  return (
    <section className="settings-page">
      <div className="settings-shell">
        <aside className="settings-side">
          <button type="button" className="settings-back" onClick={onBack} title={t('set.backHint')}>
            <svg width="14" height="14" viewBox="0 0 14 14" fill="none" aria-hidden="true">
              <path d="M8.5 2.5L4 7l4.5 4.5" stroke="currentColor" strokeWidth="1.7" strokeLinecap="round" strokeLinejoin="round" />
            </svg>
            <span>{t('set.back')}</span>
          </button>
          <div className="settings-side-title">{t('set.title')}</div>
          <nav className="settings-nav" aria-label={t('set.title')}>
            {navItems.map(([id, label, icon]) => (
              <button
                key={id}
                type="button"
                className={`settings-nav-item ${section === id ? 'active' : ''}`}
                aria-current={section === id ? 'page' : undefined}
                onClick={() => setSection(id)}
              >
                <PapIcon name={icon} size={15} />
                <span>{label}</span>
              </button>
            ))}
          </nav>
        </aside>

        <div className="settings-content">
          {notice && (
            <div className={`notice ${noticeType}`} style={{ marginBottom: 18 }}>{notice}</div>
          )}
          <div className="settings-pane" key={section}>
            <div className="settings-grid">
              <section className="card" hidden={section !== 'appearance'}>
                <h2>{t('set.appearance')}</h2>
                <p className="card-sub">{t('set.appearanceSub')}</p>
                <div className="settings-toolbar">
                  <div className="lang-picker" title={t('set.themeSub')}>
                    <span className="field-label">{t('set.theme')}</span>
                    <select
                      className="select mini"
                      value={theme}
                      onChange={(e) => onThemeChange?.(e.target.value as 'dark' | 'light' | 'claude-dark' | 'claude-light' | 'gpt-dark' | 'gpt-light' | 'material-dark' | 'material-light' | 'cli')}
                    >
                      <option value="material-dark">{t('set.themeMaterialDark')}</option>
                      <option value="material-light">{t('set.themeMaterialLight')}</option>
                      <option value="dark">{t('set.themeDefaultDark')}</option>
                      <option value="light">{t('set.themeDefaultLight')}</option>
                      <option value="claude-dark">{t('set.themeClaudeDark')}</option>
                      <option value="claude-light">{t('set.themeClaudeLight')}</option>
                      <option value="gpt-dark">{t('set.themeGptDark')}</option>
                      <option value="gpt-light">{t('set.themeGptLight')}</option>
                      <option value="cli">{t('set.themeCli')}</option>
                    </select>
                  </div>
                  <label className="check-item" title={t('set.amoledSub')}>
                    <input
                      type="checkbox"
                      checked={!!amoled}
                      onChange={(e) => onAmoledChange?.(e.target.checked)}
                    />
                    {t('set.amoled')}
                  </label>
                  <div className="lang-picker" title={t('set.languageSub')}>
                    <span className="field-label">{t('set.language')}</span>
                    <select
                      className="select mini"
                      value={lang}
                      onChange={(e) => onLangChange(e.target.value === 'en' ? 'en' : 'fr')}
                    >
                      <option value="fr">Français</option>
                      <option value="en">English</option>
                    </select>
                    <span className="card-sub" style={{ fontSize: 10.5 }}>{t('set.languageInstall')}</span>
                  </div>
                </div>
                {theme?.startsWith('material') && (
                  <div className="material-palette" title={t('set.materialColorSub')}>
                    <span className="material-palette-label">{t('set.materialColor')}</span>
                    <button
                      type="button"
                      className={`material-swatch material-swatch-default ${!materialColor ? 'active' : ''}`}
                      title={t('set.materialColorDefault')}
                      aria-label={t('set.materialColorDefault')}
                      onClick={() => onMaterialColorChange?.('')}
                    />
                    {MATERIAL_SEEDS.map((seed) => {
                      const active = materialColor?.toLowerCase() === seed.hex;
                      return (
                        <button
                          key={seed.id}
                          type="button"
                          className={`material-swatch ${active ? 'active' : ''}`}
                          style={{ background: seed.hex }}
                          title={t(`set.materialColor_${seed.id}`)}
                          aria-label={t(`set.materialColor_${seed.id}`)}
                          onClick={() => onMaterialColorChange?.(seed.hex)}
                        />
                      );
                    })}
                    <label
                      className={`material-custom ${materialColor && !MATERIAL_SEEDS.some((s) => s.hex === materialColor.toLowerCase()) ? 'active' : ''}`}
                      title={t('set.materialColorCustom')}
                    >
                      <input
                        type="color"
                        value={materialColor || '#6750a4'}
                        aria-label={t('set.materialColorCustom')}
                        onChange={(e) => onMaterialColorChange?.(e.target.value)}
                      />
                      <span>{t('set.materialColorCustom')}</span>
                    </label>
                  </div>
                )}
              </section>

              <section className="card" id="set-connections" hidden={section !== 'connections'}>
            <h2>{t('set.connections')}</h2>
            <p className="card-sub">{t('set.connectionsSub')}</p>
            <form className="form" ref={connectionFormRef} onSubmit={save} key={editingConnection?.id ?? 'new'}>
              <label>{t('set.name')}
                <input className="field" name="name" placeholder="Ma clé Anthropic" defaultValue={editingConnection?.name ?? ''} required />
              </label>
              <label>{t('set.providerType')}
                <select className="field" name="type" value={connType} onChange={(e) => changeConnType(e.target.value as 'claude' | 'openai' | 'custom')}>
                  <option value="claude">Claude (Anthropic)</option>
                  <option value="openai">ChatGPT / OpenAI</option>
                  <option value="custom">{t('set.custom')}</option>
                </select>
              </label>
              {connType === 'custom' ? (
                <>
                  <div className="endpoint-hint">
                    {t('set.customNote')}<br />
                    {t('set.customUrlHint')} <code>http://localhost:11434/v1</code>).
                  </div>
                  <label>{t('set.baseUrl')} <span style={{ color: 'var(--text-3)' }}>{t('set.baseUrlEditable')}</span>
                    <input className="field" name="baseUrl" required placeholder="http://localhost:11434/v1" value={connBaseUrl} onChange={(e) => setConnBaseUrl(e.target.value)} />
                  </label>
                </>
              ) : (
                <div className="endpoint-hint">
                  Endpoint {connType === 'claude' ? 'Claude' : 'OpenAI'} : <code>{connType === 'claude' ? (endpoints?.claude ?? 'https://api.anthropic.com/v1/messages') : (endpoints?.openai ?? 'https://api.openai.com/v1/chat/completions')}</code>
                </div>
              )}
              <div>
                <span className="field-label">{t('set.models')} <span style={{ color: 'var(--text-3)', fontWeight: 400 }}>{t('set.modelsSub')}</span></span>
                {connModels.length > 0 && (
                  <div className="model-chips">
                    {connModels.map((m, index) => (
                      <span className={`model-chip ${index === 0 ? 'default' : ''}`} key={m}>
                        <button type="button" className="model-chip-name" title={t('set.modelDefault')} onClick={() => makeConnDefault(m)}>{m}</button>
                        {index === 0 && <span className="model-chip-tag">{t('set.modelDefaultTag')}</span>}
                        <button type="button" className="chip-remove" title={t('set.delete')} onClick={() => removeConnModel(m)}>×</button>
                      </span>
                    ))}
                  </div>
                )}
                <div className="model-add">
                  <input
                    className="field"
                    name="model"
                    placeholder={t('set.modelPlaceholder')}
                    value={connModelDraft}
                    onChange={(e) => setConnModelDraft(e.target.value)}
                    onKeyDown={(e) => { if (e.key === 'Enter') { e.preventDefault(); addConnModels(); } }}
                  />
                  <button type="button" className="btn btn-ghost" onClick={() => addConnModels()}>{t('set.modelAdd')}</button>
                </div>
              </div>
              <label>{t('set.apiKey')}
                <input className="field" name="apiKey" type="password" autoComplete="new-password" placeholder={editingConnection ? t('set.apiKeyKeep') : t('set.apiKeyPlaceholder')} />
              </label>
              <div className="form-actions">
                <button className="btn btn-primary">{editingConnection ? t('set.updateConnection') : t('set.saveConnection')}</button>
                {editingConnection && (
                  <button
                    type="button"
                    className="btn btn-ghost"
                    onClick={() => { cancelEditConnection(); connectionFormRef.current?.reset(); }}
                  >{t('set.cancel')}</button>
                )}
              </div>
            </form>

            <div className="connection-list">
              {data.connections.map((c: Connection) => (
                <div className="connection-row" key={c.id}>
                  <div className="meta">
                    <div className="name">{c.name} <span className="status-chip">{c.type}</span></div>
                    <div className="sub">{(c.models?.length ? c.models : [c.model]).join(' · ')}{c.base_url ? ` · ${c.base_url}` : ''}</div>
                  </div>
                  <button
                    className="text-btn"
                    disabled={testing === c.id}
                    onClick={() => test({ id: c.id }, c.id)}
                  >
                    {testing === c.id ? t('set.testing') : (testResult[c.id] === 'ok' ? t('set.testOk') : testResult[c.id] === 'err' ? t('set.testFail') : t('set.test'))}
                  </button>
                  <button className="text-btn" onClick={() => startEditConnection(c)}>{t('set.edit')}</button>
                  <button className="text-btn danger" onClick={async () => { await api()('connection:delete', { id: c.id }); await refresh(); }}>{t('set.delete')}</button>
                </div>
              ))}
            </div>
            <p className="card-sub" style={{ marginTop: 14 }}>
              {t('set.openaiNote')}
            </p>
          </section>

          <div className="settings-sections">
            <div className="card" id="set-teams" hidden={section !== 'teams'}>
              <h2>{t('set.teams')}</h2>
              <p className="card-sub">{t('set.teamsSub')}</p>
              <form className="form" ref={teamFormRef} onSubmit={saveTeam} key={editingTeam?.id ?? 'new'}>
                <label>{t('set.teamName')}
                  <input className="field" name="name" required placeholder={t('set.teamNamePlaceholder')} defaultValue={editingTeam?.name ?? ''} />
                </label>
                <div>
                  <span className="field-label">{t('set.participants')}</span>
                  <div className="check-list">
                    {data.agents.map((a: Agent) => (
                      <label className="check-item" key={a.id}>
                        <input
                          type="checkbox"
                          checked={teamAgents.includes(a.id)}
                          onChange={(e) => setTeamAgents((prev) => (
                            e.target.checked ? [...new Set([...prev, a.id])] : prev.filter((id) => id !== a.id)
                          ))}
                        /> {a.name}
                      </label>
                    ))}
                  </div>
                </div>
                <div>
                  <span className="field-label">{t('set.folders')}</span>
                  <div className="form-actions">
                    <button type="button" className="btn btn-ghost" onClick={pickTeamFolder}>
                      <PapIcon name="layers" size={14} /> {t('set.assignFolder')}
                    </button>
                  </div>
                  {teamFolders.length > 0 && (
                    <div className="folder-chips" style={{ marginTop: 8 }}>
                      {teamFolders.map((f) => (
                        <span className="folder-chip" key={f}>
                          <PapIcon name="layers" size={12} />
                          <span className="label">{f}</span>
                          <button type="button" className="chip-remove" onClick={() => {
                            setTeamFolders((prev) => prev.filter((x) => x !== f));
                          }}>×</button>
                        </span>
                      ))}
                    </div>
                  )}
                  <label className="check-item" style={{ marginTop: 8, display: 'flex' }}>
                    <input
                      type="checkbox"
                      checked={teamAllowRun}
                      onChange={(e) => setTeamAllowRun(e.target.checked)}
                    />
                    {t('set.allowRun')}
                  </label>
                  <span className="card-sub" style={{ fontSize: 10.5, display: 'block', marginTop: 4 }}>
                    {t('set.allowRunSub')}
                  </span>
                </div>
                {(data.vmes || []).length > 0 && (
                  <div>
                    <span className="field-label">{t('set.vmeTeam')}</span>
                    <select
                      className="field"
                      value={teamVme}
                      onChange={(e) => setTeamVme(e.target.value)}
                    >
                      <option value="">{t('set.vmeTeamNone')}</option>
                      {(data.vmes as Vme[])
                        .filter((v) => !v.teamId || v.id === editingTeam?.virtual_machine)
                        .map((v) => (
                          <option key={v.id} value={v.id}>{v.name}</option>
                        ))}
                    </select>
                    {teamVme && (
                      <>
                        <label className="check-item" style={{ marginTop: 8, display: 'flex' }}>
                          <input
                            type="checkbox"
                            checked={teamVmRun}
                            onChange={(e) => setTeamVmRun(e.target.checked)}
                          />
                          {t('set.vmeAllowRun')}
                        </label>
                        <span className="card-sub" style={{ fontSize: 10.5, display: 'block', marginTop: 4 }}>
                          {t('set.vmeAllowRunSub')}
                        </span>
                      </>
                    )}
                  </div>
                )}
                <div className="form-actions">
                  <button className="btn btn-primary">{editingTeam ? t('set.updateTeam') : t('set.saveTeam')}</button>
                  {editingTeam && (
                    <button type="button" className="btn btn-ghost" onClick={cancelEditTeam}>{t('set.cancel')}</button>
                  )}
                </div>
              </form>
              {data.teams.map((t_: any) => {
                const folders = decodeFolders(t_.folders);
                const writable = decodeWritable(t_.folders);
                return (
                <div className="connection-row" key={t_.id}>
                  <div className="meta">
                    <div className="name">{t_.name}</div>
                    <div className="sub">
                      {(JSON.parse(t_.agent_ids) as string[]).length} agents
                      {folders.length > 0 ? ` · ${folders.length} ${t('set.foldersCount')}` : ''}
                    </div>
                    {folders.length > 0 && (
                      <div className="folder-chips" style={{ marginTop: 6 }}>
                        {folders.map((f: string) => (
                          <span className="folder-chip" key={f}>
                            <PapIcon name="layers" size={12} />
                            <span className="label">{f}</span>
                            <button
                              type="button"
                              className={`chip-toggle ${writable.has(f) ? 'on' : ''}`}
                              title={writable.has(f) ? t('set.writableOn') : t('set.writableOff')}
                              onClick={() => toggleFolderWritable(t_.id, f)}
                            >{writable.has(f) ? t('set.writableOn') : t('set.writableOff')}</button>
                            <button type="button" className="chip-remove" title={t('set.removeFolder')} onClick={() => removeFolderFromTeam(t_.id, f)}>×</button>
                          </span>
                        ))}
                      </div>
                    )}
                    <label className="check-item" style={{ marginTop: 6, display: 'flex' }}>
                      <input
                        type="checkbox"
                        checked={t_.allow_run === 1}
                        onChange={() => toggleTeamRun(t_.id)}
                      />
                      {t('set.allowRun')}
                    </label>
                    {(data.vmes || []).length > 0 && (
                      <div style={{ marginTop: 8 }}>
                        <span className="field-label">{t('set.vmeTeam')}</span>
                        <select
                          className="select mini"
                          value={t_.virtual_machine || ''}
                          onChange={(e) => setTeamVmeAssignment(t_.id, e.target.value || null)}
                        >
                          <option value="">{t('set.vmeTeamNone')}</option>
                          {(data.vmes as Vme[])
                            .filter((v) => !v.teamId || v.id === t_.virtual_machine)
                            .map((v) => (
                              <option key={v.id} value={v.id}>{v.name}</option>
                            ))}
                        </select>
                        {t_.virtual_machine && (
                          <label className="check-item" style={{ marginTop: 6, display: 'flex' }}>
                            <input
                              type="checkbox"
                              checked={t_.vm_allow_run === 1}
                              onChange={() => toggleTeamVmRun(t_.id)}
                            />
                            {t('set.vmeAllowRun')}
                          </label>
                        )}
                      </div>
                    )}
                  </div>
                  <div style={{ display: 'grid', gap: 4, justifyItems: 'end' }}>
                    <button className="text-btn" onClick={() => startEditTeam(t_)}>{t('set.edit')}</button>
                    <button className="text-btn" onClick={() => assignFolderToTeam(t_.id)}>{t('set.addFolder')}</button>
                    {t_.virtual_machine && (
                      <button className="text-btn" onClick={() => openVme(t_.virtual_machine)}>{t('set.openVme')}</button>
                    )}
                  </div>
                  <button className="text-btn danger" onClick={async () => { await api()('team:delete', { id: t_.id }); await refresh(); }}>{t('set.delete')}</button>
                </div>
                );
              })}
            </div>

            <div className="card" id="set-vme" hidden={section !== 'vme'}>
              <h2>{t('set.vme')}</h2>
              <p className="card-sub">{t('set.vmeSub')}</p>
              <form className="form" ref={vmeFormRef} onSubmit={createVme}>
                <label>{t('set.vmeName')}
                  <input className="field" name="name" required placeholder={t('set.vmeNamePlaceholder')} />
                </label>
                <label>{t('set.vmePages')}
                  <textarea className="field" name="pages" rows={3} placeholder={t('set.vmePagesPlaceholder')} />
                </label>
                <div className="form-actions">
                  <button className="btn btn-primary">{t('set.createVme')}</button>
                </div>
              </form>
              <p className="card-sub" style={{ marginTop: 10 }}>{t('set.vmeHint')}</p>
              <div className="connection-list">
                {(data.vmes || []).length === 0 && <div className="history-empty">{t('set.noVme')}</div>}
                {((data.vmes || []) as Vme[]).map((v) => {
                  const owner = v.teamId ? data.teams.find((t_: any) => t_.id === v.teamId) : null;
                  return (
                    <div className="connection-row" key={v.id}>
                      <div className="meta">
                        <div className="name">
                          <PapIcon name="monitor" size={13} /> {v.name}
                          <span className={`status-chip ${v.ready ? 'ok' : ''}`}>
                            {v.ready ? t('team.vmReady') : '…'}
                          </span>
                        </div>
                        <div className="sub">
                          {owner
                            ? t('set.vmeAssignedTo', { team: owner.name })
                            : t('set.vmeFree')}
                          {' · '}
                          <span title={v.path}>{t('set.vmePath')} {v.path.length > 46 ? `…${v.path.slice(-44)}` : v.path}</span>
                        </div>
                        {v.pages.length > 0 && (
                          <div className="folder-chips" style={{ marginTop: 6 }}>
                            {v.pages.map((p) => (
                              <span className="folder-chip" key={p.url}>
                                <PapIcon name="globe" size={12} />
                                <span className="label">{p.label}</span>
                              </span>
                            ))}
                          </div>
                        )}
                      </div>
                      <button className="text-btn" onClick={() => openVme(v.id)}>{t('set.openVme')}</button>
                      {v.pages.length > 0 && (
                        <button className="text-btn" onClick={() => openVme(v.id, 0)}>{t('set.openVmePage')}</button>
                      )}
                      <button
                        className="text-btn danger"
                        disabled={!!v.teamId}
                        title={v.teamId ? t('set.vmeAssignedTo', { team: owner?.name ?? '' }) : undefined}
                        onClick={async () => {
                          try { await api()('vme:delete', { id: v.id }); await refresh(); setNotice(t('set.deletedVme')); }
                          catch (err) { setNotice(String(err instanceof Error ? err.message : err)); }
                        }}
                      >{t('set.delete')}</button>
                    </div>
                  );
                })}
              </div>
            </div>

            <div className="card" id="set-mcp" hidden={section !== 'mcp'} onMouseEnter={() => { if (!mcpServers.length) void refreshMcp(); }}>
              <h2>{t('set.mcp')}</h2>
              <p className="card-sub">{t('set.mcpSub')}</p>
              <form className="form" ref={mcpFormRef} onSubmit={saveMcp} key={editingMcp?.name ?? 'new'}>
                <div className="form-row">
                  <label>{t('set.mcpName')}
                    <input className="field" name="name" required placeholder="filesystem" defaultValue={editingMcp?.name ?? ''} readOnly={!!editingMcp} />
                  </label>
                </div>
                <label>{t('set.mcpConfig')}
                  <textarea className="field" name="config" rows={4} required defaultValue={editingMcp ? JSON.stringify(editingMcp.config, null, 2) : ''}
                    placeholder={'{\n  "command": "npx",\n  "args": ["-y", "@modelcontextprotocol/server-filesystem", "C:\\\\projets"],\n  "env": { "MY_TOKEN": "..." }\n}'} />
                </label>
                <div className="form-actions">
                  <button className="btn btn-primary">{editingMcp ? t('set.updateMcp') : t('set.mcpSave')}</button>
                  {editingMcp && (
                    <button
                      type="button"
                      className="btn btn-ghost"
                      onClick={() => { setEditingMcp(null); mcpFormRef.current?.reset(); }}
                    >{t('set.cancel')}</button>
                  )}
                </div>
              </form>
              <div className="connection-list">
                {mcpServers.map((s) => (
                  <div className="connection-row" key={s.name}>
                    <div className="meta">
                      <div className="name">
                        {s.name}
                        <span className={`status-chip ${s.state === 'ready' ? 'ok' : s.state === 'error' ? 'err' : ''}`}>
                          {s.state === 'ready' ? t('set.mcpReady') : s.state === 'starting' ? t('set.mcpStarting') : s.state === 'error' ? t('set.mcpError') : t('set.mcpStopped')}
                        </span>
                      </div>
                      <div className="sub">
                        {s.config.command}{(s.config.args ?? []).length ? ` ${s.config.args!.join(' ')}` : ''}
                        {s.state === 'ready' && s.tools.length ? ` · ${s.tools.length} ${t('set.mcpTools')}` : ''}
                        {s.error ? ` — ${s.error.slice(0, 120)}` : ''}
                      </div>
                    </div>
                    {s.state === 'ready'
                      ? <button className="text-btn" onClick={() => disconnectMcp(s.name)}>{t('set.mcpDisconnect')}</button>
                      : <button className="text-btn" disabled={mcpBusy === s.name} onClick={() => connectMcp(s.name)}>{mcpBusy === s.name ? t('set.mcpConnecting') : t('set.mcpConnect')}</button>}
                    <button
                      className="text-btn"
                      onClick={() => {
                        setEditingMcp(s);
                        document.getElementById('set-mcp')?.scrollIntoView({ behavior: 'smooth', block: 'start' });
                      }}
                    >{t('set.edit')}</button>
                    <button className="text-btn danger" onClick={() => deleteMcp(s.name)}>{t('set.delete')}</button>
                  </div>
                ))}
                {!mcpServers.length && <p className="card-sub">{t('set.noMcp')}</p>}
              </div>
              <p className="card-sub" style={{ marginTop: 14 }}>{t('set.mcpHint')}</p>
            </div>

            <div className="card" id="set-skills" hidden={section !== 'skills'} onMouseEnter={() => { if (!skills.length) void refreshSkills(); }}>
              <h2>{t('set.skills')}</h2>
              <p className="card-sub">{t('set.skillsSub')}</p>
              <label className="check-item" style={{ marginBottom: 14 }}>
                <input
                  type="checkbox"
                  checked={skillsOn}
                  onChange={async (e) => {
                    const next = e.target.checked;
                    setSkillsOn(next);
                    try {
                      await api()('settings:set', { key: 'skills.enabled', value: next ? '1' : '0' });
                      setNotice(next ? t('set.skillsOn') : t('set.skillsOff'));
                    } catch (err) { setSkillsOn(!next); setNotice(String(err instanceof Error ? err.message : err)); }
                  }}
                />
                {t('set.skillsToggle')}
              </label>
              <div className="connection-row" style={{ alignItems: 'flex-start' }}>
                <PapIcon name="globe" size={16} />
                <div style={{ flex: 1 }}>
                  <div style={{ font: '600 12.5px var(--font-sans)' }}>{t('set.webTitle')}</div>
                  <div style={{ fontSize: 11.5, color: 'var(--text-2)', marginTop: 3 }}>{t('set.webSub')}</div>
                </div>
                <span className={`dot ok`} />
              </div>
              <div className="connection-list">
                {skills.map((s) => (
                  <div className="connection-row" key={s.id}>
                    <div className="meta">
                      <div className="name">{s.name} <span className="status-chip">{s.source}</span></div>
                      <div className="sub">{s.description || s.folder}</div>
                    </div>
                    <button className="text-btn" onClick={() => previewSkill(s.id)}>{t('set.skillsPreview')}</button>
                  </div>
                ))}
                {!skills.length && <p className="card-sub">{t('set.noSkills')}</p>}
              </div>
              <p className="card-sub" style={{ marginTop: 10 }}>
                {skillSources.map((src) => `${src.source} : ${src.dir}${src.exists ? '' : ` (${t('set.skillsAbsent')})`}`).join(' · ')}
              </p>
              <p className="card-sub" style={{ marginTop: 6 }}>{t('set.skillsHint')}</p>
            </div>

            <div className="card" id="set-usage" hidden={section !== 'usage'}>
              <h2>{t('set.usage')}</h2>
              <p className="card-sub">{t('set.usageSub')}</p>
              <label className="check-item">
                <input
                  type="checkbox"
                  checked={!!showUsage}
                  onChange={(e) => onShowUsageChange?.(e.target.checked)}
                />
                {t('set.usageToggle')}
              </label>
              <p className="card-sub" style={{ marginTop: 8 }}>{t('set.usageHint')}</p>
            </div>

            <div className="card" id="set-agent" hidden={section !== 'agent'}>
              <h2>{t('set.agent')}</h2>
              <p className="card-sub">{t('set.agentSub')}</p>
              <form className="form" onSubmit={saveAgentSettings}>
                <div style={{ display: 'grid', gridTemplateColumns: '1fr 1fr', gap: 10 }}>
                  <label style={{ display: 'grid', gap: 6, fontSize: 12 }}>
                    {t('set.maxTokens')}
                    <input className="field" type="number" name="maxTokens" min={0} step={1024} placeholder={t('set.maxTokensAuto')} defaultValue={data?.settings?.['agent.maxTokens'] ?? '8192'} />
                  </label>
                  <label style={{ display: 'grid', gap: 6, fontSize: 12 }}>
                    {t('set.maxRounds')}
                    <input className="field" type="number" name="maxRounds" min={2} max={40} defaultValue={data?.settings?.['agent.maxRounds'] ?? '16'} />
                  </label>
                </div>
                <label style={{ display: 'grid', gap: 6, fontSize: 12 }}>
                  {t('set.verifyCommand')}
                  <input className="field" name="verifyCommand" placeholder={t('set.verifyPlaceholder')} defaultValue={data?.settings?.['agent.verifyCommand'] ?? ''} />
                </label>
                <p className="card-sub" style={{ marginTop: 0 }}>{t('set.verifyHint')}</p>
                <label className="check-item">
                  <input type="checkbox" name="nativeTools" defaultChecked={data?.settings?.['agent.nativeTools'] !== '0'} />
                  {t('set.nativeTools')}
                </label>
                <label style={{ display: 'grid', gap: 6, fontSize: 12 }}>
                  {t('set.sandbox')}
                  <select className="field" name="sandbox" defaultValue={data?.settings?.['agent.sandbox'] ?? 'auto'}>
                    <option value="auto">{t('set.sandboxAuto')}</option>
                    <option value="strict">{t('set.sandboxStrict')}</option>
                    <option value="off">{t('set.sandboxOff')}</option>
                  </select>
                </label>
                <p className="card-sub" style={{ marginTop: 0 }}>{t('set.sandboxHint')}</p>
                <label className="check-item">
                  <input type="checkbox" name="approvals" defaultChecked={data?.settings?.['agent.approvals'] === '1'} />
                  {t('set.approvals')}
                </label>
                <p className="card-sub" style={{ marginTop: 0 }}>{t('set.approvalsHint')}</p>
                <div style={{ display: 'grid', gridTemplateColumns: '1fr 1fr', gap: 10 }}>
                  <label style={{ display: 'grid', gap: 6, fontSize: 12 }}>{t('set.contextBudget')}
                    <input className="field" type="number" name="contextBudget" min={4000} step={10000} defaultValue={data?.settings?.['agent.contextBudget'] ?? '120000'} />
                  </label>
                  <label style={{ display: 'grid', gap: 6, fontSize: 12 }}>{t('set.fallback')}
                    <select className="field" name="fallbackConnection" defaultValue={data?.settings?.['agent.fallbackConnection'] ?? ''}>
                      <option value="">{t('set.fallbackNone')}</option>
                      {(data?.connections ?? []).map((connection: { id: string; name: string }) => <option key={connection.id} value={connection.id}>{connection.name}</option>)}
                    </select>
                  </label>
                </div>
                <p className="card-sub" style={{ marginTop: 0 }}>{t('set.fallbackHint')}</p>
                <div className="form-actions"><button className="btn btn-primary">{t('set.searchSave')}</button></div>
              </form>
            </div>

            <div className="card" id="set-usage-stats" hidden={section !== 'usage'} onMouseEnter={() => { void refreshUsage(); }}>
              <h2>{t('usage.title')}</h2>
              <p className="card-sub">{t('usage.hint')}</p>
              <div className="usage-totals">
                <div><strong>{usage ? (usage.totals.input + usage.totals.output).toLocaleString() : '—'}</strong><span>{t('usage.total')}</span></div>
                <div><strong>{usage ? usage.totals.input.toLocaleString() : '—'}</strong><span>{t('usage.input')}</span></div>
                <div><strong>{usage ? usage.totals.output.toLocaleString() : '—'}</strong><span>{t('usage.output')}</span></div>
                <div><strong>{usage ? usage.totals.messages.toLocaleString() : '—'}</strong><span>{t('usage.messages')}</span></div>
              </div>
              {usage?.days.length ? (
                <div className="usage-bars">
                  {usage.days.slice().reverse().map((day) => {
                    const max = Math.max(...usage.days.map((entry) => entry.tokens), 1);
                    return (
                      <div key={day.day} className="usage-bar" title={`${day.day} · ${day.tokens.toLocaleString()} tokens · ${day.messages} messages`}>
                        <div className="usage-bar-fill" style={{ height: `${Math.max(4, Math.round((day.tokens / max) * 100))}%` }} />
                        <span>{day.day.slice(5)}</span>
                      </div>
                    );
                  })}
                </div>
              ) : <p className="card-sub">{t('usage.none')}</p>}
              {usage?.conversations.length ? (
                <div className="usage-top">
                  <div className="card-sub">{t('usage.top')}</div>
                  {usage.conversations.map((conversation) => (
                    <div key={conversation.id} className="usage-row">
                      <span>{conversation.title || conversation.id.slice(0, 8)}</span>
                      <strong>{conversation.tokens.toLocaleString()}</strong>
                    </div>
                  ))}
                </div>
              ) : null}
            </div>

            <div className="card" id="set-websearch" hidden={section !== 'websearch'}>
              <h2>{t('set.websearch')}</h2>
              <p className="card-sub">{t('set.websearchSub')}</p>
              <div className="form">
                <label style={{ display: 'grid', gap: 6, fontSize: 12 }}>
                  {t('set.searchProvider')}
                  <select className="field" value={searchProvider} onChange={(e) => { setSearchProvider(e.target.value); setSearchResult(''); }}>
                    <option value="">{t('set.searchNone')}</option>
                    {(searchCfg?.providers ?? []).map((provider) => (
                      <option key={provider.id} value={provider.id}>{provider.label}</option>
                    ))}
                  </select>
                </label>
                <label style={{ display: 'grid', gap: 6, fontSize: 12 }}>
                  {t('set.searchKey')}
                  <input
                    className="field"
                    type="password"
                    autoComplete="new-password"
                    value={searchKey}
                    onChange={(e) => setSearchKey(e.target.value)}
                    placeholder={searchCfg?.hasKey
                      ? t('set.searchKeySaved')
                      : (searchCfg?.providers.find((provider) => provider.id === searchProvider)?.keyHint ?? '')}
                  />
                </label>
                <div className="form-actions">
                  <button type="button" className="btn btn-primary" disabled={searchBusy === 'save'} onClick={() => { void saveSearch(); }}>{t('set.searchSave')}</button>
                  <button type="button" className="btn" disabled={!searchProvider || searchBusy === 'test'} onClick={() => { void testSearch(); }}>{searchBusy === 'test' ? t('set.searchTesting') : t('set.searchTest')}</button>
                  {searchCfg?.hasKey && <button type="button" className="btn" onClick={() => { void clearSearchKey(); }}>{t('set.searchClear')}</button>}
                  {searchProvider && searchCfg?.providers.find((provider) => provider.id === searchProvider)?.docs && (
                    <button
                      type="button"
                      className="btn"
                      onClick={() => { void api()('link:open', { url: searchCfg!.providers.find((provider) => provider.id === searchProvider)!.docs }); }}
                    >{t('set.searchDocs')}</button>
                  )}
                </div>
                {searchResult && <p className="card-sub" style={{ marginTop: 0 }}>{searchResult}</p>}
              </div>
            </div>

            <div className="card" id="set-browser" hidden={section !== 'browser'} onMouseEnter={() => { void refreshBrowser(); }}>
              <h2>{t('browser.settings')}</h2>
              <p className="card-sub">{t('browser.settingsSub')}</p>
              <label className="check-item">
                <input type="checkbox" checked={browserHeaded} onChange={(e) => { void toggleBrowserHeaded(e.target.checked); }} />
                {t('browser.showDuring')}
              </label>
              <label style={{ display: 'grid', gap: 6, fontSize: 12, marginTop: 8 }}>
                {t('browser.domains')}
                <input
                  className="field"
                  value={browserDomains}
                  placeholder="exemple.org, docs.exemple.org"
                  onChange={(e) => setBrowserDomains(e.target.value)}
                  onBlur={(e) => { void saveBrowserDomains(e.target.value.trim()); }}
                />
              </label>
              <p className="card-sub" style={{ marginTop: 0 }}>{t('browser.domainsHint')}</p>
              <p className="card-sub" style={{ marginTop: 8 }}>
                {browserInfo?.open
                  ? t('browser.openAt', { url: browserInfo.url || '—' })
                  : t('browser.closed')}
              </p>
              <div className="form-actions">
                <button type="button" className="btn btn-primary" onClick={() => { void (async () => { try { setBrowserInfo(await api()('browser:show')); } catch { /* no IPC */ } })(); }}>{t('browser.open')}</button>
                <button type="button" className="btn" onClick={() => { void (async () => { try { setBrowserInfo(await api()('browser:close')); } catch { /* no IPC */ } })(); }}>{t('browser.close')}</button>
              </div>
            </div>

            <div className="card" id="set-accounts" hidden={section !== 'accounts'} onMouseEnter={() => { if (!siteAccounts.length) void refreshAccounts(); }}>
              <h2>{t('set.accounts')}</h2>
              <p className="card-sub">{t('set.accountsSub')}</p>
              <form className="form" ref={accountFormRef} onSubmit={saveAccount} key={editingAccount?.id ?? 'new'}>
                <div className="form-row">
                  <label>{t('set.accountName')}
                    <input className="field" name="name" required placeholder={t('set.accountNamePlaceholder')} defaultValue={editingAccount?.name ?? ''} />
                  </label>
                  <label>{t('set.accountSite')}
                    <input className="field" name="site" required placeholder={t('set.accountSitePlaceholder')} defaultValue={editingAccount?.site ?? ''} />
                  </label>
                </div>
                <label>{t('set.accountLoginUrl')}
                  <input className="field" name="loginUrl" placeholder={t('set.accountLoginUrlPlaceholder')} defaultValue={editingAccount?.login_url ?? ''} />
                </label>
                <div className="form-row">
                  <label>{t('set.accountUsername')}
                    <input className="field" name="username" required autoComplete="off" defaultValue={editingAccount?.username ?? ''} />
                  </label>
                  <label>{t('set.accountPassword')}
                    <input className="field" name="password" type="password" autoComplete="new-password" required={!editingAccount} placeholder={editingAccount ? t('set.accountPasswordKeep') : ''} />
                  </label>
                </div>
                <label>{t('set.accountNotes')}
                  <input className="field" name="notes" defaultValue={editingAccount?.notes ?? ''} />
                </label>
                <div className="form-actions">
                  <button className="btn btn-primary">{editingAccount ? t('set.accountUpdate') : t('set.accountSave')}</button>
                  {editingAccount && (
                    <button
                      type="button"
                      className="btn btn-ghost"
                      onClick={() => { setEditingAccount(null); accountFormRef.current?.reset(); }}
                    >{t('set.cancel')}</button>
                  )}
                </div>
              </form>
              <div className="connection-list">
                {siteAccounts.map((account) => (
                  <div className="connection-row" key={account.id}>
                    <div className="meta">
                      <div className="name">{account.name} <span className="status-chip">{account.site}</span></div>
                      <div className="sub">
                        {account.username}{account.login_url ? ` · ${account.login_url}` : ''}{account.notes ? ` · ${account.notes}` : ''}
                      </div>
                    </div>
                    <button
                      className="text-btn"
                      onClick={() => {
                        setEditingAccount(account);
                        document.getElementById('set-accounts')?.scrollIntoView({ behavior: 'smooth', block: 'start' });
                      }}
                    >{t('set.edit')}</button>
                    <button className="text-btn danger" onClick={() => { void deleteAccount(account.id); }}>{t('set.delete')}</button>
                  </div>
                ))}
                {!siteAccounts.length && <p className="card-sub">{t('set.noAccounts')}</p>}
              </div>
              <p className="card-sub" style={{ marginTop: 8 }}>{t('set.accountHint')}</p>
            </div>

            <div className="card" id="set-logs" hidden={section !== 'logs'} onMouseEnter={() => { if (!logInfo || !logTail) void refreshLogs(); }}>
              <h2>{t('set.logs')}</h2>
              <p className="card-sub">{t('set.logsSub')}</p>
              <label className="check-item">
                <input
                  type="checkbox"
                  checked={logsOn}
                  onChange={(e) => { void toggleLogs(e.target.checked); }}
                />
                {t('set.logsToggle')}
              </label>
              <p className="card-sub" style={{ marginTop: 8 }}>{t('set.logsWarning')}</p>
              <div className="connection-row" style={{ alignItems: 'flex-start' }}>
                <div className="meta" style={{ flex: 1, minWidth: 0 }}>
                  <div className="name">
                    {t('set.logsFile')}
                    <span className={`status-chip ${logsOn ? 'ok' : ''}`}>
                      {logsOn ? t('set.logsEnabled') : t('set.logsDisabled')}
                    </span>
                  </div>
                  <div className="sub" title={logInfo?.path || ''} style={{ overflowWrap: 'anywhere' }}>
                    {logInfo?.path || t('set.logsPathUnknown')} · {formatBytes(logInfo?.size ?? 0)}
                  </div>
                </div>
                <div style={{ display: 'grid', gap: 4, justifyItems: 'end' }}>
                  <button className="text-btn" onClick={() => { void revealLogs(); }}>{t('set.logsReveal')}</button>
                  <button className="text-btn" disabled={logBusy} onClick={() => { void refreshLogs(); }}>
                    {logBusy ? t('set.logsLoading') : t('set.logsRefresh')}
                  </button>
                </div>
                <button className="text-btn danger" onClick={() => { void clearLogs(); }}>{t('set.logsClear')}</button>
              </div>
              <div className="form-actions" style={{ marginTop: 4 }}>
                <button type="button" className="btn btn-primary" disabled={debugExplainBusy} onClick={() => { void explainLogs(); }}>
                  {debugExplainBusy ? t('set.debugExplainBusy') : t('set.debugExplain')}
                </button>
                <button type="button" className="btn" onClick={() => { void exportDiagnostic(); }}>{t('set.debugExport')}</button>
              </div>
              {debugExplain && <pre className="skill-preview log-preview">{debugExplain}</pre>}
              <pre className="skill-preview log-preview">{logTail || t('set.logsEmpty')}</pre>
              <p className="card-sub" style={{ marginTop: 8 }}>{t('set.logsHint')}</p>
            </div>
            <div className="card" id="set-feedback" hidden={section !== 'feedback'}>
              <h2>{t('feedback.title')}</h2>
              <p className="card-sub">{t('feedback.sub')}</p>
              {feedbackCfg && !feedbackCfg.configured && (
                <div className="notice error" style={{ marginBottom: 10 }}>{t('feedback.notConfigured')}</div>
              )}
              <div className="form">
                <div>
                  <span className="field-label">{t('feedback.category')}</span>
                  <div className="form-actions" role="group" aria-label={t('feedback.category')}>
                    <button
                      type="button"
                      className={`btn ${feedbackCategory === 'bug' ? 'btn-primary' : ''}`}
                      aria-pressed={feedbackCategory === 'bug'}
                      onClick={() => { setFeedbackCategory('bug'); setFeedbackResult(null); }}
                    >{t('feedback.categoryBug')}</button>
                    <button
                      type="button"
                      className={`btn ${feedbackCategory === 'suggestion' ? 'btn-primary' : ''}`}
                      aria-pressed={feedbackCategory === 'suggestion'}
                      onClick={() => { setFeedbackCategory('suggestion'); setFeedbackResult(null); }}
                    >{t('feedback.categorySuggestion')}</button>
                  </div>
                </div>
                <label>{t('feedback.message')}
                  <textarea
                    className="field"
                    rows={5}
                    maxLength={4000}
                    value={feedbackMessage}
                    placeholder={t('feedback.messagePlaceholder')}
                    onChange={(e) => { setFeedbackMessage(e.target.value); setFeedbackResult(null); }}
                  />
                </label>
                <p className="card-sub" style={{ marginTop: 0 }}>
                  {t('feedback.techInfo')}{' '}
                  {`v${feedbackCfg?.version ?? data.version ?? '—'} · ${feedbackCfg?.platform ?? '—'} · ${new Date().toLocaleDateString(lang === 'fr' ? 'fr-FR' : 'en-US')}`}
                </p>
                <div className="form-actions">
                  <button
                    type="button"
                    className="btn btn-primary"
                    disabled={!feedbackCategory || !feedbackMessage.trim() || feedbackBusy || feedbackCfg?.configured === false}
                    onClick={() => { void sendFeedback(); }}
                  >{feedbackBusy ? t('feedback.sending') : t('feedback.send')}</button>
                </div>
                {feedbackResult && (
                  <div className={`notice ${feedbackResult.ok ? '' : 'error'}`}>{feedbackResult.text}</div>
                )}
              </div>
            </div>
            <div className="card" id="set-update" hidden={section !== 'update'}>
              <h2>{t('set.update')}</h2>
              <p className="card-sub">{t('set.updateSub')}</p>
              <div className="connection-row" style={{ alignItems: 'flex-start' }}>
                <div className="meta" style={{ flex: 1, minWidth: 0 }}>
                  <div className="name">
                    {t('set.updateCurrent')}
                    <span className="status-chip">{data.version ? `v${data.version}` : '—'}</span>
                  </div>
                  <div className="sub">
                    {updateState === 'checking' ? t('set.updateChecking')
                      : updateState === 'uptodate' ? t('set.updateUptodate')
                      : updateState === 'available' && updateInfo
                        ? t('set.updateAvailable', { version: updateInfo.version, size: formatBytes(updateInfo.size) })
                      : updateState === 'downloading' ? t('set.updateDownloading', { percent: updatePercent })
                      : updateState === 'ready' && updateInfo ? t('set.updateReady')
                      : updateState === 'error' ? updateError
                      : t('set.updateIdle')}
                  </div>
                </div>
                <div style={{ display: 'grid', gap: 4, justifyItems: 'end' }}>
                  <button className="text-btn" disabled={updateState === 'checking'} onClick={() => { void checkUpdate(); }}>
                    {updateState === 'checking' ? t('set.updateChecking') : t('set.updateCheck')}
                  </button>
                  {updateState === 'available' && updateInfo && (
                    <button className="text-btn" onClick={() => { void downloadUpdate(); }}>
                      {t('set.updateDownload', { size: formatBytes(updateInfo.size) })}
                    </button>
                  )}
                  {updateState === 'ready' && (
                    <button className="text-btn" onClick={() => { void installUpdateNow(); }}>{t('set.updateInstall')}</button>
                  )}
                </div>
              </div>
              {updateInfo?.notes && (updateState === 'available' || updateState === 'ready') && (
                <>
                  <p className="card-sub" style={{ marginTop: 10 }}>{t('set.updateNotes')}</p>
                  <pre className="skill-preview">{updateInfo.notes.slice(0, 2000)}</pre>
                </>
              )}
              {updateResult && <div className="notice" style={{ marginTop: 10 }}>{updateResult}</div>}
            </div>
            {skillPreview && (
              <div className="card">
                <h2>{skillPreview.name}</h2>
                <pre className="skill-preview">{skillPreview.body}</pre>
                <div className="form-actions">
                  <button className="btn btn-ghost" onClick={() => setSkillPreview(null)}>{t('set.close')}</button>
                </div>
              </div>
            )}
          </div>
            </div>
          </div>
        </div>
      </div>
    </section>
  );
}
