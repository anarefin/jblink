'use client';

import * as React from 'react';
import { useConsole, VAR_LABELS } from '@/lib/store';
import { ENTITY_LABEL, type EntityKind } from '@/lib/entities';
import { CopyButton } from '@/components/api/bits';
import { useHydrated } from '@/components/shell/Shell';
import { Input } from '@/components/ui/input';
import { Table, TableBody, TableCell, TableHead, TableHeader, TableRow } from '@/components/ui/table';

export function MyData() {
  const hydrated = useHydrated();
  const vars = useConsole((s) => s.vars);
  const entities = useConsole((s) => s.entities);
  const setVar = useConsole((s) => s.setVar);
  if (!hydrated) return null;
  const byKind = Object.values(entities).reduce<Record<string, typeof entities[string][]>>((acc, e) => {
    (acc[e.kind] ??= []).push(e);
    return acc;
  }, {});
  return (
    <div className="mx-auto max-w-6xl space-y-8 p-4 md:p-6">
      <header>
        <h1 className="text-2xl font-semibold tracking-tight">My test data</h1>
        <p className="text-muted-foreground">
          Everything the console remembers in this browser: <strong>variables</strong> (usable as <code className="font-mono">{'{{name}}'}</code>{' '}
          in any request) and every <strong>record</strong> it has seen in a response. Reset from the top bar to start over.
        </p>
      </header>
      <section className="space-y-2">
        <h2 className="font-semibold">Variables</h2>
        <div className="overflow-x-auto rounded-lg border">
          <Table>
            <TableHeader>
              <TableRow>
                <TableHead>Variable</TableHead>
                <TableHead>Meaning</TableHead>
                <TableHead>Value (editable)</TableHead>
              </TableRow>
            </TableHeader>
            <TableBody>
              {Object.entries(vars)
                .sort()
                .map(([k, v]) => (
                  <TableRow key={k}>
                    <TableCell className="font-mono text-xs">{`{{${k}}}`}</TableCell>
                    <TableCell className="text-xs text-muted-foreground">{VAR_LABELS[k] ?? ''}</TableCell>
                    <TableCell>
                      <Input className="h-7 font-mono text-xs" value={v} onChange={(e) => setVar(k, e.target.value)} />
                    </TableCell>
                  </TableRow>
                ))}
            </TableBody>
          </Table>
        </div>
      </section>
      <section className="space-y-4">
        <h2 className="font-semibold">Records seen ({Object.keys(entities).length})</h2>
        {Object.keys(byKind).length === 0 && <p className="text-sm text-muted-foreground">None yet — seed demo data or create something.</p>}
        {Object.entries(byKind).map(([kind, list]) => (
          <div key={kind} className="space-y-1">
            <h3 className="text-sm font-medium">
              {ENTITY_LABEL[kind as EntityKind]}s ({list.length})
            </h3>
            <div className="space-y-0.5 rounded-lg border p-1">
              {list.map((e) => (
                <div key={e.id} className="flex items-center gap-2 px-2 py-0.5 text-xs">
                  <span className="truncate">{e.label}</span>
                  <code className="ml-auto truncate font-mono text-muted-foreground">{e.id}</code>
                  <CopyButton text={e.id} label="" />
                </div>
              ))}
            </div>
          </div>
        ))}
      </section>
    </div>
  );
}
