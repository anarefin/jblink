'use client';

import * as React from 'react';
import Link from 'next/link';
import { Play, Square, Trash2, Info } from 'lucide-react';
import { catalog, runFolders } from '@/lib/runner';
import { useConsole } from '@/lib/store';
import { featureByFolder } from '@/features/registry';
import { ScenarioList, RunStatusIcon } from '@/components/api/Scenarios';
import { Button } from '@/components/ui/button';
import { Progress } from '@/components/ui/progress';
import { Badge } from '@/components/ui/badge';

export function ScenarioDashboard() {
  const runs = useConsole((s) => s.scenarioRuns);
  const clear = useConsole((s) => s.clearScenarioRuns);
  const searchEnabled = useConsole((s) => s.bootstrap?.searchEnabled);
  const [busy, setBusy] = React.useState(false);
  const [p, setP] = React.useState({ done: 0, total: 0, label: '' });
  const [openFolder, setOpenFolder] = React.useState<string | null>(null);
  const stop = React.useRef(false);

  const all = catalog.folders.flatMap((f) => f.requests);
  const count = (s: string) => all.filter((r) => runs[r.id]?.status === s).length;

  async function runAll() {
    setBusy(true);
    stop.current = false;
    useConsole.getState().setVars({ run: String(Date.now()), now: new Date().toISOString().replace(/\.\d+Z$/, 'Z') });
    await runFolders(
      catalog.folders.map((f) => f.id),
      {
        deps: 'never',
        shouldStop: () => stop.current,
        onProgress: (e) => setP({ done: e.done, total: e.total, label: e.current?.title ?? '' }),
      },
    );
    setBusy(false);
  }

  return (
    <div className="mx-auto max-w-6xl space-y-6 p-4 md:p-6">
      <header className="space-y-2">
        <h1 className="text-2xl font-semibold tracking-tight">All test scenarios</h1>
        <p className="max-w-3xl text-muted-foreground">
          {all.length} scenarios in {catalog.folders.length} folders — the exact suite the backend team runs with Newman
          (<code className="font-mono text-xs">docs/postman/jblink.postman_collection.json</code>), executed here in your browser. Each one sends a
          real request and checks the status, error code and response body.
        </p>
      </header>

      <div className="space-y-3 rounded-xl border bg-card p-4">
        <div className="flex flex-wrap items-center gap-2">
          <Badge variant="outline" className="text-emerald-600">{count('passed')} passed</Badge>
          <Badge variant="outline" className="text-rose-600">{count('failed')} failed</Badge>
          <Badge variant="outline" className="text-amber-600">{count('skipped')} skipped</Badge>
          <Badge variant="outline">{all.length - count('passed') - count('failed') - count('skipped')} not run</Badge>
          <div className="ml-auto flex gap-2">
            <Button size="sm" variant="ghost" onClick={clear} disabled={busy}>
              <Trash2 /> Clear results
            </Button>
            {busy ? (
              <Button size="sm" variant="destructive" onClick={() => (stop.current = true)}>
                <Square /> Stop
              </Button>
            ) : (
              <Button size="sm" onClick={runAll}>
                <Play /> Run everything (≈1–2 min)
              </Button>
            )}
          </div>
        </div>
        {busy && (
          <div className="space-y-1">
            <Progress value={p.total ? (p.done / p.total) * 100 : 0} />
            <p className="truncate text-xs text-muted-foreground">
              {p.done}/{p.total} — {p.label}
            </p>
          </div>
        )}
        <p className="flex gap-1.5 text-xs text-muted-foreground">
          <Info className="size-3.5 shrink-0" />
          Runs folders in order so earlier folders create the data later ones need. Search scenarios accept 503 when Typesense is off
          {searchEnabled === false ? ' (it is off now)' : ''}; tokenization ones accept 403 when no tokenization key is configured.
        </p>
      </div>

      <div className="space-y-2">
        {catalog.folders.map((f) => {
          const passed = f.requests.filter((r) => runs[r.id]?.status === 'passed').length;
          const failed = f.requests.filter((r) => runs[r.id]?.status === 'failed').length;
          const feature = featureByFolder[f.id];
          const isOpen = openFolder === f.id;
          return (
            <div key={f.id} className="rounded-xl border bg-card">
              <button className="flex w-full flex-wrap items-center gap-2 p-3 text-left" onClick={() => setOpenFolder(isOpen ? null : f.id)}>
                <span className="font-mono text-xs text-muted-foreground">{f.id}</span>
                <span className="font-medium">{f.name}</span>
                <span className="flex gap-0.5">
                  {f.requests.map((r) => (
                    <RunStatusIcon key={r.id} run={runs[r.id]} className="size-3" />
                  ))}
                </span>
                <span className="ml-auto text-xs text-muted-foreground">
                  {passed}/{f.requests.length} passed{failed ? `, ${failed} failed` : ''}
                </span>
                {feature && (
                  <Link href={`/${feature.slug}`} className="text-xs underline" onClick={(e) => e.stopPropagation()}>
                    {feature.title} page
                  </Link>
                )}
              </button>
              {isOpen && (
                <div className="border-t p-3">
                  <ScenarioList folders={[f.id]} />
                </div>
              )}
            </div>
          );
        })}
      </div>
    </div>
  );
}
