'use client';

import * as React from 'react';
import { Trash2 } from 'lucide-react';
import { useConsole } from '@/lib/store';
import { Sheet, SheetContent, SheetDescription, SheetHeader, SheetTitle } from '@/components/ui/sheet';
import { Button } from '@/components/ui/button';
import { MethodBadge, StatusPill } from '@/components/api/bits';
import { ResponseView } from '@/components/api/ResponseView';
import { cn } from '@/lib/utils';

/** Activity log: every request sent this session, newest first, with full details. */
export function Inspector() {
  const open = useConsole((s) => s.inspectorOpen);
  const setOpen = useConsole((s) => s.setInspectorOpen);
  const activity = useConsole((s) => s.activity);
  const [idx, setIdx] = React.useState(0);
  const selected = activity[idx];
  return (
    <Sheet open={open} onOpenChange={setOpen}>
      <SheetContent side="right" className="w-full overflow-y-auto sm:max-w-3xl!">
        <SheetHeader>
          <SheetTitle>Activity</SheetTitle>
          <SheetDescription>Every request the console sent in this browser session (newest first). Click one to inspect it.</SheetDescription>
        </SheetHeader>
        <div className="space-y-3 px-4 pb-6">
          {activity.length === 0 && <p className="text-sm text-muted-foreground">Nothing sent yet.</p>}
          {activity.length > 0 && (
            <Button size="xs" variant="ghost" onClick={() => useConsole.setState({ activity: [], lastResult: undefined })}>
              <Trash2 /> Clear
            </Button>
          )}
          <div className="max-h-64 space-y-0.5 overflow-y-auto rounded-lg border p-1">
            {activity.map((a, i) => (
              <button
                key={a.at + i}
                onClick={() => setIdx(i)}
                className={cn('flex w-full items-center gap-2 rounded px-2 py-1 text-left text-xs hover:bg-muted', i === idx && 'bg-muted')}
              >
                <StatusPill status={a.status} />
                <MethodBadge method={a.request.method} />
                <span className="truncate font-mono">{a.request.path}</span>
                <span className="ml-auto shrink-0 text-muted-foreground">{new Date(a.at).toLocaleTimeString()}</span>
              </button>
            ))}
          </div>
          {selected && <ResponseView result={selected} />}
        </div>
      </SheetContent>
    </Sheet>
  );
}
