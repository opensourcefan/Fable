import {TestBed} from '@angular/core/testing';
import {ActivatedRouteSnapshot, Router, RouterStateSnapshot, UrlTree} from '@angular/router';
import {BehaviorSubject, firstValueFrom, isObservable} from 'rxjs';
import {beforeEach, describe, expect, it} from 'vitest';
import {User, UserService, UserState} from '../../../features/settings/user-management/user.service';
import {BookdropGuard} from './bookdrop.guard';
import {LibraryStatsGuard} from './library-stats.guard';
import {ManageLibraryGuard} from './manage-library.guard';
import {UserStatsGuard} from './user-stats.guard';

function makeUser(permissions: Partial<User['permissions']>): User {
  return {
    id: 1,
    username: 'tester',
    permissions: {
      admin: false,
      canAccessBookdrop: false,
      canAccessLibraryStats: false,
      canManageLibrary: false,
      canAccessUserStats: false,
      ...permissions,
    },
  } as User;
}

describe('Permission Route Guards (cold-reload state.loaded wait)', () => {
  let userState$: BehaviorSubject<UserState>;
  let router: Router;
  const route = {} as ActivatedRouteSnapshot;
  const state = {} as RouterStateSnapshot;

  beforeEach(() => {
    userState$ = new BehaviorSubject<UserState>({user: null, loaded: false, error: null});

    TestBed.configureTestingModule({
      providers: [
        {
          provide: UserService,
          useValue: {userState$: userState$.asObservable()},
        },
      ],
    });

    router = TestBed.inject(Router);
  });

  const cases = [
    {name: 'BookdropGuard', guard: BookdropGuard, permission: 'canAccessBookdrop' as const},
    {name: 'LibraryStatsGuard', guard: LibraryStatsGuard, permission: 'canAccessLibraryStats' as const},
    {name: 'ManageLibraryGuard', guard: ManageLibraryGuard, permission: 'canManageLibrary' as const},
    {name: 'UserStatsGuard', guard: UserStatsGuard, permission: 'canAccessUserStats' as const},
  ];

  for (const {name, guard, permission} of cases) {
    it(`${name} waits for loaded=true and allows authorized user on cold reload`, async () => {
      const obs = TestBed.runInInjectionContext(() => guard(route, state));
      expect(isObservable(obs)).toBe(true);

      let settled = false;
      const resultPromise = firstValueFrom(obs as ReturnType<typeof userState$.asObservable>).then((val) => {
        settled = true;
        return val;
      });

      await Promise.resolve();
      expect(settled).toBe(false);

      userState$.next({user: makeUser({[permission]: true}), loaded: true, error: null});
      expect(await resultPromise).toBe(true);
    });

    it(`${name} redirects unauthorized user to /dashboard via UrlTree`, async () => {
      const obs = TestBed.runInInjectionContext(() => guard(route, state));
      const resultPromise = firstValueFrom(obs as ReturnType<typeof userState$.asObservable>);

      userState$.next({user: makeUser({}), loaded: true, error: null});
      const result = await resultPromise;

      expect(result).toBeInstanceOf(UrlTree);
      expect(router.serializeUrl(result as UrlTree)).toBe('/dashboard');
    });
  }
});
