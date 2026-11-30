import { useEffect, useState } from 'react'
import { type Article, fetchPage } from './api'

type Loaded = {
  /** Which query these articles belong to */
  key: string
  status: 'loading' | 'error' | 'ready'
  error?: string
  articles: Article[]
  total: number
  cursor: string | null
}

/**
 * Articles from the server's whole database, page by page: one source's (`source`),
 * search results (`q`), or both. Nothing is fetched while `enabled` is false.
 */
export function usePagedArticles({ source, q, enabled = true }: { source?: string; q?: string; enabled?: boolean }) {
  const key = `${source ?? ''}\u001f${q ?? ''}`
  const [loaded, setLoaded] = useState<Loaded | null>(null)
  const [attempt, setAttempt] = useState(0)
  const [loadingMore, setLoadingMore] = useState(false)

  useEffect(() => {
    if (!enabled) return
    const controller = new AbortController()
    fetchPage({ source, q }, controller.signal)
      .then((page) =>
        setLoaded({ key, status: 'ready', articles: page.articles, total: page.total, cursor: page.nextCursor }),
      )
      .catch((e: Error) => {
        if (!controller.signal.aborted) {
          setLoaded({ key, status: 'error', error: e.message, articles: [], total: 0, cursor: null })
        }
      })
    return () => controller.abort()
  }, [key, source, q, enabled, attempt])

  // Until this query's first page arrives, it's loading (not the previous query's list)
  const current: Loaded =
    loaded?.key === key ? loaded : { key, status: 'loading', articles: [], total: 0, cursor: null }

  function loadMore() {
    const { cursor } = current
    if (!cursor || loadingMore) return
    setLoadingMore(true)
    fetchPage({ source, q, cursor })
      .then((page) =>
        setLoaded((l) =>
          l && l.key === key && l.cursor === cursor
            ? { ...l, articles: [...l.articles, ...page.articles], cursor: page.nextCursor }
            : l,
        ),
      )
      .catch(() => {}) // the button stays, so it can be tried again
      .finally(() => setLoadingMore(false))
  }

  return {
    articles: current.articles,
    status: current.status,
    error: current.error,
    total: current.total,
    hasMore: current.cursor !== null,
    loadingMore,
    loadMore,
    retry: () => setAttempt((n) => n + 1),
  }
}
