'use client';

import * as React from 'react';
import Link from 'next/link';
import {
  AlertTriangle,
  ArrowLeft,
  ArrowRight,
  CheckCircle2,
  ChevronLeft,
  Clock,
  FastForward,
  KeyRound,
  Loader2,
  Play,
  RotateCcw,
  Sparkles,
  Trophy,
} from 'lucide-react';
import type { ApiResult } from '@/lib/types';
import type { Tutorial, TutorialStep } from '@/content/tutorials/types';
import { tutorialBySlug } from '@/content/tutorials';
import { pick } from '@/content/tutorials/helpers';
import { resolveRequest, send } from '@/lib/http';
import { missingVars } from '@/lib/template';
import { useConsole } from '@/lib/store';
import { useHydrated } from '@/components/shell/Shell';
import { ResponseView } from '@/components/api/ResponseView';
import { JsonView } from '@/components/api/JsonView';
import { CREDENTIAL_INFO, MethodBadge } from '@/components/api/bits';
import { Button } from '@/components/ui/button';
import { Skeleton } from '@/components/ui/skeleton';
import { cn } from '@/lib/utils';
import { ConceptLinks, Prose, doneKey, progressKey, readStorage, writeStorage } from './shared';

interface StepOutcome {
  result: ApiResult;
  expected: boolean;
  takeaway: string;
}

interface Progress {
  current: number;
  results: Record<number, StepOutcome>;
}

function loadProgress(t: Tutorial): Progress {
  const raw = readStorage(progressKey(t.slug));
  if (raw) {
    try {
      const p = JSON.parse(raw) as Progress;
      if (typeof p.current === 'number' && p.results && typeof p.results === 'object') {
        return { current: Math.min(Math.max(0, p.current), t.steps.length - 1), results: p.results };
      }
    } catch {
      /* corrupted: start fresh */
    }
  }
  return { current: 0, results: {} };
}

function freshRunVars(t: Tutorial): Record<string, string> {
  const vars: Record<string, string> = {
    run: String(Date.now()),
    now: new Date().toISOString().replace(/\.\d+Z$/, 'Z'),
  };
  // Blank out this tutorial's captured ids so stale ones from an earlier run are never reused.
  for (const s of t.steps) for (const k of Object.keys(s.capture ?? {})) vars[k] = '';
  return vars;
}

export function TutorialRunner({ slug }: { slug: string }) {
  const t = tutorialBySlug[slug];
  const hydrated = useHydrated();
  const [session, setSession] = React.useState(0);

  if (!t) return <div className="p-6">Unknown tutorial.</div>;

  const startOver = () => {
    writeStorage(progressKey(t.slug), null);
    useConsole.getState().setVars(freshRunVars(t));
    setSession((s) => s + 1);
  };

  return (
    <div className="mx-auto max-w-6xl space-y-6 p-4 md:p-8">
      <header className="space-y-3">
        <Link href="/learn" className="inline-flex items-center gap-1 text-sm text-muted-foreground hover:text-foreground">
          <ChevronLeft className="size-4" /> All tutorials
        </Link>
        <div className="flex flex-wrap items-start justify-between gap-3">
          <div className="min-w-0 space-y-1.5">
            <h1 className="text-2xl font-semibold tracking-tight md:text-3xl">{t.title}</h1>
            <p className="max-w-3xl text-muted-foreground">{t.summary}</p>
            <p className="flex flex-wrap items-center gap-3 text-xs text-muted-foreground">
              <span className="inline-flex items-center gap-1">
                <Clock className="size-3.5" /> {t.minutes} min
              </span>
              <span>{t.steps.length} steps</span>
              <span>{t.level}</span>
            </p>
          </div>
          <Button variant="outline" size="sm" onClick={startOver} data-testid="start-over" disabled={!hydrated}>
            <RotateCcw /> Start over
          </Button>
        </div>
        <ConceptLinks ids={t.concepts} label="Read first (optional):" />
      </header>

      {hydrated ? (
        <RunnerBody key={session} tutorial={t} onStartOver={startOver} />
      ) : (
        <div className="grid grid-cols-1 gap-6 lg:grid-cols-[260px_minmax(0,1fr)]">
          <Skeleton className="h-14 lg:h-80" />
          <Skeleton className="h-96" />
        </div>
      )}
    </div>
  );
}

