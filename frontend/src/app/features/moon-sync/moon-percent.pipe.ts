import {formatNumber} from '@angular/common';
import {inject, LOCALE_ID, Pipe, type PipeTransform} from '@angular/core';

/** A place in a book, as the texts about Moon+ sync give it. A book without progress is at 0%. */
@Pipe({name: 'moonPercent'})
export class MoonPercentPipe implements PipeTransform {
  private readonly locale = inject(LOCALE_ID);

  transform(percent: number | null): string {
    return `${formatNumber(percent ?? 0, this.locale, '1.0-1')}%`;
  }
}
