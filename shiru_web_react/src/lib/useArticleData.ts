import { useCallback, useEffect, useMemo, useRef, useState } from 'react'
import {
  type Article,
  type Snapshot,
  fetchArticles,
  fetchMutes,
  fetchPage,
  keepUnchanged,
  markAllRead as markAllReadOnServer,
  markRead,
  type Mutes,
  refreshNow,
  saveArticle,
  saveMutes,
  undoMarkAll,
  uniqueArticles,
} from './api'
import type { ArticlesState } from './articles'
import { FlagStore } from './flags'
import { noMutes } from './mutes'
import { loadReadable } from './readable'
import { NEW_VISIT_AFTER, readLastVisit, saveLastVisit } from './visits'

const REFETCH_EVERY = 5 * 60 * 1000
const HOUR = 60 * 60 * 1000

type Data = Omit<Snapshot, 'nextCursor' | 'mutes'> & {
  status: ArticlesState['status']
  error?: string
  loadedAt: number
  /** Older articles loaded with "Load more"; null until the first time */
  older: Article[] | null
  /** Where the next older page starts; null when there's nothing older */
  olderCursor: string | null
}

const empty: Data = {
  status: 'loading',
  articles: [],
  feeds: [],
  updatedAt: null,
  loadedAt: 0,
  older: null,
  olderCursor: null,
}

/** New articles from the server. Articles that drop off the newest list stay, among
 * the older ones, once those are loaded: no gap between the two. Articles that didn't
 * change keep their objects, so only changed cards redraw. */
function withSnapshot(prev: Data, snapshot: Snapshot): Data {
  const articles = keepUnchanged(prev.articles, snapshot.articles)
  const older = prev.older && (articles === prev.articles ? prev.older : uniqueArticles(prev.articles, prev.older))
  return {
    articles,
    feeds: snapshot.feeds,
    updatedAt: snapshot.updatedAt,
    status: 'ready',
    loadedAt: Date.now(),
    older,
    olderCursor: older ? prev.olderCursor : snapshot.nextCursor,
  }
}

