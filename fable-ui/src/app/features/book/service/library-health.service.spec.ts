import {beforeEach, describe, expect, it, vi} from 'vitest';
import {TestBed} from '@angular/core/testing';
import {LibraryHealthService} from './library-health.service';
import {HttpClient} from '@angular/common/http';
import {RxStompService} from '../../../shared/websocket/rx-stomp.service';
import {AuthService} from '../../../shared/service/auth.service';
import {BehaviorSubject, of, Subject} from 'rxjs';
import {IMessage} from '@stomp/stompjs';

describe('LibraryHealthService', () => {
  let service: LibraryHealthService;
  let httpGetSpy: ReturnType<typeof vi.fn>;
  let wsSubject: Subject<IMessage>;
  let tokenSubject: BehaviorSubject<string | null>;

  beforeEach(() => {
    httpGetSpy = vi.fn().mockReturnValue(of({}));
    wsSubject = new Subject<IMessage>();
    tokenSubject = new BehaviorSubject<string | null>('test-access-token');

    TestBed.configureTestingModule({
      providers: [
        LibraryHealthService,
        {provide: HttpClient, useValue: {get: httpGetSpy}},
        {provide: RxStompService, useValue: {watch: vi.fn(() => wsSubject.asObservable())}},
        {provide: AuthService, useValue: {token$: tokenSubject.asObservable()}},
      ]
    });

    service = TestBed.inject(LibraryHealthService);
  });

  it('should not fetch health while unauthenticated and should clear state on logout', () => {
    tokenSubject.next(null);
    httpGetSpy.mockReturnValue(of({2: false}));
    service.initialize();

    expect(httpGetSpy).not.toHaveBeenCalled();

    const results: boolean[] = [];
    service.isUnhealthy$(2).subscribe(v => results.push(v));
    expect(results[results.length - 1]).toBe(false);

    tokenSubject.next('logged-in-token');
    expect(httpGetSpy).toHaveBeenCalledTimes(1);
    expect(results[results.length - 1]).toBe(true);

    tokenSubject.next(null);
    expect(results[results.length - 1]).toBe(false);
  });

  it('should fetch initial health on initialize', () => {
    httpGetSpy.mockReturnValue(of({1: true, 2: false}));
    service.initialize();

    expect(httpGetSpy).toHaveBeenCalled();
  });

  it('should emit unhealthy for a library with false health', () => {
    httpGetSpy.mockReturnValue(of({1: true, 2: false}));
    service.initialize();

    const results: boolean[] = [];
    service.isUnhealthy$(2).subscribe(v => results.push(v));

    expect(results).toContain(true);
  });

  it('should emit healthy for a library with true health', () => {
    httpGetSpy.mockReturnValue(of({1: true}));
    service.initialize();

    const results: boolean[] = [];
    service.isUnhealthy$(1).subscribe(v => results.push(v));

    expect(results[results.length - 1]).toBe(false);
  });

  it('should emit false for unknown library', () => {
    httpGetSpy.mockReturnValue(of({}));
    service.initialize();

    const results: boolean[] = [];
    service.isUnhealthy$(99).subscribe(v => results.push(v));

    expect(results[results.length - 1]).toBe(false);
  });

  it('should update state from websocket messages', () => {
    httpGetSpy.mockReturnValue(of({1: true}));
    service.initialize();

    const results: boolean[] = [];
    service.isUnhealthy$(1).subscribe(v => results.push(v));

    wsSubject.next({body: JSON.stringify({libraryHealth: {1: false}})} as IMessage);

    expect(results[results.length - 1]).toBe(true);
  });

  it('should use distinctUntilChanged to avoid duplicate emissions', () => {
    httpGetSpy.mockReturnValue(of({1: true}));
    service.initialize();

    const results: boolean[] = [];
    service.isUnhealthy$(1).subscribe(v => results.push(v));

    // Same state again via websocket
    wsSubject.next({body: JSON.stringify({libraryHealth: {1: true}})} as IMessage);
    wsSubject.next({body: JSON.stringify({libraryHealth: {1: true}})} as IMessage);

    expect(results.length).toBe(1);
  });

  it('should emit inaccessible paths and formatted tooltip when library is unhealthy', () => {
    httpGetSpy.mockReturnValue(of({1: false}));
    service.initialize();

    const tooltips: string[] = [];
    service.getInaccessibleTooltip$(1, ['/comics/fallback'], 'Library path is inaccessible').subscribe(v => tooltips.push(v));

    expect(tooltips[tooltips.length - 1]).toBe('Library path is inaccessible: /comics/fallback');

    wsSubject.next({
      body: JSON.stringify({
        libraryHealth: {1: false},
        inaccessiblePaths: {1: ['/comics/missing-a', '/comics/missing-b']}
      })
    } as IMessage);

    expect(tooltips[tooltips.length - 1]).toBe('Library path is inaccessible: /comics/missing-a, /comics/missing-b');
  });
});
