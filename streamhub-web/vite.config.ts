import react from '@vitejs/plugin-react';
import { defineConfig } from 'vitest/config';

const api = process.env.STREAMHUB_API ?? 'http://localhost:8080';
const storage = process.env.STREAMHUB_STORAGE_ENDPOINT ?? 'http://localhost:9000';

// Everything the browser talks to is same-origin:
// - /api: the refresh token is a SameSite=Strict cookie.
// - /storage: presigned object-storage URLs. The storage server sends no CORS headers, and the upload
//   needs to read ETag. changeOrigin restores the Host header, which is part of the signature.
const proxy = {
  '/api': { target: api },
  '/storage': {
    target: storage,
    changeOrigin: true,
    rewrite: (path: string) => path.replace(/^\/storage/, ''),
  },
};

export default defineConfig({
  plugins: [react()],
  server: { port: 5173, strictPort: true, proxy },
  preview: { port: 4173, strictPort: true, proxy },
  test: { environment: 'node' },
});
