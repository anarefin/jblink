'use client';

import { useConsole } from '@/lib/store';
import { CURL_ENV_HELP } from '@/lib/http';
import { CopyButton, CREDENTIAL_INFO } from '@/components/api/bits';
import type { Credential } from '@/lib/types';
import { MtlsPanel } from '@/components/shell/MtlsPanel';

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
        <dl className="grid grid-cols-1 gap-y-1 text-sm sm:grid-cols-[180px_1fr]">
          <dt className="text-muted-foreground">Backend (through Envoy)</dt>
          <dd className="min-w-0 break-all font-mono">{b?.apiUrl ?? '…'}</dd>
          <dt className="text-muted-foreground">Console identity</dt>
          <dd className="min-w-0 break-all font-mono">spiffe://jblink.local/console</dd>
          <dt className="text-muted-foreground">Roles</dt>
          <dd className="min-w-0 break-all font-mono">admin, poster, reader, ops_recon</dd>
          <dt className="text-muted-foreground">Status</dt>
          <dd className="min-w-0 break-all font-mono">{!b ? '…' : b.error ?? (b.ready ? 'connected' : 'starting')}</dd>
        </dl>
        <p className="text-xs text-muted-foreground">
          The browser calls <code className="font-mono">/api/jblink/…</code> on this console; the console&apos;s server opens an mTLS connection to
          Envoy with its client certificate and forwards the request (the backend has CORS disabled). Configure it with{' '}
          <code className="font-mono">JBLINK_API_URL</code>, <code className="font-mono">JBLINK_CLIENT_CERT</code>,{' '}
          <code className="font-mono">JBLINK_CLIENT_KEY</code>, <code className="font-mono">JBLINK_CA_CERT</code> and{' '}
          <code className="font-mono">JBLINK_METRICS_TOKEN</code>.
        </p>
      </section>
      <MtlsPanel />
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
        <p className="text-sm text-muted-foreground">Every response has a curl tab. They call Envoy directly with the dev certificates. Set this up once:</p>
        <div className="relative">
          <pre className="overflow-x-auto rounded-lg border bg-muted/40 p-3 font-mono text-xs">{CURL_ENV_HELP}</pre>
          <CopyButton text={CURL_ENV_HELP} className="absolute top-2 right-2" />
        </div>
      </section>
    </div>
  );
}
