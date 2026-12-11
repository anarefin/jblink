'use client';

import * as React from 'react';
import Link from 'next/link';
import { usePathname } from 'next/navigation';
import { ThemeProvider, useTheme } from 'next-themes';
import {
  Activity,
  BookA,
  Command as CommandIcon,
  Database,
  FlaskConical,
  GraduationCap,
  Menu,
  Moon,
  Rocket,
  RotateCcw,
  Settings,
  Sprout,
  Sun,
  Terminal,
} from 'lucide-react';
import { TooltipProvider } from '@/components/ui/tooltip';
import { Toaster } from '@/components/ui/sonner';
import { Button } from '@/components/ui/button';
import { Sheet, SheetContent, SheetHeader, SheetTitle } from '@/components/ui/sheet';
import { Dialog, DialogContent, DialogDescription, DialogFooter, DialogHeader, DialogTitle } from '@/components/ui/dialog';
import { FEATURES, GROUP_ORDER } from '@/features/registry';
import { FeatureIcon } from '@/components/icons';
import { useConsole, type Bootstrap } from '@/lib/store';
import type { Credential } from '@/lib/types';
import { CREDENTIAL_INFO, HelpTip, NativeSelect } from '@/components/api/bits';
import { SeedDialog } from './SeedDialog';
import { Inspector } from './Inspector';
import { GlossaryDrawer } from './GlossaryDrawer';
import { CommandPalette } from './CommandPalette';
import { BackendDown } from './BackendDown';
import { cn } from '@/lib/utils';

export function Providers({ children }: { children: React.ReactNode }) {
  return (
    <ThemeProvider attribute="class" defaultTheme="system" enableSystem disableTransitionOnChange>
      <TooltipProvider delay={200}>
        {children}
        <Toaster richColors position="bottom-right" />
      </TooltipProvider>
    </ThemeProvider>
  );
}

/** Polls /api/ui/bootstrap so the health dot and tenant badge stay current. */
function useBootstrap() {
  const setBootstrap = useConsole((s) => s.setBootstrap);
  React.useEffect(() => {
    let alive = true;
    const tick = async () => {
      try {
        const b = (await (await fetch('/api/ui/bootstrap', { cache: 'no-store' })).json()) as Bootstrap;
        if (alive) setBootstrap(b);
      } catch {
        if (alive) setBootstrap({ backendUp: false, ready: false, apiUrl: '', checkedAt: new Date().toISOString(), error: 'UI server unreachable' });
      }
    };
    tick();
    const id = setInterval(tick, 15_000);
    return () => {
      alive = false;
      clearInterval(id);
    };
  }, [setBootstrap]);
}

/** Avoid hydration mismatches for state that lives in localStorage. */
const noopSubscribe = () => () => {};
export function useHydrated() {
  return React.useSyncExternalStore(noopSubscribe, () => true, () => false);
}

const TOP_LINKS = [
  { href: '/', label: 'Getting started', icon: Rocket },
  { href: '/learn', label: 'Learn by doing', icon: GraduationCap },
  { href: '/scenarios', label: 'All test scenarios', icon: FlaskConical },
  { href: '/console', label: 'Request console', icon: Terminal },
  { href: '/data', label: 'My test data', icon: Database },
];

function NavLink({ href, label, icon, onClick }: { href: string; label: string; icon: React.ReactNode; onClick?: () => void }) {
  const path = usePathname();
  const active = href === '/' ? path === '/' : path === href || path.startsWith(href + '/');
  return (
    <Link
      href={href}
      onClick={onClick}
      className={cn('flex items-center gap-2 rounded-lg px-2 py-1.5 text-sm hover:bg-muted', active && 'bg-muted font-medium text-foreground')}
    >
      <span className="text-muted-foreground [&_svg]:size-4">{icon}</span>
      {label}
    </Link>
  );
}

