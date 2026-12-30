import { Injectable, NgZone, OnDestroy, inject } from '@angular/core';
import { BehaviorSubject, Observable, Subscription, combineLatest, defer, merge, of } from 'rxjs';
import { debounceTime, distinctUntilChanged, map, shareReplay, skip } from 'rxjs/operators';
import { LayoutMode, UiPreferencesService } from '../../shared/service/ui-preferences.service';
import { detectHasTouchInput } from '../../shared/util/search-overlay-focus.util';

export type DeviceBreakpoint = 'mobile' | 'mobile-tablet' | 'desktop';

@Injectable({
  providedIn: 'root'
})
export class MobileUxService implements OnDestroy {
  private readonly MOBILE_LONG_EDGE_MAX_PX = 1200;
  private readonly RESIZE_DEBOUNCE_MS = 150;

  private uiPrefs = inject(UiPreferencesService);
  private ngZone = inject(NgZone);

  private screenWidthSubject = new BehaviorSubject<number>(
    typeof window !== 'undefined' ? window.innerWidth : 1024
  );
  private screenHeightSubject = new BehaviorSubject<number>(
    typeof window !== 'undefined' ? window.innerHeight : 768
  );

  /**
   * True when the device exposes a touch digitizer.
   * Used for OSK / focus behavior only — does NOT change layout breakpoints.
   */
  private readonly hasTouchInputSubject = new BehaviorSubject<boolean>(
    typeof window !== 'undefined' ? detectHasTouchInput() : false
  );

  /** Touch-capability signal for keyboard helpers (not layout chrome). */
  public readonly hasTouchInput$: Observable<boolean> = this.hasTouchInputSubject.pipe(
    distinctUntilChanged(),
    shareReplay(1)
  );

  private enterZone<T>(): (source: Observable<T>) => Observable<T> {
    return (source: Observable<T>) => new Observable<T>(subscriber =>
      source.subscribe({
        next: value => this.ngZone.run(() => subscriber.next(value)),
        error: err => this.ngZone.run(() => subscriber.error(err)),
        complete: () => this.ngZone.run(() => subscriber.complete()),
      })
    );
  }

  /** Debounced screen width observable (re-enters NgZone only when debounced width changes). */
  public readonly screenWidth$: Observable<number> = this.screenWidthSubject.asObservable().pipe(
    debounceTime(this.RESIZE_DEBOUNCE_MS),
    distinctUntilChanged(),
    this.enterZone(),
    shareReplay(1)
  );

  /** Debounced screen height observable (re-enters NgZone only when debounced height changes). */
  public readonly screenHeight$: Observable<number> = this.screenHeightSubject.asObservable().pipe(
    debounceTime(this.RESIZE_DEBOUNCE_MS),
    distinctUntilChanged(),
    this.enterZone(),
    shareReplay(1)
  );

  private readonly immediateScreenWidth$: Observable<number> = defer(() => merge(
    of(this.screenWidthSubject.value),
    this.screenWidthSubject.pipe(skip(1), debounceTime(this.RESIZE_DEBOUNCE_MS))
  )).pipe(
    distinctUntilChanged(),
    shareReplay(1)
  );

  private readonly immediateScreenHeight$: Observable<number> = defer(() => merge(
    of(this.screenHeightSubject.value),
    this.screenHeightSubject.pipe(skip(1), debounceTime(this.RESIZE_DEBOUNCE_MS))
  )).pipe(
    distinctUntilChanged(),
    shareReplay(1)
  );

  /** Three-tier breakpoint: mobile (≤phoneBreakpoint), mobile-tablet (phoneBreakpoint–tabletBreakpoint), desktop (>tabletBreakpoint). */
  public readonly breakpoint$: Observable<DeviceBreakpoint> = combineLatest([
    this.immediateScreenWidth$,
    this.immediateScreenHeight$,
    this.uiPrefs.layoutMode$,
    this.uiPrefs.phoneBreakpoint$,
    this.uiPrefs.tabletBreakpoint$
  ]).pipe(
    map(([width, height, mode, phoneBreakpoint, tabletBreakpoint]) => {
      if (mode === 'phone') return 'mobile';
      if (mode === 'tablet') return 'mobile-tablet';
      if (mode === 'desktop') return 'desktop';
      if (mode === 'auto-shape') {
        if (width <= phoneBreakpoint) return 'mobile';
        return height > width ? 'mobile-tablet' : 'desktop';
      }
      if (width <= phoneBreakpoint) {
        return 'mobile';
      } else if (width <= tabletBreakpoint) {
        return 'mobile-tablet';
      } else {
        return 'desktop';
      }
    }),
    distinctUntilChanged(),
    this.enterZone(),
    shareReplay(1)
  );

  /**
   * Dual-constraint mobile interaction mode.
   * True when short edge ≤ phoneBreakpoint AND long edge ≤ 1200.
   */
  public readonly isMobileInteractionMode$: Observable<boolean> = combineLatest([
    this.immediateScreenWidth$,
    this.immediateScreenHeight$,
    this.uiPrefs.layoutMode$,
    this.uiPrefs.phoneBreakpoint$
  ]).pipe(
    map(([width, height, mode, phoneBreakpoint]) => {
      if (mode === 'phone') return true;
      if (mode === 'tablet' || mode === 'desktop') return false;
      const shortEdge = Math.min(width, height);
      const longEdge = Math.max(width, height);
      return shortEdge <= phoneBreakpoint && longEdge <= this.MOBILE_LONG_EDGE_MAX_PX;
    }),
    distinctUntilChanged(),
    this.enterZone(),
    shareReplay(1)
  );

