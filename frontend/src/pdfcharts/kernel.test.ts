import { describe, expect, it } from 'vitest';
import { FIXTURES } from './fixtures';
import { formatWith, setSeparators } from './intl';
import { optionFor, problem, render } from './kernel';

describe('the PDF chart kernel (CWBA-165)', () => {
  it('formats numbers as Intl does, with the locale’s separators the server sends', () => {
    expect(formatWith(1234.5, { maximumFractionDigits: 2 })).toBe('1,234.5');
    expect(formatWith(1234.5, { minimumFractionDigits: 2, maximumFractionDigits: 2 })).toBe('1,234.50');
    expect(formatWith(-0.004, { maximumFractionDigits: 2 })).toBe('0');
    expect(formatWith(-1234567)).toBe('-1,234,567');
    setSeparators({ decimal: ',', group: '.' });
    expect(formatWith(1234.5, { maximumFractionDigits: 1 })).toBe('1.234,5');
    setSeparators({ decimal: '.', group: ',' });
  });

  it('builds the browser’s option, as a still picture', () => {
    const o = optionFor(FIXTURES.column!) as { animation?: boolean; tooltip?: unknown; series: { markLine?: unknown }[] };
    expect(o.animation).toBe(false);
    expect(o.tooltip).toBeUndefined();
    // the reference line and the event come from withExtras, as on screen
    expect(o.series.some((s) => s.markLine)).toBe(true);
  });

  it('draws nothing where the browser shows a message instead', () => {
    const avg = { ...FIXTURES.pctColumn!, model: { ...FIXTURES.pctColumn!.model, columns: FIXTURES.pctColumn!.model.columns.map((c) => ({ ...c, additive: false })) } };
    expect(problem(avg)).toContain('can’t be added up');
    expect(render(JSON.stringify(avg))).toBe('');
    expect(problem(FIXTURES.pctColumn!)).toBeNull();
  });

  it('renders an SVG with the labels escaped', () => {
    const svg = render(JSON.stringify(FIXTURES.bar));
    expect(svg.startsWith('<svg')).toBe(true);
    expect(svg).toContain('Q1 &lt;draft&gt;');
    expect(svg).toContain('Q4 ]]&gt;');
  });
});
