import { GlossaryList } from '@/components/shell/GlossaryDrawer';

export const metadata = { title: 'Glossary' };

export default function Page() {
  return (
    <div className="mx-auto max-w-3xl space-y-6 p-4 md:p-6">
      <header>
        <h1 className="text-2xl font-semibold tracking-tight">Glossary</h1>
        <p className="text-muted-foreground">Every ledger word used in this console, in plain English. Also available from the book icon in the top bar.</p>
      </header>
      <GlossaryList />
    </div>
  );
}
