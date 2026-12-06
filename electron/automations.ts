/**
 * Scheduling helpers for Automations.
 *
 * The desktop app runs them from a one-minute timer in the main process; these
 * pure functions decide when the next run is due and validate the schedule.
 */

export type ScheduleKind = 'daily' | 'interval' | 'hourly';

export interface AutomationSchedule {
  kind: ScheduleKind;
  /** "HH:MM" for daily, minutes for interval (hourly ignores it). */
  value: string;
}

/** Validate a schedule; returns an error message or an empty string. */
export function validateSchedule(kind: string, value: string): string {
  if (kind === 'daily') {
    return /^([01]\d|2[0-3]):[0-5]\d$/.test(value.trim()) ? '' : 'Heure attendue au format HH:MM.';
  }
  if (kind === 'interval') {
    const minutes = Number(value);
    return Number.isFinite(minutes) && minutes >= 5 && minutes <= 10_080 ? '' : 'Intervalle attendu entre 5 minutes et 7 jours.';
  }
  if (kind === 'hourly') return '';
  return 'Planification inconnue.';
}

/** Next occurrence strictly after `from`. */
export function nextRunAt(kind: ScheduleKind, value: string, from = new Date()): Date {
  if (kind === 'interval') {
    const minutes = Math.max(5, Math.round(Number(value) || 60));
    return new Date(from.getTime() + minutes * 60_000);
  }
  if (kind === 'hourly') {
    const next = new Date(from);
    next.setMinutes(0, 0, 0);
    next.setHours(next.getHours() + 1);
    return next;
  }
  const match = /^(\d{2}):(\d{2})$/.exec(value.trim());
  const hours = match ? Number(match[1]) : 9;
  const minutes = match ? Number(match[2]) : 0;
  const next = new Date(from);
  next.setHours(hours, minutes, 0, 0);
  if (next.getTime() <= from.getTime()) next.setDate(next.getDate() + 1);
  return next;
}

/** Human summary used by the UI and notifications. */
export function describeSchedule(kind: ScheduleKind, value: string): string {
  if (kind === 'interval') return `Toutes les ${Math.round(Number(value) || 60)} minutes`;
  if (kind === 'hourly') return 'Toutes les heures';
  return `Chaque jour à ${value || '09:00'}`;
}
