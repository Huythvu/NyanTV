import { DurableObject } from 'cloudflare:workers'

const providers = {
  anilist: { name: 'AniList', auth: 'https://anilist.co/api/v2/oauth/authorize' },
  mal: { name: 'MyAnimeList', auth: 'https://myanimelist.net/v1/oauth2/authorize', token: 'https://myanimelist.net/v1/oauth2/token' },
}
const headers = {
  'cache-control': 'no-store', 'referrer-policy': 'no-referrer',
  'content-security-policy': "default-src 'none'; style-src 'unsafe-inline'; frame-ancestors 'none'; base-uri 'none'",
  'x-content-type-options': 'nosniff',
}
const json = (body, status = 200) => Response.json(body, { status, headers })
const failed = (status = 400) => json({ status: 'failed' }, status)
const random = () => crypto.randomUUID().replaceAll('-', '')
const cookie = '__Host-nyan='
const page = (message, extra = '', status = 200, policy = 'no-referrer') => new Response(
  `<!doctype html><meta name="viewport" content="width=device-width, initial-scale=1">
  <title>NyanTV pairing</title><style>body{background:#10101c;color:white;font:18px/1.5 system-ui;margin:12vh auto;padding:24px;max-width:390px}
  b{color:#c5bfff;letter-spacing:3px}input,button{box-sizing:border-box;font:inherit;width:100%;padding:14px;border:0;border-radius:12px;margin:6px 0}
  button{background:#c5bfff;color:#16152e;font-weight:bold}</style>
  <b>NYAN TV</b><h1>${message}</h1>${extra}`,
  { status, headers: { ...headers, 'referrer-policy': policy, 'content-type': 'text/html; charset=utf-8' } })

function continuePage(provider, target) {
  return page('Code accepted',
    `Finish connecting your account in this tab.
    <a style="display:block;text-align:center;margin-top:22px;padding:14px;background:#c5bfff;color:#16152e;font-weight:bold;border-radius:12px;text-decoration:none"
    rel="noreferrer" href="${target.replaceAll('&','&amp;')}">Open ${provider.name}</a>`)
}

function credentials(env, provider) {
  if (!Object.hasOwn(providers, provider)) return null
  const prefix = provider.toUpperCase()
  const client_id = env[prefix + '_CLIENT_ID']
  if (provider === 'anilist') {
    return client_id && env.ANILIST_SIGNING_KEY && /^https:\/\/[a-z0-9-]+(?:\.[a-z0-9-]+)*\.run\.app$/.test(env.ANILIST_ORIGIN)
      ? { client_id } : null
  }
  const client_secret = env[prefix + '_CLIENT_SECRET']
  return client_id && client_secret ? { client_id, client_secret } : null
}

async function exchange(env, provider, fields, diagnostic = {}) {
  const creds = credentials(env, provider)
  if (!creds) return null
  const headers = { Accept: 'application/json', 'User-Agent': 'NyanTV/2.0 (' + env.PUBLIC_ORIGIN + ')' }
  let endpoint = providers[provider].token
  let body
  if (provider === 'anilist') {
    endpoint = env.ANILIST_ORIGIN + '/exchange'
    body = JSON.stringify({ time: Date.now(), code: fields.code })
    const key = await crypto.subtle.importKey('pkcs8',
      Uint8Array.from(atob(env.ANILIST_SIGNING_KEY), c => c.charCodeAt(0)),
      { name: 'ECDSA', namedCurve: 'P-256' }, false, ['sign'])
    const sig = await crypto.subtle.sign({ name: 'ECDSA', hash: 'SHA-256' }, key, new TextEncoder().encode(body))
    headers['X-Nyan-Signature'] = btoa(String.fromCharCode(...new Uint8Array(sig)))
    headers['Content-Type'] = 'application/json'
  } else {
    headers['Content-Type'] = 'application/x-www-form-urlencoded'
    body = new URLSearchParams({ ...creds, ...fields })
  }
  const response = await fetch(endpoint, {
    method: 'POST', redirect: 'manual', signal: AbortSignal.timeout(18000), headers, body,
  })
  if (!response.ok) {
    const html = response.headers.get('content-type')?.includes('text/html')
    const text = await response.text()
    let error
    try { error = JSON.parse(text)?.error } catch {}
    const edgeCode = /^error code: (1[0-9]{3})$/i.exec(text.trim())?.[1]
    diagnostic.message = error === 'invalid_client' ? 'The provider rejected the app credentials.'
      : error === 'invalid_grant' ? 'The authorization code was rejected or expired.'
      : response.headers.get('cf-mitigated') === 'challenge' ? 'A Cloudflare challenge blocked the token request.'
      : edgeCode ? 'Network error ' + edgeCode + '.'
      : error === 'access_denied' ? 'Provider denied access.'
      : error === 'invalid_request' ? 'Provider rejected the token request format.'
      : html ? 'Token endpoint returned an HTML page (HTTP ' + response.status + ').'
      : 'Token request returned HTTP ' + response.status + (error ? ' (provider error).' : text ? ' (unrecognized response).' : ' (empty response).')
    return null
  }
  const data = await response.json()
  if (typeof data.access_token !== 'string' || !data.access_token) return null
  return { accessToken: data.access_token, refreshToken: data.refresh_token || null }
}

