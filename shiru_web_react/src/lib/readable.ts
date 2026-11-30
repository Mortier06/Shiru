import { type Article, articleKey, fetchReadable, type Readable } from './api'

/** Articles fetched for the reader, newest last: reopening one is instant */
const loaded = new Map<string, Promise<Readable>>()
const KEEP = 40

/**
 * The article and its text, fetched once and then kept. Called when a finger touches an
 * article in the list too, so the fetch starts while the tap is still going on.
 */
export function loadReadable(article: Pick<Article, 'source' | 'id'>): Promise<Readable> {
  const key = articleKey(article)
  let readable = loaded.get(key)
  if (!readable) {
    readable = fetchReadable(article)
    // A failure isn't kept: "Try again" asks the server again
    readable.catch(() => loaded.delete(key))
    loaded.set(key, readable)
    if (loaded.size > KEEP) loaded.delete(loaded.keys().next().value!)
  }
  return readable
}
