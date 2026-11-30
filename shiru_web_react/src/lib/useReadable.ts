import { useEffect, useState } from 'react'
import { HttpError, type Readable } from './api'
import { loadReadable } from './readable'

type Loaded = {
  /** Which article this is */
  key: string
  status: 'loading' | 'error' | 'ready'
  readable?: Readable
  /** The server has no such article (it was cleaned up, or the link is wrong) */
  notFound?: boolean
}

/** An article and its text for the reader view. The first open can take a second or two. */
export function useReadable(source: string, id: string) {
  const key = `${source}\u001f${id}`
  const [loaded, setLoaded] = useState<Loaded | null>(null)
  const [attempt, setAttempt] = useState(0)

  useEffect(() => {
    let current = true
    // Often already under way (the tap started it) or done (opened before)
    loadReadable({ source, id })
      .then((readable) => current && setLoaded({ key, status: 'ready', readable }))
      .catch((e: Error) => {
        if (current) setLoaded({ key, status: 'error', notFound: e instanceof HttpError && e.status === 404 })
      })
    return () => {
      current = false
    }
  }, [key, source, id, attempt])

  const current: Loaded = loaded?.key === key ? loaded : { key, status: 'loading' }
  return { ...current, retry: () => setAttempt((n) => n + 1) }
}
