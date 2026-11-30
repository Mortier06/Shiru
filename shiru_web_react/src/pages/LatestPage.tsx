import { RefreshCw, X } from 'lucide-react'
import { useCallback, useMemo, useRef, useState } from 'react'
import { Link } from 'react-router'
import ArticleList from '../components/ArticleList'
import { textField } from '../components/buttons'
import Toast from '../components/Toast'
import { isNew, useArticles } from '../lib/articles'
import { useFlagVersion } from '../lib/flags'
import { isMuted } from '../lib/mutes'
import { usePageActive } from '../lib/pageActive'
import { usePullToRefresh } from '../lib/pullToRefresh'
import { useStoredFlag } from '../lib/stored'
import { useDebounced } from '../lib/useDebounced'
import { usePagedArticles } from '../lib/usePagedArticles'

/** Searches start from this many characters */
const MIN_SEARCH = 2

export default function LatestPage() {
  const latest = useArticles()
  const [input, setInput] = useState('')
  const query = useDebounced(input.trim(), 300)
  const searching = query.length >= MIN_SEARCH
  // Search covers everything the server has (6 months), not only what's loaded here
  const results = usePagedArticles({ q: query, enabled: searching })

  const shown = usePageActive()

  // Muted words and sources stay out of Latest; "Hide read" (this device) leaves out what
  // the server had as read when the list loaded, so an article read just now doesn't
  // vanish from under you: it goes at the next refresh
  const [hideRead, setHideRead] = useStoredFlag('shiru:hide-read')
  const notMuted = useMemo(
    () => latest.articles.filter((a) => !isMuted(a, latest.mutes, { sources: true })),
    [latest.articles, latest.mutes],
  )
  const mutedCount = latest.articles.length - notMuted.length
  const visible = useMemo(() => (hideRead ? notMuted.filter((a) => !a.read) : notMuted), [notMuted, hideRead])
  useFlagVersion(latest.read) // the count below follows every article read
  const unread = notMuted.filter((a) => !latest.read.get(a)).length

  const [toast, setToast] = useState<{ text: string; undo?: () => void } | null>(null)
  const closeToast = useCallback(() => setToast(null), [])
  async function markAll() {
    try {
      const done = await latest.markAllRead()
      if (done) setToast({ text: `Marked ${done.marked} as read`, undo: done.undo })
    } catch {
      setToast({ text: 'Couldn’t reach the server' })
    }
  }

  // Pull down from the top to fetch the feeds now
  const pull = useRef<HTMLDivElement>(null)
  usePullToRefresh(pull, latest.refresh, shown && !searching)

  const sourceCount = new Set(latest.feeds.map((f) => f.name)).size || new Set(latest.articles.map((a) => a.source)).size
  // New = published since your last visit, and not read yet
  const newCount = notMuted.filter((a) => isNew(a, latest.newSince) && !latest.read.get(a)).length

  return (
    <>
      <h1 className="sr-only">Latest</h1>
      <div ref={pull} aria-hidden className="pull" data-refreshing={latest.refreshing}>
        <RefreshCw className="size-5" strokeWidth={2.2} />
      </div>
      <p className="mt-2.5 mb-3.5 max-w-[62ch] text-ink-2" aria-live="polite">
  
      {searching ? (
          results.status === 'ready' ? (
            <>
              <strong className="text-ink">
                {results.total} {results.total === 1 ? 'article' : 'articles'}
              </strong>{' '}
              match “{query}” in the last 6 months.
            </>
          ) : (
            <>Searching the last 6 months…</>
          )
        ) : latest.status === 'ready' ? (
          <>
            Newest from <strong className="text-ink">{sourceCount} {sourceCount === 1 ? 'source' : 'sources'}</strong>
            {newCount > 0 && (
              <>
                ,{' '}
                <span className="rounded-[2px] bg-spot px-1 whitespace-nowrap text-on-spot">{newCount} new</span>
              </>
            )}
            .
          </>
        ) : (
          ' '
        )}
      </p>
      <div className="relative mb-[18px] flex">
        <input
          type="search"
          value={input}
          onChange={(e) => setInput(e.target.value)}
          placeholder="Search articles"
          autoComplete="off"
          enterKeyHint="search"
          aria-label="Search articles"
          className={`flex-1 pr-11 [&::-webkit-search-cancel-button]:hidden ${textField}`}
        />
        {input && (
          <button
            type="button"
            onClick={() => setInput('')}
            aria-label="Clear search"
            className="absolute inset-y-0 right-0 grid w-11 place-items-center text-ink-2"
          >
            <X className="size-5" strokeWidth={1.9} aria-hidden />
          </button>
        )}
      </div>

      {!searching && latest.status === 'ready' && (
        <div className="-mt-2 mb-3 flex flex-wrap items-center justify-between gap-x-3 gap-y-1.5 text-[13.5px]">
          <span className="text-ink-2">
            <b className="text-ink">{unread}</b> unread
            {mutedCount > 0 && (
              <>
                {' · '}
                <Link to="/sources#muted" className="underline underline-offset-2">
                  {mutedCount} muted
                </Link>
              </>
            )}
          </span>
          <span className="flex gap-1.5">
            <button
              type="button"
              onClick={() => setHideRead(!hideRead)}
              aria-pressed={hideRead}
              className={`min-h-9 rounded-full border-[1.5px] px-3 font-bold transition-colors ${
                hideRead ? 'border-ink bg-ink text-paper' : 'border-frame text-ink active:bg-rule'
              }`}
            >
              Hide read
            </button>
            <button
              type="button"
              onClick={markAll}
              disabled={unread === 0}
              className="min-h-9 rounded-full border-[1.5px] border-frame px-3 font-bold text-ink transition-colors active:bg-rule disabled:opacity-40"
            >
              Mark all read
            </button>
          </span>
        </div>
      )}

      {searching ? (
        <ArticleList
          articles={results.articles}
          status={results.status}
          error={results.error}
          onRetry={results.retry}
          emptyTitle={`Nothing matches “${query}”`}
          emptyDetail="Every word has to appear, in the title, summary or source."
          emptyAction={{ label: 'Clear search', onClick: () => setInput('') }}
          more={results.hasMore ? { onClick: results.loadMore, loading: results.loadingMore } : null}
        />
      ) : (
        <ArticleList
          articles={visible}
          status={latest.status}
          error={latest.error}
          onRetry={latest.reload}
          {...(hideRead && notMuted.length > 0
            ? {
                emptyTitle: 'All caught up',
                emptyDetail: 'Nothing unread among the newest articles.',
                emptyAction: { label: 'Show read', onClick: () => setHideRead(false) },
              }
            : {})}
          more={latest.hasOlder ? { onClick: latest.loadOlder, loading: latest.loadingOlder } : null}
        />
      )}
      {toast && shown && (
        <Toast
          text={toast.text}
          action={toast.undo && { label: 'Undo', onClick: toast.undo }}
          onClose={closeToast}
        />
      )}
    </>
  )
}
