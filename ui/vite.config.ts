import { defineConfig } from 'vite';
import react from '@vitejs/plugin-react';

export default defineConfig({
  plugins: [react()],
  // The Tauri shell points at this fixed port in development. The host is
  // explicit so the dev server is reachable from a container preview.
  server: { port: 5174, strictPort: true, host: '0.0.0.0' },
  preview: { port: 4174, strictPort: true },
  build: { outDir: 'dist', emptyOutDir: true }
});
