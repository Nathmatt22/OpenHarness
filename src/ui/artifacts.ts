/**
 * Renderer entry point for the artifact parser. The implementation lives in
 * `shared/` because the main process also rewrites artifact fences when an
 * edited page is saved (electron/main.ts, `artifact:save`).
 */
export * from '../../shared/artifacts';
