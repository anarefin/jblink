/** Liveness of the console itself (used by the Docker HEALTHCHECK). Does not call the backend. */
export function GET() {
  return Response.json({ status: 'UP' });
}
