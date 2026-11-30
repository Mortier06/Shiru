import { useCallback, useState } from 'react'

/** A yes/no kept in this browser (a per-device preference, like "Hide read") */
export function useStoredFlag(key: string): [boolean, (on: boolean) => void] {
  const [on, setOn] = useState(() => {
    try {
      return localStorage.getItem(key) === '1'
    } catch {
      return false // private mode, blocked storage: off
    }
  })
  const set = useCallback(
    (next: boolean) => {
      setOn(next)
      try {
        localStorage.setItem(key, next ? '1' : '0')
      } catch {
        // not remembered, still works for now
      }
    },
    [key],
  )
  return [on, set]
}
