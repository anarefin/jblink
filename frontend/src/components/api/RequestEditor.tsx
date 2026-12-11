'use client';

import * as React from 'react';
import { Send, Wand2, Plus, Trash2, Loader2 } from 'lucide-react';
import type { ApiRequest, ApiResult, Credential, HttpMethod } from '@/lib/types';
import { send } from '@/lib/http';
import { missingVars } from '@/lib/template';
import { useConsole, VAR_LABELS } from '@/lib/store';
import { Button } from '@/components/ui/button';
import { Input } from '@/components/ui/input';
import { Textarea } from '@/components/ui/textarea';
import { Label } from '@/components/ui/label';
import { CREDENTIAL_INFO, HelpTip, NativeSelect } from './bits';
import { ResponseView } from './ResponseView';

const METHODS: HttpMethod[] = ['GET', 'POST', 'PUT', 'PATCH', 'DELETE'];

export const CREDENTIAL_OPTIONS = (Object.keys(CREDENTIAL_INFO) as Credential[]).map((c) => ({
  value: c,
  label: CREDENTIAL_INFO[c].label,
}));

/**
 * A raw request editor: method, path, credential, headers, body. Used by the Request Console
 * and by "Edit & send" on scenarios. {{variables}} are resolved at send time.
 * `initial` is only read on mount — give it a new `key` to load a different request.
 */
export function RequestEditor({
  initial,
  onResult,
  showResponse = true,
}: {
  initial: ApiRequest;
  onResult?: (r: ApiResult) => void;
  showResponse?: boolean;
}) {
  const vars = useConsole((s) => s.vars);
  const [req, setReq] = React.useState<ApiRequest>(initial);
  const [headers, setHeaders] = React.useState<[string, string][]>(Object.entries(initial.headers ?? {}));
  const [busy, setBusy] = React.useState(false);
  const [result, setResult] = React.useState<ApiResult>();

  const missing = [
    ...new Set([...missingVars(req.path, vars), ...missingVars(req.body, vars), ...headers.flatMap(([, v]) => missingVars(v, vars))]),
  ];
  const bodyIsJson = (() => {
    if (!req.body?.trim()) return true;
    try {
      JSON.parse(req.body.replace(/\{\{[^}]+\}\}/g, '0'));
      return true;
    } catch {
      return false;
    }
  })();

  async function go() {
    setBusy(true);
    const r = await send({
      ...req,
      headers: headers.length ? Object.fromEntries(headers.filter(([k]) => k.trim())) : undefined,
      body: req.method === 'GET' || req.form ? undefined : req.body,
    });
    setBusy(false);
    setResult(r);
    onResult?.(r);
  }

  return (
    <div className="space-y-3">
      <div className="flex flex-col gap-2 sm:flex-row">
        <NativeSelect
          aria-label="HTTP method"
          className="sm:w-28"
          value={req.method}
          onChange={(v) => setReq({ ...req, method: v as HttpMethod })}
          options={METHODS.map((m) => ({ value: m, label: m }))}
        />
        <Input
          aria-label="Path"
          className="font-mono text-sm"
          value={req.path}
          onChange={(e) => setReq({ ...req, path: e.target.value })}
          placeholder="/ledgers?limit=10"
          onKeyDown={(e) => {
            if (e.key === 'Enter' && (e.metaKey || e.ctrlKey)) go();
          }}
        />
        <Button onClick={go} disabled={busy} className="sm:w-28">
          {busy ? <Loader2 className="animate-spin" /> : <Send />} Send
        </Button>
      </div>

      <div className="grid gap-3 sm:grid-cols-2">
        <div className="space-y-1">
          <Label className="flex items-center gap-1.5 text-xs">
            Credential <HelpTip>{CREDENTIAL_INFO[req.credential].help}</HelpTip>
          </Label>
          <NativeSelect value={req.credential} onChange={(v) => setReq({ ...req, credential: v as Credential })} options={CREDENTIAL_OPTIONS} />
        </div>
        <div className="space-y-1">
          <Label className="flex items-center gap-1.5 text-xs">
            Extra headers <HelpTip>Sent as-is to the backend, e.g. X-Request-Id. The credential header is added for you.</HelpTip>
          </Label>
          <div className="space-y-1">
            {headers.map(([k, v], i) => (
              <div key={i} className="flex gap-1">
                <Input className="h-7 font-mono text-xs" value={k} placeholder="Header" onChange={(e) => setHeaders(headers.map((h, j) => (j === i ? [e.target.value, h[1]] : h)))} />
                <Input className="h-7 font-mono text-xs" value={v} placeholder="value" onChange={(e) => setHeaders(headers.map((h, j) => (j === i ? [h[0], e.target.value] : h)))} />
                <Button size="icon-sm" variant="ghost" onClick={() => setHeaders(headers.filter((_, j) => j !== i))} aria-label="Remove header">
                  <Trash2 />
                </Button>
              </div>
            ))}
            <Button size="xs" variant="outline" onClick={() => setHeaders([...headers, ['', '']])}>
              <Plus /> Add header
            </Button>
          </div>
        </div>
      </div>

      {req.form ? (
        <div className="rounded-lg border p-3 text-xs">
          <p className="mb-1 font-medium">{req.contentType === 'application/x-www-form-urlencoded' ? 'Form fields (urlencoded)' : 'Multipart form'}</p>
          {req.form.map((p, i) => (
            <div key={i} className="flex gap-2 font-mono">
              <span>{p.key}</span>=<span>{p.type === 'file' ? `📎 ${p.src ?? p.file?.name}` : p.value}</span>
            </div>
          ))}
        </div>
      ) : (
        req.method !== 'GET' && (
          <div className="space-y-1">
            <div className="flex items-center justify-between">
              <Label className="text-xs">Body ({req.contentType ?? 'application/json'})</Label>
              <div className="flex items-center gap-2">
                {!bodyIsJson && <span className="text-xs text-amber-600">Not valid JSON — it will be sent anyway (good for testing 400s).</span>}
                <Button
                  size="xs"
                  variant="ghost"
                  onClick={() => {
                    try {
                      setReq({ ...req, body: JSON.stringify(JSON.parse(req.body ?? ''), null, 2) });
                    } catch {
                      /* leave as is */
                    }
                  }}
                >
                  <Wand2 /> Format
                </Button>
              </div>
            </div>
            <Textarea
              aria-label="Request body"
              className="min-h-40 font-mono text-xs"
              value={req.body ?? ''}
              onChange={(e) => setReq({ ...req, body: e.target.value })}
              placeholder='{ "name": "My ledger" }'
            />
          </div>
        )
      )}

      {missing.length > 0 && (
        <p className="rounded-lg border border-amber-500/30 bg-amber-500/5 p-2 text-xs">
          These variables are not set yet and will be sent literally:{' '}
          {missing.map((m) => (
            <code key={m} className="mr-1 font-mono" title={VAR_LABELS[m]}>
              {`{{${m}}}`}
            </code>
          ))}
          — click <span className="font-medium">Seed demo data</span> in the top bar to create them.
        </p>
      )}
      {showResponse && <ResponseView result={result} />}
    </div>
  );
}
