/** Where a range is in this window, whether or not it is in the iframe of a book. */
export function rectInWindow(range: Range): DOMRect {
  const rect = range.getBoundingClientRect();
  const frame = range.startContainer.ownerDocument?.defaultView?.frameElement?.getBoundingClientRect();
  return new DOMRect(rect.left + (frame?.left ?? 0), rect.top + (frame?.top ?? 0), rect.width, rect.height);
}
