import type {AnnotationTransferItem} from '@embedpdf/snippet';
import {beforeEach, describe, expect, it} from 'vitest';

import {AnnotationChanges, toRequest} from './annotation-changes';

const item = (id: string) => ({annotation: {id, type: 9}}) as unknown as AnnotationTransferItem;

describe('AnnotationChanges', () => {
  let changes: AnnotationChanges;
  const request = (...present: string[]) => toRequest(changes.take(), present.map(item));

  beforeEach(() => {
    changes = new AnnotationChanges();
  });

  it('has only what was changed', () => {
    changes.created('new');
    changes.changed('edited', true);
    changes.deleted('gone');

    expect(request('untouched', 'new', 'edited')).toEqual({created: [item('new')], updated: [item('edited')], deleted: ['gone']});
    expect(changes.isEmpty).toBe(true);
  });

  it('still creates what was edited before it was saved', () => {
    changes.created('a');
    changes.changed('a', true);

    expect(request('a')).toEqual({created: [item('a')], updated: [], deleted: []});
  });

  it('creates an annotation of the PDF itself once someone edits it, as the server doesn\'t have it', () => {
    changes.changed('in the file', false);

    expect(request('in the file').created).toEqual([item('in the file')]);
  });

  it('creates one again that was deleted and came back with undo', () => {
    changes.deleted('a');
    changes.created('a');

    expect(request('a')).toEqual({created: [item('a')], updated: [], deleted: []});
  });

  it('keeps what couldn\'t be saved, unless more was done since', () => {
    changes.created('a');
    changes.created('b');
    changes.changed('c', true);
    const failed = changes.take();
    changes.changed('a', true);
    changes.deleted('b');
    changes.putBack(failed);

    expect(request('a', 'c')).toEqual({created: [item('a')], updated: [item('c')], deleted: ['b']});
  });
});
