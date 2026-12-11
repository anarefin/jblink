'use client';

import * as React from 'react';
import Link from 'next/link';
import { ArrowRight, CheckCircle2, CircleDashed, FlaskConical, GraduationCap, Loader2, Server, Sprout, Terminal, Wallet, ShieldCheck } from 'lucide-react';
import { useConsole } from '@/lib/store';
import { allRequests } from '@/lib/runner';
import { useHydrated } from '@/components/shell/Shell';
import { Button } from '@/components/ui/button';
import { FEATURES, GROUP_ORDER } from '@/features/registry';
import { FeatureIcon } from '@/components/icons';
import { cn } from '@/lib/utils';
import { MtlsPanel } from '@/components/shell/MtlsPanel';

function Step({
  n,
  done,
  pending,
  title,
  children,
  action,
}: {
  n: number;
  done: boolean;
  pending?: boolean;
  title: string;
  children: React.ReactNode;
  action?: React.ReactNode;
}) {
  return (
    <li className={cn('flex gap-3 rounded-xl border bg-card p-4', done && 'border-emerald-500/40')}>
      <div className="flex flex-col items-center">
        {pending ? (
          <Loader2 className="size-6 animate-spin text-sky-500" />
        ) : done ? (
          <CheckCircle2 className="size-6 text-emerald-500" />
        ) : (
          <span className="flex size-6 items-center justify-center rounded-full border text-xs font-semibold">{n}</span>
        )}
      </div>
      <div className="min-w-0 flex-1 space-y-1">
        <p className="font-medium">{title}</p>
        <div className="text-sm text-muted-foreground">{children}</div>
      </div>
      {action && <div className="shrink-0 self-center">{action}</div>}
    </li>
  );
}

