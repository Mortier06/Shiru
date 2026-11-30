/**
 * One ResizeObserver for every element that needs one (each card's description),
 * instead of one each: hundreds of observers when several lists are kept.
 */
const callbacks = new Map<Element, () => void>()
let observer: ResizeObserver | null = null

/** Calls `onResize` when `element` changes size (and once soon after this call).
 * Returns the function that stops it. */
export function observeSize(element: Element, onResize: () => void): () => void {
  observer ??= new ResizeObserver((entries) => {
    for (const entry of entries) callbacks.get(entry.target)?.()
  })
  callbacks.set(element, onResize)
  observer.observe(element)
  return () => {
    callbacks.delete(element)
    observer?.unobserve(element)
  }
}
