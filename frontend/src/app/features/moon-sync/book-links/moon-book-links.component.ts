import {ChangeDetectionStrategy, Component, computed, effect, inject, input, signal, untracked} from '@angular/core';
import {RouterLink} from '@angular/router';
import {TranslocoDirective} from '@jsverse/transloco';
import {injectMutation, injectQuery} from '@tanstack/angular-query';

import {AppAccordionComponent} from '../../../shared/ui/accordion/app-accordion.component';
import {AppAccordionContentDirective} from '../../../shared/ui/accordion/app-accordion.directives';
import {AppButtonComponent} from '../../../shared/ui/button/app-button.component';
import {AppMessageComponent} from '../../../shared/ui/message/app-message.component';
import {AppTagComponent} from '../../../shared/ui/tag/app-tag.component';
import {UserService} from '../../settings/user-management/user.service';
import {canPull, canSync} from '../can-sync';
import {MoonUndoComponent} from '../choices/moon-undo.component';
import {MoonSyncCommandService} from '../data/moon-sync-command.service';
import type {MoonBookLink} from '../data/moon-sync.models';
import {MoonSyncQueryService} from '../data/moon-sync-query.service';
import {MoonDeletedHighlightsComponent} from '../deleted/moon-deleted-highlights.component';
import {MoonHistoryComponent} from '../history/moon-history.component';
import {MoonHistoryEntryComponent} from '../history/moon-history-entry.component';
import {injectLatestMoonAction} from '../latest-moon-action';
import {MOON_LINK_COLORS} from '../moon-link-colors';

/**
 * How a book's files stand with Moon+ Reader. Opening the book takes over what is new in Moon+, and links it if Moon+ has it by now.
 * Shows nothing while Moon+ sync is off or isn't the user's, except highlights that it deleted before: someone may have turned it off because of them.
 */
@Component({
  selector: 'app-moon-book-links',
  imports: [
    RouterLink, TranslocoDirective, AppAccordionComponent, AppAccordionContentDirective, AppButtonComponent, AppMessageComponent, AppTagComponent,
    MoonDeletedHighlightsComponent, MoonHistoryComponent, MoonHistoryEntryComponent, MoonUndoComponent,
  ],
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `
    @if (links().length) {
      <div class="flex flex-col gap-2 text-[length:var(--app-text-sm)]" *transloco="let t; prefix: 'moonSync'">
        <ul class="m-0 flex list-none flex-col gap-1.5 p-0">
          @for (link of links(); track link.bookFileId) {
            <li class="flex flex-wrap items-center gap-x-1.5 gap-y-1">
              <span class="font-semibold text-text">
                {{ $count > 1 ? t('links.labelWithFormat', {format: format(link)}) : t('links.label') }}
              </span>
              <app-tag size="sm" [color]="colors[link.state]" [label]="t('links.state.' + link.state)" />
              @if (link.moonFileName) {
                <span class="min-w-0 break-words text-text-secondary">{{ link.moonFileName }}</span>
              }
            </li>
          }
        </ul>
        @if (canSync()) {
          <div class="flex flex-wrap items-center gap-x-3 gap-y-1">
            <app-button size="sm" [label]="t('sync.action')" [loading]="sync.isPending()" (clicked)="syncNow()" />
            <div class="min-w-0 text-text-secondary" role="status">
              @for (entry of outcome(); track entry.id) {
                @if (links().length > 1) {
                  <span class="break-words font-medium">{{ entry.fileName }}</span>
                }
                <app-moon-history-entry [entry]="entry" />
              } @empty {
                @if (nothingNew()) {
                  {{ t('sync.nothingNew') }}
                }
              }
            </div>
            @if (sync.isError()) {
              <app-message color="red">{{ t('sync.error') }}</app-message>
            }
          </div>
          <app-moon-undo [bookId]="bookId()" />
        }
        @if (canInspect()) {
          <a class="self-start text-text-secondary underline underline-offset-2 hover:text-text" [routerLink]="['/book', bookId(), 'moon-sync']">{{ t('inspect.link') }}</a>
        }
        <app-accordion class="max-w-2xl" [items]="[t('history.title')]">
          <ng-template appAccordionContent><app-moon-history [bookId]="bookId()" /></ng-template>
        </app-accordion>
      </div>
    }
    <app-moon-deleted-highlights class="mt-2" [bookId]="bookId()" />
  `,
})
export class MoonBookLinksComponent {
  private readonly queries = inject(MoonSyncQueryService);
  private readonly commands = inject(MoonSyncCommandService);
  private readonly userService = inject(UserService);
  readonly bookId = input.required<number>();
  private readonly query = injectQuery(() => this.queries.bookLinks(this.bookId()));
  protected readonly sync = injectMutation(() => this.commands.syncBook());

  protected readonly colors = MOON_LINK_COLORS;
  protected readonly links = computed(() => this.query.data() ?? []);
  protected readonly canSync = computed(() => canSync(this.links()));
  /** Also while progress isn't synced yet: that is a time to look. */
  protected readonly canInspect = computed(() => (this.userService.currentUser()?.permissions.admin ?? false)
    && this.links().some(link => link.moonFileName !== null && link.state !== 'NO_ACCESS'));
  /** Whether someone has chosen something else since the last sync, which says itself what came of it. */
  private readonly latestAction = injectLatestMoonAction(this.bookId);
  private readonly overruled = computed(() => this.latestAction() > this.sync.submittedAt());
  /** The last sync's, unless another book is shown by now. */
  protected readonly outcome = computed(() =>
    this.sync.variables()?.bookId === this.bookId() && !this.overruled() ? this.sync.data() ?? [] : []);
  /** Whether the button was pressed for the book: only then an answer is expected. */
  private readonly askedFor = signal<number | null>(null);
  protected readonly nothingNew = computed(() => this.askedFor() === this.bookId() && this.sync.isSuccess() && !this.overruled());
  private pulledBookId: number | null = null;

  constructor() {
    effect(() => {
      const bookId = this.bookId();
      if (canPull(this.links()) && this.pulledBookId !== bookId) {
        this.pulledBookId = bookId;
        untracked(() => this.sync.mutate({bookId, pullOnly: true}));
      }
    });
  }

  protected syncNow(): void {
    this.askedFor.set(this.bookId());
    this.sync.mutate({bookId: this.bookId(), pullOnly: false});
  }

  protected format(link: MoonBookLink): string {
    return link.fileName.slice(link.fileName.lastIndexOf('.') + 1).toUpperCase();
  }
}
