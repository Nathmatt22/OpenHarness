/** Decode a JSON string list stored on a team row without throwing on bad data. */
export function parseStringList(raw: unknown): string[] {
  try {
    const parsed = JSON.parse(String(raw ?? '[]'));
    return Array.isArray(parsed) ? parsed.filter((value): value is string => typeof value === 'string') : [];
  } catch {
    return [];
  }
}

/** Pick the team displayed for a team-chat thread, from the thread or the selector. */
export function resolveTeamChatTeamId(
  teams: { id: string }[],
  conversations: { id: string; team_id?: string | null }[],
  activeId: string,
  explicitTeamId: string
): string {
  const threadTeam = activeId ? conversations.find((conversation) => conversation.id === activeId)?.team_id : '';
  if (threadTeam && teams.some((team) => team.id === threadTeam)) return threadTeam;
  if (explicitTeamId && teams.some((team) => team.id === explicitTeamId)) return explicitTeamId;
  return teams[0]?.id || '';
}