/** Mounted only after hydration, so it may read localStorage and the persisted store directly. */
function RunnerBody({ tutorial: t, onStartOver }: { tutorial: Tutorial; onStartOver: () => void }) {
  const [progress, setProgress] = React.useState<Progress>(() => loadProgress(t));
  const [running, setRunning] = React.useState<number | null>(null);
  const [batch, setBatch] = React.useState(false);
  const vars = useConsole((s) => s.vars);
  const apiKeyLabel = useConsole((s) => s.apiKeyLabel);
  const hasApiKey = useConsole((s) => !!s.apiKey);
  const setVars = useConsole((s) => s.setVars);
  const mainRef = React.useRef<HTMLDivElement>(null);

  const { current, results } = progress;
  const step = t.steps[current];
  const outcome = results[current];
  const allDone = t.steps.every((_, i) => results[i]?.expected);
  const passed = t.steps.filter((_, i) => results[i]?.expected).length;
  const busy = running !== null || batch;

  React.useEffect(() => {
    if (Object.keys(progress.results).length || progress.current) writeStorage(progressKey(t.slug), JSON.stringify(progress));
  }, [progress, t.slug]);

  React.useEffect(() => {
    if (allDone) writeStorage(doneKey(t.slug), new Date().toISOString());
  }, [allDone, t.slug]);

  const goTo = (i: number) => {
    setProgress((p) => ({ ...p, current: Math.min(Math.max(0, i), t.steps.length - 1) }));
    requestAnimationFrame(() => mainRef.current?.scrollIntoView({ block: 'start', behavior: 'smooth' }));
  };

  const runStep = async (i: number): Promise<boolean> => {
    const s = t.steps[i];
    setRunning(i);
    const res = await send(s.request);
    const expected = s.expectStatus.includes(res.status);
    let takeaway = '';
    if (expected) {
      if (s.capture) {
        const captured: Record<string, string> = {};
        for (const [k, path] of Object.entries(s.capture)) {
          const v = pick(res.body, path);
          if (v !== undefined && v !== null && v !== '') captured[k] = String(v);
        }
        if (Object.keys(captured).length) setVars(captured);
      }
      try {
        s.onResult?.(res.body, res.status);
      } catch {
        /* side effects are best-effort */
      }
      try {
        takeaway = s.takeaway(res.body, res.status, res.headers);
      } catch {
        takeaway = 'The step did what we expected.';
      }
    }
    setProgress((p) => ({ ...p, results: { ...p.results, [i]: { result: res, expected, takeaway } } }));
    setRunning(null);
    return expected;
  };

  const runRemaining = async () => {
    setBatch(true);
    for (let i = current; i < t.steps.length; i++) {
      setProgress((p) => ({ ...p, current: i }));
      const ok = await runStep(i);
      if (!ok) break;
    }
    setBatch(false);
  };

  return (
    <>
      <div className="space-y-1.5">
        <div className="flex items-center justify-between text-xs text-muted-foreground">
          <span>
            Step {current + 1} of {t.steps.length}
          </span>
          <span>
            {passed}/{t.steps.length} done
          </span>
        </div>
        <div className="h-1.5 overflow-hidden rounded-full bg-muted">
          <div className="h-full rounded-full bg-emerald-500 transition-all" style={{ width: `${(passed / t.steps.length) * 100}%` }} />
        </div>
      </div>

      <div className="grid grid-cols-1 gap-6 lg:grid-cols-[260px_minmax(0,1fr)]">
        <StepRail tutorial={t} progress={progress} running={running} onSelect={busy ? undefined : goTo} />

        <div ref={mainRef} className="min-w-0 scroll-mt-4 space-y-4">
          <section className="space-y-4 rounded-xl border bg-card p-4 md:p-5">
            <div className="space-y-1">
              <p className="text-xs font-semibold tracking-wide text-sky-600 uppercase">Step {current + 1}</p>
              <h2 className="text-xl font-semibold" data-testid="step-title">
                {step.title}
              </h2>
            </div>
            <Prose text={step.explain} className="text-sm text-muted-foreground" />
            {step.concepts && <ConceptLinks ids={step.concepts} />}

            <RequestPreview step={step} vars={vars} apiKeyLabel={hasApiKey ? apiKeyLabel ?? 'stored key' : undefined} />

            <div className="flex flex-wrap items-center gap-2">
              <Button onClick={() => runStep(current)} disabled={busy} data-testid="run-step">
                {running === current ? <Loader2 className="animate-spin" /> : <Play />}
                {outcome ? 'Run again' : 'Run this step'}
              </Button>
              <span className="text-xs text-muted-foreground">
                Expected status:{' '}
                {step.expectStatus.map((s) => (
                  <code
                    key={s}
                    className={cn(
                      'mr-1 rounded px-1.5 py-0.5 font-mono font-semibold',
                      s < 300
                        ? 'bg-emerald-500/15 text-emerald-700 dark:text-emerald-300'
                        : 'bg-amber-500/15 text-amber-700 dark:text-amber-300',
                    )}
                  >
                    {s}
                  </code>
                ))}
                {step.expectStatus.every((s) => s >= 400) && '(this step is supposed to fail)'}
              </span>
            </div>
          </section>

          {outcome && <OutcomeBox step={step} outcome={outcome} />}
          {outcome && <ResponseView result={outcome.result} />}

          <nav className="flex flex-wrap items-center gap-2">
            <Button variant="outline" onClick={() => goTo(current - 1)} disabled={busy || current === 0} data-testid="prev-step">
              <ArrowLeft /> Back
            </Button>
            {current < t.steps.length - 1 && (
              <Button
                variant={outcome?.expected ? 'default' : 'outline'}
                onClick={() => goTo(current + 1)}
                disabled={busy}
                data-testid="next-step"
              >
                Next <ArrowRight />
              </Button>
            )}
            {!allDone && (
              <Button variant="ghost" onClick={runRemaining} disabled={busy} data-testid="run-remaining" className="ml-auto">
                {batch ? <Loader2 className="animate-spin" /> : <FastForward />} Run remaining steps
              </Button>
            )}
          </nav>

          {allDone && <CompletionCard tutorial={t} onStartOver={onStartOver} />}
        </div>
      </div>
    </>
  );
}

