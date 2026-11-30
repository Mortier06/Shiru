import { startTransition, useEffect, useState } from 'react'
import { type Article, articleKey } from '../lib/api'
import ArticleCard from './ArticleCard'
import { secondaryButton } from './buttons'
import StatusMessage from './StatusMessage'

type Props = {
  articles: Article[]
  status: 'loading' | 'error' | 'ready'
  error?: string
  onRetry?: () => void
  showSource?: boolean
  emptyTitle?: string
  emptyDetail?: string
  emptyAction?: { label: string; onClick: () => void }
  /** "Load more" below the list, when there are older articles */
  more?: { onClick: () => void; loading: boolean } | null
}

export default function ArticleList({
  articles,
  status,
  error,
  onRetry,
  showSource,
  emptyTitle = 'No articles yet',
  emptyDetail,
  emptyAction,
  more,
}: Props) {
  // The first screenful at once, then the rest in steps between frames: 200 cards in one
  // go hold up the first paint (and every tap meanwhile) for a few hundred ms on a phone
  const [shown, setShown] = useState(FIRST)
  useEffect(() => {
    if (shown >= articles.length) return
    // The next frame, or 100 ms, whichever comes first: frames can stall (a page out of
    // sight, a busy or throttled browser), and the list must still fill up
    const more = () => startTransition(() => setShown((n) => n + STEP))
    const frame = requestAnimationFrame(more)
    const timer = setTimeout(() => {
      cancelAnimationFrame(frame)
      more()
    }, 100)
    return () => {
      cancelAnimationFrame(frame)
      clearTimeout(timer)
    }
  }, [shown, articles.length])

  if (status === 'loading') return <Skeleton />
  if (status === 'error') {
    return (
      <StatusMessage
        title="Couldn't load articles"
        detail={error ?? 'Is the API server running?'}
        action={onRetry && { label: 'Try again', onClick: onRetry }}
      />
    )
  }
  if (articles.length === 0) return <StatusMessage title={emptyTitle} detail={emptyDetail} action={emptyAction} />

  return (
    <>
      <ul className="border-t border-rule">
        {articles.slice(0, shown).map((a) => (
          <li key={articleKey(a)} className="border-b border-rule">
            <ArticleCard article={a} showSource={showSource} />
          </li>
        ))}
      </ul>
      {more && shown >= articles.length && (
        <div className="py-6 text-center">
          <button type="button" onClick={more.onClick} disabled={more.loading} className={`w-full max-w-xs ${secondaryButton}`}>
            {more.loading ? 'Loading…' : 'Load more'}
          </button>
        </div>
      )}
    </>
  )
}

/** Cards drawn at once (more than a tall phone shows), then per step */
const FIRST = 12
const STEP = 30

/** Placeholder rows in screentone while the articles load. */
function Skeleton() {
  return (
    <ul className="border-t border-rule" aria-label="Loading">
      {Array.from({ length: 6 }, (_, i) => (
        <li key={i} className="space-y-2 border-b border-rule py-3.5">
          <div className="screentone h-3 w-28 rounded-[2px]" />
          <div className="screentone h-4 w-11/12 rounded-[2px]" />
          <div className="screentone h-4 w-2/3 rounded-[2px]" />
        </li>
      ))}
    </ul>
  )
}
