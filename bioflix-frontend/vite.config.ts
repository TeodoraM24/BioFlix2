import { defineConfig, loadEnv } from 'vite';
import react from '@vitejs/plugin-react';

// The frontend talks ONLY to the gateway (the single public entry point of BioFlix).
// In dev, Vite proxies /api to the gateway so all requests are same-origin (no CORS needed).
// The gateway also has CORS for http://localhost:5173, so setting VITE_API_BASE_URL=http://localhost:8080
// and skipping the proxy works too.
export default defineConfig(({ mode }) => {
  const env = loadEnv(mode, process.cwd(), '');
  const gateway = env.GATEWAY_URL || 'http://localhost:8080';

  return {
    plugins: [react()],
    server: {
      // Port 5173 matters: payment-service's Stripe success/cancel URLs and the gateway's CORS point here.
      port: 5173,
      strictPort: true,
      proxy: {
        '/api': { target: gateway, changeOrigin: true },
      },
    },
    preview: {
      port: 5173,
      proxy: {
        '/api': { target: gateway, changeOrigin: true },
      },
    },
  };
});
