import {inject, Injectable} from '@angular/core';
import {HttpClient} from '@angular/common/http';
import {BehaviorSubject, combineLatest, EMPTY, Observable} from 'rxjs';
import {catchError, distinctUntilChanged, map, switchMap} from 'rxjs/operators';
import {RxStompService} from '../../../shared/websocket/rx-stomp.service';
import {API_CONFIG} from '../../../core/config/api-config';
import {AuthService} from '../../../shared/service/auth.service';

@Injectable({providedIn: 'root'})
export class LibraryHealthService {
  private readonly url = `${API_CONFIG.BASE_URL}/api/v1/libraries/health`;
  private http = inject(HttpClient);
  private rxStompService = inject(RxStompService);
  private authService = inject(AuthService, {optional: true});

  private healthSubject = new BehaviorSubject<Record<number, boolean>>({});
  private inaccessiblePathsSubject = new BehaviorSubject<Record<number, string[]>>({});
  private initialized = false;

  initialize(): void {
    if (this.initialized) {
      return;
    }
    this.initialized = true;

    if (this.authService?.token$) {
      this.authService.token$.pipe(
        distinctUntilChanged(),
        switchMap(token => {
          if (!token) {
            this.healthSubject.next({});
            this.inaccessiblePathsSubject.next({});
            return EMPTY;
          }
          return this.http.get<Record<number, boolean>>(this.url).pipe(
            catchError(() => EMPTY)
          );
        })
      ).subscribe(health => {
        this.healthSubject.next(health ?? {});
      });
    } else {
      this.http.get<Record<number, boolean>>(this.url).pipe(
        catchError(() => EMPTY)
      ).subscribe(health => {
        this.healthSubject.next(health ?? {});
      });
    }

    this.rxStompService.watch('/topic/library-health').subscribe(msg => {
      try {
        const payload = JSON.parse(msg.body);
        this.healthSubject.next(payload.libraryHealth ?? {});
        if (payload.inaccessiblePaths) {
          this.inaccessiblePathsSubject.next(payload.inaccessiblePaths);
        }
      } catch (e) {
        console.warn('Failed to parse library health message', e);
      }
    });
  }

  isUnhealthy$(libraryId: number): Observable<boolean> {
    return this.healthSubject.pipe(
      map(health => health[libraryId] === false),
      distinctUntilChanged()
    );
  }

  getInaccessiblePaths$(libraryId: number, fallbackPaths: string[] = []): Observable<string[]> {
    return combineLatest([this.healthSubject, this.inaccessiblePathsSubject]).pipe(
      map(([health, pathsMap]) => {
        if (health[libraryId] !== false) {
          return [];
        }
        const fromWs = pathsMap[libraryId];
        return (fromWs && fromWs.length > 0) ? fromWs : fallbackPaths;
      })
    );
  }

  getInaccessibleTooltip$(libraryId: number, fallbackPaths: string[], baseLabel: string): Observable<string> {
    return this.getInaccessiblePaths$(libraryId, fallbackPaths).pipe(
      map(paths => paths.length > 0 ? `${baseLabel}: ${paths.join(', ')}` : baseLabel),
      distinctUntilChanged()
    );
  }
}
