import { type RefObject, useEffect } from 'react'

/** Finger travel needed before letting go refreshes */
export const PULL_TRIGGER = 80

/**
 * Pull down from the top of the page to refresh (touch screens). The distance goes
 * straight into the indicator's style (`--pull`, `data-armed`), not through React: no
 * redraw of the page for every finger movement.
 */
export function usePullToRefresh(indicator: RefObject<HTMLElement | null>, onRefresh: () => void, enabled: boolean) {
  useEffect(() => {
    if (!enabled) return
    let startY: number | null = null
    let pull = 0
    const show = (px: number) => {
      pull = px
      const el = indicator.current
      if (!el) return
      el.style.setProperty('--pull', String(px))
      el.dataset.armed = String(px >= PULL_TRIGGER)
    }
    const start = (e: TouchEvent) => {
      startY = window.scrollY <= 0 && e.touches.length === 1 ? e.touches[0].clientY : null
    }
    const move = (e: TouchEvent) => {
      if (startY === null) return
      // Only while at the top: a pull, not a scroll back up the page
      if (window.scrollY > 0 && pull === 0) {
        startY = null
        return
      }
      show(Math.max(0, e.touches[0].clientY - startY))
    }
    const end = () => {
      if (startY !== null && pull >= PULL_TRIGGER) onRefresh()
      startY = null
      show(0)
    }
    window.addEventListener('touchstart', start, { passive: true })
    window.addEventListener('touchmove', move, { passive: true })
    window.addEventListener('touchend', end)
    window.addEventListener('touchcancel', end)
    return () => {
      window.removeEventListener('touchstart', start)
      window.removeEventListener('touchmove', move)
      window.removeEventListener('touchend', end)
      window.removeEventListener('touchcancel', end)
      show(0)
    }
  }, [indicator, onRefresh, enabled])
}
