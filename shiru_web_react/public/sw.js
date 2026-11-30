// Shiru service worker: lets the app open without a connection, showing the
// articles it saw last. Registered in main.tsx, only in production builds.

const SHELL = 'shiru-shell-v5' // the app itself: index.html, JS, CSS, fonts
const DATA = 'shiru-data-v2' // the last /articles, /articles/saved and /articles/mutes responses
const READER = 'shiru-reader-v1' // articles opened in the reader view, the newest ones
const READER_KEEP = 150
const PRECACHE = ['/', '/icon.png', '/logo.png', '/fonts/quattro-regular.woff2', '/fonts/quattro-bold.woff2']
// How long to wait for the server before showing the cached copy instead: a connection
// this slow is as good as offline (a train, a basement), and the Pi answers in 0.1 s
const NETWORK_WAIT = 4000

self.addEventListener('install', (event) => {
  event.waitUntil(
    caches
      .open(SHELL)
      .then((cache) => cache.addAll(PRECACHE))
      .then(() => self.skipWaiting()),
  )
})

// Remove caches from older versions of this file
self.addEventListener('activate', (event) => {
  event.waitUntil(
    caches
      .keys()
      .then((keys) => Promise.all(keys.filter((k) => ![SHELL, DATA, READER].includes(k)).map((k) => caches.delete(k))))
      .then(() => self.clients.claim()),
  )
})

self.addEventListener('fetch', (event) => {
  const { request } = event
  const url = new URL(request.url)
  // Only our own GET requests
  if (request.method !== 'GET' || url.origin !== self.location.origin) return
  // Thumbnails: the browser's own cache keeps them (a week), so this cache can't grow forever.
  // Older pages and search: only online.
  if (url.pathname === '/thumb' || url.pathname === '/articles/page') return
  // The Android app's download: straight from the server. (As a navigation it would
  // otherwise be stored as the app's page, '/', below.)
  if (url.pathname.startsWith('/android/')) return

  if (request.mode === 'navigate') {
    // Every page (/, /saved, /sources/BBC%20World, ...) is the same index.html. Checked
    // first, so opening a page never gets an API answer instead. From the cache at once:
    // opening the app must never wait for the network (a phone waking up can take
    // seconds to reconnect its VPN, and iOS shows a black screen until the page draws).
    // A fresh copy is fetched alongside, so a new version shows from the next start.
    event.respondWith(cacheThenUpdate(event, SHELL, '/'))
  } else if (['/articles', '/articles/saved', '/articles/mutes'].includes(url.pathname)) {
    // The last answer is kept, so the newest articles and Saved open offline too
    event.respondWith(networkFirst(event, DATA))
  } else if (url.pathname === '/articles/read') {
    // Opened articles (and saved ones, which the app opens in the background) read offline
    event.respondWith(networkFirst(event, READER))
    event.waitUntil(trim(READER, READER_KEEP))
  } else if (url.pathname.startsWith('/assets/') || url.pathname.startsWith('/fonts/')) {
    // Built files have a hash in their name and never change, so the cache is always right
    event.respondWith(cacheFirst(request, SHELL))
  } else {
    // Everything else of ours: icons, the manifest
    event.respondWith(networkFirst(event, SHELL))
  }
})

// Fresh from the server when it answers in time. Otherwise (offline, a server error, or
// no answer within NETWORK_WAIT) the cached copy, if there is one; without one, it waits
// for the server. A late answer still updates the cache, for next time.
async function networkFirst(event, cacheName, cacheKey = event.request) {
  const cache = await caches.open(cacheName)
  const network = fetch(event.request).then((response) => {
    if (response.ok) event.waitUntil(cache.put(cacheKey, response.clone()))
    return response
  })
  // Kept alive until it's done, even after the cached copy was answered
  event.waitUntil(network.catch(() => {}))

  const cached = await cache.match(cacheKey)
  if (!cached) return network
  try {
    const response = await Promise.race([network, wait(NETWORK_WAIT)])
    return response?.ok ? response : cached // undefined: it took too long
  } catch {
    return cached // offline
  }
}

const wait = (ms) => new Promise((resolve) => setTimeout(resolve, ms))

// The cached copy straight away (or the server's, when nothing is cached yet); the
// server's answer replaces the cached copy for next time
async function cacheThenUpdate(event, cacheName, cacheKey) {
  const cache = await caches.open(cacheName)
  const network = fetch(event.request).then((response) => {
    if (response.ok) event.waitUntil(cache.put(cacheKey, response.clone()))
    return response
  })
  // Kept alive until it's done, also after the cached copy was answered
  event.waitUntil(network.catch(() => {}))
  return (await cache.match(cacheKey)) ?? network
}

async function cacheFirst(request, cacheName) {
  const cache = await caches.open(cacheName)
  const cached = await cache.match(request)
  if (cached) return cached
  const response = await fetch(request)
  if (response.ok) cache.put(request, response.clone())
  return response
}

// Keeps the newest `keep` entries (a cache lists its entries oldest first)
async function trim(cacheName, keep) {
  const cache = await caches.open(cacheName)
  const keys = await cache.keys()
  await Promise.all(keys.slice(0, Math.max(0, keys.length - keep)).map((key) => cache.delete(key)))
}
