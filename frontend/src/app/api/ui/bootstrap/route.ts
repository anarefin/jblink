import { connection } from 'next/server';
import { backend, defaultTenant } from '@/lib/server/backend';

/**
 * One call that tells the UI everything it needs to start: is the backend up and ready, which
 * tenant is the default one.
 */

async function probe(path: string, init?: RequestInit) {
  try {
    const r = await fetch(`${backend.url}${path}`, { cache: 'no-store', signal: AbortSignal.timeout(4000), ...init });
    return r;
  } catch {
    return undefined;
  }
}

export async function GET() {
  await connection(); // always run per request — never prerender
  const checkedAt = new Date().toISOString();
  const health = await probe('/health');
  const backendUp = !!health;
  if (!backendUp) {
    return Response.json({ backendUp, ready: false, apiUrl: backend.publicUrl, checkedAt, error: `Cannot reach ${backend.url}` });
  }
  const ready = (await probe('/actuator/health/readiness'))?.ok ?? false;
  try {
    const t = await defaultTenant(true);
    return Response.json({
      backendUp,
      ready,
      tenantId: t.id,
      tenantName: t.name,
      apiUrl: backend.publicUrl,
      checkedAt,
    });
  } catch (e) {
    return Response.json({ backendUp, ready, apiUrl: backend.publicUrl, checkedAt, error: (e as Error).message });
  }
}
