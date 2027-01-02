import {inject, Injectable, signal} from '@angular/core';

import type {LookupTab} from '../../../shared/lookup/lookup.models';
import {ReaderViewManagerService} from '../../core/view-manager.service';
import {rectInWindow} from '../../shared/range-rect.util';
import {ReaderSelectionService, type SelectionDetail} from '../selection/selection.service';

/** What the lookup card is open for. */
interface OpenedLookup {
  tab: LookupTab;
  text: string;
  /** Where the selection was in the window. */
  anchor: DOMRect;
  /** The selection service forgets both once the popup or the selection is gone. */
  selection: SelectionDetail;
  overlappingAnnotationId: number | null;
}

@Injectable()
export class ReaderLookupService {
  private readonly selectionService = inject(ReaderSelectionService);
  private readonly viewManager = inject(ReaderViewManagerService);

  private readonly _opened = signal<OpenedLookup | null>(null);
  readonly opened = this._opened.asReadonly();

  /** In place of the popup, which also knows the highlight that the selection overlaps. The selection stays. */
  open(tab: LookupTab): void {
    const selection = this.selectionService.getCurrentSelection();
    if (!selection) return;
    const {lookupText, overlappingAnnotationId} = this.selectionService.state();
    this._opened.set({tab, text: lookupText, anchor: rectInWindow(selection.range), selection, overlappingAnnotationId});
    this.selectionService.hidePopup();
  }

  isOpenOn(cfi: string): boolean {
    return this._opened()?.selection.cfi === cfi;
  }

  close(): void {
    this._opened.set(null);
    this.selectionService.handleAction({type: 'dismiss'});
    this.viewManager.focusBook();
  }

  /** Closes the card, if it is open, for a new selection. */
  giveWay(): void {
    this._opened.set(null);
  }
}
