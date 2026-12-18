import { useEffect, useMemo, useRef, useState, type PointerEvent as ReactPointerEvent } from 'react';
import {
  designFileName, designToSvg, elementLabel, moveElement, removeElement, serializeDesign, updateElement,
  type DesignElement, type DesignProject
} from '../../shared/design';
import type { TFunction } from './i18n';

/**
 * First-level vector editor for ```ohdesign artifacts: element list, select,
 * drag or type X/Y, change fill colour, edit a text, delete, then export the
 * project (.ohdesign.json), SVG or transparent PNG.
 *
 * NOTE (future photo editor): the editor works on the shared design model
 * (shared/design.ts). A raster/photo mode can add an `image` element type and
 * its own toolbar without changing this shell or the exporters.
 */

function downloadBlob(blob: Blob, name: string) {
  const url = URL.createObjectURL(blob);
  const link = document.createElement('a');
  link.href = url;
  link.download = name;
  document.body.appendChild(link);
  link.click();
  link.remove();
  window.setTimeout(() => URL.revokeObjectURL(url), 1000);
}

function loadImage(src: string): Promise<HTMLImageElement> {
  return new Promise((resolve, reject) => {
    const image = new Image();
    image.onload = () => resolve(image);
    image.onerror = () => reject(new Error('image'));
    image.src = src;
  });
}

/** Rasterise the SVG on a transparent canvas (no background fill). */
export async function designToPngBlob(project: DesignProject): Promise<Blob> {
  const svg = designToSvg(project);
  const url = URL.createObjectURL(new Blob([svg], { type: 'image/svg+xml;charset=utf-8' }));
  try {
    const image = await loadImage(url);
    const canvas = document.createElement('canvas');
    canvas.width = Math.max(1, Math.round(project.canvas.width));
    canvas.height = Math.max(1, Math.round(project.canvas.height));
    const ctx = canvas.getContext('2d');
    if (!ctx) throw new Error('canvas');
    ctx.drawImage(image, 0, 0, canvas.width, canvas.height);
    return await new Promise<Blob>((resolve, reject) => {
      canvas.toBlob((blob) => { if (blob) resolve(blob); else reject(new Error('png')); }, 'image/png');
    });
  } finally {
    URL.revokeObjectURL(url);
  }
}

const toColorInput = (value: string | undefined) =>
  value && /^#[0-9a-f]{6}$/i.test(value) ? value : '#000000';

function numeric(value: string, fallback: number): number {
  const n = Number(value);
  return Number.isFinite(n) ? n : fallback;
}

