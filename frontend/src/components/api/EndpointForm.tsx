'use client';

import * as React from 'react';
import { Braces, CheckCircle2, ChevronDown, Eye, Loader2, Send, Sparkles, Eraser } from 'lucide-react';
import type { EndpointSpec, FieldSpec, FieldValue } from '@/features/types';
import type { ApiRequest, ApiResult, Credential, FormPart } from '@/lib/types';
import { send } from '@/lib/http';
import { missingVars, resolve } from '@/lib/template';
import { entitiesOf, useConsole } from '@/lib/store';
import { ENTITY_LABEL } from '@/lib/entities';
import { Button } from '@/components/ui/button';
import { Input } from '@/components/ui/input';
import { Textarea } from '@/components/ui/textarea';
import { Label } from '@/components/ui/label';
import { Switch } from '@/components/ui/switch';
import { Dialog, DialogContent, DialogDescription, DialogFooter, DialogHeader, DialogTitle } from '@/components/ui/dialog';
import { CREDENTIAL_INFO, HelpTip, MethodBadge, NativeSelect, RichText } from './bits';
import { CREDENTIAL_OPTIONS } from './RequestEditor';
import { JsonView } from './JsonView';
import { ResponseView } from './ResponseView';
import { FilterBuilder } from './FilterBuilder';
import { cn } from '@/lib/utils';

type Values = Record<string, string | boolean | File | undefined>;

/** True when the response is exactly the error the spec's "Fill example" is meant to teach. */
function isExpectedOutcome(r: ApiResult, o: NonNullable<EndpointSpec['exampleOutcome']>): boolean {
  if (r.status !== o.status || typeof r.body !== 'object' || r.body === null) return false;
  const detail = (r.body as { error_detail?: { code?: unknown } }).error_detail;
  return detail?.code === o.code;
}

const SYSTEM_BALANCES = ['@World', '@cash', '@revenue', '@fees'];

/** Convert a FieldValue (spec example/default) into the form's string/boolean representation. */
function toFormValue(f: FieldSpec, v: FieldValue | undefined): string | boolean | undefined {
  if (v === undefined) return undefined;
  if (f.kind === 'boolean') return Boolean(v);
  if (f.kind === 'json') return typeof v === 'string' ? v : JSON.stringify(v, null, 2);
  if (f.kind === 'filters') return typeof v === 'string' ? v : JSON.stringify(v);
  if (f.kind === 'tags') return Array.isArray(v) ? v.join(', ') : String(v);
  return String(v);
}

function setPath(obj: Record<string, unknown>, path: string, value: unknown) {
  const keys = path.split('.');
  let o = obj;
  keys.slice(0, -1).forEach((k) => {
    if (typeof o[k] !== 'object' || o[k] === null) o[k] = {};
    o = o[k] as Record<string, unknown>;
  });
  o[keys[keys.length - 1]] = value;
}

