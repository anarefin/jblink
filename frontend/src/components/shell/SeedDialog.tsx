'use client';

import * as React from 'react';
import { CheckCircle2, CircleDashed, Loader2, RotateCw, Sprout, XCircle } from 'lucide-react';
import { runScenario, seedRequests, SEED_STEPS } from '@/lib/runner';
import { useConsole } from '@/lib/store';
import type { ScenarioRun } from '@/lib/types';
import { parseError } from '@/lib/errors';
import { hintFor } from '@/lib/errorHints';
import { Button } from '@/components/ui/button';
import { Progress } from '@/components/ui/progress';
import { Dialog, DialogContent, DialogDescription, DialogFooter, DialogHeader, DialogTitle } from '@/components/ui/dialog';
import { toast } from 'sonner';

/**
 * Creates a demo data set by running selected catalog requests in order. Each run gets a fresh
 * {{run}} suffix so references and names never collide with earlier seeds.
 */
export function SeedDialog({ open, onOpenChange }: { open: boolean; onOpenChange: (o: boolean) => void }) {
  const [runs, setRuns] = React.useState<(ScenarioRun | undefined)[]>([]);
  const [busy, setBusy] = React.useState(false);
  const [current, setCurrent] = React.useState(-1);
  const backendUp = useConsole((s) => s.bootstrap?.backendUp);
  const steps = React.useMemo(() => seedRequests(), []);

  async function start(fromIndex = 0) {
    setBusy(true);
    if (fromIndex === 0) {
      useConsole.getState().setVars({ run: String(Date.now()), now: new Date().toISOString().replace(/\.\d+Z$/, 'Z') });
      setRuns([]);
    }
    for (let i = fromIndex; i < steps.length; i++) {
      setCurrent(i);
      const r = await runScenario(steps[i]);
      setRuns((prev) => {
        const next = [...prev];
        next[i] = r;
        return next;
      });
      if (r.status !== 'passed') {
        setBusy(false);
        toast.error(`Seed stopped at “${steps[i].title}”`);
        return;
      }
    }
    setBusy(false);
    setCurrent(-1);
    useConsole.getState().markSeeded();
    toast.success('Demo data ready — dropdowns everywhere now offer these records.');
  }

  const failedAt = runs.findIndex((r) => r && r.status !== 'passed');
  const done = runs.filter((r) => r?.status === 'passed').length;

  return (
    <Dialog open={open} onOpenChange={(o) => !busy && onOpenChange(o)}>
      <DialogContent className="max-h-[90vh] overflow-y-auto sm:max-w-2xl">
        <DialogHeader>
          <DialogTitle className="flex items-center gap-2">
            <Sprout className="size-5 text-emerald-500" /> Seed demo data
          </DialogTitle>
          <DialogDescription>
            Creates a small, realistic data set through the real API — a ledger, two customers, wallets with money in them, a monitor, an account,
            an API key and more. Safe to run as often as you like: every run uses new unique names.
          </DialogDescription>
        </DialogHeader>
        {!backendUp && (
          <p className="rounded-lg border border-rose-500/40 bg-rose-500/5 p-2 text-sm">
            The backend is not reachable yet. Start it with <code className="font-mono">docker compose up -d</code> first.
          </p>
        )}
        <Progress value={(done / steps.length) * 100} />
        <ol className="space-y-1.5">
          {SEED_STEPS.map((s, i) => {
            const r = runs[i];
            const err = r && r.status !== 'passed' ? parseError(r.result?.body) : undefined;
            return (
              <li key={s.name} className="flex gap-2 text-sm">
                {current === i && busy ? (
                  <Loader2 className="mt-0.5 size-4 shrink-0 animate-spin text-sky-500" />
                ) : r?.status === 'passed' ? (
                  <CheckCircle2 className="mt-0.5 size-4 shrink-0 text-emerald-500" />
                ) : r ? (
                  <XCircle className="mt-0.5 size-4 shrink-0 text-rose-500" />
                ) : (
                  <CircleDashed className="mt-0.5 size-4 shrink-0 text-muted-foreground" />
                )}
                <div className="min-w-0">
                  <p className="font-medium">{steps[i].title.replace('{{run}}', '…')}</p>
                  <p className="text-xs text-muted-foreground">{s.why}</p>
                  {r && r.status !== 'passed' && (
                    <p className="mt-1 text-xs text-rose-600 dark:text-rose-400">
                      {r.note ??
                        `${r.result?.status} ${err?.detail?.code ?? ''} — ${err?.message ?? r.tests.find((t) => !t.passed)?.error ?? 'failed'}`}
                      {hintFor(err?.detail?.code) && <span className="block text-muted-foreground">{hintFor(err?.detail?.code)!.fix}</span>}
                    </p>
                  )}
                </div>
              </li>
            );
          })}
        </ol>
        <DialogFooter>
          {failedAt >= 0 && !busy && (
            <Button variant="outline" onClick={() => start(failedAt)}>
              <RotateCw /> Retry from failed step
            </Button>
          )}
          <Button onClick={() => start(0)} disabled={busy}>
            {busy ? <Loader2 className="animate-spin" /> : <Sprout />} {done === steps.length ? 'Seed again' : 'Start seeding'}
          </Button>
        </DialogFooter>
      </DialogContent>
    </Dialog>
  );
}
