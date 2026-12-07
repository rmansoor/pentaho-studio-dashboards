import type { InlineQuery } from '@studio/common/lib/types';

const strings = (o: Record<string, unknown>, ...keys: string[]) => keys.every((k) => typeof o[k] === 'string' && (o[k] as string).length > 0);
const arrays = (o: Record<string, unknown>, ...keys: string[]) => keys.every((k) => Array.isArray(o[k]));

/**
 * Whether a stored inline query has the shape of an analysis or report spec. A dashboard file is anyone's to edit,
 * so a malformed one is dropped on load rather than sent anywhere; the endpoints that run it check it again.
 */
export function inlineOk(q: unknown): q is InlineQuery {
  if (!q || typeof q !== 'object') return false;
  const { kind, spec } = q as { kind?: unknown; spec?: unknown };
  if (!spec || typeof spec !== 'object') return false;
  const sp = spec as Record<string, unknown>;
  if (kind === 'analysis') return sp.kind === 'analysis' && strings(sp, 'catalog', 'cube') && arrays(sp, 'rows', 'columns', 'measures', 'filters');
  if (kind === 'report') return sp.kind === 'report' && strings(sp, 'domain', 'model') && arrays(sp, 'columns', 'groups', 'filters') && !sp.source;
  if (kind === 'chart') {
    const src = sp.source as Record<string, unknown> | undefined;
    return sp.kind === 'modelChart' && !!src && typeof src === 'object' && strings(src, 'domain', 'model') && arrays(sp, 'dimensions', 'measures', 'filters')
      && (sp.measures as unknown[]).length > 0 && (sp.measures as unknown[]).length <= 10 && (sp.dimensions as unknown[]).length <= 3;
  }
  return false;
}
