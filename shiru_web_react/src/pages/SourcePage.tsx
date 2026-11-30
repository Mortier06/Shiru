import { Eye, EyeOff } from 'lucide-react'
import { useMemo } from 'react'
import { useParams } from 'react-router'
import ArticleList from '../components/ArticleList'
import PageTitle from '../components/PageTitle'
import Problem from '../components/Problem'
import { useArticles } from '../lib/articles'
import { isMuted } from '../lib/mutes'
import { timeAgo } from '../lib/time'
import { usePagedArticles } from '../lib/usePagedArticles'

export default function SourcePage() {
  const { name = '' } = useParams()
  const { feeds, loadedAt, mutes, setMutes } = useArticles()
  // Everything the server has from this source, page by page
  const list = usePagedArticles({ source: name })
  const feed = feeds.find((f) => f.name === name)
  // Muted words hide articles here too; the source itself being muted only affects Latest
  const shown = useMemo(() => list.articles.filter((a) => !isMuted(a, mutes, { sources: false })), [list.articles, mutes])
  const hiddenHere = list.articles.length - shown.length
  const mutedSource = mutes.sources.includes(name)
  const toggleMuted = () =>
    setMutes({ ...mutes, sources: mutedSource ? mutes.sources.filter((s) => s !== name) : [...mutes.sources, name] })

  return (
    <>
      <PageTitle title={name} back={{ to: '/sources', label: 'Sources' }} />
      {feed?.error && (
        <Problem>
          <p className="font-bold">
            This feed isn’t updating
            {feed.lastSuccess ? `; it last worked ${timeAgo(feed.lastSuccess, loadedAt)}.` : ' and has never worked.'}
          </p>
          <p className="mt-1 break-words">{feed.error}</p>
        </Problem>
      )}
      {list.status === 'ready' && list.total > 0 && (
        <p className="mb-3 text-ink-2">
          <strong className="text-ink">{list.total} {list.total === 1 ? 'article' : 'articles'}</strong> from the last 6
          months{hiddenHere > 0 && `, ${hiddenHere} hidden by muted words`}.
        </p>
      )}
      <button
        type="button"
        onClick={toggleMuted}
        aria-pressed={mutedSource}
        className="mb-3.5 flex min-h-9 items-center gap-2 rounded-full border-[1.5px] border-frame px-3 text-[13.5px] font-bold transition-colors active:bg-rule"
      >
        {mutedSource ? (
          <>
            <EyeOff className="size-4" strokeWidth={2} aria-hidden /> Hidden from Latest: show again
          </>
        ) : (
          <>
            <Eye className="size-4" strokeWidth={2} aria-hidden /> Hide from Latest
          </>
        )}
      </button>
      <ArticleList
        articles={shown}
        status={list.status}
        error={list.error}
        onRetry={list.retry}
        showSource={false}
        emptyTitle={feed?.error ? 'No articles to show' : undefined}
        more={list.hasMore ? { onClick: list.loadMore, loading: list.loadingMore } : null}
      />
    </>
  )
}