export function GettingStarted() {
  const hydrated = useHydrated();
  const b = useConsole((s) => s.bootstrap);
  const seededAt = useConsole((s) => s.seededAt);
  const runs = useConsole((s) => s.scenarioRuns);
  const fundRun = Object.values(runs).some((r) => r.status === 'passed' && allRequests.find((x) => x.id === r.id)?.folder === '05');
  const totalRun = Object.values(runs).filter((r) => r.status === 'passed' || r.status === 'failed').length;
  const failed = Object.values(runs).filter((r) => r.status === 'failed').length;
  const tutorialDone = hydrated && (() => {
    try {
      return !!localStorage.getItem('tutorial-done:money-101');
    } catch {
      return false;
    }
  })();

  return (
    <div className="mx-auto max-w-5xl space-y-8 p-4 md:p-8">
      <header className="space-y-2">
        <p className="text-sm font-medium text-sky-600">Jblink API test console</p>
        <h1 className="text-3xl font-semibold tracking-tight">Explore and test the Jblink ledger — no prior knowledge needed</h1>
        <p className="max-w-3xl text-muted-foreground">
          Jblink is a <strong>ledger</strong>: it records money moving between <strong>balances</strong> (wallets) with double-entry accuracy.
          This console lets you call every API with friendly forms, run ready-made happy and unhappy test scenarios, and see in plain English
          what each response means. Follow the five steps below.
        </p>
      </header>

      <ol className="space-y-3">
        <Step n={1} pending={!b} done={!!b?.backendUp && !!b.ready} title="The backend is running">
          {!b ? (
            'Checking…'
          ) : b.backendUp ? (
            b.ready ? (
              <>Connected — answering on <code className="font-mono">{b.apiUrl}</code>.</>
            ) : (
              'Reachable but still starting. Give it a few seconds.'
            )
          ) : b.certsMissing ? (
            <>
              The console&apos;s certificate files are missing, so it cannot prove who it is. From the repo root run{' '}
              <code className="font-mono">scripts/dev-certs.sh</code>, then reload. ({b.error})
            </>
          ) : (
            <>
              Not reachable. From the repo root run <code className="font-mono">docker compose up -d</code> (backend only) or{' '}
              <code className="font-mono">docker compose --profile ui up -d</code> (backend + this console).
            </>
          )}
        </Step>
        <Step n={2} done={!!b?.backendUp} title="The console proved who it is">
          {b?.backendUp ? (
            <>
              Every call goes through Envoy over <Link className="underline" href="/glossary#mtls">mTLS</Link> as{' '}
              <code className="font-mono">spiffe://jblink.local/console</code> (roles admin, poster, reader, ops_recon). Nothing to paste — see
              the box below for what that means.
            </>
          ) : (
            b?.error ?? 'Waiting for the backend.'
          )}
        </Step>
        <Step
          n={3}
          done={hydrated && !!seededAt}
          title="Seed demo data"
          action={
            <Button size="sm" onClick={() => window.dispatchEvent(new Event('jblink:open-seed'))} disabled={!b?.backendUp}>
              <Sprout /> Seed
            </Button>
          }
        >
          Creates a ledger, two customers (Alice and Bob) with USD wallets, money, holds, a monitor, a matching rule and more — so every form has
          something to pick from.
        </Step>
        <Step
          n={4}
          done={hydrated && (fundRun || tutorialDone)}
          title="Move your first money"
          action={
            <Button size="sm" variant="outline" render={<Link href="/learn/money-101" />} nativeButton={false}>
              <GraduationCap /> Money 101
            </Button>
          }
        >
          A 5-minute guided tutorial: create wallets, fund one from <code className="font-mono">@World</code>, transfer, and check the balances.
        </Step>
        <Step
          n={5}
          done={hydrated && totalRun > 50 && failed === 0}
          title="Run every test scenario"
          action={
            <Button size="sm" variant="outline" render={<Link href="/scenarios" />} nativeButton={false}>
              <FlaskConical /> Open
            </Button>
          }
        >
          {allRequests.length} ready-made scenarios (the same suite as the backend&apos;s Postman/Newman tests) check happy paths and every
          documented error. {hydrated && totalRun > 0 && `${totalRun} run so far, ${failed} failing.`}
        </Step>
      </ol>

      <MtlsPanel />

      <section className="space-y-3">
        <h2 className="text-lg font-semibold">Where to go next</h2>
        <div className="grid gap-3 sm:grid-cols-2 lg:grid-cols-3">
          {[
            { href: '/transactions', icon: Wallet, title: 'Move money', text: 'Transfers, splits, dry runs and idempotency.' },
            { href: '/settings', icon: ShieldCheck, title: 'Call it yourself', text: 'Copy any request as curl with the dev certificates (mTLS).' },
            { href: '/console', icon: Terminal, title: 'Raw requests', text: 'Send anything — even malformed JSON — and inspect the reply.' },
          ].map((c) => (
            <Link key={c.href} href={c.href} className="group rounded-xl border bg-card p-4 hover:border-foreground/30">
              <c.icon className="mb-2 size-5" />
              <p className="flex items-center gap-1 font-medium">
                {c.title} <ArrowRight className="size-3.5 transition-transform group-hover:translate-x-0.5" />
              </p>
              <p className="text-sm text-muted-foreground">{c.text}</p>
            </Link>
          ))}
        </div>
      </section>

      <section className="space-y-3">
        <h2 className="text-lg font-semibold">All features</h2>
        {GROUP_ORDER.map((g) => {
          const items = FEATURES.filter((f) => f.group === g);
          if (!items.length) return null;
          return (
            <div key={g}>
              <p className="mb-1.5 text-xs font-semibold tracking-wide text-muted-foreground uppercase">{g}</p>
              <div className="grid gap-2 sm:grid-cols-2 lg:grid-cols-3">
                {items.map((f) => {
                  return (
                    <Link key={f.slug} href={`/${f.slug}`} className="flex gap-3 rounded-lg border p-3 hover:bg-muted/50">
                      <FeatureIcon name={f.icon} className="mt-0.5 size-4 shrink-0" />
                      <span>
                        <span className="block text-sm font-medium">{f.title}</span>
                        <span className="block text-xs text-muted-foreground">{f.tagline}</span>
                      </span>
                    </Link>
                  );
                })}
              </div>
            </div>
          );
        })}
      </section>
      <p className="flex items-center gap-2 text-xs text-muted-foreground">
        <Server className="size-3.5" /> Everything you do here hits your local Jblink backend through this console&apos;s server, which presents
        the console&apos;s client certificate — no certificate or secret ever reaches your browser.
        <CircleDashed className="hidden" />
      </p>
    </div>
  );
}
