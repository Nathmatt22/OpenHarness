import { useEffect, useRef, useState } from 'react';
import { createPortal } from 'react-dom';
import { api } from './types';
import type { TFunction } from './i18n';

/**
 * A generic right-click menu for text: cut / copy / paste / select all.
 *
 * It only appears on editable fields and on real text selections, and it stays
 * out of the way of components that already handle their own right click (the
 * conversation and folder rows call `preventDefault()` before this document
 * listener runs).
 */
type MenuState = {
  x: number;
  y: number;
  editable: boolean;
  text: string;
  target: HTMLElement | null;
  start: number;
  end: number;
  range: Range | null;
};

/** The text control or contenteditable node under the pointer, if editable. */
function editableTarget(node: EventTarget | null): HTMLElement | null {
  const el = node instanceof HTMLElement ? node : null;
  if (!el) return null;
  const field = el.closest('input, textarea') as HTMLInputElement | HTMLTextAreaElement | null;
  if (field) {
    if (field.disabled || field.readOnly) return null;
    if (field instanceof HTMLInputElement) {
      const type = (field.type || 'text').toLowerCase();
      const textual = ['text', 'search', 'url', 'tel', 'email', 'password', 'number'];
      if (!textual.includes(type)) return null;
    }
    return field;
  }
  return el.closest('[contenteditable="true"]') as HTMLElement | null;
}

/** Text currently selected inside the target (or in the document). */
function selectionText(target: HTMLElement | null): string {
  if (target instanceof HTMLInputElement || target instanceof HTMLTextAreaElement) {
    const start = target.selectionStart ?? 0;
    const end = target.selectionEnd ?? 0;
    return end > start ? target.value.slice(start, end) : '';
  }
  return window.getSelection()?.toString() ?? '';
}

export function GlobalContextMenu({ t }: { t: TFunction }) {
  const [menu, setMenu] = useState<MenuState | null>(null);
  const menuRef = useRef<HTMLDivElement>(null);

  useEffect(() => {
    const open = (event: MouseEvent) => {
      // Components with their own menu (sidebar rows) already handled it.
      if (event.defaultPrevented) return;
      const el = event.target instanceof HTMLElement ? event.target : null;
      if (!el || el.closest('.context-menu')) return;
      const target = editableTarget(event.target);
      const text = selectionText(target);
      const editable = !!target;
      // Nothing to act on: leave the right click alone.
      if (!editable && !text.trim()) return;

      const field = target instanceof HTMLInputElement || target instanceof HTMLTextAreaElement ? target : null;
      let range: Range | null = null;
      if (target && !field) {
        const selection = window.getSelection();
        if (selection && selection.rangeCount && selection.anchorNode && target.contains(selection.anchorNode)) {
          range = selection.getRangeAt(0).cloneRange();
        }
      }
      event.preventDefault();
      setMenu({
        x: Math.min(event.clientX, Math.max(12, window.innerWidth - 232)),
        y: Math.min(event.clientY, Math.max(12, window.innerHeight - 190)),
        editable,
        text,
        target,
        start: field?.selectionStart ?? 0,
        end: field?.selectionEnd ?? 0,
        range
      });
    };
    document.addEventListener('contextmenu', open);
    return () => document.removeEventListener('contextmenu', open);
  }, []);

  useEffect(() => {
    if (!menu) return;
    const close = () => setMenu(null);
    const onKey = (event: KeyboardEvent) => { if (event.key === 'Escape') setMenu(null); };
    window.addEventListener('click', close);
    window.addEventListener('blur', close);
    window.addEventListener('resize', close);
    window.addEventListener('keydown', onKey);
    document.addEventListener('scroll', close, true);
    return () => {
      window.removeEventListener('click', close);
      window.removeEventListener('blur', close);
      window.removeEventListener('resize', close);
      window.removeEventListener('keydown', onKey);
      document.removeEventListener('scroll', close, true);
    };
  }, [menu]);

  /** Put the caret/selection back where the user right-clicked. */
  const restore = (state: MenuState) => {
    const { target } = state;
    if (!target) return;
    target.focus();
    if (target instanceof HTMLInputElement || target instanceof HTMLTextAreaElement) {
      target.setSelectionRange(state.start, state.end);
    } else if (state.range) {
      const selection = window.getSelection();
      selection?.removeAllRanges();
      selection?.addRange(state.range);
    }
  };

  const copy = async () => {
    const text = menu?.text ?? '';
    setMenu(null);
    if (!text) return;
    try { await api()('clipboard:write', { text }); } catch { /* clipboard unavailable */ }
  };

  const cut = async () => {
    if (!menu) return;
    const state = menu;
    setMenu(null);
    if (!state.editable || !state.text) return;
    try { await api()('clipboard:write', { text: state.text }); } catch { return; }
    restore(state);
    document.execCommand('delete');
  };

  const paste = async () => {
    if (!menu) return;
    const state = menu;
    setMenu(null);
    if (!state.editable) return;
    let text = '';
    try { text = await api()('clipboard:read'); } catch { return; }
    if (!text) return;
    restore(state);
    const { target } = state;
    if (target instanceof HTMLInputElement || target instanceof HTMLTextAreaElement) {
      const room = target.maxLength > 0
        ? Math.max(0, target.maxLength - (target.value.length - (state.end - state.start)))
        : text.length;
      document.execCommand('insertText', false, text.slice(0, room));
      return;
    }
    document.execCommand('insertText', false, text);
  };

  const selectAll = () => {
    if (!menu) return;
    const { target } = menu;
    setMenu(null);
    if (!target) return;
    target.focus();
    if (target instanceof HTMLInputElement || target instanceof HTMLTextAreaElement) {
      target.select();
      return;
    }
    const range = document.createRange();
    range.selectNodeContents(target);
    const selection = window.getSelection();
    selection?.removeAllRanges();
    selection?.addRange(range);
  };

  if (!menu) return null;

  return createPortal(
    <div
      ref={menuRef}
      className="context-menu"
      style={{ left: menu.x, top: menu.y }}
      role="menu"
      onClick={(event) => event.stopPropagation()}
      onContextMenu={(event) => event.preventDefault()}
    >
      {menu.editable && menu.text && (
        <button className="context-item" role="menuitem" onClick={() => { void cut(); }}>{t('menu.cut')}</button>
      )}
      {menu.text && (
        <button className="context-item" role="menuitem" onClick={() => { void copy(); }}>{t('menu.copy')}</button>
      )}
      {menu.editable && (
        <button className="context-item" role="menuitem" onClick={() => { void paste(); }}>{t('menu.paste')}</button>
      )}
      {menu.editable && (
        <>
          <div className="context-sep" />
          <button className="context-item" role="menuitem" onClick={selectAll}>{t('menu.selectAll')}</button>
        </>
      )}
    </div>,
    document.body
  );
}
