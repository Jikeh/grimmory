import {Dialog} from '@angular/cdk/dialog';
import {ChangeDetectionStrategy, Component, computed, DestroyRef, inject, signal} from '@angular/core';
import {toSignal} from '@angular/core/rxjs-interop';
import {TranslocoDirective, TranslocoService} from '@jsverse/transloco';
import {injectMutation, injectQuery} from '@tanstack/angular-query';

import {AppButtonComponent} from '../../../../../shared/ui/button/app-button.component';
import {AppFieldComponent} from '../../../../../shared/ui/field/app-field.component';
import {AppInputComponent} from '../../../../../shared/ui/input/app-input.component';
import {AppMessageComponent} from '../../../../../shared/ui/message/app-message.component';
import {AppNumberInputComponent} from '../../../../../shared/ui/number-input/app-number-input.component';
import {AppSelectComponent} from '../../../../../shared/ui/select/app-select.component';
import {type SelectOption} from '../../../../../shared/ui/select/app-select.options';
import {AppSwitchComponent} from '../../../../../shared/ui/switch/app-switch.component';
import type {MoonConnection, MoonDeviceId, MoonFormats, MoonSyncSettings} from '../../../../moon-sync/data/moon-sync.models';
import {MoonSyncCommandService} from '../../../../moon-sync/data/moon-sync-command.service';
import {MoonSyncQueryService} from '../../../../moon-sync/data/moon-sync-query.service';
import {MoonHistoryComponent} from '../../../../moon-sync/history/moon-history.component';
import {MoonWarningOverviewComponent} from '../../../../moon-sync/warnings/moon-warning-overview.component';
import {MoonLinksComponent} from './moon-links.component';
import {openMoonSendQuestion} from './moon-send-question.component';
import {MoonSyncAllComponent} from './moon-sync-all.component';

type Group = 'progress' | 'highlights' | 'running';
interface ConnectionFields {
  readonly linkedUserId: number | null;
  readonly driveFolderId: string;
  readonly serviceAccountFile: string;
}
type FormatGroup = 'exactToGrimmory' | 'exactToMoon';
type Change = (settings: MoonSyncSettings) => MoonSyncSettings;

const HIGHLIGHT_SWITCHES: readonly (keyof MoonSyncSettings['highlights'])[] =
  ['toGrimmory', 'toMoon', 'pdfToMoon', 'deleteInGrimmory', 'deleteInMoon', 'createMoonFiles'];
const FORMAT_GROUPS: readonly FormatGroup[] = ['exactToGrimmory', 'exactToMoon'];
const FORMATS: readonly (keyof MoonFormats)[] = ['epub', 'mobi', 'pdf'];

/** Admin-only. Switches save as they are flipped; the connection is typed first, tried out and then saved. */
@Component({
  selector: 'app-moon-sync-settings',
  imports: [
    TranslocoDirective,
    AppButtonComponent,
    AppFieldComponent,
    AppInputComponent,
    AppMessageComponent,
    AppNumberInputComponent,
    AppSelectComponent,
    AppSwitchComponent,
    MoonHistoryComponent,
    MoonLinksComponent,
    MoonSyncAllComponent,
    MoonWarningOverviewComponent,
  ],
  changeDetection: ChangeDetectionStrategy.OnPush,
  templateUrl: './moon-sync-settings.component.html',
  styleUrl: './moon-sync-settings.component.scss',
})
export class MoonSyncSettingsComponent {
  private readonly queries = inject(MoonSyncQueryService);
  private readonly commands = inject(MoonSyncCommandService);
  private readonly t = inject(TranslocoService);
  private readonly dialog = inject(Dialog);
  private readonly destroyRef = inject(DestroyRef);
  private readonly activeLang = toSignal(this.t.langChanges$, {initialValue: this.t.getActiveLang()});

  protected readonly query = injectQuery(() => this.queries.settings());
  private readonly users = injectQuery(() => this.queries.users());
  protected readonly save = injectMutation(() => this.commands.saveSettings());
  protected readonly test = injectMutation(() => this.commands.testConnection());

  protected readonly highlightSwitches = HIGHLIGHT_SWITCHES;
  protected readonly formatGroups = FORMAT_GROUPS;
  protected readonly formats = FORMATS;

  protected readonly settings = computed(() => this.query.data()?.settings);

  /** What was typed and isn't stored yet. It stays until it is, also when saving it was refused. */
  private readonly typed = signal<Partial<ConnectionFields>>({});
  protected readonly fields = computed<ConnectionFields>(() => {
    const saved = this.settings()?.connection;
    return {
      linkedUserId: saved?.linkedUserId ?? null,
      driveFolderId: saved?.driveFolderId ?? '',
      serviceAccountFile: saved?.serviceAccountFile ?? '',
      ...this.typed(),
    };
  });

  /** The changes on their way to the server. */
  private saving: Change[] = [];

