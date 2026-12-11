'use client';

import * as React from 'react';
import { ArrowRight, RotateCcw } from 'lucide-react';
import type { ApiResult } from '@/lib/types';
import { send } from '@/lib/http';
import { MethodBadge } from '@/components/api/bits';
import { JsonView } from '@/components/api/JsonView';
import { Button } from '@/components/ui/button';
import { Badge } from '@/components/ui/badge';
import { Table, TableBody, TableCell, TableHead, TableHeader, TableRow } from '@/components/ui/table';

interface FeedEvent {
  seq: number;
  event_id: string;
  type: string;
  aggregate_type: string;
  aggregate_id: string;
  payload: unknown;
  occurred_at: string;
}

interface FeedPage {
  events: FeedEvent[];
  next_cursor: number;
}

const STEPS = [
  'Your cursor starts at 0: you have handled nothing yet.',
  'Press “Fetch next page”. The console calls GET /events?after=<cursor>&limit=<page size>.',
  'Jblink returns the events with a higher seq, oldest first, and next_cursor (the last seq returned).',
  'Process the events, then save next_cursor as your new cursor. The console does that for you here.',
  'Fetch again. An empty page means nothing new: keep the same cursor and ask again later.',
];

/**
 * The Events page's hands-on walkthrough (jledger 10): one button fetches the page after the
 * current cursor and moves the cursor to next_cursor, so a reader sees cursor polling work.
 */
export function EventFeedPanel() {
  const [cursor, setCursor] = React.useState(0);
  const [limit, setLimit] = React.useState(5);
  const [type, setType] = React.useState('');
  const [busy, setBusy] = React.useState(false);
  const [last, setLast] = React.useState<{ asked: number; result: ApiResult }>();
  const [seen, setSeen] = React.useState<FeedEvent[]>([]);
  const [selected, setSelected] = React.useState<FeedEvent>();

  const path = `/events?after=${cursor}&limit=${limit}${type ? `&type=${encodeURIComponent(type)}` : ''}`;

  const fetchNext = async () => {
    setBusy(true);
    const asked = cursor;
    const result = await send({ method: 'GET', path, credential: 'console' });
    setLast({ asked, result });
    if (result.ok) {
      const page = result.body as FeedPage;
      setSeen((s) => [...s, ...page.events]);
      setCursor(page.next_cursor);
    }
    setBusy(false);
  };

  const reset = () => {
    setCursor(0);
    setSeen([]);
    setLast(undefined);
    setSelected(undefined);
  };

  const page = last?.result.ok ? (last.result.body as FeedPage) : undefined;

  return (
    <div className="space-y-4">
      <div className="rounded-xl border bg-card p-4">
        <h2 className="mb-2 text-lg font-semibold">Cursor polling, step by step</h2>
        <ol className="list-decimal space-y-1 pl-5 text-sm text-muted-foreground">
          {STEPS.map((s) => (
            <li key={s}>{s}</li>
          ))}
        </ol>
      </div>

      <div className="space-y-3 rounded-xl border bg-card p-4">
        <div className="flex flex-wrap items-end gap-3">
          <div>
            <p className="text-xs text-muted-foreground">Your cursor</p>
            <p className="font-mono text-2xl font-semibold" data-testid="event-cursor">
              {cursor}
            </p>
          </div>
          <label className="text-xs text-muted-foreground">
            Page size
            <select
              className="mt-1 block rounded-md border bg-background px-2 py-1 text-sm text-foreground"
              value={limit}
              onChange={(e) => setLimit(Number(e.target.value))}
            >
              {[1, 5, 20, 100].map((n) => (
                <option key={n} value={n}>
                  {n}
                </option>
              ))}
            </select>
          </label>
          <label className="text-xs text-muted-foreground">
            Only type
            <select
              className="mt-1 block rounded-md border bg-background px-2 py-1 text-sm text-foreground"
              value={type}
              onChange={(e) => setType(e.target.value)}
            >
              <option value="">all events</option>
              <option value="transaction.applied">transaction.applied</option>
              <option value="transaction.void">transaction.void</option>
              <option value="transaction.rejected">transaction.rejected</option>
              <option value="ledger.created">ledger.created</option>
              <option value="balance.created">balance.created</option>
              <option value="bulk_transaction.applied">bulk_transaction.applied</option>
              <option value="balance.monitor">balance.monitor</option>
            </select>
          </label>
          <div className="ml-auto flex gap-2">
            <Button variant="outline" size="sm" onClick={reset} disabled={busy}>
              <RotateCcw /> Start over
            </Button>
            <Button size="sm" onClick={fetchNext} disabled={busy}>
              Fetch next page <ArrowRight />
            </Button>
          </div>
        </div>
        <div className="flex min-w-0 items-center gap-2 text-xs">
          <MethodBadge method="GET" />
          <code className="truncate font-mono">{path}</code>
        </div>

        {last && !last.result.ok && (
          <p className="text-sm text-rose-600">
            The call failed ({last.result.status}). See the response inspector for the error. The caller needs the reader role (the console has it).
          </p>
        )}
        {page && (
          <p className="text-sm" data-testid="event-page-summary">
            {page.events.length === 0 ? (
              <>
                Nothing after seq {last!.asked}. The cursor stays at <b>{page.next_cursor}</b>: wait and fetch again later.
              </>
            ) : (
              <>
                Got {page.events.length} event{page.events.length === 1 ? '' : 's'} (seq {page.events[0].seq} to{' '}
                {page.events[page.events.length - 1].seq}). The cursor moved from {last!.asked} to <b>{page.next_cursor}</b>.
              </>
            )}
          </p>
        )}
      </div>

      {seen.length > 0 && (
        <div className="space-y-2">
          <div className="flex items-center gap-2">
            <h3 className="text-sm font-semibold">Events read so far</h3>
            <Badge variant="outline">{seen.length}</Badge>
            <span className="text-xs text-muted-foreground">Click a row to see its payload.</span>
          </div>
          <div className="overflow-x-auto rounded-lg border">
            <Table>
              <TableHeader>
                <TableRow>
                  <TableHead>seq</TableHead>
                  <TableHead>type</TableHead>
                  <TableHead>about</TableHead>
                  <TableHead>occurred at</TableHead>
                </TableRow>
              </TableHeader>
              <TableBody>
                {seen.map((e) => (
                  <TableRow key={e.event_id} className="cursor-pointer" onClick={() => setSelected(e)}>
                    <TableCell className="font-mono text-xs">{e.seq}</TableCell>
                    <TableCell className="font-mono text-xs">{e.type}</TableCell>
                    <TableCell className="max-w-64 truncate font-mono text-xs">{e.aggregate_id}</TableCell>
                    <TableCell className="font-mono text-xs">{e.occurred_at}</TableCell>
                  </TableRow>
                ))}
              </TableBody>
            </Table>
          </div>
        </div>
      )}
      {selected && (
        <div className="space-y-1">
          <p className="text-xs text-muted-foreground">Event {selected.seq} (payload is the snapshot at commit):</p>
          <JsonView value={selected} />
        </div>
      )}
    </div>
  );
}
