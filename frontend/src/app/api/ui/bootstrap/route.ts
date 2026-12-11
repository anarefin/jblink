import { connection } from 'next/server';
import { backend } from '@/lib/server/backend';
import { CertsMissingError, mtlsFetch } from '@/lib/server/mtls';

/**
 * One call that tells the UI everything it needs to start: are the console's certificates in
 * place, and is the backend (reached through Envoy over mTLS) up and ready.
 */

type Probe = { res?: Response; error?: string; certsMissing?: boolean };

async function probe(path: string): Promise<Probe> {
  try {
    return { res: await mtlsFetch(path, { timeoutMs: 4000 }) };
  } catch (e) {
    return { error: (e as Error).message, certsMissing: e instanceof CertsMissingError };
  }
}

export async function GET() {
  await connection(); // always run per request — never prerender
  const checkedAt = new Date().toISOString();
  const base = { apiUrl: backend.publicUrl, checkedAt };
  const health = await probe('/health');
  if (!health.res) {
    return Response.json({
      ...base,
      backendUp: false,
      ready: false,
      certsMissing: !!health.certsMissing,
      error: health.certsMissing ? health.error : `Cannot reach ${backend.url} (Envoy): ${health.error}`,
    });
  }
  const ready = (await probe('/actuator/health/readiness')).res?.ok ?? false;
  return Response.json({ ...base, backendUp: true, ready });
}
