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
  master: {
    label: 'Tenant master key',
    short: 'Master key',
    help: 'Full access to your tenant. Sent as X-Jblink-Key: mk_<tenant_id>_<secret>.',
  },
  apikey: {
    label: 'API key (scoped)',
    short: 'API key',
    help: 'A key you created on the API Keys page. Only allowed what its scopes say — great for testing 403s.',
  },
  invalid: {
    label: 'Invalid key (expect 401)',
    short: 'Invalid key',
    help: 'A deliberately wrong master key. Every protected call should answer 401 AUTH_INVALID_API_KEY.',
  },
  platform: {
    label: 'Platform admin key',
    short: 'Platform key',
    help: 'Sent as X-Platform-Key. Needed for /admin/** (tenants, hash chain) and backups. Tenant keys are refused there.',
  },
  metrics: {
    label: 'Metrics bearer token',
    short: 'Metrics token',
    help: 'Authorization: Bearer <token> — only for GET /metrics (Prometheus).',
  },
  none: {
    label: 'No credential (expect 401)',
    short: 'No credential',
    help: 'Send nothing. Public routes (/, /health) still work; everything else answers 401 AUTH_MISSING_API_KEY.',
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
              <code key={j} className="rounded bg-muted px-1 py-0.5 font-mono text-[0.85em]">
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