function StepRail({
  tutorial: t,
  progress,
  running,
  onSelect,
}: {
  tutorial: Tutorial;
  progress: Progress;
  running: number | null;
  onSelect?: (i: number) => void;
}) {
  return (
    <nav aria-label="Tutorial steps" className="min-w-0 lg:sticky lg:top-4 lg:self-start">
      <ol className="flex gap-1.5 overflow-x-auto pb-1 lg:flex-col lg:overflow-visible lg:pb-0">
        {t.steps.map((s, i) => {
          const r = progress.results[i];
          const isCurrent = i === progress.current;
          return (
            <li key={i} className="shrink-0">
              <button
                type="button"
                onClick={() => onSelect?.(i)}
                disabled={!onSelect}
                aria-current={isCurrent ? 'step' : undefined}
                title={s.title}
                className={cn(
                  'flex w-full items-center gap-2 rounded-lg border px-2 py-1.5 text-left text-sm transition-colors disabled:cursor-default',
                  isCurrent ? 'border-sky-500/50 bg-sky-500/10' : 'border-transparent hover:bg-muted',
                )}
              >
                {running === i ? (
                  <Loader2 className="size-5 shrink-0 animate-spin text-sky-500" />
                ) : r?.expected ? (
                  <CheckCircle2 className="size-5 shrink-0 text-emerald-500" />
                ) : r ? (
                  <AlertTriangle className="size-5 shrink-0 text-amber-500" />
                ) : (
                  <span
                    className={cn(
                      'flex size-5 shrink-0 items-center justify-center rounded-full border text-[10px] font-semibold',
                      isCurrent && 'border-sky-500 text-sky-600',
                    )}
                  >
                    {i + 1}
                  </span>
                )}
                <span className={cn('hidden min-w-0 truncate lg:inline', isCurrent ? 'font-medium' : 'text-muted-foreground')}>
                  {s.title}
                </span>
              </button>
            </li>
          );
        })}
      </ol>
    </nav>
  );
}

