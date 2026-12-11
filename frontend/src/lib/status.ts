/** Plain-English meaning of HTTP statuses the Jblink API returns. */
export const STATUS_TEXT: Record<number, { title: string; meaning: string }> = {
  0: { title: 'No response', meaning: 'The backend could not be reached. Is it running? (docker compose up)' },
  200: { title: 'OK', meaning: 'The request worked and the response has the result.' },
  201: { title: 'Created', meaning: 'A new record was created. Its id is in the response.' },
  202: { title: 'Accepted', meaning: 'Accepted for background processing. Check back later for the result.' },
  204: { title: 'No content', meaning: 'It worked; there is simply nothing to return.' },
  400: { title: 'Bad request', meaning: 'The request itself is wrong — a missing or invalid field. Fix the input and retry.' },
  401: { title: 'Unauthorized', meaning: 'No valid credential was sent. Check the credential switcher (top bar).' },
  403: { title: 'Forbidden', meaning: 'You are authenticated but not allowed to do this (scope, tenant or feature disabled).' },
  404: { title: 'Not found', meaning: 'The id or route does not exist (or belongs to another tenant).' },
  409: { title: 'Conflict', meaning: 'The request clashes with current state — duplicate, already done, or reused reference.' },
  413: { title: 'Payload too large', meaning: 'The body is bigger than the server accepts.' },
  423: { title: 'Locked', meaning: 'A balance is locked by another in-flight write. Retry after the Retry-After seconds.' },
  429: { title: 'Too many requests', meaning: 'Rate limit hit. Wait for Retry-After seconds, then retry.' },
  500: { title: 'Server error', meaning: 'Something failed inside the backend. Check the ledger container logs.' },
  502: { title: 'Bad gateway', meaning: 'The UI proxy could not talk to the backend.' },
  503: { title: 'Unavailable', meaning: 'A dependency is down or disabled (e.g. search without Typesense), or the queue is full.' },
};

export function statusInfo(status: number) {
  return (
    STATUS_TEXT[status] ?? {
      title: status >= 500 ? 'Server error' : status >= 400 ? 'Client error' : 'Success',
      meaning: '',
    }
  );
}

export function statusTone(status: number): 'ok' | 'warn' | 'error' | 'none' {
  if (status === 0) return 'none';
  if (status < 300) return 'ok';
  if (status < 500) return 'warn';
  return 'error';
}
