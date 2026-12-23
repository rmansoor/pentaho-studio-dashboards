/**
 * What the kernel's code needs of Intl, for Rhino, which has none (CWBA-165). Number formatting follows the locale's
 * separators, which the server sends (from Java's DecimalFormatSymbols for the schedule's locale), so a German PDF
 * shows 1.234,5 as the German page does. Only the calls the chart code makes are covered: Number.toLocaleString with
 * minimum/maximumFractionDigits, Intl.NumberFormat#format, Intl.PluralRules#select, Intl.getCanonicalLocales and
 * Intl.Locale#maximize.
 */
export interface Separators {
  decimal: string;
  group: string;
}

let sep: Separators = { decimal: '.', group: ',' };

export function setSeparators(s: Separators | undefined) {
  if (s && typeof s.decimal === 'string' && typeof s.group === 'string') sep = s;
}

type Opts = { minimumFractionDigits?: number; maximumFractionDigits?: number; useGrouping?: boolean };

/** A number with grouping and between min and max fraction digits (default 0 and 3, as Intl). */
export function formatWith(v: number, o: Opts = {}): string {
  if (!isFinite(v)) return isNaN(v) ? 'NaN' : v > 0 ? '∞' : '-∞';
  const min = Math.max(0, Math.min(20, o.minimumFractionDigits ?? 0));
  const max = Math.max(min, Math.min(20, o.maximumFractionDigits ?? Math.max(min, 3)));
  let s = Math.abs(v).toFixed(max);
  if (max > min) {
    // drop trailing zeros down to min
    const dot = s.indexOf('.');
    if (dot >= 0) {
      let end = s.length;
      while (end > dot + 1 + min && s[end - 1] === '0') end--;
      if (end === dot + 1) end = dot;
      s = s.slice(0, end);
    }
  }
  const [int, frac] = s.split('.');
  const grouped = o.useGrouping === false ? int : int.replace(/\B(?=(\d{3})+(?!\d))/g, sep.group);
  const neg = v < 0 && /[1-9]/.test(s);
  return (neg ? '-' : '') + grouped + (frac ? sep.decimal + frac : '');
}

/** Installs the shim when there's no Intl (Rhino); the browser and Node keep theirs. */
export function installIntl(g: Record<string, unknown>) {
  if (typeof g.Intl !== 'undefined') return;
  class NumberFormat {
    constructor(_locale?: unknown, private o: Opts = {}) {}
    format(n: number) {
      return formatWith(n, this.o);
    }
  }
  class PluralRules {
    constructor(private locale?: string) {}
    select(n: number) {
      const l = String(this.locale ?? 'en').toLowerCase();
      if (l.startsWith('zh')) return 'other';
      if (l.startsWith('fr')) return n === 0 || n === 1 ? 'one' : 'other';
      return n === 1 ? 'one' : 'other';
    }
  }
  class Locale {
    constructor(private tag: string) {}
    maximize() {
      return this;
    }
    toString() {
      return this.tag;
    }
  }
  g.Intl = { NumberFormat, PluralRules, Locale, getCanonicalLocales: (l: string | string[]) => (Array.isArray(l) ? l : [l]) };
  // eslint-disable-next-line no-extend-native
  Number.prototype.toLocaleString = function (this: number, _locale?: unknown, o?: Opts) {
    return formatWith(Number(this), o ?? {});
  };
}
