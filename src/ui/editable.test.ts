import { describe, expect, it } from 'vitest';
import { isEditableInputType } from './editable';

describe('editable input types', () => {
  it('excludes number inputs because setSelectionRange throws on them', () => {
    expect(isEditableInputType('number')).toBe(false);
    expect(isEditableInputType('checkbox')).toBe(false);
    expect(isEditableInputType('text')).toBe(true);
    expect(isEditableInputType('search')).toBe(true);
  });
});
