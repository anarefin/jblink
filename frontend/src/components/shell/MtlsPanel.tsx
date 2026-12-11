'use client';

import Link from 'next/link';
import { ShieldCheck } from 'lucide-react';
import { CopyButton } from '@/components/api/bits';

const CURL_EXAMPLE = `curl --cert dev-certs/<name>.pem --key dev-certs/<name>-key.pem \\
  --cacert dev-certs/ca.pem https://localhost:8443/ledgers`;

/**
 * Plain-language explanation of how callers prove who they are (mTLS + SPIFFE IDs), for people
 * who have never heard of either. Shown on Getting Started and Settings.
 */
export function MtlsPanel({ compact = false }: { compact?: boolean }) {
  return (
    <section className="space-y-3 rounded-xl border bg-card p-4 text-sm">
      <h2 className="flex items-center gap-2 font-semibold">
        <ShieldCheck className="size-4 text-emerald-600" /> How the ledger knows who is calling
      </h2>
      <ol className="list-decimal space-y-1.5 pl-5 text-muted-foreground">
        <li>
          The ledger only talks to callers that <strong>prove who they are with a client certificate</strong>. This is called{' '}
          <Link className="underline" href="/glossary#mtls">mTLS</Link> (mutual TLS): both sides of the connection show a certificate, not
          just the server.
        </li>
        <li>
          A small proxy called <strong>Envoy</strong> sits in front of the ledger (on <code className="font-mono">https://localhost:8443</code>).
          It checks the certificate against the project&apos;s own certificate authority and tells the ledger the caller&apos;s{' '}
          <Link className="underline" href="/glossary#spiffe-id">SPIFFE ID</Link> — a name like{' '}
          <code className="font-mono">spiffe://jblink.local/console</code>.
        </li>
        <li>
          The ledger looks that name up and gives it <Link className="underline" href="/glossary#role">roles</Link>:{' '}
          <code className="font-mono">poster</code> (move money), <code className="font-mono">reader</code> (look things up),{' '}
          <code className="font-mono">admin</code> (admin routes) and <code className="font-mono">ops_recon</code> (reconciliation).
        </li>
        <li>
          <strong>This console&apos;s server acts as <code className="font-mono">spiffe://jblink.local/console</code></strong> with all four
          roles. It presents the certificate for you, so you never paste keys and your browser needs no certificate.
        </li>
      </ol>
      {!compact && (
        <div className="space-y-2">
          <p className="text-muted-foreground">
            <strong>Calling the API yourself?</strong> Run <code className="font-mono">scripts/dev-certs.sh</code> once from the repo root (it
            creates <code className="font-mono">dev-certs/</code>), then pass a certificate to curl — replace{' '}
            <code className="font-mono">&lt;name&gt;</code> with a certificate name, e.g. <code className="font-mono">console</code>:
          </p>
          <div className="relative">
            <pre className="overflow-x-auto rounded-lg border bg-muted/40 p-3 pr-10 font-mono text-xs">{CURL_EXAMPLE}</pre>
            <CopyButton text={CURL_EXAMPLE} className="absolute top-2 right-2" />
          </div>
          <p className="text-muted-foreground">
            For a browser or Postman, import <code className="font-mono">dev-certs/&lt;name&gt;.p12</code> (password{' '}
            <code className="font-mono">changeit</code>) and open <code className="font-mono">https://localhost:8443/…</code> directly.
          </p>
        </div>
      )}
    </section>
  );
}
