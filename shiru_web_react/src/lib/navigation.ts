import { createContext, useCallback, useContext, useLayoutEffect, useRef } from 'react'
import { type Location, type NavigateOptions, useNavigate } from 'react-router'

/**
 * Navigation for article cards that doesn't redraw them.
 *
 * React Router's useLocation, useNavigate and <Link> all follow the location, and a
 * <Routes location={…}> hands its children a new one at every render of <Layout> (every
 * move between pages, every fetch). 200 cards following it would all redraw each time.
 * These two never change for a card, so its memo holds.
 */

/** The list page a card is shown on (each kept page in Layout has its own), so the
 * reader view knows which list to keep underneath. A function, read at the tap: the
 * page's location is a new object at every visit, the function stays the same. */
export const ListLocationContext = createContext<() => Location | null>(() => null)

/** For <Layout>: the function above for one kept page */
export function useLatest<T>(value: T): () => T {
  const latest = useRef(value)
  useLayoutEffect(() => {
    latest.current = value
  })
  return useCallback(() => latest.current, [])
}

type Go = (to: string, options?: NavigateOptions) => void

/** React Router's navigate, as one function that keeps its identity */
export const GoContext = createContext<Go>(() => {})

/** For <Layout>: a navigate that never changes, always calling the newest one */
export function useStableNavigate(): Go {
  const navigate = useNavigate()
  const latest = useRef(navigate)
  useLayoutEffect(() => {
    latest.current = navigate
  })
  return useCallback<Go>((to, options) => void latest.current(to, options), [])
}

/** An internal link that opens like <Link> does (a plain click), and like any link
 * otherwise (a new tab with ctrl/cmd, a middle click) */
export function useLinkClick(to: string, options?: () => NavigateOptions) {
  const go = useContext(GoContext)
  return (event: React.MouseEvent<HTMLAnchorElement>) => {
    if (event.defaultPrevented || event.button !== 0 || event.metaKey || event.ctrlKey || event.shiftKey || event.altKey) {
      return
    }
    event.preventDefault()
    go(to, options?.())
  }
}
