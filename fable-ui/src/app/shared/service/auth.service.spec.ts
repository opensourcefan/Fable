import {TestBed} from '@angular/core/testing';
import {HttpClient, HttpErrorResponse} from '@angular/common/http';
import {Router} from '@angular/router';
import {firstValueFrom, of, throwError} from 'rxjs';
import {afterEach, beforeEach, describe, expect, it, vi} from 'vitest';
import {AuthService} from './auth.service';
import {PostLoginInitializerService} from '../../core/services/post-login-initializer.service';

describe('AuthService token storage', () => {
  beforeEach(() => {
    localStorage.clear();
    sessionStorage.clear();

    TestBed.configureTestingModule({
      providers: [
        AuthService,
        {provide: HttpClient, useValue: {post: vi.fn(), get: vi.fn()}},
        {provide: Router, useValue: {navigate: vi.fn().mockResolvedValue(true)}},
        {provide: PostLoginInitializerService, useValue: {initialize: vi.fn().mockReturnValue(of(void 0))}}
      ]
    });
  });

  afterEach(() => {
    localStorage.clear();
    sessionStorage.clear();
  });

  it('stores and exposes token expiry and default-password metadata', () => {
    const service = TestBed.inject(AuthService);

    service.saveInternalTokens({
      accessToken: 'access-token',
      refreshToken: 'refresh-token',
      expires: 123456,
      isDefaultPassword: true
    });

    expect(service.getInternalAccessToken()).toBe('access-token');
    expect(service.getInternalRefreshToken()).toBe('refresh-token');
    expect(service.getInternalAccessTokenExpiry()).toBe(123456);
    expect(service.getInternalDefaultPassword()).toBe(true);
  });

  it('clears stale persisted auth state during startup hydration', () => {
    localStorage.setItem('accessToken_Internal', 'stale-access-token');
    localStorage.setItem('refreshToken_Internal', 'stale-refresh-token');

    const service = TestBed.inject(AuthService);

    expect(service.getInternalAccessToken()).toBeNull();
    expect(service.getInternalRefreshToken()).toBeNull();
    expect(service.getInternalAccessTokenExpiry()).toBeNull();
    expect(service.getInternalDefaultPassword()).toBeNull();
  });

  it('reports when a stored internal access token is still valid', () => {
    const service = TestBed.inject(AuthService);

    service.saveInternalTokens({
      accessToken: 'access-token',
      refreshToken: 'refresh-token',
      expires: Date.now() + 60_000,
      isDefaultPassword: false
    });

    expect(service.hasValidInternalAccessToken()).toBe(true);
  });

  it('adopts rotated tokens written by another tab instead of failing on stale 401 refresh', async () => {
    const httpMock = TestBed.inject(HttpClient) as unknown as {post: ReturnType<typeof vi.fn>};
    const service = TestBed.inject(AuthService);
    const futureExpiry = Date.now() + 600_000;

    service.saveInternalTokens({
      accessToken: 'expired-access',
      refreshToken: 'refresh-r1',
      expires: Date.now() - 1_000,
      isDefaultPassword: false
    });

    httpMock.post.mockImplementation(() => {
      // Simulate another tab rotating R1 -> R2 while this request was in flight
      localStorage.setItem('accessToken_Internal', 'fresh-access-from-tab-a');
      localStorage.setItem('refreshToken_Internal', 'refresh-r2');
      localStorage.setItem('accessToken_Internal_Expires', String(futureExpiry));
      localStorage.setItem('isDefaultPassword_Internal', 'false');
      return throwError(() => new HttpErrorResponse({status: 401}));
    });

    const result = await firstValueFrom(service.internalRefreshToken());

    expect(result.accessToken).toBe('fresh-access-from-tab-a');
    expect(result.refreshToken).toBe('refresh-r2');
    expect(service.getInternalAccessToken()).toBe('fresh-access-from-tab-a');
    expect(service.tokenSubject.value).toBe('fresh-access-from-tab-a');
  });

  it('skips HTTP refresh when another tab rotated tokens while waiting on Web Locks', async () => {
    const httpMock = TestBed.inject(HttpClient) as unknown as {post: ReturnType<typeof vi.fn>};
    const service = TestBed.inject(AuthService);
    const futureExpiry = Date.now() + 600_000;

    service.saveInternalTokens({
      accessToken: 'expired-access',
      refreshToken: 'refresh-r1',
      expires: Date.now() - 1_000,
      isDefaultPassword: false
    });

    const originalLocks = (navigator as Navigator & {locks?: unknown}).locks;
    Object.defineProperty(navigator, 'locks', {
      configurable: true,
      value: {
        request: vi.fn((_name: string, cb: () => Promise<void>) => {
          localStorage.setItem('accessToken_Internal', 'locked-fresh-access');
          localStorage.setItem('refreshToken_Internal', 'refresh-r2');
          localStorage.setItem('accessToken_Internal_Expires', String(futureExpiry));
          localStorage.setItem('isDefaultPassword_Internal', 'false');
          return cb();
        })
      }
    });

    try {
      const result = await firstValueFrom(service.internalRefreshToken());
      expect(result.accessToken).toBe('locked-fresh-access');
      expect(result.refreshToken).toBe('refresh-r2');
      expect(httpMock.post).not.toHaveBeenCalled();
    } finally {
      Object.defineProperty(navigator, 'locks', {
        configurable: true,
        value: originalLocks
      });
    }
  });

  it('syncs tokenSubject when another tab updates tokens via storage event', () => {
    const service = TestBed.inject(AuthService);
    const futureExpiry = Date.now() + 600_000;

    localStorage.setItem('accessToken_Internal', 'synced-access');
    localStorage.setItem('refreshToken_Internal', 'synced-refresh');
    localStorage.setItem('accessToken_Internal_Expires', String(futureExpiry));
    localStorage.setItem('isDefaultPassword_Internal', 'false');

    window.dispatchEvent(new StorageEvent('storage', {
      key: 'accessToken_Internal',
      newValue: 'synced-access',
      storageArea: localStorage
    }));

    expect(service.tokenSubject.value).toBe('synced-access');
  });
});