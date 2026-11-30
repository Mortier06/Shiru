import { useEffect, useLayoutEffect, useRef, useState } from 'react'
import { useLocation } from 'react-router'

/** Pixels to scroll before the dock reacts, so small movements don't flicker it */
const THRESHOLD = 8

/**
 * True while scrolling down (to hide the dock), false after scrolling up, near the top
 * of the page, at its very end, and on arriving at another page.
 */
export function useHideOnScroll() {
  const [hidden, setHidden] = useState(false)
  const { pathname, search } = useLocation()
  const page = pathname + search
  const ignoreUntil = useRef(0)

  // Moving to another page restores its scroll position (useScrollPerPage); that jump
  // isn't the user scrolling, so it mustn't hide the dock. Runs before the restore.
  useLayoutEffect(() => {
    ignoreUntil.current = performance.now() + 300
  }, [page])

  useEffect(() => {
    let last = window.scrollY
    const onScroll = () => {
      const y = window.scrollY
      if (performance.now() < ignoreUntil.current) {
        // The jump to the new page's position: show the dock there
        last = y
        setHidden(false)
        return
      }
      const atEnd = window.innerHeight + y >= document.documentElement.scrollHeight - 2
      if (y < 40 || atEnd) setHidden(false)
      else if (y > last + THRESHOLD) setHidden(true)
      else if (y < last - THRESHOLD) setHidden(false)
      if (Math.abs(y - last) > THRESHOLD) last = y
    }
    window.addEventListener('scroll', onScroll, { passive: true })
    return () => window.removeEventListener('scroll', onScroll)
  }, [])

  return hidden
}

/**
 * Each page keeps its own scroll position: back on Latest you're where you left it,
 * and a page you haven't seen yet starts at the top (the browser alone would keep
 * the previous page's position).
 */
export function useScrollPerPage() {
  const { pathname, search } = useLocation()
  // The query is part of the page: /read?source=…&id=… is one article
  const page = pathname + search
  const positions = useRef(new Map<string, number>())
  const current = useRef(page)

  useEffect(() => {
    const onScroll = () => positions.current.set(current.current, window.scrollY)
    window.addEventListener('scroll', onScroll, { passive: true })
    return () => window.removeEventListener('scroll', onScroll)
  }, [])

  // Before the browser paints the new page
  useLayoutEffect(() => {
    current.current = page
    window.scrollTo(0, positions.current.get(page) ?? 0)
  }, [page])
}
