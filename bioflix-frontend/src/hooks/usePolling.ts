import { useCallback, useEffect, useRef, useState, type DependencyList } from 'react';
import { isApiError } from '../api/client';

export interface PollingOptions<T> {
  intervalMs: number;
  /** Stop polling once this returns true. */
  stopWhen?: (data: T) => boolean;
  /** Keep polling on 404 (e.g. the payment doesn't exist until booking.created has been consumed). */
  retryOn404?: boolean;
  /** Give up after this many ms (0 = never). */
  timeoutMs?: number;
  enabled?: boolean;
}

export interface PollingState<T> {
  data: T | undefined;
  error: unknown;
  /** True while waiting for the first result or still polling. */
  polling: boolean;
  timedOut: boolean;
  /** Restart polling (e.g. after a user action changed the state). */
  restart: () => void;
}

/**
 * Polls an endpoint. Used because the system is event-driven: after a booking is created the payment,
 * confirmation and tickets appear a moment later via RabbitMQ.
 */
export function usePolling<T>(
  fetcher: (signal: AbortSignal) => Promise<T>,
  options: PollingOptions<T>,
  deps: DependencyList,
): PollingState<T> {
  const { intervalMs, retryOn404 = false, timeoutMs = 0, enabled = true } = options;
  const [data, setData] = useState<T | undefined>(undefined);
  const [error, setError] = useState<unknown>(null);
  const [polling, setPolling] = useState(enabled);
  const [timedOut, setTimedOut] = useState(false);
  const [runKey, setRunKey] = useState(0);

  const fetcherRef = useRef(fetcher);
  fetcherRef.current = fetcher;
  const stopWhenRef = useRef(options.stopWhen);
  stopWhenRef.current = options.stopWhen;

  useEffect(() => {
    if (!enabled) {
      setPolling(false);
      return;
    }
    const controller = new AbortController();
    const started = Date.now();
    let timer: ReturnType<typeof setTimeout> | undefined;
    setPolling(true);
    setTimedOut(false);

    const tick = async () => {
      let keepGoing = true;
      try {
        const result = await fetcherRef.current(controller.signal);
        if (controller.signal.aborted) return;
        setData(result);
        setError(null);
        if (stopWhenRef.current?.(result)) keepGoing = false;
      } catch (e) {
        if (controller.signal.aborted) return;
        if (!(retryOn404 && isApiError(e, 404))) {
          setError(e);
          keepGoing = false;
        }
      }
      if (keepGoing && timeoutMs > 0 && Date.now() - started > timeoutMs) {
        setTimedOut(true);
        keepGoing = false;
      }
      if (keepGoing) timer = setTimeout(tick, intervalMs);
      else setPolling(false);
    };
    void tick();

    return () => {
      controller.abort();
      if (timer) clearTimeout(timer);
    };
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [...deps, enabled, intervalMs, retryOn404, timeoutMs, runKey]);

  const restart = useCallback(() => setRunKey((k) => k + 1), []);
  return { data, error, polling, timedOut, restart };
}