export default {
  async fetch(req, env) {
    try {
      const url = new URL(req.url)
      if (url.protocol !== 'https:' || url.origin !== env.PUBLIC_ORIGIN) return failed(403)
      const route = req.method + ' ' + url.pathname
      if (route === 'GET /health') return json({ status: 'ok' })
      if (Number(req.headers.get('content-length')) > 16384) return failed(413)
      if (env.AUTH_LIMIT && (route === 'POST /pair/new' || route === 'POST /refresh/mal')) {
        const key = route + ':' + (req.headers.get('CF-Connecting-IP') || 'unknown')
        if (!(await env.AUTH_LIMIT.limit({ key })).success) return failed(429)
      }
      if (route === 'POST /refresh/mal') {
        if (!req.headers.get('content-type')?.startsWith('application/json')) return failed()
        const { refreshToken } = await req.json()
        if (typeof refreshToken !== 'string' || !refreshToken || refreshToken.length > 8192) return failed()
        const result = await exchange(env, 'mal', { grant_type: 'refresh_token', refresh_token: refreshToken })
        return result ? json(result) : failed(502)
      }
      let id
      if (route === 'POST /pair/new') {
        if (!credentials(env, url.searchParams.get('provider'))) return failed(503)
        id = random()
      } else if (['GET /pair', 'POST /pair', 'POST /pair/poll', 'DELETE /pair'].includes(route)) {
        id = url.searchParams.get('id')
      } else if (route === 'GET /callback') {
        id = url.searchParams.get('state')?.split('.')[0]
      } else return failed(404)
      if (!/^[a-f0-9]{32}$/.test(id)) return failed()
      const stub = env.SESSIONS.get(env.SESSIONS.idFromName(id))
      if (route === 'POST /pair/new') url.searchParams.set('id', id)
      return await stub.fetch(url.toString(), {
        method: req.method, headers: req.headers, body: req.body, redirect: 'manual',
      })
    } catch { return failed(503) }
  }
}

export class PairSession extends DurableObject {
  async alarm() { await this.ctx.storage.deleteAll() }

