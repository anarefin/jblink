'use client';

import * as React from 'react';
import { CheckCircle2, ChevronRight, CircleDashed, Loader2, Play, PencilLine, SkipForward, Square, XCircle, ThumbsUp, ShieldAlert } from 'lucide-react';
import type { CatalogRequest, ScenarioRun } from '@/lib/types';
import { catalog, folderById, runFolders, runScenario, toApiRequest } from '@/lib/runner';
import { useConsole } from '@/lib/store';
import { hintFor } from '@/lib/errorHints';
import { SCENARIO_WHY } from '@/content/explanations';
import { Button } from '@/components/ui/button';
import { Badge } from '@/components/ui/badge';
import { Progress } from '@/components/ui/progress';
import { Collapsible, CollapsibleContent, CollapsibleTrigger } from '@/components/ui/collapsible';
import { Dialog, DialogContent, DialogDescription, DialogHeader, DialogTitle } from '@/components/ui/dialog';
import { CREDENTIAL_INFO, MethodBadge } from './bits';
import { ResponseView } from './ResponseView';
import { RequestEditor } from './RequestEditor';
import { cn } from '@/lib/utils';

export function RunStatusIcon({ run, className }: { run?: ScenarioRun; className?: string }) {
  const s = run?.status ?? 'idle';
  const c = cn('size-4 shrink-0', className);
  if (s === 'running') return <Loader2 className={cn(c, 'animate-spin text-sky-500')} />;
  if (s === 'passed') return <CheckCircle2 className={cn(c, 'text-emerald-500')} />;
  if (s === 'failed') return <XCircle className={cn(c, 'text-rose-500')} />;
  if (s === 'skipped') return <SkipForward className={cn(c, 'text-amber-500')} />;
  return <CircleDashed className={cn(c, 'text-muted-foreground')} />;
}

/** Plain-English "why" for a scenario: curated text, else derived from the error code. */
export function scenarioWhy(item: CatalogRequest): string | undefined {
  if (SCENARIO_WHY[item.name]) return SCENARIO_WHY[item.name];
  const h = hintFor(item.expect.code);
  return h?.why;
}

function expectationText(item: CatalogRequest) {
  const st = item.expect.status.join(' or ');
  return item.expect.code ? `${st} ${item.expect.code}` : st || 'see checks';
}

export function ScenarioCard({ item, defaultOpen }: { item: CatalogRequest; defaultOpen?: boolean }) {
  const run = useConsole((s) => s.scenarioRuns[item.id]);
  const [open, setOpen] = React.useState(!!defaultOpen);
  const [editing, setEditing] = React.useState(false);
  const why = scenarioWhy(item);
  const unhappy = item.kind === 'unhappy';

  return (
    <div className={cn('rounded-lg border bg-card', run?.status === 'failed' && 'border-rose-500/40')}>
      <Collapsible open={open} onOpenChange={setOpen}>
        <div className="flex items-center gap-2 p-2.5">
          <CollapsibleTrigger className="flex min-w-0 flex-1 items-center gap-2 text-left" aria-label={`Details: ${item.title}`}>
            <ChevronRight className={cn('size-4 shrink-0 text-muted-foreground transition-transform', open && 'rotate-90')} />
            <RunStatusIcon run={run} />
            <span
              className={cn(
                'inline-flex shrink-0 items-center gap-1 rounded px-1.5 py-0.5 text-[10px] font-semibold uppercase',
                unhappy ? 'bg-amber-500/15 text-amber-700 dark:text-amber-300' : 'bg-emerald-500/15 text-emerald-700 dark:text-emerald-300',
              )}
              title={unhappy ? 'Unhappy path: the request is expected to be rejected' : 'Happy path: the request is expected to succeed'}
            >
              {unhappy ? <ShieldAlert className="size-3" /> : <ThumbsUp className="size-3" />}
              {unhappy ? 'Unhappy' : 'Happy'}
            </span>
            <MethodBadge method={item.method} />
            <span className="truncate text-sm font-medium">{item.title}</span>
          </CollapsibleTrigger>
          <span className="hidden shrink-0 font-mono text-xs text-muted-foreground md:inline">→ {expectationText(item)}</span>
          <Button size="xs" variant="outline" onClick={() => runScenario(item)} disabled={run?.status === 'running'}>
            <Play /> Run
          </Button>
        </div>
        <CollapsibleContent>
          <div className="space-y-3 border-t p-3 text-sm">
            <div className="grid gap-2 md:grid-cols-3">
              <div>
                <p className="text-xs font-medium text-muted-foreground uppercase">What we send</p>
                <p className="font-mono text-xs break-all">
                  {item.method} {item.path}
                </p>
                <p className="text-xs text-muted-foreground">with {CREDENTIAL_INFO[item.credential].label.toLowerCase()}</p>
              </div>
              <div>
                <p className="text-xs font-medium text-muted-foreground uppercase">What should happen</p>
                <p className="font-mono text-xs">{expectationText(item)}</p>
              </div>
              <div>
                <p className="text-xs font-medium text-muted-foreground uppercase">Why</p>
                <p className="text-xs">{why ?? (unhappy ? 'The backend must reject this request.' : 'A normal, valid request.')}</p>
              </div>
            </div>
            {item.checks.length > 0 && (
              <div>
                <p className="text-xs font-medium text-muted-foreground uppercase">Checks</p>
                <ul className="mt-1 space-y-0.5">
                  {(run?.tests.length ? run.tests : item.checks.map((name) => ({ name, passed: undefined as boolean | undefined, error: undefined as string | undefined }))).map((t, i) => (
                    <li key={i} className="flex items-start gap-1.5 text-xs">
                      {t.passed === undefined ? (
                        <CircleDashed className="mt-0.5 size-3 text-muted-foreground" />
                      ) : t.passed ? (
                        <CheckCircle2 className="mt-0.5 size-3 text-emerald-500" />
                      ) : (
                        <XCircle className="mt-0.5 size-3 text-rose-500" />
                      )}
                      <span>
                        {t.name}
                        {t.error && <span className="block text-rose-600 dark:text-rose-400">{t.error}</span>}
                      </span>
                    </li>
                  ))}
                </ul>
              </div>
            )}
            {run?.note && <p className="rounded border border-amber-500/30 bg-amber-500/5 p-2 text-xs">{run.note}</p>}
            {run?.result && <ResponseView result={run.result} compact />}
            <div className="flex gap-2">
              <Button size="xs" variant="ghost" onClick={() => setEditing(true)}>
                <PencilLine /> Edit &amp; send
              </Button>
            </div>
          </div>
        </CollapsibleContent>
      </Collapsible>
      <Dialog open={editing} onOpenChange={setEditing}>
        <DialogContent className="max-h-[90vh] overflow-y-auto sm:max-w-3xl">
          <DialogHeader>
            <DialogTitle>Edit &amp; send: {item.title}</DialogTitle>
            <DialogDescription>
              Tweak anything and send it. This is a one-off request — the scenario&apos;s checks are not run.
            </DialogDescription>
          </DialogHeader>
          <RequestEditor initial={toApiRequest(item)} />
        </DialogContent>
      </Dialog>
    </div>
  );
}

