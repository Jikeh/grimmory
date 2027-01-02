import { type Overlay, type OverlayRef } from '@angular/cdk/overlay';

import { scrollLockStrategy } from '../scroll-lock';
import { appMenuSheetPaneClass } from './menu.styles';

/** An overlay at the bottom of the screen, for panels with `appMenuSheetPanelClass`. */
export function createSheetOverlay(overlay: Overlay): OverlayRef {
  return overlay.create({
    scrollStrategy: scrollLockStrategy(),
    hasBackdrop: true,
    backdropClass: 'app-menu-sheet-backdrop',
    width: '100%',
    panelClass: appMenuSheetPaneClass.split(' '),
    positionStrategy: overlay.position().global().bottom('0'),
  });
}