function SidebarNav({ onNavigate }: { onNavigate?: () => void }) {
  return (
    <nav className="space-y-4 p-3" aria-label="Main">
      <div className="space-y-0.5">
        {TOP_LINKS.map((l) => (
          <NavLink key={l.href} href={l.href} label={l.label} icon={<l.icon />} onClick={onNavigate} />
        ))}
      </div>
      {GROUP_ORDER.map((g) => {
        const items = FEATURES.filter((f) => f.group === g);
        if (!items.length) return null;
        return (
          <div key={g} className="space-y-0.5">
            <p className="px-2 text-[11px] font-semibold tracking-wide text-muted-foreground uppercase">{g}</p>
            {items.map((f) => (
              <NavLink key={f.slug} href={`/${f.slug}`} label={f.title} icon={<FeatureIcon name={f.icon} />} onClick={onNavigate} />
            ))}
          </div>
        );
      })}
      <div className="space-y-0.5">
        <p className="px-2 text-[11px] font-semibold tracking-wide text-muted-foreground uppercase">Help</p>
        <NavLink href="/glossary" label="Glossary" icon={<BookA />} onClick={onNavigate} />
        <NavLink href="/settings" label="Settings & curl" icon={<Settings />} onClick={onNavigate} />
      </div>
    </nav>
  );
}

function HealthBadge() {
  const b = useConsole((s) => s.bootstrap);
  const tone = !b ? 'bg-muted-foreground' : !b.backendUp ? 'bg-rose-500' : !b.ready || b.error ? 'bg-amber-500' : 'bg-emerald-500';
  const label = !b ? 'Checking…' : !b.backendUp ? 'Backend down' : !b.ready ? 'Starting…' : b.error ? 'Tenant missing' : 'Backend up';
  return (
    <Link href="/" className="flex items-center gap-2 rounded-lg border px-2 py-1 text-xs hover:bg-muted" title={b?.error ?? `Tenant ${b?.tenantId ?? ''}`}>
      <span className={cn('size-2 rounded-full', tone, b?.backendUp && b.ready && !b.error && 'animate-pulse')} />
      <span className="hidden sm:inline">{label}</span>
      {b?.tenantId && <span className="hidden font-mono text-muted-foreground lg:inline">{b.tenantName}</span>}
    </Link>
  );
}

function CredentialSwitcher() {
  const hydrated = useHydrated();
  const credential = useConsole((s) => s.credential);
  const setCredential = useConsole((s) => s.setCredential);
  const apiKeyLabel = useConsole((s) => s.apiKeyLabel);
  const options = (Object.keys(CREDENTIAL_INFO) as Credential[]).map((c) => ({
    value: c,
    label: c === 'apikey' && apiKeyLabel ? `API key: ${apiKeyLabel}` : CREDENTIAL_INFO[c].label,
  }));
  return (
    <div className="flex items-center gap-1.5">
      <NativeSelect
        aria-label="Default credential"
        className="h-8 w-32 text-xs sm:w-52"
        value={hydrated ? credential : 'master'}
        onChange={(v) => setCredential(v as Credential)}
        options={options}
      />
      <HelpTip>
        <span className="block font-medium">Default credential for new requests.</span>
        {CREDENTIAL_INFO[hydrated ? credential : 'master'].help} Each form can override it in its “Send as” box. Scenarios always use the
        credential they were designed for.
      </HelpTip>
    </div>
  );
}

function ThemeToggle() {
  const { resolvedTheme, setTheme } = useTheme();
  return (
    <Button variant="ghost" size="icon-sm" aria-label="Toggle dark mode" onClick={() => setTheme(resolvedTheme === 'dark' ? 'light' : 'dark')}>
      <Sun className="hidden dark:block" />
      <Moon className="dark:hidden" />
    </Button>
  );
}

function ResetButton() {
  const reset = useConsole((s) => s.reset);
  const [open, setOpen] = React.useState(false);
  return (
    <>
      <Button variant="ghost" size="sm" onClick={() => setOpen(true)} title="Forget seeded ids and scenario results">
        <RotateCcw /> <span className="hidden xl:inline">Reset</span>
      </Button>
      <Dialog open={open} onOpenChange={setOpen}>
        <DialogContent>
          <DialogHeader>
            <DialogTitle>Reset the console?</DialogTitle>
            <DialogDescription>
              This forgets the ids, variables and scenario results stored in your browser. Nothing is deleted on the backend — the next seed simply
              creates fresh records with a new run suffix.
            </DialogDescription>
          </DialogHeader>
          <DialogFooter>
            <Button variant="outline" onClick={() => setOpen(false)}>
              Cancel
            </Button>
            <Button
              variant="destructive"
              onClick={() => {
                reset();
                setOpen(false);
              }}
            >
              Reset console
            </Button>
          </DialogFooter>
        </DialogContent>
      </Dialog>
    </>
  );
}

