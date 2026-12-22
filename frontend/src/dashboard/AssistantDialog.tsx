import { useQuery, useQueryClient } from '@tanstack/react-query';
import { Settings2, Sparkles } from 'lucide-react';
import { useEffect, useState } from 'react';
import { Button, Field, Modal, Toggle, cx, inputCls } from '@studio/common/components/ui';
import { metaApi, olapApi } from '@studio/common/lib/api';
import { AssistantModelField } from './AssistantModelField';
import { SourceSelect } from './SourceSelect';
import type { AnalysisSpec, InlineQuery, ReportSpec } from '@studio/common/lib/types';
import { PROVIDERS, assistantApi, buildWidget, type AssistantStatus, type ModelList, type Provider } from './assistant';
import { buildersTexts as t } from '../i18n/builders';

const examples = () => [t('assistant.examples.one'), t('assistant.examples.two'), t('assistant.examples.three')];
const LAST_SOURCE = 'studio-dashboards.assistant.source';

/**
 * "Ask for a widget" (CWBA-151): describe it in words, pick the cube or reporting model it comes from, and the
 * assistant builds it. The result is saved as a normal analysis or report next to the dashboard and placed as a
 * widget whose settings open, so it can be checked and corrected. Administrators turn the assistant on here.
 */
export function AssistantDialog({ open, onClose, onCreated }: {
  open: boolean;
  onClose: () => void;
  /** Where the widget's document is saved: the dashboard's folder, else the user's home. */
  folder: string | null;
  /** The widget, kept in the dashboard (CWBA-308). */
  onCreated: (w: { type: 'analysis' | 'report'; query: InlineQuery; title: string }, note: string | null) => void;
}) {
  const qc = useQueryClient();
  const status = useQuery({ queryKey: ['assistant-status'], queryFn: assistantApi.status, enabled: open, staleTime: 30_000 });
  const admin = status.data?.on !== undefined;
  const [showSettings, setShowSettings] = useState(false);
  const [source, setSource] = useState(() => localStorage.getItem(LAST_SOURCE) ?? '');
  const [request, setRequest] = useState('');
  const [step, setStep] = useState<string | null>(null);
  const [error, setError] = useState<string | null>(null);

  const build = async () => {
    setError(null);
    const [kind, a, b] = source.split('|');
    if (!kind || !request.trim()) return;
    localStorage.setItem(LAST_SOURCE, source);
    try {
      setStep(t('assistant.readingSource'));
      const target =
        kind === 'olap'
          ? { kind: 'olap' as const, meta: await qc.fetchQuery({ queryKey: ['cube', a, b], queryFn: () => olapApi.cube(a, b), staleTime: 600_000 }) }
          : { kind: 'meta' as const, model: await qc.fetchQuery({ queryKey: ['metaModel', a, b], queryFn: () => metaApi.model(a, b), staleTime: 600_000 }) };
      const built = await buildWidget(request, target, {
        ask: async (body) => (await assistantApi.widget({ ...body, source: kind === 'olap' ? { kind: 'olap', catalog: a, cube: b } : { kind: 'meta', domain: a, model: b } })).answer,
        members: async (level) => (await olapApi.members(a, b, level, undefined, 1000)).members,
        runMdx: async (mdx) => {
          const cs = await olapApi.query(a, mdx);
          return { rows: cs.rows };
        },
        runReport: (body) => metaApi.query(body),
        onStep: setStep,
      });
      const note = [built.problem, built.rows === 0 ? t('assistant.noData') : null].filter(Boolean).join(' ') || null;
      const query: InlineQuery = built.kind === 'analysis' ? { kind: 'analysis', spec: built.spec as AnalysisSpec } : { kind: 'report', spec: built.spec as ReportSpec };
      onCreated({ type: built.kind, query, title: built.spec.title }, note);
      setRequest('');
      onClose();
    } catch (e) {
      setError(e instanceof Error ? e.message : String(e));
    } finally {
      setStep(null);
    }
  };

  const ready = !!status.data?.enabled;
  return (
    <Modal open={open} onOpenChange={(o) => !o && onClose()} title={t('assistant.title')} width={600}
      footer={ready && !showSettings ? <><Button onClick={onClose}>{t('common.cancel')}</Button><Button variant="primary" disabled={!source || !request.trim() || !!step} onClick={build}><Sparkles size={14} /> {step ? t('common.step', { step }) : t('assistant.build')}</Button></> : <Button onClick={onClose}>{t('common.close')}</Button>}>
      {status.isLoading && <p className="text-sm text-ink-soft">{t('assistant.checking')}</p>}
      {!status.isLoading && !ready && !admin && <p className="text-sm text-ink-soft">{t('assistant.off')}</p>}
      {admin && (showSettings || !ready) && <AssistantSettings status={status.data!} onSaved={(s) => { qc.setQueryData(['assistant-status'], s); if (s.enabled) setShowSettings(false); }} />}
      {ready && !showSettings && (
        <>
          <Field label={t('assistant.from')}>
            <SourceSelect value={source} onChange={setSource} enabled={open && !!status.data?.enabled} />
          </Field>
          <Field label={t('assistant.describe')} hint={t('assistant.forExample', { examples: examples().join(' · ') })}>
            <textarea className={cx(inputCls, 'h-24 py-2')} value={request} maxLength={1000} onChange={(e) => setRequest(e.target.value)}
              onKeyDown={(e) => { if (e.key === 'Enter' && (e.metaKey || e.ctrlKey)) void build(); }} placeholder={examples()[0]} />
          </Field>
          <p className="text-xs text-ink-soft">{t('assistant.privacy')}</p>
          {error && <p role="alert" className="mt-2 rounded-md bg-danger/10 px-2 py-1.5 text-sm text-danger">{error}</p>}
          {admin && <button className="mt-3 inline-flex items-center gap-1 text-xs text-ink-soft hover:text-ink" onClick={() => setShowSettings(true)}><Settings2 size={12} /> {t('assistant.settingsLink')}</button>}
        </>
      )}
    </Modal>
  );
}

