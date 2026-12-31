import {Injectable, OnDestroy, inject} from '@angular/core';
import {Router} from '@angular/router';
import {MobileUxService} from '../../core/services/mobile-ux.service';

export interface MobileBackHandle {
  release: (removeHistoryEntry?: boolean) => void;
}

interface MobileBackEntry {
  token: number;
  close: () => void;
}

@Injectable({
  providedIn: 'root'
})
export class MobileBackNavigationService implements OnDestroy {
  private readonly STATE_KEY = 'fableMobileBackToken';
  private readonly SESSION_KEY = 'fableMobileBackSession';

  private readonly router = inject(Router);
  private readonly mobileUx = inject(MobileUxService);

  private readonly sessionId = `${Date.now()}-${Math.random().toString(36).slice(2, 10)}`;
  private nextToken = 0;
  private stack: MobileBackEntry[] = [];
  private issuedTokens = new Set<number>();
  private ignoreNextPopstateCount = 0;

  constructor() {
    if (typeof window !== 'undefined') {
      window.addEventListener('popstate', this.onPopState);
    }
  }

  ngOnDestroy(): void {
    if (typeof window !== 'undefined') {
      window.removeEventListener('popstate', this.onPopState);
    }
  }

  register(close: () => void): MobileBackHandle {
    if (typeof window === 'undefined' || !this.isMobileInteractionMode()) {
      return {
        release: () => undefined,
      };
    }

    const token = ++this.nextToken;
    this.issuedTokens.add(token);
    this.stack.push({token, close});

    const nextState = {
      ...window.history.state,
      [this.STATE_KEY]: token,
      [this.SESSION_KEY]: this.sessionId,
    };

    if (this.isOrphanedTokenState(window.history.state)) {
      window.history.replaceState(nextState, '', this.router.url);
    } else {
      window.history.pushState(nextState, '', this.router.url);
    }

    let released = false;

    return {
      release: (removeHistoryEntry = true) => {
        if (released) {
          return;
        }

        released = true;
        this.releaseEntry(token, removeHistoryEntry);
      },
    };
  }

  /** True when at least one overlay/dialog back token is registered. */
  get hasOverlayEntry(): boolean {
    return this.stack.length > 0;
  }

  /**
   * Invoke the same history.back() path used by OS / edge-swipe back.
   * When an overlay token exists, popstate closes it; otherwise route history pops.
   */
  requestBack(): boolean {
    if (typeof window === 'undefined') {
      return false;
    }
    window.history.back();
    return true;
  }

  private releaseEntry(token: number, removeHistoryEntry: boolean): void {
    const index = this.stack.findIndex(entry => entry.token === token);
    if (index === -1) {
      return;
    }

    const isTopEntry = index === this.stack.length - 1;
    this.stack.splice(index, 1);

    if (!removeHistoryEntry || !isTopEntry || typeof window === 'undefined') {
      return;
    }

    this.ignoreNextPopstateCount += 1;
    window.history.back();
  }

  private onPopState = (event: PopStateEvent): void => {
    const state = event.state;

    if (this.ignoreNextPopstateCount > 0) {
      this.ignoreNextPopstateCount -= 1;
      if (this.isOrphanedTokenState(state)) {
        this.skipOrphanedHistoryEntry();
      }
      return;
    }

    const entry = this.stack.pop();
    if (entry) {
      entry.close();
      if (this.isOrphanedTokenState(state)) {
        this.skipOrphanedHistoryEntry();
      }
      return;
    }

    if (this.isOrphanedTokenState(state)) {
      this.skipOrphanedHistoryEntry();
    }
  };

  private isOrphanedTokenState(state: unknown): boolean {
    if (!state || typeof state !== 'object') {
      return false;
    }
    const record = state as Record<string, unknown>;
    if (record[this.SESSION_KEY] !== this.sessionId) {
      return false;
    }
    const token = record[this.STATE_KEY];
    if (typeof token !== 'number' || !this.issuedTokens.has(token)) {
      return false;
    }
    return !this.stack.some(entry => entry.token === token);
  }

  private skipOrphanedHistoryEntry(): void {
    if (typeof window === 'undefined') {
      return;
    }
    this.ignoreNextPopstateCount += 1;
    window.history.back();
  }

  private isMobileInteractionMode(): boolean {
    return this.mobileUx.isMobileInteractionMode;
  }
}
