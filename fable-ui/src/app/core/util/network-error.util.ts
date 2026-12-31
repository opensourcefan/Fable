import {HttpErrorResponse} from '@angular/common/http';

/**
 * Returns true ONLY for confirmed transient transport or upstream gateway failures
 * (network offline / status 0, or HTTP 502 / 503 / 504).
 *
 * Intentionally returns false for 401/403, other 4xx/500 responses, and generic Error
 * instances so retry interceptors only retry safe transport/gateway failures.
 */
export function isTransientNetworkError(err: unknown): boolean {
  if (!(err instanceof HttpErrorResponse)) {
    return false;
  }
  return err.status === 0 || err.status === 502 || err.status === 503 || err.status === 504;
}

/**
 * Returns true when a token refresh error should preserve the stored session
 * instead of wiping localStorage and forcing logout (offline/status 0, 5xx
 * server/container restart errors, or 429 rate-limit backoff).
 *
 * Fails closed on explicit 401/403 auth rejections and non-HTTP errors.
 */
export function isPreservableRefreshError(err: unknown): boolean {
  if (!(err instanceof HttpErrorResponse)) {
    return false;
  }
  return err.status === 0 || err.status === 429 || (err.status >= 500 && err.status < 600);
}

