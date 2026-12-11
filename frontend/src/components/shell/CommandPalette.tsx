'use client';

import * as React from 'react';
import { useRouter } from 'next/navigation';
import { useConsole } from '@/lib/store';
import { FEATURES } from '@/features/registry';
import { TUTORIALS } from '@/content/tutorials';
import { allRequests } from '@/lib/runner';
import { featureByFolder } from '@/features/registry';
import { FeatureIcon } from '@/components/icons';
import { CommandDialog, CommandEmpty, CommandGroup, CommandInput, CommandItem, CommandList } from '@/components/ui/command';
import { MethodBadge } from '@/components/api/bits';

/** ⌘K: jump to any page, endpoint, tutorial or scenario. */
export function CommandPalette() {
  const open = useConsole((s) => s.paletteOpen);
  const setOpen = useConsole((s) => s.setPaletteOpen);
  const router = useRouter();
  const go = (href: string) => {
    setOpen(false);
    router.push(href);
  };
  return (
    <CommandDialog open={open} onOpenChange={setOpen} title="Jump to" description="Search pages, endpoints, tutorials and scenarios">
      <CommandInput placeholder="Type a page, endpoint (e.g. POST /transactions) or error code…" />
      <CommandList>
        <CommandEmpty>Nothing found.</CommandEmpty>
        <CommandGroup heading="Pages">
          {[
            ['/', 'Getting started'],
            ['/learn', 'Learn by doing'],
            ['/scenarios', 'All test scenarios'],
            ['/console', 'Request console'],
            ['/data', 'My test data'],
            ['/glossary', 'Glossary'],
            ['/settings', 'Settings & curl'],
          ].map(([href, label]) => (
            <CommandItem key={href} onSelect={() => go(href)}>
              {label}
            </CommandItem>
          ))}
          {FEATURES.map((f) => {
            return (
              <CommandItem key={f.slug} value={`${f.title} ${f.tagline}`} onSelect={() => go(`/${f.slug}`)}>
                <FeatureIcon name={f.icon} /> {f.title}
                <span className="ml-2 truncate text-xs text-muted-foreground">{f.tagline}</span>
              </CommandItem>
            );
          })}
        </CommandGroup>
        <CommandGroup heading="Endpoints">
          {FEATURES.flatMap((f) =>
            f.endpoints.map((e) => (
              <CommandItem key={`${f.slug}-${e.id}`} value={`${e.method} ${e.path} ${e.title}`} onSelect={() => go(`/${f.slug}`)}>
                <MethodBadge method={e.method} /> <span className="font-mono text-xs">{e.path}</span>
                <span className="ml-2 truncate text-xs text-muted-foreground">{e.title}</span>
              </CommandItem>
            )),
          )}
        </CommandGroup>
        <CommandGroup heading="Tutorials">
          {TUTORIALS.map((t) => (
            <CommandItem key={t.slug} value={`tutorial ${t.title}`} onSelect={() => go(`/learn/${t.slug}`)}>
              {t.title}
            </CommandItem>
          ))}
        </CommandGroup>
        <CommandGroup heading="Scenarios">
          {allRequests.map((r) => (
            <CommandItem key={r.id} value={`${r.name} ${r.method} ${r.path}`} onSelect={() => go(`/${featureByFolder[r.folder]?.slug ?? 'scenarios'}`)}>
              <MethodBadge method={r.method} /> <span className="truncate">{r.title}</span>
              {r.expect.code && <span className="ml-auto font-mono text-[10px] text-muted-foreground">{r.expect.code}</span>}
            </CommandItem>
          ))}
        </CommandGroup>
      </CommandList>
    </CommandDialog>
  );
}
