import { notFound } from 'next/navigation';
import { TUTORIALS, tutorialBySlug } from '@/content/tutorials';
import { TutorialRunner } from '@/components/learn/TutorialRunner';

export const dynamicParams = false;

export function generateStaticParams() {
  return TUTORIALS.map((t) => ({ slug: t.slug }));
}

export default async function Page({ params }: PageProps<'/learn/[slug]'>) {
  const { slug } = await params;
  if (!tutorialBySlug[slug]) notFound();
  return <TutorialRunner slug={slug} />;
}
