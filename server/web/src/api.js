// Calls to the server this page came from (protocol v1). The session cookie signs the page in (12.2); a change
// carries the header that tells the server it is the console's own request.
export async function api(method, path, body) {
  const headers = {}
  if (method !== 'GET' && method !== 'HEAD') headers['X-GeoCrew-Web'] = '1'
  if (body !== undefined) headers['Content-Type'] = 'application/json'
  const resp = await fetch(path, {
    method,
    headers,
    body: body === undefined ? undefined : JSON.stringify(body),
    credentials: 'same-origin',
  })
  let data = null
  try {
    data = await resp.json()
  } catch {
    // No body, as a 204.
  }
  if (!resp.ok) throw problem(resp, data)
  return { status: resp.status, data }
}

function problem(resp, data) {
  const e = new Error((data && data.message) || resp.statusText)
  e.status = resp.status
  e.code = data && data.error
  // Some answers say more, such as what a thing is like now.
  e.data = data
  return e
}

// What a call that went wrong says, for one made without api().
export async function failure(resp) {
  return problem(resp, await resp.json().catch(() => null))
}

// A name for this computer and browser, for the member's device list.
export function deviceName() {
  const ua = navigator.userAgent
  const system = /Windows/.test(ua)
    ? 'Windows'
    : /Mac OS X/.test(ua)
      ? 'macOS'
      : /Android/.test(ua)
        ? 'Android'
        : /iPhone|iPad/.test(ua)
          ? 'iOS'
          : /Linux/.test(ua)
            ? 'Linux'
            : ''
  const browser = /Edg\//.test(ua) ? 'Edge' : /Firefox\//.test(ua) ? 'Firefox' : /Chrome\//.test(ua) ? 'Chrome' : /Safari\//.test(ua) ? 'Safari' : 'Browser'
  return [system, browser].filter(Boolean).join(' · ')
}
