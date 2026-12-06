import { describe, it, expect } from 'vitest';
import { nextRunAt, validateSchedule, describeSchedule } from './automations';

describe('automation schedules', () => {
  it('validates daily, interval and hourly schedules', () => {
    expect(validateSchedule('daily', '09:30')).toBe('');
    expect(validateSchedule('daily', '25:00')).toMatch(/HH:MM/);
    expect(validateSchedule('interval', '15')).toBe('');
    expect(validateSchedule('interval', '1')).toMatch(/Intervalle/);
    expect(validateSchedule('hourly', '')).toBe('');
    expect(validateSchedule('weekly', '')).toMatch(/inconnue/i);
  });

  it('computes the next daily run from a fixed date', () => {
    const from = new Date('2026-12-06T08:00:00');
    expect(nextRunAt('daily', '09:00', from).toISOString()).toContain('2026-12-06T09:00');
    const late = new Date('2026-12-06T10:00:00');
    expect(nextRunAt('daily', '09:00', late).toISOString()).toContain('2026-12-07T09:00');
  });

  it('adds the interval and rounds to the next hour', () => {
    const from = new Date('2026-12-06T08:10:00');
    expect(nextRunAt('interval', '15', from).getTime() - from.getTime()).toBe(15 * 60_000);
    expect(nextRunAt('hourly', '', from).toISOString()).toContain('2026-12-06T09:00');
    expect(describeSchedule('interval', '15')).toMatch(/15 minutes/);
  });
});
