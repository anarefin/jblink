import {
  BookOpen, Rocket, Library, Users, Wallet, ArrowLeftRight, Hand, Layers, BellRing, Landmark, Tags,
  KeyRound, Webhook, Scale, Search, ShieldCheck, Terminal, FlaskConical, GraduationCap, Database,
  Activity, Settings, History, GitBranch, type LucideIcon,
} from 'lucide-react';

/** Icon names usable in FeatureSpec.icon. Add here if you need another lucide icon. */
export const ICONS: Record<string, LucideIcon> = {
  BookOpen, Rocket, Library, Users, Wallet, ArrowLeftRight, Hand, Layers, BellRing, Landmark, Tags,
  KeyRound, Webhook, Scale, Search, ShieldCheck, Terminal, FlaskConical, GraduationCap, Database,
  Activity, Settings, History, GitBranch,
};

export function iconFor(name: string): LucideIcon {
  return ICONS[name] ?? BookOpen;
}

/** Renders a FeatureSpec icon by name (a lookup, not a component created during render). */
export function FeatureIcon({ name, className }: { name: string; className?: string }) {
  const Icon = ICONS[name] ?? BookOpen;
  return <Icon className={className} />;
}