  get isMobileInteractionMode(): boolean {
    const mode = this.uiPrefs.layoutMode;
    if (mode === 'phone') return true;
    if (mode === 'tablet' || mode === 'desktop') return false;
    const width = this.screenWidthSubject.value;
    const height = this.screenHeightSubject.value;
    const shortEdge = Math.min(width, height);
    const longEdge = Math.max(width, height);
    return shortEdge <= this.uiPrefs.phoneBreakpoint && longEdge <= this.MOBILE_LONG_EDGE_MAX_PX;
  }

  get layoutMode(): LayoutMode {
    return this.uiPrefs.layoutMode;
  }

  setLayoutMode(value: LayoutMode): void {
    this.uiPrefs.setLayoutMode(value);
  }

  get isPhone(): boolean {
    return this.getBreakpointForCurrentViewport() === 'mobile';
  }

  get isTablet(): boolean {
    return this.getBreakpointForCurrentViewport() === 'mobile-tablet';
  }

  get isMobileOrTablet(): boolean {
    return this.isPhone || this.isTablet;
  }

  get isDesktop(): boolean {
    return !this.isMobileOrTablet;
  }

  /**
   * Touch digitizer present (maxTouchPoints / ontouchstart).
   * Prefer this over width checks when deciding whether to run OSK focus helpers.
   * Does not affect layout-phone / layout-desktop body classes.
   */
  get hasTouchInput(): boolean {
    return this.hasTouchInputSubject.value;
  }

  private resizeListener: (() => void) | null = null;
  private breakpointSubscription!: Subscription;
  private headerPositionSubscription!: Subscription;

  constructor() {
    this.initListeners();
    this.applyBodyLayoutClass(this.getBreakpointForCurrentViewport());
    this.breakpointSubscription = this.breakpoint$.subscribe(bp => {
      this.ngZone.run(() => this.applyBodyLayoutClass(bp));
    });

    this.headerPositionSubscription = combineLatest([
      this.uiPrefs.headerPosition$,
      this.uiPrefs.tabletHeaderPosition$
    ]).subscribe(() => {
      this.syncHeaderPositionClass();
    });

    this.syncTouchDigitizerClass();
  }

  private applyBodyLayoutClass(bp: DeviceBreakpoint): void {
    if (typeof document === 'undefined') {
      return;
    }
    const body = document.body;
    body.classList.remove('layout-phone', 'layout-tablet', 'layout-desktop');
    if (bp === 'mobile') {
      body.classList.add('layout-phone');
    } else if (bp === 'mobile-tablet') {
      body.classList.add('layout-tablet');
    } else {
      body.classList.add('layout-desktop');
    }
    // Re-evaluate header position class when breakpoint changes
    this.syncHeaderPositionClass();
    this.syncTouchDigitizerClass();
  }

  /**
   * Applies or removes header-bottom from independent phone and tablet prefs.
   * Phone gate unchanged: isPhone && phone pref. Tablet: isTablet && tablet pref.
   * Never applies in desktop (including auto-shape landscape).
   */
  private syncHeaderPositionClass(): void {
    if (typeof document === 'undefined') return;
    const body = document.body;
    const phoneWantsBottom = this.isPhone && this.uiPrefs.headerPosition === 'bottom';
    const tabletWantsBottom = this.isTablet && this.uiPrefs.tabletHeaderPosition === 'bottom';
    if (phoneWantsBottom || tabletWantsBottom) {
      body.classList.add('header-bottom');
    } else {
      body.classList.remove('header-bottom');
    }
  }

  /**
   * Marks tablet + desktop-touch sessions for press-feedback CSS.
   * Never set under Phone Mode (`layout-phone`) — phone press styles stay untouched.
   */
  private syncTouchDigitizerClass(): void {
    if (typeof document === 'undefined') return;
    document.body.classList.toggle(
      'touch-digitizer',
      this.hasTouchInput && !this.isPhone
    );
  }

  private getBreakpointForCurrentViewport(): DeviceBreakpoint {
    const width = this.screenWidthSubject.value;
    const height = this.screenHeightSubject.value;
    const mode = this.uiPrefs.layoutMode;

    if (mode === 'phone') return 'mobile';
    if (mode === 'tablet') return 'mobile-tablet';
    if (mode === 'desktop') return 'desktop';

    if (mode === 'auto-shape') {
      if (width <= this.uiPrefs.phoneBreakpoint) return 'mobile';
      return height > width ? 'mobile-tablet' : 'desktop';
    }

    if (width <= this.uiPrefs.phoneBreakpoint) return 'mobile';
    if (width <= this.uiPrefs.tabletBreakpoint) return 'mobile-tablet';
    return 'desktop';
  }

  ngOnDestroy(): void {
    if (typeof window !== 'undefined' && this.resizeListener) {
      window.removeEventListener('resize', this.resizeListener);
      this.resizeListener = null;
    }
    if (this.breakpointSubscription) {
      this.breakpointSubscription.unsubscribe();
    }
    if (this.headerPositionSubscription) {
      this.headerPositionSubscription.unsubscribe();
    }
  }

  private initListeners(): void {
    if (typeof window === 'undefined') {
      return;
    }

    this.resizeListener = () => {
      this.screenWidthSubject.next(window.innerWidth);
      this.screenHeightSubject.next(window.innerHeight);
    };
    this.ngZone.runOutsideAngular(() => {
      window.addEventListener('resize', this.resizeListener!, { passive: true });
    });
  }
}