/** Administrators: on or off, the service and model, and its API key (write-only: a saved key is never shown). */
export function AssistantSettings({ status, onSaved }: { status: AssistantStatus; onSaved: (s: AssistantStatus) => void }) {
  const [on, setOn] = useState(!!status.on);
  const [insights, setInsights] = useState(!!status.insightsSendData);
  const [askOn, setAskOn] = useState(!!status.askSendsData);
  const [provider, setProvider] = useState<Provider>(status.provider ?? 'anthropic');
  const [model, setModel] = useState(status.model ?? PROVIDERS.anthropic.defaultModel);
  const [key, setKey] = useState('');
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const hasKey = !!status.keys?.[provider];
  // the key as it was when its field was left: not asked for at every keystroke
  const [enteredKey, setEnteredKey] = useState('');
  const [list, setList] = useState<ModelList>({});
  useEffect(() => {
    if (!enteredKey && !hasKey) {
      setList({});
      return;
    }
    let on = true;
    setList({ loading: true });
    assistantApi.models(provider, enteredKey).then(
      (models) => on && setList({ models }),
      (e: unknown) => on && setList({ error: e instanceof Error ? e.message : String(e) }),
    );
    return () => {
      on = false;
    };
  }, [provider, enteredKey, hasKey]);
  const pickProvider = (p: Provider) => {
    setProvider(p);
    setModel(p === status.provider ? (status.model ?? '') : PROVIDERS[p].defaultModel);
    setKey('');
    setEnteredKey('');
  };
  const save = async (extra: { clearKey?: boolean } = {}) => {
    setBusy(true);
    setError(null);
    try {
      onSaved(await assistantApi.save({ enabled: on, provider, model, insightsSendData: insights, askSendsData: askOn, ...(key ? { apiKey: key } : {}), ...extra }));
      setKey('');
      setEnteredKey('');
    } catch (e) {
      setError(e instanceof Error ? e.message : String(e));
    } finally {
      setBusy(false);
    }
  };
  const service = provider === 'openai' ? t('settings.serviceOpenai') : t('settings.serviceAnthropic');
  return (
    <div className="mb-3 rounded-lg border border-line p-3">
      <p className="mb-2 text-sm font-semibold">{t('settings.title')}</p>
      <p className="mb-3 text-xs text-ink-soft">{t('settings.intro', { service })}</p>
      <Toggle checked={on} onChange={setOn} label={t('settings.letUsers')} />
      <Toggle checked={insights} onChange={setInsights} label={t('settings.letInsights')} />
      <p className="mb-2 pl-6 text-xs text-ink-soft">{t('settings.insightsNote', { service })}</p>
      <Toggle checked={askOn} onChange={setAskOn} label={t('settings.letAsk')} />
      <p className="mb-2 pl-6 text-xs text-ink-soft">{t('settings.askNote', { service })}</p>
      <Field label={t('settings.service')}>
        <select className={inputCls} value={provider} onChange={(e) => pickProvider(e.target.value as Provider)}>
          {(Object.keys(PROVIDERS) as Provider[]).map((p) => <option key={p} value={p}>{PROVIDERS[p].label}</option>)}
        </select>
      </Field>
      <AssistantModelField key={provider} value={model} onChange={setModel} list={list} placeholder={provider === 'openai' ? t('settings.openaiModelName') : PROVIDERS.anthropic.defaultModel}
        hint={provider === 'openai' ? t('settings.openaiHint') : undefined} />
      <Field label={provider === 'openai' ? t('settings.openaiKey') : t('settings.anthropicKey')} hint={hasKey ? t('settings.keySaved') : t('settings.required')}>
        <input type="password" autoComplete="off" className={inputCls} value={key} onChange={(e) => setKey(e.target.value)} onBlur={() => setEnteredKey(key.trim())} placeholder={hasKey ? t('settings.savedPlaceholder') : ''} />
      </Field>
      {error && <p role="alert" className="mb-2 text-sm text-danger">{error}</p>}
      <div className="flex gap-2">
        <Button variant="primary" disabled={busy || (on && !model.trim())} onClick={() => save()}>{busy ? t('settings.checking') : t('common.save')}</Button>
        {hasKey && <Button variant="ghost" disabled={busy} onClick={() => save({ clearKey: true })}>{t('settings.removeKey')}</Button>}
      </div>
    </div>
  );
}
