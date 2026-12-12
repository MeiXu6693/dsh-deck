// Blob URLs live in the creating document. Capture the click before the page
// removes its anchor or revokes the URL. There is no JavaScript-to-app bridge.
(() => {
  if (window !== window.top || window.__deckBlobReader) return
  const clicks = new Map()
  const reads = new Map()
  const remember = (map, key, value, ttl) => {
    if (map.size >= 4) map.delete(map.keys().next().value)
    map.set(key, value)
    setTimeout(() => { if (map.get(key) === value) map.delete(key) }, ttl)
  }
  function open(url, name) {
    if (!url.startsWith('blob:') || new URL(url).origin !== location.origin) return
    const entry = { name: name.slice(0, 512) }
    fetch(url).then(response => {
      if (!response.ok) throw Error()
      return response.blob()
    }).then(blob => { entry.blob = blob }, () => { entry.failed = true })
    return entry
  }
  document.addEventListener('click', event => {
    const link = event.target.closest?.('a[download]')
    if (!link?.href.startsWith('blob:')) return
    const entry = open(link.href, link.download)
    if (entry) remember(clicks, link.href, entry, 30000)
  }, true)
  window.__deckBlobReader = {
    start(id, url) {
      const entry = clicks.get(url) ?? open(url, '')
      clicks.delete(url)
      if (!entry) return false
      remember(reads, id, entry, 120000)
      return true
    },
    meta(id) {
      const entry = reads.get(id)
      if (!entry || entry.failed) return false
      return entry.blob ? { size: entry.blob.size, mime: entry.blob.type, name: entry.name } : null
    },
    take(id, offset, count) {
      const entry = reads.get(id)
      if (!entry || entry.failed) return false
      if (entry.part) {
        const part = entry.part
        entry.part = null
        entry.reading = false
        return part
      }
      if (!entry.reading) {
        entry.reading = true
        const reader = new FileReader()
        reader.onload = () => { entry.part = reader.result.split(',')[1] }
        reader.onerror = reader.onabort = () => { entry.failed = true }
        reader.readAsDataURL(entry.blob.slice(offset, offset + count))
      }
      return null
    },
    close(id) { reads.delete(id) },
  }
})()
