import { useState } from 'react';
import { Field, inputCls } from '@studio/common/components/ui';
import type { ModelList } from './assistant';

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
  const note = list.loading ? 'Looking up the models this key can use…' : list.error ? `The list of models couldn't be read: ${list.error}` : pick ? undefined : hint;
  return (
    <>
      <Field label="Model" hint={note}>
        {pick ? (
          <select className={inputCls} value={other ? OTHER : value} onChange={(e) => {
            const typed = e.target.value === OTHER;
            setTyping(typed);
            if (!typed) onChange(e.target.value);
          }}>
            {value === '' && !other && <option value="">Choose a model</option>}
            {models.map((m) => <option key={m} value={m}>{m}</option>)}
            <option value={OTHER}>Type a name…</option>
          </select>
        ) : (
          <input className={inputCls} value={value} onChange={(e) => onChange(e.target.value)} placeholder={placeholder} />
        )}
      </Field>
      {pick && other && (
        <Field label="Model name" hint="The ID the provider uses. It is checked when you save.">
          <input className={inputCls} value={value} onChange={(e) => onChange(e.target.value)} placeholder={placeholder} />
        </Field>
      )}
    </>
  );
}
