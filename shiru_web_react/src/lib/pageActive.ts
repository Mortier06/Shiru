import { createContext, useContext } from 'react'

/** Whether the page is the one on screen: pages stay in the page, hidden, after you
 * leave them (see Layout) */
export const PageActiveContext = createContext(true)

export function usePageActive(): boolean {
  return useContext(PageActiveContext)
}
