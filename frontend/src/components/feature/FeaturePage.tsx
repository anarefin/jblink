'use client';

import * as React from 'react';
import Link from 'next/link';
import { AlertTriangle, BookOpen, ChevronDown, RefreshCw, Database } from 'lucide-react';
import type { EndpointSpec, FeatureSpec } from '@/features/types';
import type { ApiResult, CatalogRequest } from '@/lib/types';
import { folderById } from '@/lib/runner';
import { send } from '@/lib/http';
import { useConsole } from '@/lib/store';
import { glossaryById } from '@/content/glossary';
import { featureBySlug } from '@/features/registry';
import { FeatureIcon } from '@/components/icons';
import { EndpointForm } from '@/components/api/EndpointForm';
import { EventFeedPanel } from '@/components/feature/EventFeedPanel';
import { ScenarioCard, ScenarioList } from '@/components/api/Scenarios';
import { MethodBadge, RichText } from '@/components/api/bits';
import { JsonView } from '@/components/api/JsonView';
import { Tabs, TabsContent, TabsList, TabsTrigger } from '@/components/ui/tabs';
import { Button } from '@/components/ui/button';
import { Badge } from '@/components/ui/badge';
import { Table, TableBody, TableCell, TableHead, TableHeader, TableRow } from '@/components/ui/table';
import { cn } from '@/lib/utils';

/** Does a catalog request (path with {{vars}}) hit this endpoint template? */
function matches(spec: EndpointSpec, r: CatalogRequest): boolean {
  if (spec.method !== r.method) return false;
  const path = r.path.split('?')[0];
  const re = new RegExp('^' + spec.path.replace(/[.*+?^$()|[\]\\]/g, '\\$&').replace(/\{[^}]+\}/g, '[^/]+') + '$');
  return re.test(path);
}

