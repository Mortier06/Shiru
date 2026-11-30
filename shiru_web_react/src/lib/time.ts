const formats = {
  long: new Intl.RelativeTimeFormat(undefined, { numeric: 'auto' }),
  /** "34m ago", "3h ago": for narrow screens */
  short: new Intl.RelativeTimeFormat(undefined, { numeric: 'auto', style: 'narrow' }),
}

const units: [Intl.RelativeTimeFormatUnit, number][] = [
  ['year', 60 * 60 * 24 * 365],
  ['month', 60 * 60 * 24 * 30],
  ['week', 60 * 60 * 24 * 7],
  ['day', 60 * 60 * 24],
  ['hour', 60 * 60],
  ['minute', 60],
]

/** "5 minutes ago", "yesterday", "3 weeks ago" (short: "5m ago", "3w ago") */
export function timeAgo(iso: string, now: number, style: keyof typeof formats = 'long'): string {
  const seconds = (new Date(iso).getTime() - now) / 1000
  for (const [unit, size] of units) {
    if (Math.abs(seconds) >= size) return formats[style].format(Math.trunc(seconds / size), unit)
  }
  return 'just now'
}