  async fetch(req) {
    return this.ctx.blockConcurrencyWhile(async () => {
      const store = this.ctx.storage
      const url = new URL(req.url)
      const id = url.searchParams.get('id')
      const route = req.method + ' ' + url.pathname
      const s = await store.get('session')
      if (route === 'POST /pair/new') {
        if (s) return failed(409)
        const provider = url.searchParams.get('provider')
        const pin = String(crypto.getRandomValues(new Uint32Array(1))[0] % 1000000).padStart(6, '0')
        const pollKey = random() + random()
        const expires = Date.now() + 600000
        await store.setAlarm(expires)
        await store.put('session', { provider, pin, pollKey, expires, phase: 'pending', attempts: 0 })
        return json({ id, pin, pollKey, expiresIn: 600 })
      }
      if (!s || Date.now() >= s.expires) return json({ status: 'expired' }, 410)
      if (route === 'POST /pair/poll' || route === 'DELETE /pair') {
        if (req.headers.get('authorization') !== 'Bearer ' + s.pollKey) return failed(403)
        if (req.method === 'DELETE' || s.phase === 'done' || s.phase === 'failed') {
          await store.deleteAll()
          if (req.method === 'DELETE') return json({ status: 'cancelled' })
          return json({ status: s.phase, provider: s.provider, ...s.tokens })
        }
        return json({ status: 'pending' })
      }
      if (route === 'GET /callback') {
        const state = url.searchParams.get('state')
        const browser = req.headers.get('cookie')?.split(/; */).includes(cookie + s.browser)
        if (s.phase !== 'authorizing' || !browser || state !== s.state) return failed(403)
        const code = url.searchParams.get('code')
        // Consume state before the external call. Never accept a second callback.
        await store.put('session', { ...s, phase: 'failed' })
        let tokens
        const diagnostic = { message: code ? 'Could not read the token response.' : 'No authorization code was returned.' }
        if (code) {
          const fields = { code, grant_type: 'authorization_code', redirect_uri: url.origin + '/callback' }
          if (s.verifier) fields.code_verifier = s.verifier
          tokens = await exchange(this.env, s.provider, fields, diagnostic).catch(() => null)
        }
        if (!tokens || Date.now() >= s.expires) return page('Sign-in was not completed',
          (Date.now() >= s.expires ? 'Pairing expired.' : diagnostic.message) + ' Restart pairing on your TV.', 400)
        const expires = Math.min(s.expires, Date.now() + 60000)
        await store.setAlarm(expires)
        await store.put('session', { phase: 'done', provider: s.provider, pollKey: s.pollKey, expires, tokens })
        return page('Return to your TV', 'You can close this tab.')
      }
      const provider = providers[s.provider]
      if (s.phase === 'authorizing' && s.target &&
          req.headers.get('cookie')?.split(/; */).includes(cookie + s.browser) &&
          (req.method === 'GET' || req.headers.get('origin') === url.origin))
        return continuePage(provider, s.target)
      if (s.phase !== 'pending') return page('Pairing already started',
        'Continue in the original browser tab, or request a new code on the TV.', 409)
      const form = `Only continue if you started pairing on your own TV.
        <form method="post"><label>Enter the six digits on your TV
        <input type="text" name="pin" inputmode="numeric" pattern="[0-9]{6}" maxlength="6" required autofocus></label>
        <button>Continue to ${provider.name}</button></form>`
      // no-referrer can turn Origin into "null" on a browser form POST.
      const pinPage = (title, status = 200) => page(title, form, status, 'same-origin')
      if (route === 'GET /pair') return pinPage('Connect ' + provider.name)
      if (req.headers.get('origin') !== url.origin)
        return page('Couldn’t verify this browser', 'Scan the TV code again and open it in Safari or Chrome.', 403)
      if (!req.headers.get('content-type')?.startsWith('application/x-www-form-urlencoded'))
        return page('Couldn’t read the form', 'Scan the TV code again and retry.', 415)
      if ((await req.formData()).get('pin') !== s.pin) {
        if (++s.attempts >= 5) { await store.deleteAll(); return page('Restart pairing on your TV', '', 410) }
        await store.put('session', s)
        return pinPage('Incorrect code', 400)
      }
      const state = id + '.' + random()
      const browser = random()
      const params = new URLSearchParams({
        client_id: credentials(this.env, s.provider).client_id,
        response_type: 'code', redirect_uri: url.origin + '/callback', state,
      })
      if (s.provider === 'mal') {
        s.verifier = random() + random()
        params.set('code_challenge', s.verifier)
        params.set('code_challenge_method', 'plain')
      }
      const target = provider.auth + '?' + params
      await store.put('session', { ...s, phase: 'authorizing', state, browser, target })
      const response = s.provider === 'mal' ? continuePage(provider, target)
        : new Response(null, { status: 303, headers: { ...headers, Location: target } })
      response.headers.set('Set-Cookie', cookie + browser + '; Secure; HttpOnly; SameSite=Lax; Path=/; Max-Age=600')
      return response
    })
  }
}
