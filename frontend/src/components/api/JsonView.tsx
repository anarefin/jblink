'use client';

import * as React from 'react';
import { cn } from '@/lib/utils';
import { kindOf, ENTITY_LABEL } from '@/lib/entities';

/** Pretty JSON with light syntax colouring; ids get a tooltip naming their type. */
export function JsonView({ value, className, maxHeight = 420 }: { value: unknown; className?: string; maxHeight?: number }) {
  const text = React.useMemo(() => {
    if (typeof value === 'string') {
      try {
        return JSON.stringify(JSON.parse(value), null, 2);
      } catch {
        return value;
      }
    }
    return JSON.stringify(value, null, 2) ?? String(value);
  }, [value]);

  const html = React.useMemo(() => highlight(text), [text]);
  return (
    <pre
      className={cn('overflow-auto rounded-lg border bg-muted/40 p-3 font-mono text-xs leading-relaxed', className)}
      style={{ maxHeight }}
    >
      {html}
    </pre>
  );
}

function highlight(text: string): React.ReactNode[] {
  const out: React.ReactNode[] = [];
  const re = /("(?:\\.|[^"\\])*")(\s*:)?|\b(true|false|null)\b|(-?\d+(?:\.\d+)?(?:[eE][+-]?\d+)?)/g;
  let last = 0;
  let m: RegExpExecArray | null;
  let i = 0;
  while ((m = re.exec(text))) {
    if (m.index > last) out.push(text.slice(last, m.index));
    if (m[1]) {
      if (m[2]) {
        out.push(
          <span key={i++} className="text-sky-700 dark:text-sky-300">
            {m[1]}
          </span>,
          m[2],
        );
      } else {
        const raw = m[1].slice(1, -1);
        const kind = kindOf(raw);
        out.push(
          <span
            key={i++}
            className={kind ? 'text-violet-700 underline decoration-dotted dark:text-violet-300' : 'text-emerald-700 dark:text-emerald-300'}
            title={kind ? `${ENTITY_LABEL[kind]} id` : undefined}
          >
            {m[1]}
          </span>,
        );
      }
    } else if (m[3]) {
      out.push(
        <span key={i++} className="text-rose-600 dark:text-rose-300">
          {m[3]}
        </span>,
      );
    } else if (m[4]) {
      out.push(
        <span key={i++} className="text-amber-700 dark:text-amber-300">
          {m[4]}
        </span>,
      );
    }
    last = re.lastIndex;
  }
  if (last < text.length) out.push(text.slice(last));
  return out;
}
