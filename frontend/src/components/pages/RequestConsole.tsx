'use client';

import * as React from 'react';
import Link from 'next/link';
import endpoints from '@/lib/endpoints.generated.json';
import type { ApiRequest, HttpMethod } from '@/lib/types';
import { useConsole } from '@/lib/store';
import { RequestEditor } from '@/components/api/RequestEditor';
import { MethodBadge } from '@/components/api/bits';
import { Input } from '@/components/ui/input';

interface Endpoint {
  method: string;
  path: string;
  summary: string;
  tag: string;
  hasBody: boolean;
}

export function RequestConsole() {
  const credential = useConsole((s) => s.credential);
  const [q, setQ] = React.useState('');
  const [req, setReq] = React.useState<ApiRequest>({ method: 'GET', path: '/ledgers?limit=10', credential });
  const [version, setVersion] = React.useState(0);
  const list = (endpoints as Endpoint[]).filter((e) => !q || `${e.method} ${e.path} ${e.summary}`.toLowerCase().includes(q.toLowerCase()));

  return (
    <div className="mx-auto grid grid-cols-1 max-w-7xl gap-5 p-4 md:p-6 lg:grid-cols-[320px_1fr]">
      <aside className="min-w-0 space-y-2">
        <h1 className="text-2xl font-semibold tracking-tight">Request console</h1>
        <p className="text-sm text-muted-foreground">
          Send any request — even broken ones. Pick an endpoint from the backend&apos;s OpenAPI document to start, then edit freely. Use{' '}
          <code className="font-mono">{'{{ledger_id}}'}</code>-style variables from <Link className="underline" href="/data">My test data</Link>.
        </p>
        <Input placeholder="Filter endpoints…" value={q} onChange={(e) => setQ(e.target.value)} />
        <div className="max-h-[65vh] space-y-0.5 overflow-y-auto rounded-lg border p-1">
          {list.map((e) => (
            <button
              key={e.method + e.path}
              className="flex w-full items-center gap-2 rounded px-2 py-1 text-left text-xs hover:bg-muted"
              title={e.summary}
              onClick={() => {
                setVersion((v) => v + 1);
                setReq({
                  method: e.method as HttpMethod,
                  path: e.path.replace(/\{(\w+)\}/g, (_, n) => `{{${n}}}`),
                  credential: e.path.startsWith('/admin') || e.path.startsWith('/backup') ? 'platform' : e.path === '/metrics' ? 'metrics' : credential,
                  body: e.hasBody ? '{\n  \n}' : undefined,
                });
              }}
            >
              <MethodBadge method={e.method} />
              <span className="truncate font-mono">{e.path}</span>
            </button>
          ))}
        </div>
      </aside>
      <section className="min-w-0 rounded-xl border bg-card p-4">
        <RequestEditor key={version} initial={req} />
      </section>
    </div>
  );
}
