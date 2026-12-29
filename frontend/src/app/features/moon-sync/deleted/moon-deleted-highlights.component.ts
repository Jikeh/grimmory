import {DatePipe} from '@angular/common';
import {ChangeDetectionStrategy, Component, computed, inject, input} from '@angular/core';
import {TranslocoDirective} from '@jsverse/transloco';
import {injectMutation, injectQuery} from '@tanstack/angular-query';

import {AppAccordionComponent} from '../../../shared/ui/accordion/app-accordion.component';
import {AppAccordionContentDirective} from '../../../shared/ui/accordion/app-accordion.directives';
import {AppButtonComponent} from '../../../shared/ui/button/app-button.component';
import {MoonChoiceResultComponent} from '../choices/moon-choice-result.component';
import {MoonSyncCommandService} from '../data/moon-sync-command.service';
import {MoonSyncQueryService} from '../data/moon-sync-query.service';
import {injectIsLatestMoonAction} from '../latest-moon-action';

/** A book's highlights that sync deleted lately, to bring them back. Shows nothing when there are none. */
@Component({
  selector: 'app-moon-deleted-highlights',
  imports: [DatePipe, TranslocoDirective, AppAccordionComponent, AppAccordionContentDirective, AppButtonComponent, MoonChoiceResultComponent],
  host: {class: 'block', '[class.hidden]': '!highlights().length && !restoredHere()'},
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `
    <div class="flex flex-col gap-2" *transloco="let t; prefix: 'moonSync.deleted'">
      @if (restoredHere()) {
        <app-moon-choice-result [entries]="restoration.data()" [failed]="false" nothingDoneKey="deleted.restored" />
      }
      @if (highlights().length) {
        <app-accordion class="max-w-2xl" [items]="[t('title', {count: highlights().length})]">
          <ng-template appAccordionContent>
            <p class="m-0 text-sm text-text-secondary">{{ t(restorable() ? 'description' : 'dryRun') }}</p>
            <ul class="m-0 mt-2 flex max-h-96 list-none flex-col divide-y divide-border overflow-y-auto p-0 text-sm" tabindex="0" [attr.aria-label]="t('title', {count: highlights().length})">
              @for (highlight of highlights(); track highlight.id) {
                <li class="flex flex-wrap items-start gap-x-3 gap-y-2 py-2">
                  <div class="flex min-w-0 flex-1 basis-60 flex-col gap-1">
                    <blockquote class="m-0 line-clamp-3 break-words border-0 border-l-4 border-solid pl-2 text-text" [style.border-color]="highlight.color">{{ highlight.text }}</blockquote>
                    @if (highlight.note) {
                      <p class="m-0 line-clamp-3 whitespace-pre-line break-words pl-3 text-text">{{ highlight.note }}</p>
                    }
                    <p class="m-0 text-text-secondary">
                      {{ t('direction.' + highlight.direction, {date: highlight.deletedAt | date: 'medium'}) }}
                      {{ t('keptUntil', {date: highlight.keptUntil | date: 'mediumDate'}) }}
                    </p>
                  </div>
                  <app-button size="sm" [label]="t('restore')" [ariaLabel]="t('restoreOne', {text: highlight.text.slice(0, 80)})" [disabled]="!restorable() || restoration.isPending()"
                              [loading]="isBeingRestored(highlight.id)" (clicked)="restore(highlight.id)" />
                </li>
              }
            </ul>
          </ng-template>
        </app-accordion>
      }
    </div>
  `,
})
export class MoonDeletedHighlightsComponent {
  private readonly queries = inject(MoonSyncQueryService);
  private readonly commands = inject(MoonSyncCommandService);
  readonly bookId = input.required<number>();
  private readonly query = injectQuery(() => this.queries.deletedHighlights(this.bookId()));
  protected readonly restoration = injectMutation(() => this.commands.restoreHighlight());

  protected readonly highlights = computed(() => this.query.data()?.highlights ?? []);
  /** Not in a dry run. */
  protected readonly restorable = computed(() => this.query.data()?.restorable ?? false);
  private readonly isLatest = injectIsLatestMoonAction(this.restoration, this.bookId);
  /** Why one couldn't be brought back is said by a message. */
  protected readonly restoredHere = computed(() => this.restoration.isSuccess() && this.isLatest());

  protected isBeingRestored(id: number): boolean {
    return this.restoration.isPending() && this.restoration.variables().id === id;
  }

  protected restore(id: number): void {
    this.restoration.mutate({bookId: this.bookId(), id});
  }
}
