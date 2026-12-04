import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { StrictMode } from 'react';
import { createRoot } from 'react-dom/client';
import { setQueryTransport } from '@studio/common/lib/api';
import { App } from './App';
import { createBatcher } from './dashboard/batch';
import './index.css';

// CWBA-140: a dashboard's widget queries go to the server as one request per refresh or filter change.
setQueryTransport(createBatcher());

const queryClient = new QueryClient({
  defaultOptions: { queries: { refetchOnWindowFocus: false, retry: 1 } },
});

createRoot(document.getElementById('root')!).render(
  <StrictMode>
    <QueryClientProvider client={queryClient}>
      <App />
    </QueryClientProvider>
  </StrictMode>,
);