/** Everything <Layout> shares with the pages: the articles and what you can do with them */
export function useArticleData(): ArticlesState {
  const [data, setData] = useState<Data>(empty)
  const [attempt, setAttempt] = useState(0)
  // When you last looked; null on a first visit
  const [lastVisit, setLastVisit] = useState(readLastVisit)
  const [loadingOlder, setLoadingOlder] = useState(false)
  const [refreshing, setRefreshing] = useState(false)
  // Saved and read, as changed here ahead of the server's next answer
  const [saved] = useState(
    () =>
      new FlagStore('saved', (article, on) =>
        saveArticle(article, on).then(() => {
          // Have the server fetch and keep the text now (and the app cache it), so a saved
          // article can be read later, offline, or after the site has taken it down
          if (on) loadReadable(article).catch(() => {})
        }),
      ),
  )
  const [read] = useState(() => new FlagStore('read', markRead))
  const [mutes, setMutesHere] = useState<Mutes>(noMutes)
  // Bumped at every change made here: an answer asked for before it has older mutes
  const mutesChanged = useRef(0)

  useEffect(() => {
    const controller = new AbortController()
    let retry: ReturnType<typeof setTimeout> | undefined

    const mutesAsked = mutesChanged.current
    // The mutes come along with the articles. Same as before: the same object, so the
    // lists filtered with them aren't filtered again.
    const takeMutes = (next: Mutes) => {
      if (mutesChanged.current !== mutesAsked) return
      setMutesHere((prev) => (JSON.stringify(prev) === JSON.stringify(next) ? prev : next))
    }

    fetchArticles(controller.signal)
      .then((snapshot) => {
        if (snapshot.mutes) takeMutes(snapshot.mutes)
        // An answer kept (offline) from before the server sent them along
        else fetchMutes(controller.signal).then(takeMutes).catch(() => {})
        // The server answers before its first fetch of the feeds is done; ask again shortly
        if (!snapshot.updatedAt) {
          retry = setTimeout(() => setAttempt((n) => n + 1), 2000)
          return
        }
        setData((prev) => withSnapshot(prev, snapshot))
      })
      .catch((e: Error) => {
        if (controller.signal.aborted) return
        // A failed background refetch keeps the articles already on screen
        setData((d) => (d.status === 'ready' ? d : { ...empty, status: 'error', error: e.message }))
      })

    return () => {
      controller.abort()
      clearTimeout(retry)
    }
  }, [attempt])

  // Leaving the app records the time. Coming back fetches again, and after a longer
  // break also moves "new" to what was published since you left.
  // While the app is open it also fetches every few minutes; the list stays on screen.
  useEffect(() => {
    const onVisibility = () => {
      if (document.visibilityState === 'hidden') {
        saveLastVisit(Date.now())
        return
      }
      const left = readLastVisit()
      if (left && Date.now() - left > NEW_VISIT_AFTER) setLastVisit(left)
      setAttempt((n) => n + 1)
    }
    const refetch = () => {
      if (document.visibilityState === 'visible') setAttempt((n) => n + 1)
    }
    document.addEventListener('visibilitychange', onVisibility)
    const timer = setInterval(refetch, REFETCH_EVERY)
    return () => {
      document.removeEventListener('visibilitychange', onVisibility)
      clearInterval(timer)
    }
  }, [])

  // Everything below keeps its identity until it really changes: pages and cards only
  // redraw when what they show changed (not on every move between pages)
  const reload = useCallback(() => {
    setData(empty)
    setAttempt((n) => n + 1)
  }, [])

  const olderCursor = data.olderCursor
  const loadOlder = useCallback(() => {
    const cursor = olderCursor
    if (!cursor || loadingOlder) return
    setLoadingOlder(true)
    fetchPage({ cursor })
      .then((page) =>
        setData((d) =>
          // Only if nothing reset the list meanwhile
          d.olderCursor === cursor
            ? { ...d, older: [...(d.older ?? []), ...page.articles], olderCursor: page.nextCursor }
            : d,
        ),
      )
      .catch(() => {}) // the button stays, so it can be tried again
      .finally(() => setLoadingOlder(false))
  }, [olderCursor, loadingOlder])

  const refresh = useCallback(() => {
    if (refreshing) return
    setRefreshing(true)
    refreshNow()
      .then((snapshot) => setData((prev) => withSnapshot(prev, snapshot)))
      .catch(() => {}) // the status keeps its last "Updated …"
      .finally(() => setRefreshing(false))
  }, [refreshing])

  const setMutes = useCallback((next: Mutes) => {
    mutesChanged.current++
    setMutesHere(next)
    saveMutes(next)
      .then(setMutesHere) // cleaned by the server: trimmed, no repeats
      .catch(() => fetchMutes().then(setMutesHere).catch(() => {})) // refused: what the server has
  }, [])

  const articles = useMemo(
    () => (data.older ? uniqueArticles(data.articles, data.older) : data.articles),
    [data.articles, data.older],
  )
  // First visit: the last hour counts as new
  const newSince = lastVisit ?? data.loadedAt - HOUR
  const card = useMemo(
    () => ({ loadedAt: data.loadedAt, newSince, saved, read }),
    [data.loadedAt, newSince, saved, read],
  )

  const updatedAt = data.updatedAt
  const markAllRead = useCallback(async () => {
    if (!updatedAt) return null
    const unread = articles.filter((a) => !read.get(a))
    read.setLocal(unread, true) // at once; the server follows
    try {
      const { marked, stamp } = await markAllReadOnServer(updatedAt)
      setAttempt((n) => n + 1) // fresh from the server: older pages and other devices agree
      const undo = () => {
        read.setLocal(unread, false)
        undoMarkAll(stamp)
          .then(() => setAttempt((n) => n + 1))
          .catch(() => read.setLocal(unread, true))
      }
      return { marked, undo }
    } catch (e) {
      read.forget(unread)
      throw e
    }
  }, [updatedAt, articles, read])

  return useMemo(
    () => ({
      articles,
      feeds: data.feeds,
      updatedAt: data.updatedAt,
      loadedAt: data.loadedAt,
      newSince,
      status: data.status,
      error: data.error,
      reload,
      hasOlder: olderCursor !== null,
      loadingOlder,
      loadOlder,
      refresh,
      refreshing,
      saved,
      read,
      markAllRead,
      mutes,
      setMutes,
      card,
    }),
    [articles, data.feeds, data.updatedAt, data.loadedAt, newSince, data.status, data.error, reload, olderCursor, loadingOlder, loadOlder, refresh, refreshing, saved, read, markAllRead, mutes, setMutes, card],
  )
}