  protected readonly userOptions = computed<SelectOption<number>[]>(() =>
    (this.users.data() ?? []).map(user => ({label: user.name || user.username, value: user.id})));
  protected readonly deviceIdOptions = computed<SelectOption<MoonDeviceId>[]>(() => {
    this.activeLang();
    return (['GRIMMORY', 'BORROWED'] as const)
      .map(value => ({value, label: this.t.translate(`moonSync.settings.deviceId.${value}`)}));
  });

  protected readonly connectionChanged = computed(() => {
    const saved = this.settings()?.connection;
    return !!saved && !sameConnection(saved, this.draft(false));
  });
  /** Turned on already, it can always be turned off. It is turned on with what is saved, so with nothing left to save. */
  protected readonly canEnable = computed(() => {
    const saved = this.settings()?.connection;
    return !!saved && (saved.enabled || (!this.connectionChanged() && saved.linkedUserId !== null && !!saved.driveFolderId));
  });

  /** Of the connection as it is typed now, not of one that was tested before. */
  protected readonly testResult = computed(() =>
    sameConnection(this.test.variables(), this.draft(false)) ? this.test.data() : undefined);

  protected type(change: Partial<ConnectionFields>): void {
    this.typed.update(typed => ({...typed, ...change}));
  }

  protected saveConnection(): void {
    const connection = this.draft(false);
    this.update(settings => ({...settings, connection: {...connection, enabled: settings.connection.enabled}}));
  }

  protected testConnection(): void {
    this.test.mutate(this.draft(false));
  }

  protected setEnabled(enabled: boolean): void {
    this.update(settings => ({...settings, connection: {...settings.connection, enabled}}));
  }

  protected set<G extends Group>(group: G, change: Partial<MoonSyncSettings[G]>): void {
    this.update(settings => ({...settings, [group]: {...settings[group], ...change}}));
  }

  protected setHighlight(key: keyof MoonSyncSettings['highlights'], on: boolean): void {
    this.set('highlights', {[key]: on});
  }

  protected setFormat(group: FormatGroup, format: keyof MoonFormats, on: boolean): void {
    this.update(settings => ({
      ...settings,
      progress: {...settings.progress, [group]: {...settings.progress[group], [format]: on}},
    }));
  }

  /** Saved when the field is left, so not every digit typed is. Anything out of range goes back to what it was. */
  protected setNumber(key: 'sweepIntervalMinutes' | 'pullWaitSeconds', input: AppNumberInputComponent, min: number, max: number): void {
    const saved = this.settings()?.running[key];
    const value = input.value();
    if (value === null || !Number.isInteger(value) || value < min || value > max) {
      input.value.set(saved ?? null);
    } else if (value !== saved) {
      this.set('running', {[key]: value});
    }
  }

  private draft(enabled: boolean): MoonConnection {
    return {
      enabled,
      linkedUserId: this.fields().linkedUserId,
      driveFolderId: this.fields().driveFolderId.trim() || null,
      serviceAccountFile: this.fields().serviceAccountFile.trim() || null,
    };
  }

  private update(change: Change, askBeforeSending = true): void {
    const current = this.settings();
    if (!current) {
      return;
    }
    const settings = change(current);
    this.saving.push(change);
    // A button that shows that it is saving is disabled, and loses the focus.
    const focused = document.activeElement instanceof HTMLElement ? document.activeElement : null;
    this.save.mutateAsync({settings, askBeforeSending}, {
      // When several are saved one after another, only the last one gets here, and goes on for the others, too.
      onSuccess: ({booksToConfirm}) => {
        const changes = this.saving;
        this.saving = [];
        if (booksToConfirm !== null) {
          this.ask(now => changes.reduce((changed, next) => next(changed), now), booksToConfirm, focused);
        }
      },
      onError: () => {
        this.saving = [];
      },
    }).then(
      ({booksToConfirm}) => {
        if (booksToConfirm === null && sameConnection(settings.connection, this.draft(false))) {
          this.typed.set({});
        }
      },
      () => undefined, // The user is told by a toast.
    );
  }

  /** Until there is an answer, everything is as it was before the change. That is made to the settings as they are then. */
  private ask(change: Change, books: number, focused: HTMLElement | null): void {
    const question = openMoonSendQuestion(this.dialog, {books}, focused);
    const forget = this.destroyRef.onDestroy(() => question.close());
    question.closed.subscribe(answer => {
      forget();
      if (answer === 'dryRun') {
        this.update(settings => {
          const changed = change(settings);
          return {...changed, running: {...changed.running, dryRun: true}};
        });
      } else if (answer === 'send') {
        this.update(change, false);
      }
    });
  }
}

function sameConnection(a: MoonConnection | undefined, b: MoonConnection | undefined): boolean {
  return a?.linkedUserId === b?.linkedUserId
    && a?.driveFolderId === b?.driveFolderId && a?.serviceAccountFile === b?.serviceAccountFile;
}