/** Scenarios of one or more folders with Run-all, a progress bar and a pass/fail summary. */
export function ScenarioList({ folders, title, filter }: { folders: string[]; title?: string; filter?: (r: CatalogRequest) => boolean }) {
  const runs = useConsole((s) => s.scenarioRuns);
  const [busy, setBusy] = React.useState(false);
  const [progress, setProgress] = React.useState({ done: 0, total: 0 });
  const stop = React.useRef(false);
  const [show, setShow] = React.useState<'all' | 'happy' | 'unhappy' | 'failed'>('all');

  const items = folders.flatMap((f) => folderById.get(f)?.requests ?? []).filter((r) => (filter ? filter(r) : true));
  const visible = items.filter((r) =>
    show === 'all' ? true : show === 'failed' ? runs[r.id]?.status === 'failed' : r.kind === show,
  );
  const passed = items.filter((r) => runs[r.id]?.status === 'passed').length;
  const failed = items.filter((r) => runs[r.id]?.status === 'failed').length;
  const skipped = items.filter((r) => runs[r.id]?.status === 'skipped').length;

  async function runAll() {
    setBusy(true);
    stop.current = false;
    await runFolders(folders, {
      deps: 'auto',
      shouldStop: () => stop.current,
      onProgress: (e) => setProgress({ done: e.done, total: e.total }),
    });
    setBusy(false);
  }

  return (
    <div className="space-y-3">
      <div className="flex flex-wrap items-center gap-2">
        {title && <h3 className="mr-2 font-semibold">{title}</h3>}
        <Badge variant="outline">{items.length} scenarios</Badge>
        <Badge variant="outline" className="text-emerald-600">
          {passed} passed
        </Badge>
        {failed > 0 && (
          <Badge variant="outline" className="text-rose-600">
            {failed} failed
          </Badge>
        )}
        {skipped > 0 && (
          <Badge variant="outline" className="text-amber-600">
            {skipped} skipped
          </Badge>
        )}
        <div className="ml-auto flex items-center gap-1">
          {(['all', 'happy', 'unhappy', 'failed'] as const).map((k) => (
            <Button key={k} size="xs" variant={show === k ? 'secondary' : 'ghost'} onClick={() => setShow(k)}>
              {k}
            </Button>
          ))}
          {busy ? (
            <Button size="sm" variant="destructive" onClick={() => (stop.current = true)}>
              <Square /> Stop
            </Button>
          ) : (
            <Button size="sm" onClick={runAll}>
              <Play /> Run all
            </Button>
          )}
        </div>
      </div>
      {busy && (
        <div className="space-y-1">
          <Progress value={progress.total ? (progress.done / progress.total) * 100 : 0} />
          <p className="text-xs text-muted-foreground">
            {progress.done}/{progress.total} — dependency folders run first when data is missing.
          </p>
        </div>
      )}
      <div className="space-y-1.5">
        {visible.map((r) => (
          <ScenarioCard key={r.id} item={r} />
        ))}
        {visible.length === 0 && <p className="text-sm text-muted-foreground">Nothing to show for this filter.</p>}
      </div>
    </div>
  );
}

export const totalScenarios = catalog.folders.reduce((a, f) => a + f.requests.length, 0);
