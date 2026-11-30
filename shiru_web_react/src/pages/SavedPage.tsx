import { useEffect, useState } from 'react'
import ArticleList from '../components/ArticleList'
import PageTitle from '../components/PageTitle'
import { type Article, fetchSaved } from '../lib/api'
import { usePageActive } from '../lib/pageActive'

type Loaded = { status: 'loading' | 'error' | 'ready'; error?: string; articles: Article[] }

export default function SavedPage() {
  const [loaded, setLoaded] = useState<Loaded>({ status: 'loading', articles: [] })
  const [attempt, setAttempt] = useState(0)

  const shown = usePageActive()

  // Fetched each time the tab is shown. An article unsaved here stays in the list until
  // you leave, so a mistaken tap can be undone with a second one.
  useEffect(() => {
    if (!shown) return
    const controller = new AbortController()
    fetchSaved(controller.signal)
      .then((articles) => setLoaded({ status: 'ready', articles }))
      .catch((e: Error) => {
        if (!controller.signal.aborted) setLoaded({ status: 'error', error: e.message, articles: [] })
      })
    return () => controller.abort()
  }, [attempt, shown])

  return (
    <>
      <PageTitle title="Saved" />
      {loaded.status === 'ready' && loaded.articles.length > 0 && (
        <p className="mb-3.5 max-w-[62ch] text-ink-2">Kept until you remove them, also after the 6-month clean-up.</p>
      )}
      <ArticleList
        articles={loaded.articles}
        status={loaded.status}
        error={loaded.error}
        onRetry={() => {
          setLoaded({ status: 'loading', articles: [] })
          setAttempt((n) => n + 1)
        }}
        emptyTitle="Nothing saved yet"
        emptyDetail="Tap the bookmark on an article to keep it here."
      />
    </>
  )
}
