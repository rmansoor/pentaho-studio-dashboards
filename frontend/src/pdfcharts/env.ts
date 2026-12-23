/**
 * What ECharts and the chart code expect of a host, for Rhino (CWBA-165); imported first, before ECharts. Timers do
 * nothing: a server-side render draws its one frame synchronously (animation off), and nothing may run after it.
 */
const g = globalThis as unknown as Record<string, unknown>;
if (typeof g.self === 'undefined') g.self = g;
if (typeof g.setTimeout === 'undefined') {
  g.setTimeout = () => 0;
  g.clearTimeout = () => undefined;
}
if (typeof g.console === 'undefined') {
  const none = () => undefined;
  g.console = { log: none, info: none, warn: none, error: none, debug: none };
}
