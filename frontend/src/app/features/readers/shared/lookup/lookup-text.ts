const MAX_WORDS_TO_DEFINE = 3;
/** Joins two parts to one word: "don't", "well-known", "e.g". */
const JOINT = /(?<=[\p{L}\p{M}\p{N}])['.-](?=[\p{L}\p{N}])/gu;

/** The text of a range with a space wherever a line or a block ends, where `Range.toString()` has nothing: "disse<br/>che" is "disseche" there. */
export function textToLookUp(range: Range): string {
  let text = '';
  const read = (node: Node): void => {
    if (!range.intersectsNode(node)) return;
    if (isText(node)) {
      text += node.data.slice(node === range.startContainer ? range.startOffset : 0, node === range.endContainer ? range.endOffset : undefined);
      return;
    }
    const gap = isElement(node) && isApart(node) ? ' ' : '';
    text += gap;
    node.childNodes.forEach(read);
    text += gap;
  };
  read(range.commonAncestorContainer);
  return text.replace(/\s+/g, ' ').trim();
}

/** A word as dictionaries have it: no soft hyphens, no punctuation or quotes around it, plain apostrophes and hyphens. */
export function wordToDefine(text: string): string {
  return text
    .normalize('NFC')
    .replace(/[\u00AD\u200B\u2060\uFEFF]/g, '')
    .replace(/[‘’ʼ]/g, '\'')
    .replace(/[‐‑]/g, '-')
    .replace(/\s+/g, ' ')
    .replace(/^[\p{P}\s`´]+|[\p{P}\s`´]+$/gu, '');
}

export function canDefine(text: string): boolean {
  const words = countWords(wordToDefine(text));
  return words > 0 && words <= MAX_WORDS_TO_DEFINE;
}

/** Also in scripts that have no spaces between words. */
function countWords(text: string): number {
  const segments = new Intl.Segmenter(undefined, {granularity: 'word'}).segment(text.replace(JOINT, ''));
  return [...segments].filter(({isWordLike}) => isWordLike).length;
}

/** What to ask a dictionary for, in this order: most tell capitals apart, and a word that begins a sentence has one. */
export function wordCandidates(word: string): string[] {
  return [...new Set([word.toLowerCase(), word])];
}

/** Whether what is in the element is no part of the word or sentence around it. */
function isApart(element: Element): boolean {
  if (element.localName === 'br') return true;
  const style = element.ownerDocument.defaultView?.getComputedStyle(element);
  // For CSS, what floats is a block, too, but the letter of a drop cap belongs to its word.
  return !!style && !/^(inline|ruby|contents|none)/.test(style.display) && !/^(left|right|inline)/.test(style.float);
}

// The nodes are of the book's own window, whose classes aren't those of this one.
function isText(node: Node): node is Text {
  return node.nodeType === Node.TEXT_NODE || node.nodeType === Node.CDATA_SECTION_NODE;
}

function isElement(node: Node): node is Element {
  return node.nodeType === Node.ELEMENT_NODE;
}
