import {A11yModule} from '@angular/cdk/a11y';
import {Overlay, type OverlayRef} from '@angular/cdk/overlay';
import {TemplatePortal} from '@angular/cdk/portal';
import {afterNextRender, ChangeDetectionStrategy, Component, computed, DestroyRef, inject, input, linkedSignal, output, type TemplateRef, viewChild, ViewContainerRef} from '@angular/core';
import {TranslocoDirective, translateSignal} from '@jsverse/transloco';
import {LucideX} from '@lucide/angular';
import {filter} from 'rxjs';

import {AppButtonComponent} from '../../../../shared/ui/button/app-button.component';
import {cn} from '../../../../shared/ui/cn';
import {appMenuSheetPanelClass} from '../../../../shared/ui/menu/menu.styles';
import {createSheetOverlay} from '../../../../shared/ui/menu/sheet-overlay';
import {overlayListSurfaceClass} from '../../../../shared/ui/overlay-list.styles';
import {AppTabListComponent, type TabItem} from '../../../../shared/ui/tabs/app-tab-list.component';
import {AppTabContentDirective, AppTabPanelDirective, AppTabsDirective} from '../../../../shared/ui/tabs/app-tabs.directives';
import {isTouchScreen} from '../reader-edges.util';
import {floatingCardPlace} from './floating-card-place';
import {LookupDefineComponent} from './lookup-define.component';
import {wordToDefine} from './lookup-text';
import type {LookupBook, LookupTab} from './lookup.models';

/** Shows what providers know about a selected text, in any reader: next to the selection, or at the bottom of a touch screen. */
@Component({
  selector: 'app-lookup-card',
  imports: [
    A11yModule, AppButtonComponent, AppTabContentDirective, AppTabListComponent, AppTabPanelDirective, AppTabsDirective, LookupDefineComponent, LucideX, TranslocoDirective,
  ],
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `
    <ng-template #card>
      <div class="flex min-h-0 w-full" cdkTrapFocus cdkTrapFocusAutoCapture *transloco="let t; prefix: 'readerLookup'">
        <!-- Not a button first: whoever is turning pages with the space bar or Enter would press it. -->
        <div [class]="panelClass" role="dialog" aria-modal="true" [attr.aria-label]="t('name', {text: text()})" tabindex="-1" cdkFocusInitial
             (keydown.escape)="closeByKey($event)">
          <div class="flex flex-none items-center gap-2 pt-2 pr-2 pl-4">
            <h2 class="m-0 min-w-0 flex-1 truncate text-base font-semibold text-text-strong">{{ text() }}</h2>
            <app-button iconOnly size="sm" variant="ghost" [ariaLabel]="t('close')" [title]="t('close')" (clicked)="closed.emit()">
              <svg lucideX aria-hidden="true"></svg>
            </app-button>
          </div>
          <div appTabs class="flex min-h-0 flex-col">
            <app-tab-list class="flex-none px-1.5" [tabs]="tabs()" size="sm" collapse="never" [ariaLabel]="t('tabs')" [(selectedTabId)]="selectedTab" />
            <div appTabPanel="define" [class]="tabPanelClass">
              <ng-template appTabContent><app-lookup-define [word]="word()" /></ng-template>
            </div>
          </div>
        </div>
      </div>
    </ng-template>
  `,
})
export class LookupCardComponent {
  private readonly overlay = inject(Overlay);
  private readonly viewContainer = inject(ViewContainerRef);
  private readonly card = viewChild.required<TemplateRef<unknown>>('card');
  private readonly isSheet = isTouchScreen();

  /** The selected text, with a space wherever a line or a block ends. */
  readonly text = input.required<string>();
  /** The passage that the text is in, for lookups that depend on it. */
  readonly context = input('');
  readonly book = input.required<LookupBook>();
  /** Where the selection is in the window. */
  readonly anchor = input.required<DOMRect>();
  /** The one to open on. */
  readonly tab = input<LookupTab>('define');
  /** Takes a result as a note on the selection. Null where a reader can't do that. */
  readonly saveAsNote = input<((result: string) => void) | null>(null);

  readonly closed = output();

  protected readonly word = computed(() => wordToDefine(this.text()));
  private readonly defineLabel = translateSignal('readerLookup.define.tab');
  protected readonly tabs = computed<TabItem[]>(() => [{id: 'define', label: this.defineLabel()}]);
  protected readonly selectedTab = linkedSignal<string | undefined>(() => this.tab());
  // Dark in every theme, as all that the readers show over a book.
  protected readonly panelClass = cn(
    overlayListSurfaceClass, 'dark flex min-h-0 w-full flex-col overflow-hidden p-0 outline-none scheme-dark', this.isSheet && appMenuSheetPanelClass,
  );
  // The outline is inside, as the card cuts off what is outside.
  protected readonly tabPanelClass =
    'min-h-0 overflow-y-auto overscroll-contain px-4 py-3 focus-visible:outline-2 focus-visible:-outline-offset-2 focus-visible:outline-primary';

  constructor() {
    let overlayRef: OverlayRef | undefined;
    afterNextRender(() => {
      overlayRef = this.isSheet ? createSheetOverlay(this.overlay) : this.createFloatingOverlay();
      // The backdrop lies over the book as well, so a click that closes the card never gets there to turn a page.
      // Nor does the second click of a double click that opened it close it again.
      overlayRef.backdropClick().pipe(filter(({detail}) => detail < 2)).subscribe(() => this.closed.emit());
      overlayRef.attach(new TemplatePortal(this.card(), this.viewContainer));
      // Or the card would lose the focus with any press beside it, and keys would get to the book while it stays open.
      overlayRef.backdropElement?.addEventListener('mousedown', event => event.preventDefault());
    });
    inject(DestroyRef).onDestroy(() => overlayRef?.dispose());
  }

  /** Nobody else is to close something for the same key. */
  protected closeByKey(event: Event): void {
    event.stopPropagation();
    event.preventDefault();
    this.closed.emit();
  }

  private createFloatingOverlay(): OverlayRef {
    const {left, top, bottom, width, maxHeight} = floatingCardPlace(this.anchor(), window.innerHeight);
    const position = this.overlay.position().global().left(left);
    return this.overlay.create({
      hasBackdrop: true,
      // None of its own: CDK's transparent one lets clicks through to the book for a moment after it opens.
      backdropClass: [],
      panelClass: ['animate-in', 'fade-in-0'],
      width,
      maxHeight,
      positionStrategy: top === null ? position.bottom(bottom) : position.top(top),
    });
  }
}
