import {ChangeDetectionStrategy, Component, computed, inject} from '@angular/core';
import {RouterLink} from '@angular/router';
import {TranslocoDirective} from '@jsverse/transloco';
import {injectQuery} from '@tanstack/angular-query';

import {AppMessageComponent} from '../../../shared/ui/message/app-message.component';
import {UserService} from '../../settings/user-management/user.service';
import {MoonSyncQueryService} from '../data/moon-sync-query.service';
import {MoonWarningTextComponent} from './moon-warning-text.component';

/** Says on the home page what keeps every book from syncing. Shows nothing while there is no such thing, or sync isn't the user's. */
@Component({
  selector: 'app-moon-sync-banner',
  imports: [RouterLink, TranslocoDirective, AppMessageComponent, MoonWarningTextComponent],
  host: {class: 'block', '[class.hidden]': '!warnings().length'},
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `
    <div class="flex flex-col gap-2 pb-4" *transloco="let t; prefix: 'moonSync'">
      @for (warning of warnings(); track warning.id) {
        <app-message color="red">
          <app-moon-warning-text [warning]="warning" />
          @if (isAdmin()) {
            <a class="ml-1 font-medium text-current underline underline-offset-2" routerLink="/settings" [queryParams]="{tab: 'device'}">{{ t('warnings.settings') }}</a>
          }
        </app-message>
      }
    </div>
  `,
})
export class MoonSyncBannerComponent {
  private readonly queries = inject(MoonSyncQueryService);
  private readonly userService = inject(UserService);
  private readonly query = injectQuery(() => this.queries.warnings());

  protected readonly warnings = computed(() => this.query.data()?.general ?? []);
  /** Others can't open these settings. */
  protected readonly isAdmin = computed(() => this.userService.currentUser()?.permissions.admin ?? false);
}