export function DesignEditor({ project, onChange, t }: {
  project: DesignProject;
  onChange: (next: DesignProject) => void;
  t: TFunction;
}) {
  const [selectedId, setSelectedId] = useState('');
  const [exporting, setExporting] = useState('');
  const [error, setError] = useState('');
  const stageRef = useRef<HTMLDivElement>(null);
  const drag = useRef<{ id: string; startX: number; startY: number; base: DesignProject; moved: boolean } | null>(null);

  const selected: DesignElement | undefined = useMemo(
    () => project.elements.find((element) => element.id === selectedId),
    [project.elements, selectedId]
  );

  // Drop a selection that no longer exists (deleted element).
  useEffect(() => {
    if (selectedId && !selected) setSelectedId('');
  }, [selectedId, selected]);

  // Selected element gets a highlight attribute in the generated SVG.
  const svgMarkup = useMemo(() => {
    const svg = designToSvg(project);
    if (!selectedId) return svg;
    const needle = `data-oh-el="${selectedId.replace(/[^A-Za-z0-9_-]/g, '')}"`;
    return svg.includes(needle) ? svg.replace(needle, `${needle} data-oh-selected="1"`) : svg;
  }, [project, selectedId]);

  const onPointerDown = (event: ReactPointerEvent<HTMLDivElement>) => {
    if (event.button !== 0) return;
    const target = (event.target as Element | null)?.closest?.('[data-oh-el]');
    const id = target?.getAttribute('data-oh-el') ?? '';
    if (!id) { setSelectedId(''); return; }
    setSelectedId(id);
    drag.current = { id, startX: event.clientX, startY: event.clientY, base: project, moved: false };
    stageRef.current?.setPointerCapture(event.pointerId);
  };

  const onPointerMove = (event: ReactPointerEvent<HTMLDivElement>) => {
    const state = drag.current;
    if (!state) return;
    const svg = stageRef.current?.querySelector('svg');
    const rect = svg?.getBoundingClientRect();
    const scale = rect && rect.width > 0 ? project.canvas.width / rect.width : 1;
    const dx = (event.clientX - state.startX) * scale;
    const dy = (event.clientY - state.startY) * scale;
    if (!state.moved && Math.abs(dx) < 0.5 && Math.abs(dy) < 0.5) return;
    state.moved = true;
    onChange(moveElement(state.base, state.id, dx, dy));
  };

  const onPointerUp = (event: ReactPointerEvent<HTMLDivElement>) => {
    if (stageRef.current?.hasPointerCapture(event.pointerId)) {
      stageRef.current.releasePointerCapture(event.pointerId);
    }
    drag.current = null;
  };

  const patch = (changes: Partial<DesignElement>) => {
    if (!selected) return;
    onChange(updateElement(project, selected.id, changes));
  };

  const remove = () => {
    if (!selected) return;
    onChange(removeElement(project, selected.id));
    setSelectedId('');
  };

  const exportSvg = () => {
    downloadBlob(new Blob([designToSvg(project)], { type: 'image/svg+xml;charset=utf-8' }), designFileName(project, 'svg'));
  };

  const exportProject = () => {
    downloadBlob(new Blob([serializeDesign(project)], { type: 'application/json;charset=utf-8' }), designFileName(project, 'ohdesign.json'));
  };

  const exportPng = async () => {
    setError('');
    setExporting('png');
    try {
      const blob = await designToPngBlob(project);
      downloadBlob(blob, designFileName(project, 'png'));
    } catch {
      setError(t('design.pngError'));
    } finally {
      setExporting('');
    }
  };

  const tags = project.elements.map((element) => element.type).join(' ');

  return (
    <div className="design-editor" data-elements={tags}>
      <aside className="design-side">
        <div className="design-export">
          <button type="button" className="btn" onClick={exportProject}>{t('design.exportProject')}</button>
          <button type="button" className="btn" onClick={exportSvg}>{t('design.exportSvg')}</button>
          <button type="button" className="btn" disabled={exporting === 'png'} onClick={() => { void exportPng(); }}>
            {exporting === 'png' ? t('artifact.saving') : t('design.exportPng')}
          </button>
        </div>
        <div className="design-section-title">{t('design.elements')} · {project.elements.length}</div>
        <ul className="design-layers">
          {project.elements.map((element) => (
            <li key={element.id}>
              <button
                type="button"
                className={`design-layer ${element.id === selectedId ? 'active' : ''}`}
                aria-pressed={element.id === selectedId}
                onClick={() => setSelectedId(element.id)}
              >
                <span className="design-swatch" style={{ background: element.fill && element.fill !== 'none' ? element.fill : 'transparent' }} />
                <span className="design-layer-name">{elementLabel(element)}</span>
                <span className="design-layer-type">{element.type}</span>
              </button>
            </li>
          ))}
          {!project.elements.length && <li className="design-empty">{t('design.empty')}</li>}
        </ul>
        {selected && (
          <div className="design-inspector">
            <div className="design-section-title">{t('design.properties')}</div>
            <label className="design-field">
              <span>X</span>
              <input type="number" value={selected.x} onChange={(event) => patch({ x: numeric(event.target.value, selected.x) })} />
            </label>
            <label className="design-field">
              <span>Y</span>
              <input type="number" value={selected.y} onChange={(event) => patch({ y: numeric(event.target.value, selected.y) })} />
            </label>
            <label className="design-field">
              <span>{t('design.fill')}</span>
              <input
                type="color"
                aria-label={t('design.fill')}
                value={toColorInput(selected.fill)}
                onChange={(event) => patch({ fill: event.target.value })}
              />
            </label>
            <label className="design-field">
              <span>{t('design.hex')}</span>
              <input
                type="text"
                value={selected.fill ?? ''}
                onChange={(event) => patch({ fill: event.target.value })}
              />
            </label>
            {selected.type === 'text' && (
              <>
                <label className="design-field">
                  <span>{t('design.text')}</span>
                  <input type="text" value={selected.text ?? ''} onChange={(event) => patch({ text: event.target.value })} />
                </label>
                <label className="design-field">
                  <span>{t('design.fontSize')}</span>
                  <input
                    type="number"
                    value={selected.fontSize ?? 24}
                    min={1}
                    max={1000}
                    onChange={(event) => patch({ fontSize: numeric(event.target.value, selected.fontSize ?? 24) })}
                  />
                </label>
              </>
            )}
            <button type="button" className="btn design-delete" onClick={remove}>{t('design.delete')}</button>
          </div>
        )}
        {error && <div className="artifact-error">{error}</div>}
      </aside>
      <div className="design-stage">
        <div
          ref={stageRef}
          className="design-canvas"
          style={{ aspectRatio: `${project.canvas.width} / ${project.canvas.height}` }}
          onPointerDown={onPointerDown}
          onPointerMove={onPointerMove}
          onPointerUp={onPointerUp}
          onPointerCancel={onPointerUp}
          dangerouslySetInnerHTML={{ __html: svgMarkup }}
        />
      </div>
    </div>
  );
}