/** Build the request + validation problems from form values. */
export function buildRequest(
  spec: EndpointSpec,
  values: Values,
  credential: Credential,
  vars: Record<string, string>,
): { req: ApiRequest; problems: string[]; bodyObj?: Record<string, unknown> } {
  const problems: string[] = [];
  let path = spec.path;
  const query = new URLSearchParams();
  const body: Record<string, unknown> = {};
  const form: FormPart[] = [];

  for (const f of spec.fields) {
    const raw = values[f.name];
    // File fields take a File, or a string path to a bundled sample (e.g. /samples/recon-statement.csv).
    const empty = raw === undefined || raw === '' || (f.kind === 'file' && !(raw instanceof File) && typeof raw !== 'string');
    if (empty) {
      if (f.required) problems.push(`${f.label} is required`);
      if (f.in === 'path') path = path.replace(`{${f.name}}`, '');
      continue;
    }
    let v: unknown = raw;
    if (typeof raw === 'string') {
      const r = resolve(raw, vars);
      if (f.kind === 'number') {
        v = Number(r);
        if (Number.isNaN(v)) problems.push(`${f.label} must be a number`);
      } else if (f.kind === 'json' || f.kind === 'filters') {
        try {
          v = JSON.parse(r);
        } catch {
          problems.push(`${f.label} is not valid JSON`);
          v = r;
        }
      } else if (f.kind === 'tags') {
        v = r.split(',').map((s) => s.trim()).filter(Boolean);
      } else v = r;
    }
    if (f.in === 'path') path = path.replace(`{${f.name}}`, encodeURIComponent(String(v)).replace(/%40/g, '@'));
    else if (f.in === 'query') query.set(f.name, String(v));
    else if (f.in === 'form') {
      if (v instanceof File) form.push({ key: f.name, type: 'file', file: v });
      else if (f.kind === 'file') form.push({ key: f.name, type: 'file', src: String(v) });
      else form.push({ key: f.name, type: 'text', value: String(v) });
    } else setPath(body, f.name, v);
  }
  const unresolved = [...new Set(Object.values(values).flatMap((v) => (typeof v === 'string' ? missingVars(v, vars) : [])))];
  if (unresolved.length)
    problems.push(
      `${unresolved.map((v) => `{{${v}}}`).join(', ')} ${unresolved.length > 1 ? 'are' : 'is'} not set yet — click “Seed demo data” or pick a value from the dropdown`,
    );
  const qs = query.toString();
  const fullPath = path + (qs ? (path.includes('?') ? '&' : '?') + qs : '');
  const hasBody = spec.method !== 'GET' && spec.method !== 'DELETE';
  const req: ApiRequest = {
    method: spec.method,
    path: fullPath,
    credential,
    ...(spec.bodyMode === 'multipart'
      ? { form, contentType: 'multipart/form-data' }
      : spec.bodyMode === 'urlencoded'
        ? { form, contentType: 'application/x-www-form-urlencoded' }
        : hasBody
          ? { body: JSON.stringify(body, null, 2), contentType: 'application/json' }
          : {}),
  };
  return { req, problems, bodyObj: hasBody ? body : undefined };
}

function RefInput({ f, value, onChange }: { f: FieldSpec; value: string; onChange: (v: string) => void }) {
  const entities = useConsole((s) => s.entities);
  const list = f.ref ? entitiesOf(entities, f.ref) : [];
  const options = [
    ...list.map((e) => ({ value: e.id, label: `${e.label} — ${e.id.slice(0, 18)}…`, group: `Known ${ENTITY_LABEL[e.kind].toLowerCase()}s` })),
    ...(f.allowIndicator ? SYSTEM_BALANCES.map((i) => ({ value: i, label: `${i} (indicator)`, group: 'Indicators' })) : []),
  ];
  const known = options.some((o) => o.value === value);
  return (
    <div className="flex flex-col gap-1 sm:flex-row">
      <NativeSelect
        className="sm:w-1/2"
        value={known ? value : ''}
        onChange={onChange}
        placeholder={options.length ? `Pick a ${f.ref ? ENTITY_LABEL[f.ref].toLowerCase() : 'value'}…` : 'Nothing yet — seed or create one'}
        options={options}
      />
      <Input className="font-mono text-xs sm:w-1/2" value={value} onChange={(e) => onChange(e.target.value)} placeholder={f.placeholder ?? 'or paste an id'} />
    </div>
  );
}

