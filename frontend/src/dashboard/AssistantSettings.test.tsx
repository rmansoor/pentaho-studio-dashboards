/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

import { cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { AssistantSettings } from './AssistantDialog';
import { AI_PROVIDERS_PAGE, assistantApi, type AssistantStatus } from './assistant';

const SHARED = { provider: 'bedrock', label: 'AWS Bedrock', model: 'anthropic.claude-opus', ready: true };
const OFF: AssistantStatus = { enabled: false, on: false, insightsSendData: false, askSendsData: false, ai: SHARED };
const NONE: AssistantStatus = { ...OFF, ai: { provider: null, label: null, model: null, ready: false } };

const save = vi.spyOn(assistantApi, 'save');

beforeEach(() => {
  save.mockReset().mockResolvedValue(OFF);
});
afterEach(cleanup);

describe('assistant settings: the shared AI provider (CWBA-967)', () => {
  it('shows the shared provider and model, read-only, with a link to the Console', () => {
    render(<AssistantSettings status={OFF} onSaved={() => {}} />);
    const shown = screen.getByTestId('assistant-provider');
    expect(shown.textContent).toContain('AWS Bedrock');
    expect(shown.textContent).toContain('anthropic.claude-opus');
    expect(screen.getByRole('link', { name: 'Open AI providers in the Console' }).getAttribute('href')).toBe(AI_PROVIDERS_PAGE);
    expect(AI_PROVIDERS_PAGE).toMatch(/\/console\/admin\?tab=ai-providers$/);
    // nothing to choose or type here: no service list, model field or key field
    expect(screen.queryByRole('combobox')).toBeNull();
    expect(document.querySelector('input[type="password"]')).toBeNull();
    expect(screen.queryByRole('textbox')).toBeNull();
  });

  it('says when no provider is set up yet, or something is missing', () => {
    render(<AssistantSettings status={NONE} onSaved={() => {}} />);
    expect(screen.getByTestId('assistant-provider').textContent).toContain('Not set up yet');
    cleanup();
    render(<AssistantSettings status={{ ...OFF, ai: { ...SHARED, ready: false } }} onSaved={() => {}} />);
    expect(screen.getByTestId('assistant-provider').textContent).toContain('something it needs is missing');
  });

  it('shows why the shared setting cannot be used', () => {
    render(<AssistantSettings status={{ ...OFF, problem: 'The shared AI provider setting couldn’t be opened' }} onSaved={() => {}} />);
    expect(screen.getByRole('alert').textContent).toContain('couldn’t be opened');
  });

  it('saves only its own switches', async () => {
    const saved: AssistantStatus = { ...OFF, enabled: true, on: true, askSendsData: true };
    save.mockResolvedValue(saved);
    const onSaved = vi.fn();
    render(<AssistantSettings status={OFF} onSaved={onSaved} />);
    fireEvent.click(screen.getByRole('checkbox', { name: 'Let users ask for widgets' }));
    fireEvent.click(screen.getByRole('checkbox', { name: 'Let viewers ask dashboards questions' }));
    fireEvent.click(screen.getByRole('button', { name: 'Save' }));
    await waitFor(() => expect(onSaved).toHaveBeenCalledWith(saved));
    expect(save).toHaveBeenCalledExactlyOnceWith({ enabled: true, insightsSendData: false, askSendsData: true });
  });

  it('shows why the server refused a save', async () => {
    save.mockRejectedValue(new Error('Couldn’t save the settings: disk full'));
    render(<AssistantSettings status={OFF} onSaved={() => {}} />);
    fireEvent.click(screen.getByRole('button', { name: 'Save' }));
    expect((await screen.findByRole('alert')).textContent).toContain('disk full');
  });
});
