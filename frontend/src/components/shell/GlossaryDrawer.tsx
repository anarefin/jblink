'use client';

import * as React from 'react';
import { useConsole } from '@/lib/store';
import { GLOSSARY } from '@/content/glossary';
import { Sheet, SheetContent, SheetDescription, SheetHeader, SheetTitle } from '@/components/ui/sheet';
import { Input } from '@/components/ui/input';
import { RichText } from '@/components/api/bits';

export function GlossaryList({ filter = '' }: { filter?: string }) {
  const q = filter.toLowerCase();
  const terms = GLOSSARY.filter((t) => !q || t.term.toLowerCase().includes(q) || t.short.toLowerCase().includes(q)).sort((a, b) =>
    a.term.localeCompare(b.term),
  );
  return (
    <dl className="space-y-4">
      {terms.map((t) => (
        <div key={t.id} id={t.id} className="scroll-mt-20">
          <dt className="font-semibold">{t.term}</dt>
          <dd className="space-y-1.5 text-sm text-muted-foreground">
            <p>{t.short}</p>
            {t.long && <RichText text={t.long} />}
            {t.example && <pre className="overflow-x-auto rounded bg-muted p-2 font-mono text-xs text-foreground">{t.example}</pre>}
          </dd>
        </div>
      ))}
      {terms.length === 0 && <p className="text-sm text-muted-foreground">No matching term.</p>}
    </dl>
  );
}

export function GlossaryDrawer() {
  const open = useConsole((s) => s.glossaryOpen);
  const setOpen = useConsole((s) => s.setGlossaryOpen);
  const [q, setQ] = React.useState('');
  return (
    <Sheet open={open} onOpenChange={setOpen}>
      <SheetContent side="right" className="w-full overflow-y-auto sm:max-w-md">
        <SheetHeader>
          <SheetTitle>Glossary</SheetTitle>
          <SheetDescription>Ledger words in plain English.</SheetDescription>
        </SheetHeader>
        <div className="space-y-4 px-4 pb-6">
          <Input placeholder="Search terms…" value={q} onChange={(e) => setQ(e.target.value)} autoFocus />
          <GlossaryList filter={q} />
        </div>
      </SheetContent>
    </Sheet>
  );
}