function Field({ f, value, onChange, invalid }: { f: FieldSpec; value: Values[string]; onChange: (v: Values[string]) => void; invalid?: boolean }) {
  const id = `fld-${f.in}-${f.name}`;
  const str = typeof value === 'string' ? value : '';
  let control: React.ReactNode;
  switch (f.kind) {
    case 'boolean':
      control = <Switch id={id} checked={value === true} onCheckedChange={(c) => onChange(c)} />;
      break;
    case 'select':
      control = (
        <NativeSelect
          id={id}
          value={str}
          onChange={onChange}
          placeholder={f.required ? 'Choose…' : '(not set)'}
          options={(f.options ?? []).map((o) => ({ value: o.value, label: o.label }))}
        />
      );
      break;
    case 'json':
    case 'textarea':
      control = (
        <Textarea id={id} aria-invalid={invalid} className={cn('min-h-20', f.kind === 'json' && 'font-mono text-xs')} value={str} placeholder={f.placeholder} onChange={(e) => onChange(e.target.value)} />
      );
      break;
    case 'filters':
      control = <FilterBuilder value={str} onChange={onChange} fields={f.filterFields ?? []} />;
      break;
    case 'ref':
      control = <RefInput f={f} value={str} onChange={onChange} />;
      break;
    case 'file':
      control = (
        <div className="space-y-1">
          <Input id={id} type="file" onChange={(e) => onChange(e.target.files?.[0])} />
          {typeof value === 'string' && value && (
            <p className="text-[11px]">
              Using sample file{' '}
              <a className="font-mono underline" href={value} target="_blank" rel="noreferrer">
                {value}
              </a>{' '}
              — pick your own file above to replace it.
            </p>
          )}
          {typeof f.example === 'string' && value !== f.example && (
            <Button type="button" size="xs" variant="outline" onClick={() => onChange(String(f.example))}>
              Use sample {String(f.example).split('/').pop()}
            </Button>
          )}
        </div>
      );
      break;
    default:
      control = (
        <Input
          id={id}
          aria-invalid={invalid}
          type={f.kind === 'number' ? 'text' : 'text'}
          inputMode={f.kind === 'number' ? 'decimal' : undefined}
          className={cn(f.kind === 'datetime' && 'font-mono text-xs')}
          value={str}
          placeholder={f.placeholder ?? (f.kind === 'datetime' ? '2030-01-01T00:00:00Z' : f.kind === 'tags' ? 'a, b, c' : undefined)}
          onChange={(e) => onChange(e.target.value)}
        />
      );
  }
  const selected = f.kind === 'select' ? f.options?.find((o) => o.value === str) : undefined;
  return (
    <div className="space-y-1">
      <Label htmlFor={id} className="flex items-center gap-1.5 text-xs">
        <span className="font-medium">{f.label}</span>
        {f.required ? <span className="text-rose-500" title="required">*</span> : <span className="text-muted-foreground">(optional)</span>}
        <code className="font-mono text-[10px] text-muted-foreground">
          {f.in === 'body' ? f.name : `${f.in}: ${f.name}`}
        </code>
        <HelpTip>
          {f.help}
          {f.example !== undefined && (
            <span className="mt-1 block font-mono opacity-80">e.g. {typeof f.example === 'string' ? f.example : JSON.stringify(f.example)}</span>
          )}
        </HelpTip>
      </Label>
      {control}
      <p className="text-[11px] leading-snug text-muted-foreground">{selected?.help ?? f.help}</p>
    </div>
  );
}

/**
 * A friendly form for one endpoint, driven by an EndpointSpec. Shows required markers, help,
 * "Fill example", "Explain this request", and lets you send invalid input on purpose.
 * Render with `key={spec.id}` so switching endpoints starts from a clean form.
 */
