import { defineConfig } from 'vite';
import { fileURLToPath } from 'node:url';

/**
 * The PDF chart kernel (CWBA-165): src/pdfcharts/kernel.ts and ECharts in one script for the server's Rhino engine.
 * Built as a plain script (IIFE, global HelixCharts); scripts/build-chart-kernel.mjs then lowers it to ES5 for Rhino.
 */
const common = fileURLToPath(new URL('./node_modules/@studio/common/src', import.meta.url));
// ECharts comes with @studio/common, as in the browser's build: the same copy, so the same version.
const echarts = fileURLToPath(new URL('./node_modules/@studio/common/node_modules/echarts', import.meta.url));

export default defineConfig({
  publicDir: false,
  define: { 'process.env.NODE_ENV': '"production"' },
  resolve: { alias: [{ find: '@studio/common', replacement: common }, { find: /^echarts$/, replacement: echarts },
    { find: /^topojson-client$/, replacement: fileURLToPath(new URL('./node_modules/@studio/common/node_modules/topojson-client', import.meta.url)) },
    // i18n.ts imports the context path from api.ts, which reads window.location as it loads
    { find: /^\.\/api$/, replacement: fileURLToPath(new URL('./src/pdfcharts/api-stub.ts', import.meta.url)) }] },
  build: {
    outDir: 'dist-kernel',
    emptyOutDir: true,
    target: 'es2015',
    minify: true,
    sourcemap: false,
    lib: { entry: fileURLToPath(new URL('./src/pdfcharts/kernel.ts', import.meta.url)), name: 'HelixCharts', formats: ['iife'], fileName: () => 'chart-kernel.js' },
  },
});
