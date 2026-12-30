import {type Dialog, DIALOG_DATA, DialogRef} from '@angular/cdk/dialog';
import {ChangeDetectionStrategy, Component, inject} from '@angular/core';
import {TranslocoDirective} from '@jsverse/transloco';

import {AppButtonComponent} from '../../../../../shared/ui/button/app-button.component';
import {scrollLockStrategy} from '../../../../../shared/ui/scroll-lock';

interface MoonSendQuestion {
  /** How many are linked right now and have something to sync with the change. */
  readonly books: number;
}
/** No answer means neither. */
type MoonSendAnswer = 'dryRun' | 'send';

const TITLE_ID = 'moon-send-title';
const TEXT_ID = 'moon-send-text';

/** Asks before a change to the settings sends to Moon+ for every linked book. */
@Component({
  selector: 'app-moon-send-question',
  imports: [TranslocoDirective, AppButtonComponent],
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `
    <div class="flex max-h-[calc(100dvh-2rem)] flex-col gap-4 overflow-y-auto rounded-xl border border-border bg-card p-5 text-text shadow-xl" *transloco="let t; prefix: 'moonSync.settings.sendQuestion'">
      <h2 class="m-0 text-base font-semibold text-text-strong" [id]="titleId">{{ t('title') }}</h2>
      <div class="flex flex-col gap-3 text-sm leading-normal" [id]="textId">
        <p class="m-0">{{ t('now') }}</p>
        <p class="m-0 font-medium text-text-strong">{{ t('books', {count: books}) }}</p>
        <p class="m-0 text-text-secondary">{{ t('dryRunFirst') }}</p>
      </div>
      <div class="flex flex-wrap justify-end gap-2">
        <app-button [label]="t('cancel')" (clicked)="dialog.close()" />
        <app-button tone="danger" [label]="t('send')" (clicked)="dialog.close('send')" />
        <app-button tone="primary" variant="solid" [label]="t('dryRun')" (clicked)="dialog.close('dryRun')" />
      </div>
    </div>
  `,
})
export class MoonSendQuestionComponent {
  protected readonly dialog = inject<DialogRef<MoonSendAnswer>>(DialogRef);
  protected readonly books = inject<MoonSendQuestion>(DIALOG_DATA).books;
  protected readonly titleId = TITLE_ID;
  protected readonly textId = TEXT_ID;
}

/** @param focused what gets the focus back */
export function openMoonSendQuestion(dialog: Dialog, question: MoonSendQuestion, focused: HTMLElement | null): DialogRef<MoonSendAnswer, MoonSendQuestionComponent> {
  return dialog.open<MoonSendAnswer, MoonSendQuestion, MoonSendQuestionComponent>(MoonSendQuestionComponent, {
    data: question,
    role: 'alertdialog',
    ariaModal: true,
    ariaLabelledBy: TITLE_ID,
    ariaDescribedBy: TEXT_ID,
    // Not a button: whoever flips the switch with the space bar could press it with that.
    autoFocus: 'dialog',
    restoreFocus: focused ?? true,
    panelClass: '[&>.cdk-dialog-container]:outline-none',
    width: '32rem',
    maxWidth: 'calc(100vw - 2rem)',
    scrollStrategy: scrollLockStrategy(),
  });
}
