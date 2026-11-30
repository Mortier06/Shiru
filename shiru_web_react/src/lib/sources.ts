import type { Article, FeedStatus } from './api'

export type SourceSummary = {
  name: string
  /** Articles the server has from it */
  count: number
  /** The newest one's publication time */
  latest: string | null
  /** Set when the feed's last fetch failed */
  failing: { lastSuccess: string | null } | null
}

/**
 * One line per source for the Sources page, by name. Every feed is listed, also one
 * that never worked and so has no articles. Counts come from the server; until it
 * has sent them (just after a restart), the loaded articles are counted instead.
 */
export function summarizeSources(articles: Article[], feeds: FeedStatus[]): SourceSummary[] {
  const byName = new Map<string, SourceSummary>()
  const get = (name: string) => {
    let s = byName.get(name)
    if (!s) {
      s = { name, count: 0, latest: null, failing: null }
      byName.set(name, s)
    }
    return s
  }

  for (const a of articles) {
    const s = get(a.source)
    s.count++
    if (a.published && (!s.latest || a.published > s.latest)) s.latest = a.published
  }
  for (const f of feeds) {
    const s = get(f.name)
    if (f.articles > 0) s.count = f.articles
    s.failing = f.error ? { lastSuccess: f.lastSuccess } : null
  }
  return [...byName.values()].sort((a, b) => a.name.localeCompare(b.name))
}
