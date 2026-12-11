'use client';

import * as React from 'react';
import Link from 'next/link';
import { BookOpen } from 'lucide-react';
import { glossaryById } from '@/content/glossary';
import { cn } from '@/lib/utils';

/* ------------------------------ localStorage ------------------------------ */

export const doneKey = (slug: string) => `tutorial-done:${slug}`;
export const progressKey = (slug: string) => `tutorial-progress:${slug}`;

export function readStorage(key: string): string | null {
  try {
    return localStorage.getItem(key);
  } catch {
    return null;
  }
}

export function writeStorage(key: string, value: string | null) {
  try {
    if (value === null) localStorage.removeItem(key);
    else localStorage.setItem(key, value);
  } catch {
    /* storage unavailable: progress just isn't remembered */
  }
}

/* --------------------------------- prose ---------------------------------- */

function Inline({ text }: { text: string }) {
  return (
    <>
      {text.split(/(`[^`]+`|\*\*[^*]+\*\*)/g).map((part, j) =>
        part.startsWith('`') && part.endsWith('`') && part.length > 1 ? (
          <code key={j} className="rounded bg-muted px-1 py-0.5 font-mono text-[0.85em] break-words">
            {part.slice(1, -1)}
          </code>
        ) : part.startsWith('**') && part.endsWith('**') && part.length > 3 ? (
          <strong key={j} className="font-semibold text-foreground">
            {part.slice(2, -2)}
          </strong>
        ) : (
          <React.Fragment key={j}>{part}</React.Fragment>
        ),
      )}
    </>
  );
}

/** Paragraphs separated by blank lines; a paragraph whose lines start with "- " becomes a list. */
export function Prose({ text, className }: { text: string; className?: string }) {
  const paras = text.trim().split(/\n\s*\n/);
  return (
    <div className={cn('space-y-2.5 leading-relaxed', className)}>
      {paras.map((p, i) => {
        const lines = p.split('\n').map((l) => l.trim()).filter(Boolean);
        const first = lines.findIndex((l) => l.startsWith('- '));
        if (first >= 0 && lines.slice(first).every((l) => l.startsWith('- '))) {
          const lead = lines.slice(0, first).join(' ');
          const bullets = lines.slice(first);
          return (
            <div key={i} className="space-y-1.5">
              {lead && (
                <p>
                  <Inline text={lead} />
                </p>
              )}
              <ul className="list-disc space-y-1 pl-5">
                {bullets.map((b, j) => (
                  <li key={j}>
                    <Inline text={b.slice(2)} />
                  </li>
                ))}
              </ul>
            </div>
          );
        }
        return (
          <p key={i}>
            <Inline text={lines.join(' ')} />
          </p>
        );
      })}
    </div>
  );
}

/* ------------------------------ glossary chips ----------------------------- */

const humanize = (id: string) => id.replace(/-/g, ' ').replace(/^\w/, (c) => c.toUpperCase());

export function ConceptLinks({ ids, label = 'Key terms:', className }: { ids: string[]; label?: string; className?: string }) {
  if (!ids.length) return null;
  return (
    <div className={cn('flex flex-wrap items-center gap-1.5', className)}>
      <span className="text-xs text-muted-foreground">{label}</span>
      {ids.map((id) => (
        <Link
          key={id}
          href={`/glossary#${id}`}
          title={glossaryById[id]?.short}
          className="inline-flex items-center gap-1 rounded-full border bg-background px-2 py-0.5 text-xs hover:border-foreground/30 hover:bg-muted"
        >
          <BookOpen className="size-3 text-sky-600" />
          {glossaryById[id]?.term ?? humanize(id)}
        </Link>
      ))}
    </div>
  );
}
