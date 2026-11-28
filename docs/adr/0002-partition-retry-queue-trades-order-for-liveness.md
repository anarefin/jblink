# A poison transaction leaves its partition instead of blocking it

Each partition is strictly FIFO (D-4). A retryable failure is retried inline at most `partition-retry-inline-max` times (3) and then moves to a per-partition retry stream, so later transactions on that partition overtake it. We accept this loss of strict order to keep the partition live, because every funds check still runs under the balance lock and against the version-checked balance. Reordering can therefore change which of two competing debits succeeds, but it can never cause a double spend.
