/** Input types that support selection ranges used by the global context menu. */
export function isEditableInputType(type: string): boolean {
  const value = String(type || 'text').toLowerCase();
  return ['text', 'search', 'url', 'tel', 'email', 'password'].includes(value);
}
