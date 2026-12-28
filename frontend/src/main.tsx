/* SPDX-FileCopyrightText: 2026 CrossWalk Data
 * SPDX-License-Identifier: LicenseRef-CrossWalk-Proprietary */

import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { StrictMode } from 'react';
import { createRoot } from 'react-dom/client';
import { setQueryTransport } from '@studio/common/lib/api';
import { loadLanguage } from '@studio/common/lib/i18n';
import { App } from './App';
import { createBatcher } from './dashboard/batch';
import './index.css';

// CWBA-140: a dashboard's widget queries go to the server as one request per refresh or filter change.
setQueryTransport(createBatcher());

const queryClient = new QueryClient({
  defaultOptions: { queries: { refetchOnWindowFocus: false, retry: 1 } },
});

async function start() {
  // the user's language (CWBA-54) before the first render; English when the server can't say
  await loadLanguage();
  createRoot(document.getElementById('root')!).render(
    <StrictMode>
      <QueryClientProvider client={queryClient}>
        <App />
      </QueryClientProvider>
    </StrictMode>,
  );
}

void start();
