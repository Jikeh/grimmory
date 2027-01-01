import type {AnnotationTransferItem} from '@embedpdf/snippet';
import {toStoredAnnotation} from './annotation-converter';

type Change = 'created' | 'updated' | 'deleted';

/** What the server applies to the annotations that it has by then (`PdfAnnotationChanges`). */
export interface AnnotationChangesRequest {
  readonly created: readonly unknown[];
  readonly updated: readonly unknown[];
  readonly deleted: readonly string[];
}

/**
 * What someone did to the annotations since they were saved last. Only that is saved, as another tab or a sync can have changed others meanwhile.
 */
export class AnnotationChanges {
  private changes = new Map<string, Change>();

  get isEmpty(): boolean {
    return this.changes.size === 0;
  }

  /** Whether someone did something to it that isn't saved yet. */
  has(id: string): boolean {
    return this.changes.has(id);
  }

  /** @param isStored whether the server has it. One that is only in the PDF itself is new to the server when someone changes it. */
  changed(id: string, isStored: boolean): void {
    this.changes.set(id, this.changes.get(id) === 'created' || !isStored ? 'created' : 'updated');
  }

  created(id: string): void {
    this.changes.set(id, 'created');
  }

  /** Also for one that was created since: a request that creates it can be on its way. */
  deleted(id: string): void {
    this.changes.set(id, 'deleted');
  }

  /** Everything up to now, which counts as saved from then on. {@link putBack} it when it wasn't. */
  take(): ReadonlyMap<string, Change> {
    const taken = this.changes;
    this.changes = new Map();
    return taken;
  }

  /** What was done after {@link take} counts more. */
  putBack(taken: ReadonlyMap<string, Change>): void {
    for (const [id, change] of taken) {
      const later = this.changes.get(id);
      if (!later || (later === 'updated' && change === 'created')) {
        this.changes.set(id, change);
      }
    }
  }
}

/** @param items the annotations as they are now */
export function toRequest(changes: ReadonlyMap<string, Change>, items: readonly AnnotationTransferItem[]): AnnotationChangesRequest {
  const of = (wanted: Change) => items.filter(item => changes.get(item.annotation.id) === wanted).map(toStoredAnnotation);
  return {created: of('created'), updated: of('updated'), deleted: [...changes].filter(([, change]) => change === 'deleted').map(([id]) => id)};
}
