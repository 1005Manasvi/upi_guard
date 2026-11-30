import { defineConfig } from 'vite';
import react from '@vitejs/plugin-react';

// The browser only ever talks to the Vite server; /api is forwarded to Spring Boot.
// Same origin means the backend needs no CORS setup.
export default defineConfig({
  plugins: [react()],
  server: {
    port: 5173,
    proxy: { '/api': 'http://localhost:8080' },
  },
});