export function EndpointForm({ spec, onResult }: { spec: EndpointSpec; onResult?: (r: ApiResult) => void }) {
  const vars = useConsole((s) => s.vars);
  const globalCred = useConsole((s) => s.credential);
  const initial = React.useCallback(
    () => Object.fromEntries(spec.fields.map((f) => [f.name, toFormValue(f, f.default)])) as Values,
    [spec],
  );
  const [values, setValues] = React.useState<Values>(initial);
  const [credential, setCredential] = React.useState<Credential>(spec.credential ?? globalCred);
  const [sendAnyway, setSendAnyway] = React.useState(false);
  const [showAdvanced, setShowAdvanced] = React.useState(false);
  const [explain, setExplain] = React.useState(false);
  const [confirm, setConfirm] = React.useState(false);
  const [busy, setBusy] = React.useState(false);
  const [result, setResult] = React.useState<ApiResult>();
  const [rawMode, setRawMode] = React.useState(false);
  const [rawBody, setRawBody] = React.useState('');

  const { req, problems } = buildRequest(spec, values, credential, vars);
  const finalReq: ApiRequest = rawMode && req.body !== undefined ? { ...req, body: rawBody } : req;
  const blocked = problems.length > 0 && !sendAnyway;

  function fillExample() {
    // {{$unique}} gives a fresh value on every click (unique references, account numbers, …).
    const exVars = { ...vars, $unique: String(Date.now()) };
    const entities = useConsole.getState().entities;
    setValues((v) => ({
      ...v,
      ...Object.fromEntries(
        spec.fields
          .filter((f) => f.example !== undefined)
          .map((f) => {
            let value = resolveExample(f.example!, exVars);
            // Seed variable not set? Fall back to the newest known record of the right kind.
            if (f.kind === 'ref' && f.ref && typeof value === 'string' && value.includes('{{')) {
              value = entitiesOf(entities, f.ref)[0]?.id ?? value;
            }
            return [f.name, toFormValue(f, value)];
          }),
      ),
    }));
    setShowAdvanced(true);
  }

  async function doSend() {
    setConfirm(false);
    setBusy(true);
    const r = await send(finalReq);
    setBusy(false);
    setResult(r);
    onResult?.(r);
  }

  const basic = spec.fields.filter((f) => !f.advanced);
  const advanced = spec.fields.filter((f) => f.advanced);

  return (
    <div className="space-y-4">
      <div className="space-y-1">
        <div className="flex flex-wrap items-center gap-2">
          <MethodBadge method={spec.method} />
          <code className="font-mono text-sm">{spec.path}</code>
          {spec.successStatus && <span className="text-xs text-muted-foreground">→ {spec.successStatus} on success</span>}
        </div>
        {spec.exampleOutcome && (
          <p className="rounded-md border border-amber-500/40 bg-amber-500/10 px-2 py-1 text-xs text-amber-800 dark:text-amber-200">
            <span className="font-medium">Fill example is meant to fail:</span> {spec.exampleOutcome.status}{' '}
            <code className="font-mono">{spec.exampleOutcome.code}</code> — {spec.exampleOutcome.why}
          </p>
        )}
        <p className="text-sm">{spec.summary}</p>
        {spec.details && <RichText text={spec.details} className="text-sm text-muted-foreground" />}
        {spec.tips && spec.tips.length > 0 && (
          <ul className="list-inside list-disc text-xs text-muted-foreground">
            {spec.tips.map((t, i) => (
              <li key={i}>{t}</li>
            ))}
          </ul>
        )}
      </div>

      <div className="flex flex-wrap gap-2">
        <Button size="sm" variant="outline" onClick={fillExample}>
          <Sparkles /> Fill example
        </Button>
        <Button size="sm" variant="ghost" onClick={() => setValues(Object.fromEntries(spec.fields.map((f) => [f.name, undefined])))}>
          <Eraser /> Clear
        </Button>
        <Button size="sm" variant="ghost" onClick={() => setExplain(true)}>
          <Eye /> Explain this request
        </Button>
        {req.body !== undefined && (
          <Button
            size="sm"
            variant={rawMode ? 'secondary' : 'ghost'}
            onClick={() => {
              if (!rawMode) setRawBody(req.body ?? '');
              setRawMode(!rawMode);
            }}
          >
            <Braces /> {rawMode ? 'Back to form' : 'Edit raw JSON'}
          </Button>
        )}
      </div>

      {rawMode ? (
        <div className="space-y-1">
          <Label className="text-xs">Raw JSON body — anything goes (malformed JSON is a valid test too)</Label>
          <Textarea className="min-h-48 font-mono text-xs" value={rawBody} onChange={(e) => setRawBody(e.target.value)} />
        </div>
      ) : (
        <div className="grid gap-4 md:grid-cols-2">
          {basic.map((f) => (
            <div key={f.name} className={cn((f.kind === 'json' || f.kind === 'textarea' || f.kind === 'ref' || f.kind === 'filters') && 'md:col-span-2')}>
              <Field f={f} value={values[f.name]} onChange={(v) => setValues((s) => ({ ...s, [f.name]: v }))} invalid={sendAnyway ? false : problems.some((p) => p.startsWith(f.label))} />
            </div>
          ))}
          {advanced.length > 0 && (
            <div className="md:col-span-2">
              <Button size="xs" variant="ghost" onClick={() => setShowAdvanced(!showAdvanced)}>
                <ChevronDown className={cn('transition-transform', showAdvanced && 'rotate-180')} />
                {showAdvanced ? 'Hide' : 'Show'} {advanced.length} more option{advanced.length > 1 ? 's' : ''}
              </Button>
            </div>
          )}
          {showAdvanced &&
            advanced.map((f) => (
              <div key={f.name} className={cn((f.kind === 'json' || f.kind === 'textarea' || f.kind === 'ref' || f.kind === 'filters') && 'md:col-span-2')}>
                <Field f={f} value={values[f.name]} onChange={(v) => setValues((s) => ({ ...s, [f.name]: v }))} />
              </div>
            ))}
        </div>
      )}

      <div className="flex flex-col gap-3 rounded-lg border bg-muted/30 p-3 sm:flex-row sm:items-end">
        <div className="flex-1 space-y-1">
          <Label className="flex items-center gap-1.5 text-xs">
            Send as <HelpTip>{CREDENTIAL_INFO[credential].help}</HelpTip>
          </Label>
          <NativeSelect value={credential} onChange={(v) => setCredential(v as Credential)} options={CREDENTIAL_OPTIONS} />
        </div>
        <label className="flex items-center gap-2 text-xs">
          <Switch checked={sendAnyway} onCheckedChange={setSendAnyway} />
          <span>
            Send anyway
            <span className="block text-muted-foreground">skip form checks to test validation errors</span>
          </span>
        </label>
        <Button onClick={() => (spec.destructive ? setConfirm(true) : doSend())} disabled={busy || blocked} className="sm:w-32">
          {busy ? <Loader2 className="animate-spin" /> : <Send />} Send
        </Button>
      </div>
      {problems.length > 0 && !sendAnyway && (
        <p className="text-xs text-amber-700 dark:text-amber-300">
          {problems.join(' · ')} — fill them in, or turn on <span className="font-medium">Send anyway</span> to see how the backend rejects it.
        </p>
      )}

      {result && spec.exampleOutcome && isExpectedOutcome(result, spec.exampleOutcome) && (
        <p className="flex items-center gap-1.5 text-sm text-emerald-700 dark:text-emerald-400" data-testid="expected-outcome">
          <CheckCircle2 className="size-4 shrink-0" /> Expected — this is the error the example demonstrates, so nothing is broken.
        </p>
      )}
      <ResponseView result={result} />

      <Dialog open={explain} onOpenChange={setExplain}>
        <DialogContent className="sm:max-w-2xl">
          <DialogHeader>
            <DialogTitle>What this request does</DialogTitle>
            <DialogDescription>{spec.summary}</DialogDescription>
          </DialogHeader>
          <div className="space-y-3 text-sm">
            <div className="flex items-center gap-2">
              <MethodBadge method={finalReq.method} />
              <code className="font-mono text-xs break-all">{resolve(finalReq.path, vars)}</code>
            </div>
            <p>
              <span className="font-medium">Header added by the console: </span>
              {CREDENTIAL_INFO[credential].help}
            </p>
            {finalReq.body !== undefined && (
              <>
                <p className="font-medium">JSON body</p>
                <JsonView value={resolve(finalReq.body, vars)} maxHeight={240} />
                <ul className="space-y-1 text-xs">
                  {spec.fields
                    .filter((f) => f.in === 'body' && values[f.name] !== undefined && values[f.name] !== '')
                    .map((f) => (
                      <li key={f.name}>
                        <code className="font-mono">{f.name}</code> — {f.help}
                      </li>
                    ))}
                </ul>
              </>
            )}
            {finalReq.form && <JsonView value={finalReq.form.map((p) => ({ [p.key]: p.type === 'file' ? `file: ${p.file?.name ?? p.src}` : p.value }))} />}
          </div>
        </DialogContent>
      </Dialog>

      <Dialog open={confirm} onOpenChange={setConfirm}>
        <DialogContent>
          <DialogHeader>
            <DialogTitle>Are you sure?</DialogTitle>
            <DialogDescription>
              {spec.title} changes data and cannot be undone from the console. It only affects your local test backend.
            </DialogDescription>
          </DialogHeader>
          <DialogFooter>
            <Button variant="outline" onClick={() => setConfirm(false)}>
              Cancel
            </Button>
            <Button variant="destructive" onClick={doSend}>
              Yes, send it
            </Button>
          </DialogFooter>
        </DialogContent>
      </Dialog>
    </div>
  );
}

function resolveExample(v: FieldValue, vars: Record<string, string>): FieldValue {
  if (typeof v === 'string') return resolve(v, vars);
  if (Array.isArray(v)) return v.map((x) => (typeof x === 'string' ? resolve(x, vars) : x)) as FieldValue;
  if (v && typeof v === 'object') return JSON.parse(resolve(JSON.stringify(v), vars));
  return v;
}
