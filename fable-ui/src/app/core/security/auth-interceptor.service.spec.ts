import {HttpErrorResponse, HttpRequest} from '@angular/common/http';
import {TestBed} from '@angular/core/testing';
import {BehaviorSubject, Subject, throwError} from 'rxjs';
import {describe, expect, it, vi} from 'vitest';
import {API_CONFIG} from '../config/api-config';
import {AuthInterceptorService, isPublicAuthEndpoint} from './auth-interceptor.service';
import {AuthService} from '../../shared/service/auth.service';

describe('isPublicAuthEndpoint', () => {
  const auth = `${API_CONFIG.BASE_URL}/api/v1/auth`;

  it('skips bearer for login/refresh/logout/oidc', () => {
    expect(isPublicAuthEndpoint(`${auth}/login`)).toBe(true);
    expect(isPublicAuthEndpoint(`${auth}/refresh`)).toBe(true);
    expect(isPublicAuthEndpoint(`${auth}/logout`)).toBe(true);
    expect(isPublicAuthEndpoint(`${auth}/remote`)).toBe(true);
    expect(isPublicAuthEndpoint(`${auth}/oidc/state`)).toBe(true);
  });

  it('attaches bearer for admin register', () => {
    expect(isPublicAuthEndpoint(`${auth}/register`)).toBe(false);
  });
});

describe('AuthInterceptorService refresh error handling', () => {
  function runWithRefreshError(refreshError: unknown) {
    const authServiceMock = {
      getInternalAccessToken: vi.fn().mockReturnValue('expired-token'),
      internalRefreshToken: vi.fn().mockReturnValue(throwError(() => refreshError)),
      saveInternalTokens: vi.fn(),
      forceLogout: vi.fn(),
      hasValidInternalAccessToken: vi.fn().mockReturnValue(false),
      isRefreshing: false,
      refreshTokenSubject: new BehaviorSubject<string | null>(null),
    };

    TestBed.configureTestingModule({
      providers: [{provide: AuthService, useValue: authServiceMock}],
    });

    const req = new HttpRequest('GET', `${API_CONFIG.BASE_URL}/api/v1/books`);
    let emittedError: unknown = null;

    TestBed.runInInjectionContext(() => {
      AuthInterceptorService(req, () => throwError(() => new HttpErrorResponse({status: 401}))).subscribe({
        error: err => {
          emittedError = err;
        },
      });
    });

    TestBed.resetTestingModule();
    return {authServiceMock, emittedError};
  }

  it('preserves session without calling forceLogout on transient status 0 / 500 / 503 / 429 refresh failure', () => {
    const {authServiceMock, emittedError} = runWithRefreshError(new HttpErrorResponse({status: 0}));
    expect(authServiceMock.forceLogout).not.toHaveBeenCalled();
    expect(authServiceMock.isRefreshing).toBe(false);
    expect(emittedError).toBeInstanceOf(HttpErrorResponse);

    const serverRestart = runWithRefreshError(new HttpErrorResponse({status: 500}));
    expect(serverRestart.authServiceMock.forceLogout).not.toHaveBeenCalled();

    const second = runWithRefreshError(new HttpErrorResponse({status: 503}));
    expect(second.authServiceMock.forceLogout).not.toHaveBeenCalled();

    const rateLimited = runWithRefreshError(new HttpErrorResponse({status: 429}));
    expect(rateLimited.authServiceMock.forceLogout).not.toHaveBeenCalled();
  });

  it('calls forceLogout on 401 refresh rejection', () => {
    const {authServiceMock} = runWithRefreshError(new HttpErrorResponse({status: 401}));
    expect(authServiceMock.forceLogout).toHaveBeenCalledWith('session_expired');
  });

  it('releases isRefreshing lock when an in-flight 401 refresh request is cancelled/unsubscribed', () => {
    const pendingRefresh$ = new Subject<never>();
    const authServiceMock = {
      getInternalAccessToken: vi.fn().mockReturnValue('expired-token'),
      internalRefreshToken: vi.fn().mockReturnValue(pendingRefresh$.asObservable()),
      saveInternalTokens: vi.fn(),
      forceLogout: vi.fn(),
      hasValidInternalAccessToken: vi.fn().mockReturnValue(false),
      isRefreshing: false,
      refreshTokenSubject: new BehaviorSubject<string | null>(null),
    };

    TestBed.configureTestingModule({
      providers: [{provide: AuthService, useValue: authServiceMock}],
    });

    const req = new HttpRequest('GET', `${API_CONFIG.BASE_URL}/api/v1/books`);
    const sub = TestBed.runInInjectionContext(() =>
      AuthInterceptorService(req, () => throwError(() => new HttpErrorResponse({status: 401}))).subscribe()
    );

    expect(authServiceMock.isRefreshing).toBe(true);
    sub.unsubscribe();
    expect(authServiceMock.isRefreshing).toBe(false);

    TestBed.resetTestingModule();
  });

  it('does not attempt refresh or forceLogout on 401 when user has no access or refresh token', () => {
    const authServiceMock = {
      getInternalAccessToken: vi.fn().mockReturnValue(null),
      getInternalRefreshToken: vi.fn().mockReturnValue(null),
      internalRefreshToken: vi.fn(),
      forceLogout: vi.fn(),
      isRefreshing: false,
      refreshTokenSubject: new BehaviorSubject<string | null>(null),
    };

    TestBed.configureTestingModule({
      providers: [{provide: AuthService, useValue: authServiceMock}],
    });

    const req = new HttpRequest('GET', `${API_CONFIG.BASE_URL}/api/v1/libraries/health`);
    let emittedError: unknown = null;

    TestBed.runInInjectionContext(() => {
      AuthInterceptorService(req, () => throwError(() => new HttpErrorResponse({status: 401}))).subscribe({
        error: err => {
          emittedError = err;
        },
      });
    });

    expect(authServiceMock.internalRefreshToken).not.toHaveBeenCalled();
    expect(authServiceMock.forceLogout).not.toHaveBeenCalled();
    expect(emittedError).toBeInstanceOf(HttpErrorResponse);

    TestBed.resetTestingModule();
  });
});