export function AppShell({ children }: { children: React.ReactNode }) {
  React.useEffect(() => {
    useConsole.persist.rehydrate();
  }, []);
  useBootstrap();
  const [mobileNav, setMobileNav] = React.useState(false);
  const [seedOpen, setSeedOpen] = React.useState(false);
  const setInspectorOpen = useConsole((s) => s.setInspectorOpen);
  const setGlossaryOpen = useConsole((s) => s.setGlossaryOpen);
  const setPaletteOpen = useConsole((s) => s.setPaletteOpen);
  const activityCount = useConsole((s) => s.activity.length);

  React.useEffect(() => {
    const onKey = (e: KeyboardEvent) => {
      if ((e.metaKey || e.ctrlKey) && e.key.toLowerCase() === 'k') {
        e.preventDefault();
        setPaletteOpen(true);
      }
    };
    const onSeed = () => setSeedOpen(true);
    window.addEventListener('keydown', onKey);
    window.addEventListener('jblink:open-seed', onSeed);
    return () => {
      window.removeEventListener('keydown', onKey);
      window.removeEventListener('jblink:open-seed', onSeed);
    };
  }, [setPaletteOpen]);

  return (
    <div className="flex min-h-screen">
      <aside className="sticky top-0 hidden h-screen w-60 shrink-0 overflow-y-auto border-r bg-sidebar lg:block">
        <Link href="/" className="flex items-center gap-2 border-b px-4 py-3.5">
          <span className="flex size-7 items-center justify-center rounded-lg bg-primary font-mono text-xs font-bold text-primary-foreground">jb</span>
          <span>
            <span className="block text-sm leading-tight font-semibold">Jblink</span>
            <span className="block text-[11px] leading-tight text-muted-foreground">API test console</span>
          </span>
        </Link>
        <SidebarNav />
      </aside>

      <div className="flex min-w-0 flex-1 flex-col">
        <header className="sticky top-0 z-30 flex flex-wrap items-center gap-x-2 gap-y-1.5 border-b bg-background/85 px-3 py-2 backdrop-blur">
          <Button variant="ghost" size="icon-sm" className="lg:hidden" aria-label="Open menu" onClick={() => setMobileNav(true)}>
            <Menu />
          </Button>
          <HealthBadge />
          <CredentialSwitcher />
          <div className="ml-auto flex items-center gap-1">
            <Button variant="outline" size="sm" className="hidden text-muted-foreground md:flex" onClick={() => setPaletteOpen(true)}>
              <CommandIcon /> Jump to… <kbd className="ml-2 rounded border px-1 font-mono text-[10px]">⌘K</kbd>
            </Button>
            <Button size="sm" onClick={() => setSeedOpen(true)}>
              <Sprout /> <span className="hidden sm:inline">Seed demo data</span>
            </Button>
            <span className="hidden sm:contents">
              <ResetButton />
            </span>
            <Button variant="ghost" size="sm" onClick={() => setInspectorOpen(true)} title="Every request this session">
              <Activity /> <span className="hidden xl:inline">Activity</span>
              {activityCount > 0 && <span className="rounded bg-muted px-1 font-mono text-[10px]">{activityCount}</span>}
            </Button>
            <Button variant="ghost" size="icon-sm" className="hidden sm:inline-flex" aria-label="Glossary" onClick={() => setGlossaryOpen(true)}>
              <BookA />
            </Button>
            <ThemeToggle />
          </div>
        </header>
        <BackendDown />
        <main className="flex-1">{children}</main>
      </div>

      <Sheet open={mobileNav} onOpenChange={setMobileNav}>
        <SheetContent side="left" className="w-72 overflow-y-auto p-0">
          <SheetHeader>
            <SheetTitle>Jblink test console</SheetTitle>
          </SheetHeader>
          <SidebarNav onNavigate={() => setMobileNav(false)} />
        </SheetContent>
      </Sheet>
      <SeedDialog open={seedOpen} onOpenChange={setSeedOpen} />
      <Inspector />
      <GlossaryDrawer />
      <CommandPalette />
    </div>
  );
}
