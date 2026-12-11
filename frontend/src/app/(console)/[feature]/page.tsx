import { notFound } from 'next/navigation';
import type { Metadata } from 'next';
import { FEATURES, featureBySlug } from '@/features/registry';
import { FeaturePage } from '@/components/feature/FeaturePage';

export const dynamicParams = false;

export function generateStaticParams() {
  return FEATURES.map((f) => ({ feature: f.slug }));
}

export async function generateMetadata({ params }: PageProps<'/[feature]'>): Promise<Metadata> {
  const { feature } = await params;
  return { title: featureBySlug[feature]?.title ?? 'Not found' };
}

export default async function Page({ params }: PageProps<'/[feature]'>) {
  const { feature } = await params;
  if (!featureBySlug[feature]) notFound();
  return <FeaturePage slug={feature} />;
}
