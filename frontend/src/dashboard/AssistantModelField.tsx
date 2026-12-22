import { useState } from 'react';
import { Field, inputCls } from '@studio/common/components/ui';
import type { ModelList } from './assistant';
import { buildersTexts as t } from '../i18n/builders';

const OTHER = '\u0000other';

/**
 * The assistant's model (CWBA-207): a list of the models the key can use, with typing a name as the last choice. Without
 * a list (no key yet, or the provider gave none) it is a plain text field.
 */
export function AssistantModelField({ value, onChange, list, placeholder, hint }: {
  value: string;
  onChange: (model: string) => void;
  list: ModelList;
  placeholder: string;
  hint?: string;
}) {
  const [typing, setTyping] = useState(false);
  const models = list.models ?? [];
  const pick = models.length > 0;
  // a name the key's list doesn't have stays visible, in the text field
  const other = typing || (value !== '' && !models.includes(value));
  const note = list.loading ? t('settings.lookingUp') : list.error ? t('settings.listFailed', { error: list.error }) : pick ? undefined : hint;
  return (
    <>
      <Field label={t('settings.model')} hint={note}>
        {pick ? (
          <select className={inputCls} value={other ? OTHER : value} onChange={(e) => {
            const typed = e.target.value === OTHER;
            setTyping(typed);
            if (!typed) onChange(e.target.value);
          }}>
            {value === '' && !other && <option value="">{t('settings.chooseModel')}</option>}
            {models.map((m) => <option key={m} value={m}>{m}</option>)}
            <option value={OTHER}>{t('settings.typeName')}</option>
          </select>
        ) : (
          <input className={inputCls} value={value} onChange={(e) => onChange(e.target.value)} placeholder={placeholder} />
        )}
      </Field>
      {pick && other && (
        <Field label={t('settings.modelName')} hint={t('settings.modelNameHint')}>
          <input className={inputCls} value={value} onChange={(e) => onChange(e.target.value)} placeholder={placeholder} />
        </Field>
      )}
    </>
  );
}
