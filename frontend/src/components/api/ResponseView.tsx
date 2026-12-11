'use client';

import * as React from 'react';
import Link from 'next/link';
import { AlertTriangle, CheckCircle2, Lightbulb, ServerCrash, Clock } from 'lucide-react';
import type { ApiResult } from '@/lib/types';
import { statusInfo } from '@/lib/status';
import { parseError } from '@/lib/errors';
import { hintFor } from '@/lib/errorHints';
import { toCurl } from '@/lib/http';
import { useConsole } from '@/lib/store';
import { Tabs, TabsContent, TabsList, TabsTrigger } from '@/components/ui/tabs';
import { CopyButton, MethodBadge, StatusPill, CREDENTIAL_INFO } from './bits';
import { JsonView } from './JsonView';
import { cn } from '@/lib/utils';

const INTERESTING_HEADERS = ['idempotent-replayed', 'retry-after', 'x-request-id', 'location', 'www-authenticate', 'content-type'];

const HEADER_HELP: Record<string, string> = {
  'idempotent-replayed': 'true = the backend recognised this reference and returned the ORIGINAL result instead of moving money twice.',
  'retry-after': 'Seconds to wait before retrying (rate limit or lock).',
  'x-request-id': 'Correlation id — search the ledger logs for it.',
  location: 'URL of the created/related resource.',
  'www-authenticate': 'Which auth scheme the server expects.',
};

/** Full response panel: plain-English status line, error explanation, body, headers, request, curl. */
export function ResponseView({ result, className, compact }: { result?: ApiResult; className?: string; compact?: boolean }) {
  const apiUrl = useConsole((s) => s.bootstrap?.apiUrl);
  if (!result)
    return (
      <div className={cn('rounded-xl border border-dashed p-6 text-center text-sm text-muted-foreground', className)}>
        Send a request to see the response here — status, a plain-English explanation, the JSON body and headers.
      </div>
    );
  const info = statusInfo(result.status);
  const err = result.ok ? undefined : parseError(result.body);
  const hint = hintFor(err?.detail?.code);
  const headers = Object.entries(result.headers).filter(([k]) => INTERESTING_HEADERS.includes(k));

  return (
    <div className={cn('space-y-3 rounded-xl border bg-card p-4', className)}>
      <div className="flex flex-wrap items-center gap-2">
        {result.networkError ? (
          <ServerCrash className="size-4 text-rose-500" />
        ) : result.ok ? (
          <CheckCircle2 className="size-4 text-emerald-500" />
        ) : (
          <AlertTriangle className="size-4 text-amber-500" />
        )}
        <StatusPill status={result.status} />
        <span className="font-medium">{info.title}</span>
        {err?.detail?.code && (
          <code className="rounded bg-amber-500/10 px-1.5 py-0.5 font-mono text-xs text-amber-800 dark:text-amber-200">
            {err.detail.code}
          </code>
        )}
        <span className="ml-auto flex items-center gap-1 text-xs text-muted-foreground">
          <Clock className="size-3" /> {result.durationMs} ms
        </span>
      </div>
      <p className="text-sm text-muted-foreground">{info.meaning}</p>

      {(err?.message || hint) && (
        <div className="space-y-1.5 rounded-lg border border-amber-500/30 bg-amber-500/5 p-3 text-sm">
          {err?.message && (
            <p>
              <span className="font-medium">Backend says: </span>
              {err.message}
            </p>
          )}
          {hint && (
            <>
              <p>
                <span className="font-medium">What it means: </span>
                {hint.why}
              </p>
              <p className="flex gap-1.5">
                <Lightbulb className="mt-0.5 size-4 shrink-0 text-amber-500" />
                <span>
                  <span className="font-medium">How to fix: </span>
                  {hint.fix}
                </span>
              </p>
            </>
          )}
          {err?.fieldErrors && Object.keys(err.fieldErrors).length > 0 && (
            <ul className="list-inside list-disc text-xs">
              {Object.entries(err.fieldErrors).map(([k, v]) => (
                <li key={k}>
                  <code className="font-mono">{k}</code>: {typeof v === 'string' ? v : JSON.stringify(v)}
                </li>
              ))}
            </ul>
          )}
        </div>
      )}

      {headers.some(([k]) => k === 'idempotent-replayed') && (
        <div className="rounded-lg border border-sky-500/30 bg-sky-500/5 p-3 text-sm">
          <span className="font-medium">Idempotent replay: </span>
          {HEADER_HELP['idempotent-replayed']}
        </div>
      )}

      <Tabs defaultValue="body">
        <TabsList>
          <TabsTrigger value="body">Body</TabsTrigger>
          <TabsTrigger value="headers">Headers ({Object.keys(result.headers).length})</TabsTrigger>
          <TabsTrigger value="request">Request</TabsTrigger>
          {!compact && <TabsTrigger value="curl">curl</TabsTrigger>}
        </TabsList>
        <TabsContent value="body">
          {result.text ? <JsonView value={result.body} /> : <p className="p-3 text-sm text-muted-foreground">(empty body)</p>}
        </TabsContent>
        <TabsContent value="headers">
          <div className="space-y-1 rounded-lg border p-3 font-mono text-xs">
            {Object.entries(result.headers).map(([k, v]) => (
              <div key={k} className={cn(INTERESTING_HEADERS.includes(k) && 'font-semibold')}>
                <span className="text-sky-700 dark:text-sky-300">{k}</span>: {v}
                {HEADER_HELP[k] && <span className="ml-2 font-sans font-normal text-muted-foreground">— {HEADER_HELP[k]}</span>}
              </div>
            ))}
          </div>
        </TabsContent>
        <TabsContent value="request">
          <div className="space-y-2 text-sm">
            <div className="flex items-center gap-2">
              <MethodBadge method={result.request.method} />
              <code className="font-mono text-xs break-all">{result.request.path}</code>
            </div>
            <p className="text-xs text-muted-foreground">
              Credential: <span className="font-medium">{CREDENTIAL_INFO[result.request.credential].label}</span> —{' '}
              {CREDENTIAL_INFO[result.request.credential].help}
            </p>
            {result.request.body && <JsonView value={result.request.body} maxHeight={260} />}
            {result.request.form && <JsonView value={result.request.form.map((p) => ({ [p.key]: p.type === 'file' ? `@${p.src ?? p.file?.name}` : p.value }))} />}
          </div>
        </TabsContent>
        {!compact && (
          <TabsContent value="curl">
            <div className="relative">
              <pre className="overflow-auto rounded-lg border bg-muted/40 p-3 font-mono text-xs">{toCurl(result.request, apiUrl)}</pre>
              <CopyButton text={toCurl(result.request, apiUrl)} className="absolute top-2 right-2" />
            </div>
            <p className="mt-2 text-xs text-muted-foreground">
              Runs against the backend directly. The env vars are explained on the <Link className="underline" href="/settings">Settings</Link> page.
            </p>
          </TabsContent>
        )}
      </Tabs>
    </div>
  );
}