/** Best endpoint for each catalog request: the matching template with the fewest {params}. */
function scenariosByEndpoint(feature: FeatureSpec): Record<string, CatalogRequest[]> {
  const out: Record<string, CatalogRequest[]> = {};
  const items = feature.folders.flatMap((f) => folderById.get(f)?.requests ?? []);
  for (const r of items) {
    const best = feature.endpoints
      .filter((e) => matches(e, r))
      .sort((a, b) => (a.path.match(/\{/g)?.length ?? 0) - (b.path.match(/\{/g)?.length ?? 0))[0];
    if (best) (out[best.id] ??= []).push(r);
  }
  return out;
}

function IntroCard({ feature }: { feature: FeatureSpec }) {
  const key = `intro-open:${feature.slug}`;
  // Remember a collapsed intro per page; read after hydration (server always renders it open).
  const stored = React.useSyncExternalStore(
    () => () => {},
    () => {
      try {
        return localStorage.getItem(key);
      } catch {
        return null;
      }
    },
    () => null,
  );
  const [override, setOverride] = React.useState<boolean | null>(null);
  const open = override ?? stored !== '0';
  const toggle = () => {
    setOverride(!open);
    try {
      localStorage.setItem(key, open ? '0' : '1');
    } catch {
      /* ignore */
    }
  };
  const setGlossaryOpen = useConsole((s) => s.setGlossaryOpen);
  return (
    <div className="rounded-xl border bg-gradient-to-br from-sky-500/5 to-violet-500/5 p-4">
      <button className="flex w-full items-center gap-2 text-left text-sm font-semibold" onClick={toggle}>
        <BookOpen className="size-4 text-sky-600" /> What is this?
        <ChevronDown className={cn('ml-auto size-4 transition-transform', open && 'rotate-180')} />
      </button>
      {open && (
        <div className="mt-3 grid grid-cols-1 gap-4 lg:grid-cols-[1fr_auto]">
          <div className="min-w-0 space-y-3">
            <RichText text={feature.intro} className="text-sm leading-relaxed" />
            {feature.concepts.length > 0 && (
              <div className="flex flex-wrap items-center gap-1.5">
                <span className="text-xs text-muted-foreground">Key terms:</span>
                {feature.concepts.map((c) => (
                  <button
                    key={c}
                    onClick={() => setGlossaryOpen(true)}
                    title={glossaryById[c]?.short}
                    className="rounded-full border bg-background px-2 py-0.5 text-xs hover:bg-muted"
                  >
                    {glossaryById[c]?.term ?? c}
                  </button>
                ))}
              </div>
            )}
            {feature.related && feature.related.length > 0 && (
              <div className="flex flex-wrap items-center gap-1.5 text-xs">
                <span className="text-muted-foreground">Related:</span>
                {feature.related.map((s) => (
                  <Link key={s} href={`/${s}`} className="underline underline-offset-2">
                    {featureBySlug[s]?.title ?? s}
                  </Link>
                ))}
              </div>
            )}
          </div>
          {feature.diagram && (
            <pre className="max-w-full self-start overflow-x-auto rounded-lg border bg-background p-3 font-mono text-[11px] leading-snug text-muted-foreground">{feature.diagram}</pre>
          )}
        </div>
      )}
    </div>
  );
}

function RequiresBanner({ feature }: { feature: FeatureSpec }) {
  if (!feature.requires) return null;
  return (
    <div className="flex gap-2 rounded-xl border border-amber-500/40 bg-amber-500/5 p-3 text-sm">
      <AlertTriangle className="mt-0.5 size-4 shrink-0 text-amber-500" />
      <RichText text={feature.requires.message} />
    </div>
  );
}

function DataBrowser({ feature }: { feature: FeatureSpec }) {
  const b = feature.browse!;
  const [res, setRes] = React.useState<ApiResult>();
  const [busy, setBusy] = React.useState(true);
  const [selected, setSelected] = React.useState<unknown>();
  const fetchRows = React.useCallback(
    () =>
      send({ method: 'GET', path: b.path, credential: b.credential ?? 'console' }).then((r) => {
        setRes(r);
        setBusy(false);
      }),
    [b],
  );
  React.useEffect(() => {
    fetchRows();
  }, [fetchRows]);
  const load = () => {
    setBusy(true);
    fetchRows();
  };
  const rows = Array.isArray(res?.body) ? (res!.body as Record<string, unknown>[]) : [];
  const cell = (v: unknown) => (v === null || v === undefined ? '—' : typeof v === 'object' ? JSON.stringify(v) : String(v));
  return (
    <div className="space-y-3">
      <div className="flex items-center gap-2">
        <MethodBadge method="GET" />
        <code className="font-mono text-xs">{b.path}</code>
        <Button size="xs" variant="outline" className="ml-auto" onClick={load} disabled={busy}>
          <RefreshCw className={cn(busy && 'animate-spin')} /> Refresh
        </Button>
      </div>
      {res && !res.ok && <p className="text-sm text-rose-600">Could not load ({res.status}). See the response inspector for details.</p>}
      {res?.ok && rows.length === 0 && (
        <div className="flex flex-col items-center gap-2 rounded-xl border border-dashed p-8 text-center text-sm text-muted-foreground">
          <Database className="size-6" />
          {b.emptyText}
        </div>
      )}
      {rows.length > 0 && (
        <div className="overflow-x-auto rounded-lg border">
          <Table>
            <TableHeader>
              <TableRow>
                {b.columns.map((c) => (
                  <TableHead key={c.key}>{c.label}</TableHead>
                ))}
              </TableRow>
            </TableHeader>
            <TableBody>
              {rows.map((r, i) => (
                <TableRow key={i} className="cursor-pointer" onClick={() => setSelected(r)}>
                  {b.columns.map((c) => (
                    <TableCell key={c.key} className="max-w-64 truncate font-mono text-xs">
                      {cell(c.key.split('.').reduce<unknown>((o, k) => (o as Record<string, unknown>)?.[k], r))}
                    </TableCell>
                  ))}
                </TableRow>
              ))}
            </TableBody>
          </Table>
        </div>
      )}
      {selected !== undefined && (
        <div className="space-y-1">
          <p className="text-xs text-muted-foreground">Selected row (click another row to switch):</p>
          <JsonView value={selected} />
        </div>
      )}
    </div>
  );
}

export function FeaturePage({ slug }: { slug: string }) {
  const feature = featureBySlug[slug];
  const runs = useConsole((s) => s.scenarioRuns);
  const [active, setActive] = React.useState(feature.endpoints[0]?.id);
  const byEndpoint = React.useMemo(() => scenariosByEndpoint(feature), [feature]);
  const endpoint = feature.endpoints.find((e) => e.id === active) ?? feature.endpoints[0];
  const all = feature.folders.flatMap((f) => folderById.get(f)?.requests ?? []);
  const passed = all.filter((r) => runs[r.id]?.status === 'passed').length;
  const failed = all.filter((r) => runs[r.id]?.status === 'failed').length;

  return (
    <div className="mx-auto max-w-7xl space-y-5 p-4 md:p-6">
      <header className="flex flex-wrap items-start gap-3">
        <div className="rounded-xl border bg-card p-2.5">
          <FeatureIcon name={feature.icon} className="size-6" />
        </div>
        <div className="min-w-0 flex-1">
          <h1 className="text-2xl font-semibold tracking-tight">{feature.title}</h1>
          <p className="text-muted-foreground">{feature.tagline}</p>
        </div>
        <div className="flex gap-1.5">
          <Badge variant="outline">{feature.endpoints.length} endpoints</Badge>
          <Badge variant="outline">{all.length} scenarios</Badge>
          {passed > 0 && <Badge variant="outline" className="text-emerald-600">{passed} passed</Badge>}
          {failed > 0 && <Badge variant="outline" className="text-rose-600">{failed} failed</Badge>}
        </div>
      </header>

      <IntroCard feature={feature} />
      <RequiresBanner feature={feature} />

      <Tabs defaultValue={feature.panel ? 'panel' : 'try'}>
        <TabsList>
          {feature.panel === 'events-feed' && <TabsTrigger value="panel">Cursor polling</TabsTrigger>}
          <TabsTrigger value="try">Try it</TabsTrigger>
          <TabsTrigger value="scenarios">Test scenarios ({all.length})</TabsTrigger>
          {feature.browse && <TabsTrigger value="browse">Browse data</TabsTrigger>}
        </TabsList>

        {feature.panel === 'events-feed' && (
          <TabsContent value="panel" className="mt-4">
            <EventFeedPanel />
          </TabsContent>
        )}

        <TabsContent value="try" className="mt-4">
          {feature.endpoints.length === 0 ? (
            <p className="text-sm text-muted-foreground">No endpoint forms on this page — use the Test scenarios tab.</p>
          ) : (
            <div className="grid grid-cols-1 gap-5 lg:grid-cols-[260px_1fr]">
              <nav className="min-w-0 space-y-1" aria-label="Endpoints">
                <p className="px-2 text-xs font-medium text-muted-foreground uppercase">Pick an action</p>
                {feature.endpoints.map((e) => (
                  <button
                    key={e.id}
                    data-endpoint={e.id}
                    onClick={() => setActive(e.id)}
                    className={cn(
                      'flex w-full items-center gap-2 rounded-lg px-2 py-1.5 text-left text-sm hover:bg-muted',
                      e.id === endpoint?.id && 'bg-muted font-medium',
                    )}
                  >
                    <MethodBadge method={e.method} />
                    <span className="truncate">{e.title}</span>
                    {byEndpoint[e.id] && <span className="ml-auto text-[10px] text-muted-foreground">{byEndpoint[e.id].length}</span>}
                  </button>
                ))}
              </nav>
              {endpoint && (
                <div className="min-w-0 space-y-5">
                  <div className="rounded-xl border bg-card p-4">
                    <h2 className="mb-3 text-lg font-semibold">{endpoint.title}</h2>
                    <EndpointForm key={endpoint.id} spec={endpoint} />
                  </div>
                  {byEndpoint[endpoint.id] && (
                    <div className="space-y-2">
                      <h3 className="text-sm font-semibold">
                        Ready-made tests for this action{' '}
                        <span className="font-normal text-muted-foreground">— happy and unhappy paths, one click each</span>
                      </h3>
                      {byEndpoint[endpoint.id].map((r) => (
                        <ScenarioCard key={r.id} item={r} />
                      ))}
                    </div>
                  )}
                </div>
              )}
            </div>
          )}
        </TabsContent>

        <TabsContent value="scenarios" className="mt-4 space-y-6">
          {feature.folders.map((f) => (
            <ScenarioList key={f} folders={[f]} title={folderById.get(f)?.name} />
          ))}
        </TabsContent>

        {feature.browse && (
          <TabsContent value="browse" className="mt-4">
            <DataBrowser feature={feature} />
          </TabsContent>
        )}
      </Tabs>
    </div>
  );
}
