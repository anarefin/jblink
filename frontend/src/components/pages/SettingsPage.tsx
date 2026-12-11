'use client';

import { useConsole } from '@/lib/store';
import { CURL_ENV_HELP } from '@/lib/http';
import { CopyButton, CREDENTIAL_INFO } from '@/components/api/bits';
import type { Credential } from '@/lib/types';

export function SettingsPage() {
  const b = useConsole((s) => s.bootstrap);
  return (
    <div className="mx-auto max-w-4xl space-y-8 p-4 md:p-6">
      <header>
        <h1 className="text-2xl font-semibold tracking-tight">Settings &amp; curl</h1>
        <p className="text-muted-foreground">How the console talks to Jblink, and how to repeat any call from your terminal.</p>
      </header>
      <section className="space-y-2">
        <h2 className="font-semibold">Connection</h2>
        <dl className="grid grid-cols-[180px_1fr] gap-y-1 text-sm">
          <dt className="text-muted-foreground">Backend (direct)</dt>
          <dd className="font-mono">{b?.apiUrl ?? '…'}</dd>
          <dt className="text-muted-foreground">Default tenant</dt>
          <dd className="font-mono">{b?.tenantId ?? b?.error ?? '…'}</dd>
          <dt className="text-muted-foreground">Search (Typesense)</dt>
          <dd>{b?.searchEnabled ? 'enabled' : 'disabled — start with docker compose --profile search and set JBLINK_TYPESENSE_DNS'}</dd>
        </dl>
        <p className="text-xs text-muted-foreground">
          The browser calls <code className="font-mono">/api/jblink/…</code> on this console; the console&apos;s server adds the real key and forwards to
          the backend (which has CORS disabled). Configure it with <code className="font-mono">JBLINK_API_URL</code>,{' '}
          <code className="font-mono">JBLINK_PLATFORM_KEY</code>, <code className="font-mono">JBLINK_DEFAULT_SECRET</code> and{' '}
          <code className="font-mono">JBLINK_METRICS_TOKEN</code>.
        </p>
      </section>
      <section className="space-y-2">
        <h2 className="font-semibold">Credentials</h2>
        <ul className="space-y-2 text-sm">
          {(Object.keys(CREDENTIAL_INFO) as Credential[]).map((c) => (
            <li key={c}>
              <span className="font-medium">{CREDENTIAL_INFO[c].label}</span> — {CREDENTIAL_INFO[c].help}
            </li>
          ))}
        </ul>
      </section>
      <section className="space-y-2">
        <h2 className="font-semibold">Use copied curl commands</h2>
        <p className="text-sm text-muted-foreground">Every response has a curl tab. Set these variables once in your shell (local docker-compose defaults):</p>
        <div className="relative">
          <pre className="overflow-x-auto rounded-lg border bg-muted/40 p-3 font-mono text-xs">{CURL_ENV_HELP}</pre>
          <CopyButton text={CURL_ENV_HELP} className="absolute top-2 right-2" />
        </div>
      </section>
    </div>
  );
}
