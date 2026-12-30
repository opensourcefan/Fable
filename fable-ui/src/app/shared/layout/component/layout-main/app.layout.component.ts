import {Component, OnDestroy, OnInit, Renderer2, ViewChild, inject} from '@angular/core';
import {NavigationEnd, Router, RouterOutlet} from '@angular/router';
import {filter, Subscription} from 'rxjs';
import {LayoutService} from "./service/app.layout.service";
import {AppSidebarComponent} from "../layout-sidebar/app.sidebar.component";
import {AppTopBarComponent} from '../layout-topbar/app.topbar.component';
import {NgClass} from '@angular/common';
import {ToastModule} from 'primeng/toast';
import {ResizableDividerDirective} from '../../../directives/resizable-divider.directive';
import {DirectoryPanelComponent} from '../../../../features/book/components/directory-panel/directory-panel.component';
import {TabletNavigationGesturesService} from '../../../../core/services/tablet-navigation-gestures.service';
import {exitAppFullscreen} from '../../../util/fullscreen.util';

@Component({
  selector: 'app-layout',
  imports: [
    RouterOutlet,
    AppSidebarComponent,
    AppTopBarComponent,
    NgClass,
    ToastModule,
    ResizableDividerDirective,
    DirectoryPanelComponent,
  ],
  templateUrl: './app.layout.component.html'
})
export class AppLayoutComponent implements OnInit, OnDestroy {

  overlayMenuOpenSubscription: Subscription;

  private routerEventsSubscription: Subscription;

  menuOutsideClickListener: (() => void) | null = null;

  profileMenuOutsideClickListener: (() => void) | null = null;

  @ViewChild(AppSidebarComponent) appSidebar!: AppSidebarComponent;

  @ViewChild(AppTopBarComponent) appTopbar!: AppTopBarComponent;

  public layoutService = inject(LayoutService);
  public renderer = inject(Renderer2);
  public router = inject(Router);
  private readonly tabletNavGestures = inject(TabletNavigationGesturesService);

  constructor() {
    this.overlayMenuOpenSubscription = this.layoutService.overlayOpen$.subscribe(() => {
      if (!this.menuOutsideClickListener) {
        this.menuOutsideClickListener = this.renderer.listen('document', 'click', (event) => {
          if (this.isOutsideClicked(event)) {
            this.hideMenu();
          }
        });
      }

      if (this.layoutService.state.staticMenuMobileActive) {
        this.blockBodyScroll();
      }
    });

    this.routerEventsSubscription = this.router.events.pipe(filter(event => event instanceof NavigationEnd))
      .subscribe(() => {
        this.hideMenu();
        this.hideProfileMenu();
      });
  }

  ngOnInit(): void {
    const saved = localStorage.getItem('bl-sidebar-width');
    localStorage.removeItem('sidebarWidth');
    const width = saved ? parseInt(saved, 10) : 225;
    document.documentElement.style.setProperty('--sidebar-width', width + 'px');
    this.tabletNavGestures.start();
  }

  /** Tablet/desktop immersive exit control (hidden in Phone Mode via CSS). */
  exitImmersiveFullscreen(): void {
    void exitAppFullscreen();
  }

  onRouteAttach(component: unknown): void {
    if (!this.isRouteReattachAware(component)) {
      return;
    }

    queueMicrotask(() => component.onRouteReattached());
  }

  onRouteDetach(component: unknown): void {
    if (!this.isRouteDetachAware(component)) {
      return;
    }

    queueMicrotask(() => component.onRouteDetached());
  }

  isOutsideClicked(event: MouseEvent): boolean {
    const sidebarEl = document.querySelector('.layout-sidebar');
    const topbarEl = document.querySelector('.layout-menu-button');
    const eventTarget = event.target as Node;
    const clickedInsideSidebar = sidebarEl?.isSameNode(eventTarget) || sidebarEl?.contains(eventTarget);
    const clickedInsideTopbar = topbarEl?.isSameNode(eventTarget) || topbarEl?.contains(eventTarget);
    return !(clickedInsideSidebar || clickedInsideTopbar);
  }

  hideMenu() {
    this.layoutService.state.overlayMenuActive = false;
    this.layoutService.state.staticMenuMobileActive = false;
    this.layoutService.state.menuHoverActive = false;
    if (this.menuOutsideClickListener) {
      this.menuOutsideClickListener();
      this.menuOutsideClickListener = null;
    }
    this.unblockBodyScroll();
  }

  hideProfileMenu() {
    this.layoutService.state.profileSidebarVisible = false;
    if (this.profileMenuOutsideClickListener) {
      this.profileMenuOutsideClickListener();
      this.profileMenuOutsideClickListener = null;
    }
  }

  blockBodyScroll(): void {
    if (document.body.classList) {
      document.body.classList.add('blocked-scroll');
    } else {
      document.body.className += ' blocked-scroll';
    }
  }

  unblockBodyScroll(): void {
    if (document.body.classList) {
      document.body.classList.remove('blocked-scroll');
    } else {
      document.body.className = document.body.className.replace(new RegExp('(^|\\b)' +
        'blocked-scroll'.split(' ').join('|') + '(\\b|$)', 'gi'), ' ');
    }
  }

  get containerClass() {
    return {
      'layout-overlay': this.layoutService.config().menuMode === 'overlay',
      'layout-static': this.layoutService.config().menuMode === 'static',
      'layout-static-inactive': this.layoutService.state.staticMenuDesktopInactive && this.layoutService.config().menuMode === 'static',
      'layout-overlay-active': this.layoutService.state.overlayMenuActive,
      'layout-mobile-active': this.layoutService.state.staticMenuMobileActive
    }
  }

  private isRouteReattachAware(component: unknown): component is { onRouteReattached: () => void } {
    return !!component && typeof (component as { onRouteReattached?: unknown }).onRouteReattached === 'function';
  }

  private isRouteDetachAware(component: unknown): component is { onRouteDetached: () => void } {
    return !!component && typeof (component as { onRouteDetached?: unknown }).onRouteDetached === 'function';
  }

  ngOnDestroy() {
    if (this.overlayMenuOpenSubscription) {
      this.overlayMenuOpenSubscription.unsubscribe();
    }

    if (this.routerEventsSubscription) {
      this.routerEventsSubscription.unsubscribe();
    }

    if (this.menuOutsideClickListener) {
      this.menuOutsideClickListener();
    }

    this.tabletNavGestures.stop();
  }
}
