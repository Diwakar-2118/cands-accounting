/// <reference types="vitest" />
import { defineConfig } from 'vite';
import react from '@vitejs/plugin-react';

export default defineConfig({
  plugins: [react()],
  server: {
    port: 5173,
    proxy: { '/api': 'http://localhost:8080', '/actuator': 'http://localhost:8080' },
  },
  // the production build is served by the Spring Boot backend (static resources)
  build: { outDir: '../backend/src/main/resources/static', emptyOutDir: true },
  test: { environment: 'node' },
});
