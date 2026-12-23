import { defineConfig } from 'vite';
import react from '@vitejs/plugin-react';
import tailwindcss from '@tailwindcss/vite';
import { fileURLToPath } from 'node:url';

// The SPA is served by Pentaho from /pentaho/content/studio-dashboards/resources/web/, but index.html is
// also returned for /pentaho/api/repos/<file>/xboard.view, so asset URLs must be absolute. Override with
// STUDIO_BASE for a non-default webapp context.
const base = process.env.STUDIO_BASE ?? '/pentaho/content/studio-dashboards/resources/web/';
const target = process.env.PENTAHO_URL ?? 'http://localhost:8090';
// @studio/common (pentaho-studio-common/web) is linked as TypeScript source.
const common = fileURLToPath(new URL('./node_modules/@studio/common/src', import.meta.url));
// The PDF chart kernel (src/pdfcharts, CWBA-165) imports these itself: the copies @studio/common's code uses.
const commonModule = (name: string) => fileURLToPath(new URL(`./node_modules/@studio/common/node_modules/${name}`, import.meta.url));

export default defineConfig({
  base,
  plugins: [react(), tailwindcss()],
  resolve: {
    alias: { '@studio/common': common, echarts: commonModule('echarts'), 'topojson-client': commonModule('topojson-client') },
    // Linked packages (@studio/common, @helix/ui) must use this app's single copy of these.
    dedupe: ['react', 'react-dom', 'zustand', 'lucide-react', '@tanstack/react-query', '@helix/ui', '@dnd-kit/core'],
  },
  build: { outDir: 'dist', emptyOutDir: true, chunkSizeWarningLimit: 2000 },
  server: {
    // `npm run dev` proxies the Pentaho APIs. Run it with STUDIO_BASE=/ (the proxy owns every /pentaho path) and
    // log in on the server itself first (its session cookie is shared across localhost ports). The server's CORS
    // gate rejects writes from another origin, so the proxy presents the server's own origin.
    proxy: {
      '/pentaho': {
        target,
        changeOrigin: true,
        configure: (proxy) => proxy.on('proxyReq', (req) => req.getHeader('origin') && req.setHeader('origin', new URL(target).origin)),
      },
    },
  },
  test: {
    environment: 'jsdom',
    // e2e/ holds the Playwright smoke test (npm run test:e2e), which needs a running server
    exclude: ['e2e/**', 'node_modules/**', 'dist/**'],
    coverage: {
      provider: 'v8',
      include: ['src/dashboard/**/*.{ts,tsx}'],
      exclude: ['src/dashboard/**/*.test.{ts,tsx}', 'src/dashboard/testFixtures.ts'],
      reporter: ['text-summary', 'text'],
      // CWBA-142: the parameter and snapshot logic stays fully tested
      thresholds: {
        'src/dashboard/params.ts': { statements: 90, branches: 90, functions: 90, lines: 90 },
        'src/dashboard/exec.ts': { statements: 90, branches: 90, functions: 90, lines: 90 },
      },
    },
  },
});
