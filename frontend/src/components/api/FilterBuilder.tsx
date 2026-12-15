'use client';

import * as React from 'react';
import { Plus, Trash2 } from 'lucide-react';
import { Button } from '@/components/ui/button';
import { Input } from '@/components/ui/input';
import { NativeSelect } from './bits';

/** Operators supported by Jblink's FilterRequest (src/main/java/com/jblink/ledger/common/filter/FilterOperator.java). */
export const FILTER_OPERATORS = [
  { value: 'eq', label: 'equals (eq)' },
  { value: 'ne', label: 'not equal (ne)' },
  { value: 'gt', label: 'greater than (gt)' },
  { value: 'gte', label: '≥ (gte)' },
  { value: 'lt', label: 'less than (lt)' },
  { value: 'lte', label: '≤ (lte)' },
  { value: 'in', label: 'one of (in) — comma list' },
  { value: 'between', label: 'between — two values: a, b' },
  { value: 'like', label: 'like — % wildcard, case-sensitive' },
  { value: 'ilike', label: 'ilike — % wildcard, any case' },
  { value: 'isnull', label: 'is empty (isnull)' },
  { value: 'isnotnull', label: 'is set (isnotnull)' },
];

interface Row {
  field: string;
  operator: string;
  value: string;
}

function parseValue(v: string): unknown {
  if (v === 'true') return true;
  if (v === 'false') return false;
  if (v.trim() !== '' && !Number.isNaN(Number(v)) && !/^0\d/.test(v)) return Number(v);
  return v;
}

/** Rows → the JSON string the form stores for a `filters` field. */
export function rowsToJson(rows: Row[]): string {
  const filters = rows
    .filter((r) => r.field)
    .map((r) => {
      if (r.operator === 'isnull' || r.operator === 'isnotnull') return { field: r.field, operator: r.operator };
      if (r.operator === 'in' || r.operator === 'between')
        return { field: r.field, operator: r.operator, values: r.value.split(',').map((x) => parseValue(x.trim())) };
      return { field: r.field, operator: r.operator, value: parseValue(r.value) };
    });
  return JSON.stringify(filters);
}

function jsonToRows(json: string): Row[] {
  try {
    const arr = JSON.parse(json) as { field?: string; operator?: string; value?: unknown; values?: unknown[] }[];
    if (!Array.isArray(arr)) return [];
    return arr.map((f) => ({
      field: f.field ?? '',
      operator: f.operator ?? 'eq',
      value: f.values ? f.values.join(', ') : f.value === undefined ? '' : String(f.value),
    }));
  } catch {
    return [];
  }
}

export function FilterBuilder({ value, onChange, fields }: { value: string; onChange: (json: string) => void; fields: string[] }) {
  const rows = jsonToRows(value || '[]');
  const update = (next: Row[]) => onChange(rowsToJson(next));
  return (
    <div className="space-y-1.5 rounded-lg border p-2">
      {rows.length === 0 && <p className="text-xs text-muted-foreground">No filters — every row matches. Add one below.</p>}
      {rows.map((r, i) => (
        <div key={i} className="flex flex-col gap-1 sm:flex-row">
          <Input
            list={`filter-fields-${fields.join('-')}`}
            className="h-7 font-mono text-xs sm:w-1/3"
            value={r.field}
            placeholder="field (e.g. name)"
            onChange={(e) => update(rows.map((x, j) => (j === i ? { ...x, field: e.target.value } : x)))}
          />
          <NativeSelect
            className="h-7 text-xs sm:w-1/3"
            value={r.operator}
            onChange={(v) => update(rows.map((x, j) => (j === i ? { ...x, operator: v } : x)))}
            options={FILTER_OPERATORS}
          />
          <Input
            className="h-7 font-mono text-xs sm:w-1/3"
            value={r.value}
            disabled={r.operator === 'isnull' || r.operator === 'isnotnull'}
            placeholder={r.operator === 'in' || r.operator === 'between' ? 'a, b' : 'value'}
            onChange={(e) => update(rows.map((x, j) => (j === i ? { ...x, value: e.target.value } : x)))}
          />
          <Button size="icon-sm" variant="ghost" aria-label="Remove filter" onClick={() => update(rows.filter((_, j) => j !== i))}>
            <Trash2 />
          </Button>
        </div>
      ))}
      <datalist id={`filter-fields-${fields.join('-')}`}>
        {fields.map((f) => (
          <option key={f} value={f} />
        ))}
      </datalist>
      <Button size="xs" variant="outline" onClick={() => update([...rows, { field: fields[0] ?? '', operator: 'eq', value: '' }])}>
        <Plus /> Add filter
      </Button>
    </div>
  );
}
