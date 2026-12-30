import {inject, Injectable} from '@angular/core';
import {fromEvent, merge, Observable, of, timer} from 'rxjs';
import {catchError, distinctUntilChanged, exhaustMap, filter, map, shareReplay, switchMap} from 'rxjs/operators';
import {AppSettingsService} from './app-settings.service';

export type AiSearchStatusValue = 'READY' | 'STARTING' | 'ERROR';

/**
 * Shared single-poller AI Search service status stream (C08-08).
 * Consolidates polling across Topbar, BookSearcher, and cached BookBrowser routes
 * into one shared observable that pauses when AI Search is disabled or the tab is hidden,
 * and polls immediately upon tab visibility resume.
 */
@Injectable({providedIn: 'root'})
export class AiSearchStatusService {
  private readonly appSettingsService = inject(AppSettingsService);

  readonly status$: Observable<AiSearchStatusValue> = this.appSettingsService.appSettings$.pipe(
    map(settings => settings?.aiSearchEnabled ?? false),
    distinctUntilChanged(),
    switchMap(enabled => {
      if (!enabled) {
        return of<AiSearchStatusValue>('READY');
      }
      const visibilityResume$ = typeof document !== 'undefined'
        ? fromEvent(document, 'visibilitychange').pipe(filter(() => !document.hidden))
        : of(null).pipe(filter(() => false));

      return merge(
        timer(0, 5000).pipe(filter(() => typeof document === 'undefined' || !document.hidden)),
        visibilityResume$
      ).pipe(
        exhaustMap(() =>
          this.appSettingsService.getAiSearchServiceStatus().pipe(
            map(res => (res?.status as AiSearchStatusValue) || 'ERROR'),
            catchError(() => of<AiSearchStatusValue>('ERROR'))
          )
        )
      );
    }),
    distinctUntilChanged(),
    shareReplay({bufferSize: 1, refCount: true})
  );
}
