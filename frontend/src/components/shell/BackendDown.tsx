'use client';

import { ServerCrash, AlertTriangle } from 'lucide-react';
import { useConsole } from '@/lib/store';
import { CopyButton } from '@/components/api/bits';

/** Friendly banner when the backend is not reachable (or the console's certificates are missing). */
export function BackendDown() {
  const b = useConsole((s) => s.bootstrap);
  if (!b || (b.backendUp && b.ready && !b.error)) return null;
  if (b.certsMissing) {
    const cmd = 'scripts/dev-certs.sh';
    return (
      <div className="m-3 flex flex-col gap-2 rounded-xl border border-amber-500/40 bg-amber-500/5 p-4 text-sm md:flex-row md:items-center">
        <AlertTriangle className="size-5 shrink-0 text-amber-500" />
        <div className="flex-1">
          <p className="font-medium">The console has no client certificate yet.</p>
          <p className="text-muted-foreground">
            The ledger only accepts callers that prove who they are with a certificate (mTLS). Run this from the repository root to create
            the dev certificates, then this banner disappears by itself. ({b.error})
          </p>
        </div>
        <code className="rounded bg-muted px-2 py-1 font-mono text-xs">{cmd}</code>
        <CopyButton text={cmd} />
      </div>
    );
  }
  if (!b.backendUp) {
    const cmd = 'docker compose up -d';
    return (
      <div className="m-3 flex flex-col gap-2 rounded-xl border border-rose-500/40 bg-rose-500/5 p-4 text-sm md:flex-row md:items-center">
        <ServerCrash className="size-5 shrink-0 text-rose-500" />
        <div className="flex-1">
          <p className="font-medium">The Jblink backend is not reachable.</p>
          <p className="text-muted-foreground">
            Start it from the repository root, then wait ~30 s for Spring to boot. This banner disappears by itself. ({b.error})
          </p>
        </div>
        <code className="rounded bg-muted px-2 py-1 font-mono text-xs">{cmd}</code>
        <CopyButton text={cmd} />
      </div>
    );
  }
  return (
    <div className="m-3 flex gap-2 rounded-xl border border-amber-500/40 bg-amber-500/5 p-3 text-sm">
      <AlertTriangle className="size-5 shrink-0 text-amber-500" />
      <p>
        {!b.ready ? 'The backend is starting up (readiness check not passing yet)…' : b.error}
      </p>
    </div>
  );
}
