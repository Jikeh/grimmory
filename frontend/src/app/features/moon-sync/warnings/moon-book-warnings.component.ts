import {ChangeDetectionStrategy, Component, computed, inject, input} from '@angular/core';
import {TranslocoDirective} from '@jsverse/transloco';
import {injectMutation, injectQuery} from '@tanstack/angular-query';

import {AppButtonComponent} from '../../../shared/ui/button/app-button.component';
import {AppMessageComponent} from '../../../shared/ui/message/app-message.component';
import {MoonChoiceResultComponent} from '../choices/moon-choice-result.component';
import {MoonSyncCommandService} from '../data/moon-sync-command.service';
import {MoonSyncQueryService} from '../data/moon-sync-query.service';
import {injectIsLatestMoonAction} from '../latest-moon-action';
import {MoonWarningTextComponent} from './moon-warning-text.component';

/**
 * Says on a book's page that its last sync failed, or why nothing was sent to Moon+, and syncs it when asked. A position that was
 * left alone has `app-moon-skipped-notice`. Shows nothing otherwise.
 */
@Component({
  selector: 'app-moon-book-warnings',
  imports: [TranslocoDirective, AppButtonComponent, AppMessageComponent, MoonChoiceResultComponent, MoonWarningTextComponent],
  host: {class: 'block', '[class.hidden]': '!warnings().length && !syncedHere()'},
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `
    <ng-container *transloco="let t; prefix: 'moonSync'">
      @if (warnings().length) {
        <app-message color="amber">
          @for (warning of warnings(); track warning.id) {
            <p class="m-0 text-text">
              @if (severalFiles()) {
                <span class="break-words font-medium">{{ warning.fileName }}:</span>
              }
              <app-moon-warning-text [warning]="warning" />
            </p>
          }
          <div class="mt-2 flex flex-wrap items-center gap-x-3 gap-y-1">
            <app-button size="sm" [label]="t('sync.action')" [loading]="sync.isPending()" (clicked)="syncNow()" />
            <span class="text-text-secondary" role="status">{{ syncedHere() ? t('warnings.stillThere') : '' }}</span>
          </div>
        </app-message>
      } @else if (syncedHere()) {
        <app-moon-choice-result [entries]="sync.data()" [failed]="sync.isError()" nothingDone="sync.nothingNew" />
      }
    </ng-container>
  `,
})
export class MoonBookWarningsComponent {
  private readonly queries = inject(MoonSyncQueryService);
  private readonly commands = inject(MoonSyncCommandService);
  readonly bookId = input.required<number>();
  private readonly query = injectQuery(() => this.queries.warnings());
  protected readonly sync = injectMutation(() => this.commands.syncBook());

  protected readonly warnings = computed(() =>
    this.query.data()?.books.filter(({bookId, kind}) => bookId === this.bookId() && kind !== 'POSITION_SKIPPED') ?? []);
  protected readonly severalFiles = computed(() => new Set(this.warnings().map(({bookFileId}) => bookFileId)).size > 1);
  protected readonly syncedHere = injectIsLatestMoonAction(this.sync, this.bookId);

  protected syncNow(): void {
    this.sync.mutate({bookId: this.bookId(), pullOnly: false});
  }
}
