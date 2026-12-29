import { describe, expect, it } from 'vitest';
import { resolveTeamChatTeamId } from './team-chat';

const teams = [{ id: 'team-a' }, { id: 'team-b' }];
const conversations = [
  { id: 'conv-a', team_id: 'team-a' },
  { id: 'conv-b', team_id: 'team-b' }
];

describe('team chat team resolution', () => {
  it('uses the team of the thread opened from the sidebar', () => {
    expect(resolveTeamChatTeamId(teams, conversations, 'conv-b', '')).toBe('team-b');
    expect(resolveTeamChatTeamId(teams, conversations, 'conv-b', 'team-a')).toBe('team-b');
  });

  it('uses the explicit team for a new thread and falls back to the first team', () => {
    expect(resolveTeamChatTeamId(teams, conversations, '', 'team-b')).toBe('team-b');
    expect(resolveTeamChatTeamId(teams, conversations, '', '')).toBe('team-a');
  });
});
