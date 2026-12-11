'use client';

import * as React from 'react';
import { cn } from '@/lib/utils';
import { Check, Copy, Info } from 'lucide-react';
import { Tooltip, TooltipContent, TooltipTrigger } from '@/components/ui/tooltip';
import { Button } from '@/components/ui/button';
import { toast } from 'sonner';
import type { Credential, HttpMethod } from '@/lib/types';

const METHOD_COLOR: Record<string, string> = {
  GET: 'bg-sky-500/15 text-sky-700 dark:text-sky-300 border-sky-500/30',
  POST: 'bg-emerald-500/15 text-emerald-700 dark:text-emerald-300 border-emerald-500/30',
  PUT: 'bg-amber-500/15 text-amber-700 dark:text-amber-300 border-amber-500/30',
  PATCH: 'bg-violet-500/15 text-violet-700 dark:text-violet-300 border-violet-500/30',
  DELETE: 'bg-rose-500/15 text-rose-700 dark:text-rose-300 border-rose-500/30',
};

export function MethodBadge({ method, className }: { method: HttpMethod | string; className?: string }) {
  return (
    <span
      className={cn(
        'inline-flex h-5 min-w-12 items-center justify-center rounded border px-1.5 font-mono text-[10px] font-semibold',
        METHOD_COLOR[method] ?? 'bg-muted',
        className,
      )}
    >
      {method}
    </span>
  );
}

export function StatusPill({ status, className }: { status: number; className?: string }) {
  const tone =
    status === 0
      ? 'bg-muted text-muted-foreground'
      : status < 300
        ? 'bg-emerald-500/15 text-emerald-700 dark:text-emerald-300'
        : status < 500
          ? 'bg-amber-500/15 text-amber-700 dark:text-amber-300'
          : 'bg-rose-500/15 text-rose-700 dark:text-rose-300';
  return (
    <span className={cn('inline-flex h-5 items-center rounded px-1.5 font-mono text-xs font-semibold', tone, className)}>
      {status || '—'}
    </span>
  );
}

export const CREDENTIAL_INFO: Record<Credential, { label: string; short: string; help: string }> = {
  console: {
    label: 'Console identity (mTLS)',
    short: 'Console',
    help: 'The console server presents its client certificate to Envoy, so the ledger sees spiffe://jblink.local/console with roles admin, poster, reader and ops_recon. Nothing to paste.',
  },
  metrics: {
    label: 'Console identity + metrics token',
    short: 'Metrics token',
    help: 'The console certificate plus Authorization: Bearer <token> — only needed for GET /metrics (Prometheus).',
  },
  none: {
    label: 'No certificate (expect refusal)',
    short: 'No certificate',
    help: 'Connect without a client certificate, like a stranger would. Envoy refuses the TLS connection before the ledger ever sees the request, so you get a "could not reach" error instead of an HTTP status.',
  },
};

export function HelpTip({ children, className }: { children: React.ReactNode; className?: string }) {
  return (
    <Tooltip>
      <TooltipTrigger
        render={<span />}
        className={cn('inline-flex cursor-help text-muted-foreground hover:text-foreground', className)}
        aria-label="Help"
      >
        <Info className="size-3.5" />
      </TooltipTrigger>
      <TooltipContent className="max-w-sm text-left leading-relaxed">{children}</TooltipContent>
    </Tooltip>
  );
}

export function CopyButton({ text, label = 'Copy', className }: { text: string; label?: string; className?: string }) {
  const [done, setDone] = React.useState(false);
  return (
    <Button
      variant="ghost"
      size="xs"
      className={className}
      onClick={async () => {
        try {
          await navigator.clipboard.writeText(text);
          setDone(true);
          toast.success('Copied to clipboard');
          setTimeout(() => setDone(false), 1500);
        } catch {
          toast.error('Clipboard not available');
        }
      }}
    >
      {done ? <Check /> : <Copy />}
      {label}
    </Button>
  );
}

/** Renders `code` spans inside plain strings (for intro/help copy). */
export function RichText({ text, className }: { text: string; className?: string }) {
  const paras = text.trim().split(/\n\s*\n/);
  return (
    <div className={cn('space-y-2', className)}>
      {paras.map((p, i) => (
        <p key={i}>
          {p.split(/(`[^`]+`|\*\*[^*]+\*\*|\[[^\]]+\]\([^)\s]+\)|\*[^*\s][^*]*\*)/g).map((part, j) =>
            part.startsWith('[') && part.includes('](') ? (
              <a
                key={j}
                className="underline underline-offset-2"
                href={part.slice(part.indexOf('](') + 2, -1)}
                {...(/^https?:/.test(part.slice(part.indexOf('](') + 2)) ? { target: '_blank', rel: 'noreferrer' } : {})}
              >
                {part.slice(1, part.indexOf(']('))}
              </a>
            ) : part.startsWith('`') ? (
              <code key={j} className="rounded bg-muted px-1 py-0.5 font-mono text-[0.85em] break-words">
                {part.slice(1, -1)}
              </code>
            ) : part.startsWith('**') ? (
              <strong key={j}>{part.slice(2, -2)}</strong>
            ) : part.length > 2 && part.startsWith('*') && part.endsWith('*') ? (
              <em key={j}>{part.slice(1, -1)}</em>
            ) : (
              <React.Fragment key={j}>{part}</React.Fragment>
            ),
          )}
        </p>
      ))}
    </div>
  );
}

export function NativeSelect({
  value,
  onChange,
  options,
  className,
  placeholder,
  id,
  ...rest
}: {
  value: string;
  onChange: (v: string) => void;
  options: { value: string; label: string; group?: string }[];
  className?: string;
  placeholder?: string;
  id?: string;
} & Omit<React.SelectHTMLAttributes<HTMLSelectElement>, 'onChange' | 'value'>) {
  const groups = [...new Set(options.map((o) => o.group ?? ''))];
  const render = (opts: typeof options) =>
    opts.map((o) => (
      <option key={o.value} value={o.value}>
        {o.label}
      </option>
    ));
  return (
    <select
      id={id}
      value={value}
      onChange={(e) => onChange(e.target.value)}
      className={cn(
        'h-8 w-full rounded-lg border border-input bg-transparent px-2 text-sm outline-none focus-visible:border-ring focus-visible:ring-3 focus-visible:ring-ring/50 dark:bg-input/30',
        className,
      )}
      {...rest}
    >
      {placeholder !== undefined && <option value="">{placeholder}</option>}
      {groups.length > 1
        ? groups.map((g) => (
            <optgroup key={g} label={g || 'Other'}>
              {render(options.filter((o) => (o.group ?? '') === g))}
            </optgroup>
          ))
        : render(options)}
    </select>
  );
}