function RequestPreview({ step, vars, apiKeyLabel }: { step: TutorialStep; vars: Record<string, string>; apiKeyLabel?: string }) {
  const req = resolveRequest(step.request, vars);
  const missing = [...new Set([...missingVars(step.request.path, vars), ...missingVars(step.request.body, vars)])];
  const cred = CREDENTIAL_INFO[req.credential];
  return (
    <div className="space-y-2 rounded-lg border bg-muted/30 p-3" data-testid="request-preview">
      <p className="text-xs font-semibold tracking-wide text-muted-foreground uppercase">What we will send</p>
      <div className="flex min-w-0 items-start gap-2">
        <MethodBadge method={req.method} className="mt-0.5 shrink-0" />
        <code className="min-w-0 font-mono text-xs break-all">{req.path}</code>
      </div>
      <p className="flex flex-wrap items-center gap-1 text-xs text-muted-foreground">
        <KeyRound className="size-3.5" /> Signed with <span className="font-medium text-foreground">{cred.label}</span>
        {req.credential === 'apikey' && (
          <span className={cn(!apiKeyLabel && 'text-amber-700 dark:text-amber-300')}>
            ({apiKeyLabel ? `using "${apiKeyLabel}"` : 'no key stored yet'})
          </span>
        )}
        <span className="hidden sm:inline">: {cred.help}</span>
      </p>
      {req.body && <JsonView value={req.body} maxHeight={280} />}
      {missing.length > 0 && (
        <p className="rounded-md border border-amber-500/30 bg-amber-500/5 p-2 text-xs text-amber-800 dark:text-amber-200">
          Not filled in yet: {missing.map((m) => `{{${m}}}`).join(', ')}. These come from earlier steps, so run them first (or use
          &quot;Run remaining steps&quot; from the start).
        </p>
      )}
    </div>
  );
}

function OutcomeBox({ step, outcome }: { step: TutorialStep; outcome: StepOutcome }) {
  const { result, expected, takeaway } = outcome;
  if (expected) {
    return (
      <div
        className="space-y-1.5 rounded-xl border border-emerald-500/40 bg-emerald-500/10 p-4"
        data-testid="step-outcome"
        data-expected="true"
      >
        <p className="flex items-center gap-1.5 text-sm font-semibold text-emerald-800 dark:text-emerald-300">
          <Sparkles className="size-4" /> What just happened
        </p>
        <Prose text={takeaway} className="text-sm" />
      </div>
    );
  }
  return (
    <div className="space-y-1.5 rounded-xl border border-amber-500/40 bg-amber-500/10 p-4" data-testid="step-outcome" data-expected="false">
      <p className="flex items-center gap-1.5 text-sm font-semibold text-amber-800 dark:text-amber-300">
        <AlertTriangle className="size-4" /> Not what we expected
      </p>
      <p className="text-sm">
        We expected <strong>{step.expectStatus.join(' or ')}</strong> but got <strong>{result.status || 'no response'}</strong>.
      </p>
      {result.status === 0 ? (
        <p className="text-sm">
          The backend didn&apos;t answer. Check it is running (<code className="font-mono text-xs">docker compose up -d</code>) and try again.
        </p>
      ) : (
        step.hint && <Prose text={step.hint} className="text-sm" />
      )}
      <p className="text-xs text-muted-foreground">
        The response below explains the error. If an earlier step was skipped, use &quot;Start over&quot; and run the steps in order.
      </p>
    </div>
  );
}

function CompletionCard({ tutorial: t, onStartOver }: { tutorial: Tutorial; onStartOver: () => void }) {
  return (
    <section
      className="space-y-3 rounded-xl border border-emerald-500/40 bg-gradient-to-br from-emerald-500/10 to-sky-500/10 p-5"
      data-testid="tutorial-complete"
    >
      <p className="flex items-center gap-2 text-lg font-semibold">
        <Trophy className="size-5 text-amber-500" /> Tutorial complete
      </p>
      <p className="text-sm text-muted-foreground">
        You ran all {t.steps.length} steps of &quot;{t.title}&quot; against a real ledger. Everything you created is still there, so you can
        explore it on the feature pages below, or run the tutorial again with fresh names.
      </p>
      <div className="flex flex-wrap gap-2">
        {t.related.map((r) => (
          <Button key={r.href} size="sm" variant="outline" render={<Link href={r.href} />} nativeButton={false}>
            {r.label} <ArrowRight />
          </Button>
        ))}
        <Button size="sm" variant="ghost" render={<Link href="/learn" />} nativeButton={false}>
          Next tutorial
        </Button>
        <Button size="sm" variant="ghost" onClick={onStartOver}>
          <RotateCcw /> Start over
        </Button>
      </div>
    </section>
  );
}
