'use client';

import * as React from 'react';
import Link from 'next/link';
import { ArrowRight, CheckCircle2, Clock, GraduationCap, ListOrdered, RotateCcw } from 'lucide-react';
import { TUTORIALS } from '@/content/tutorials';
import { useHydrated } from '@/components/shell/Shell';
import { Button } from '@/components/ui/button';
import { cn } from '@/lib/utils';
import { ConceptLinks, doneKey, progressKey, readStorage } from './shared';

export function TutorialIndex() {
  const hydrated = useHydrated();
  // localStorage is read only after mount, so server and first client render match.
  const status = React.useMemo(() => {
    const out: Record<string, { done: boolean; started: boolean }> = {};
    if (!hydrated) return out;
    for (const t of TUTORIALS) {
      out[t.slug] = { done: !!readStorage(doneKey(t.slug)), started: !!readStorage(progressKey(t.slug)) };
    }
    return out;
  }, [hydrated]);
  const doneCount = Object.values(status).filter((s) => s.done).length;

  return (
    <div className="mx-auto max-w-5xl space-y-8 p-4 md:p-8">
      <header className="space-y-2">
        <p className="flex items-center gap-1.5 text-sm font-medium text-sky-600">
          <GraduationCap className="size-4" /> Learn by doing
        </p>
        <h1 className="text-3xl font-semibold tracking-tight">Guided tutorials that send real requests</h1>
        <div className="max-w-3xl space-y-2 text-muted-foreground">
          <p>
            No ledger knowledge needed. Each tutorial is a short story, such as paying a friend, a hotel deposit or a refund, told one API
            call at a time. You see exactly what will be sent, press <strong>Run</strong>, and get the real response from your local
            Jblink backend with a plain-English explanation of what just happened and why the numbers are what they are.
          </p>
          <p>
            Some steps fail <em>on purpose</em>. A ledger saying &quot;no&quot; at the right moment is as important as a ledger saying
            &quot;yes&quot;. Every tutorial creates its own data, so you can repeat it as often as you like. If you are completely new, start
            with <strong>Money 101</strong>.
          </p>
        </div>
        {hydrated && doneCount > 0 && (
          <p className="text-sm text-emerald-700 dark:text-emerald-400">
            {doneCount} of {TUTORIALS.length} tutorials completed.
          </p>
        )}
      </header>

      <ol className="grid gap-4 md:grid-cols-2">
        {TUTORIALS.map((t, i) => {
          const s = status[t.slug];
          return (
            <li
              key={t.slug}
              className={cn('flex flex-col gap-3 rounded-xl border bg-card p-4', s?.done && 'border-emerald-500/40')}
              data-testid={`tutorial-card-${t.slug}`}
            >
              <div className="flex items-start gap-3">
                {s?.done ? (
                  <CheckCircle2 className="mt-0.5 size-6 shrink-0 text-emerald-500" aria-label="Completed" />
                ) : (
                  <span className="mt-0.5 flex size-6 shrink-0 items-center justify-center rounded-full border text-xs font-semibold">
                    {i + 1}
                  </span>
                )}
                <div className="min-w-0 space-y-1">
                  <h2 className="font-semibold leading-snug">{t.title}</h2>
                  <p className="text-sm text-muted-foreground">{t.summary}</p>
                </div>
              </div>
              <div className="flex flex-wrap items-center gap-2 text-xs text-muted-foreground">
                <span className="inline-flex items-center gap-1">
                  <Clock className="size-3.5" /> {t.minutes} min
                </span>
                <span className="inline-flex items-center gap-1">
                  <ListOrdered className="size-3.5" /> {t.steps.length} steps
                </span>
                <span
                  className={cn(
                    'rounded-full px-2 py-0.5 font-medium',
                    t.level === 'Beginner'
                      ? 'bg-emerald-500/10 text-emerald-700 dark:text-emerald-300'
                      : 'bg-violet-500/10 text-violet-700 dark:text-violet-300',
                  )}
                >
                  {t.level}
                </span>
                {s?.done && <span className="font-medium text-emerald-700 dark:text-emerald-400">Done</span>}
              </div>
              <ConceptLinks ids={t.concepts.slice(0, 5)} label="You will learn:" />
              <div className="mt-auto flex justify-end pt-1">
                <Button size="sm" variant={s?.done ? 'outline' : 'default'} render={<Link href={`/learn/${t.slug}`} />} nativeButton={false}>
                  {s?.done ? (
                    <>
                      <RotateCcw /> Do it again
                    </>
                  ) : s?.started ? (
                    <>
                      Continue <ArrowRight />
                    </>
                  ) : (
                    <>
                      Start <ArrowRight />
                    </>
                  )}
                </Button>
              </div>
            </li>
          );
        })}
      </ol>
    </div>
  );
}
