import { config } from '../config';
import type { ProblemDetail } from './types';

/**
 * Thin fetch wrapper for the BioFlix gateway.
 *
 * How auth works end to end:
 *  - The browser only ever sends `Authorization: Bearer <token>`.
 *  - The gateway strips any X-User-Id / X-User-Role the client sends, asks user-service
 *    (GET /api/v1/auth/validate) who the token belongs to, and sets those headers itself.
 *  - So the frontend never sends identity headers – it just attaches the token.
 */
export class ApiError extends Error {
  readonly status: number;
  readonly title: string;
  readonly detail?: string;
  readonly fieldErrors?: Record<string, string> | string[];

  constructor(status: number, title: string, detail?: string, fieldErrors?: Record<string, string> | string[]) {
    super(detail || title);
    this.name = 'ApiError';
    this.status = status;
    this.title = title;
    this.detail = detail;
    this.fieldErrors = fieldErrors;
  }
}

export function isApiError(e: unknown, status?: number): e is ApiError {
  return e instanceof ApiError && (status === undefined || e.status === status);
}

/**
 * When to attach the token:
 *  - required: fail fast with 401 if not logged in (gateway would answer 401 anyway)
 *  - optional: attach if logged in (public catalog / seat map)
 *  - none:     never attach (dev-token endpoint)
 */
export type AuthRequirement = 'required' | 'optional' | 'none';

export interface RequestOptions {
  method?: 'GET' | 'POST' | 'PUT' | 'PATCH' | 'DELETE';
  body?: unknown;
  headers?: Record<string, string>;
  auth?: AuthRequirement;
  signal?: AbortSignal;
}

type TokenGetter = () => Promise<string | null>;

let tokenGetter: TokenGetter = async () => null;
let unauthorizedHandler: () => void = () => {};

/** Called by the auth provider so the client can fetch a fresh token for every request. */
export function configureApiAuth(getter: TokenGetter, onUnauthorized: () => void) {
  tokenGetter = getter;
  unauthorizedHandler = onUnauthorized;
}

async function buildHeaders(opts: RequestOptions, accept: string): Promise<Headers> {
  const headers = new Headers(opts.headers);
  headers.set('Accept', accept);
  if (opts.body !== undefined) headers.set('Content-Type', 'application/json');

  const auth = opts.auth ?? 'required';
  if (auth !== 'none') {
    let token: string | null = null;
    try {
      token = await tokenGetter();
    } catch {
      token = null;
    }
    if (token) headers.set('Authorization', `Bearer ${token}`);
    else if (auth === 'required') throw new ApiError(401, 'Unauthorized', 'You need to log in first.');
  }
  return headers;
}

async function send(path: string, opts: RequestOptions, accept: string): Promise<Response> {
  const headers = await buildHeaders(opts, accept);
  let response: Response;
  try {
    response = await fetch(`${config.apiBaseUrl}${path}`, {
      method: opts.method ?? 'GET',
      headers,
      body: opts.body !== undefined ? JSON.stringify(opts.body) : undefined,
      signal: opts.signal,
    });
  } catch (e) {
    if (e instanceof DOMException && e.name === 'AbortError') throw e;
    throw new ApiError(0, 'Network error', 'Could not reach the BioFlix gateway. Is it running?');
  }

  if (!response.ok) {
    const error = await toApiError(response);
    // An expired / revoked token: let the auth layer log out. (403 = deleted account, handled by the UI.)
    if (response.status === 401 && headers.has('Authorization')) unauthorizedHandler();
    throw error;
  }
  return response;
}

async function toApiError(response: Response): Promise<ApiError> {
  const fallbackTitle = response.statusText || `HTTP ${response.status}`;
  let text = '';
  try {
    text = await response.text();
  } catch {
    /* ignore */
  }
  if (text) {
    try {
      const problem = JSON.parse(text) as ProblemDetail;
      return new ApiError(
        response.status,
        problem.title || fallbackTitle,
        problem.detail || undefined,
        problem.errors,
      );
    } catch {
      return new ApiError(response.status, fallbackTitle, text.slice(0, 300));
    }
  }
  if (response.status === 503) {
    return new ApiError(503, 'Service unavailable', 'A BioFlix service is not available right now – try again shortly.');
  }
  return new ApiError(response.status, fallbackTitle);
}

/** JSON request. Returns undefined for 204 / empty bodies. */
export async function apiRequest<T>(path: string, opts: RequestOptions = {}): Promise<T> {
  const response = await send(path, opts, 'application/json, application/problem+json');
  if (response.status === 204) return undefined as T;
  const text = await response.text();
  return (text ? JSON.parse(text) : undefined) as T;
}

/** Same as apiRequest but also returns response headers (e.g. Idempotent-Replayed). */
export async function apiRequestWithHeaders<T>(
  path: string,
  opts: RequestOptions = {},
): Promise<{ data: T; headers: Headers; status: number }> {
  const response = await send(path, opts, 'application/json, application/problem+json');
  const text = await response.text();
  return { data: (text ? JSON.parse(text) : undefined) as T, headers: response.headers, status: response.status };
}

/** Binary download with auth (used for ticket QR codes, which need the Bearer token). */
export async function apiBlob(path: string, opts: RequestOptions = {}): Promise<Blob> {
  const response = await send(path, opts, 'image/png, */*');
  return response.blob();
}

export function query(params: Record<string, string | number | undefined | null>): string {
  const search = new URLSearchParams();
  for (const [key, value] of Object.entries(params)) {
    if (value !== undefined && value !== null && value !== '') search.set(key, String(value));
  }
  const s = search.toString();
  return s ? `?${s}` : '';
}
