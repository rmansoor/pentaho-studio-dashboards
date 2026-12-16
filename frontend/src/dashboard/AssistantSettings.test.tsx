import { cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { AssistantSettings } from './AssistantDialog';
import { assistantApi, type AssistantStatus } from './assistant';

const OFF: AssistantStatus = { enabled: false, on: true, provider: 'anthropic', model: 'claude-opus-5-5', keys: { anthropic: false, openai: false } };
const SAVED: AssistantStatus = { ...OFF, enabled: true, keys: { anthropic: true, openai: false } };

const models = vi.spyOn(assistantApi, 'models');
const save = vi.spyOn(assistantApi, 'save');
const model = () => screen.getByLabelText(/^Model(?! name)/) as HTMLSelectElement | HTMLInputElement;
const options = () => [...model().querySelectorAll('option')].map((o) => o.textContent);

function enterKey(label: RegExp, key: string) {
  const field = screen.getByLabelText(label);
  fireEvent.change(field, { target: { value: key } });
  fireEvent.blur(field);
}

beforeEach(() => {
  models.mockReset().mockResolvedValue([]);
  save.mockReset();
});
afterEach(cleanup);

describe('assistant settings: the model and key (CWBA-207)', () => {
  it("lists the saved key's models with the default selected", async () => {
    models.mockResolvedValue(['claude-opus-5-5', 'claude-older']);
    render(<AssistantSettings status={SAVED} onSaved={() => {}} />);
    await waitFor(() => expect(options()).toEqual(['claude-opus-5-5', 'claude-older', 'Type a name…']));
    expect(model().value).toBe('claude-opus-5-5');
    expect(models).toHaveBeenCalledExactlyOnceWith('anthropic', '');
  });

  it('asks nothing without a key, and lists once a key was entered', async () => {
    models.mockResolvedValue(['gpt-5.4', 'gpt-5.4-mini']);
    render(<AssistantSettings status={OFF} onSaved={() => {}} />);
    fireEvent.change(screen.getByLabelText(/^Service/), { target: { value: 'openai' } });
    expect(model().tagName).toBe('INPUT');
    expect(models).not.toHaveBeenCalled();
    enterKey(/^OpenAI API key/, 'sk-made-up');
    await waitFor(() => expect(options()).toEqual(['Choose a model', 'gpt-5.4', 'gpt-5.4-mini', 'Type a name…']));
    expect(models).toHaveBeenCalledExactlyOnceWith('openai', 'sk-made-up');
    fireEvent.change(model(), { target: { value: 'gpt-5.4-mini' } });
    save.mockResolvedValue(SAVED);
    fireEvent.click(screen.getByRole('button', { name: 'Save' }));
    await waitFor(() => expect(save).toHaveBeenCalledWith(expect.objectContaining({ provider: 'openai', model: 'gpt-5.4-mini', apiKey: 'sk-made-up' })));
  });

  it('takes a typed name, and shows why the server refused it', async () => {
    models.mockResolvedValue(['claude-opus-5-5']);
    render(<AssistantSettings status={SAVED} onSaved={() => {}} />);
    await waitFor(() => expect(model().tagName).toBe('SELECT'));
    fireEvent.change(model(), { target: { value: [...model().querySelectorAll('option')].at(-1)!.value } });
    fireEvent.change(screen.getByLabelText(/^Model name/), { target: { value: 'GPT-5.4 mini' } });
    save.mockRejectedValue(new Error('The model "GPT-5.4 mini" isn\'t available to this key. Nothing was saved.'));
    fireEvent.click(screen.getByRole('button', { name: 'Save' }));
    expect((await screen.findByRole('alert')).textContent).toContain("isn't available to this key");
    expect((screen.getByLabelText(/^Model name/) as HTMLInputElement).value).toBe('GPT-5.4 mini');
  });

  it('keeps a saved name that is not on the list in view', async () => {
    models.mockResolvedValue(['claude-opus-5-5']);
    render(<AssistantSettings status={{ ...SAVED, model: 'GPT-5.4 mini' }} onSaved={() => {}} />);
    expect(((await screen.findByLabelText(/^Model name/)) as HTMLInputElement).value).toBe('GPT-5.4 mini');
  });

  it('says why there is no list, and typing still works', async () => {
    models.mockRejectedValue(new Error('The key was rejected by Anthropic.'));
    render(<AssistantSettings status={SAVED} onSaved={() => {}} />);
    await screen.findByText(/The key was rejected by Anthropic/);
    fireEvent.change(model(), { target: { value: 'another' } });
    expect(model().value).toBe('another');
  });
});
