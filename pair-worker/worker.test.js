import { test, after } from 'node:test'
import assert from 'node:assert/strict'
import {generateKeyPairSync, verify} from 'node:crypto'
import { Miniflare, Response, convertV4MiniflareOptions } from 'miniflare'

const origin = 'https://test.invalid'
const exchanges = []
const {privateKey, publicKey} = generateKeyPairSync('ec',{namedCurve:'prime256v1'})
const mf = new Miniflare(convertV4MiniflareOptions({
  name:"nyantv-pair", cf:false, unsafeEphemeralDurableObjects: true, modules: true, scriptPath: './worker.js', compatibilityDate: '2026-06-01',
  durableObjects: { SESSIONS: { className: 'PairSession', useSQLite: true } },
  bindings: { PUBLIC_ORIGIN: origin, MAL_CLIENT_ID: 'm', MAL_CLIENT_SECRET: 'mock',
    ANILIST_CLIENT_ID: 'a', ANILIST_ORIGIN:'https://test.run.app',
    ANILIST_SIGNING_KEY:privateKey.export({format:'der',type:'pkcs8'}).toString('base64') },
  outboundService: async req => {
    const body = req.headers.get('content-type') === 'application/json'
      ? await req.json() : Object.fromEntries(new URLSearchParams(await req.text()))
    const signature=req.headers.get('x-nyan-signature')
    exchanges.push({ url: req.url, body, signature })
    if (body.code === 'invalid') return Response.json({error:'invalid_grant',description:'private details'}, {status:400})
    return Response.json({ access_token: 'simulated', refresh_token: body.client_id === 'm' ? 'rotated' : null })
  }
}))
after(() => mf.dispose())
const call = (path, method='GET', headers={}, body) =>
  mf.dispatchFetch(origin + path, { method, headers, body, redirect:'manual' })
const start = async provider => (await call('/pair/new?provider='+provider,'POST')).json()
const poll = s => call('/pair/poll?id='+s.id,'POST',{authorization:'Bearer '+s.pollKey})
const submit = s => call('/pair?id='+s.id,'POST',{origin,'content-type':'application/x-www-form-urlencoded'},'pin='+s.pin)
const target = async r => new URL(r.headers.get('location') ?? (await r.text()).match(/href="([^"]+)"/)[1].replaceAll('&amp;','&'))

for (const provider of ['mal','anilist']) test(provider+' browser flow and one-time delivery', async () => {
  const s = await start(provider)
  assert.match(s.pin,/^[0-9]{6}$/)
  assert.equal((await poll(s)).status,200)
  assert.equal((await poll({...s,pollKey:s.id})).status,403)
  const form = await call('/pair?id='+s.id)
  assert.equal(form.headers.get('referrer-policy'),'same-origin')
  const html = await form.text()
  assert.ok(!html.includes(s.pollKey) && !html.includes(s.pin))
  const redirect = await submit(s)
  assert.equal(redirect.status,provider==='mal'?200:303)
  assert.equal(redirect.headers.get('referrer-policy'),'no-referrer')
  const auth = await target(redirect)
  assert.equal(auth.hostname, provider==='mal'?'myanimelist.net':'anilist.co')
  assert.equal(auth.searchParams.get('redirect_uri'),origin+'/callback')
  const cookie = redirect.headers.get('set-cookie').split(';')[0]
  assert.equal((await call('/pair?id='+s.id)).status,409)
  assert.equal((await target(await call('/pair?id='+s.id,'GET',{cookie}))).href,auth.href)
  assert.equal((await target(await call('/pair?id='+s.id,'POST',{cookie,origin}))).href,auth.href)
  const callback = '/callback?code=example&state='+auth.searchParams.get('state')
  assert.equal((await call(callback)).status,403)
  assert.equal((await call(callback+'bad','GET',{cookie})).status,403)
  assert.equal((await call(callback,'GET',{cookie})).status,200)
  const exchange = exchanges.at(-1)
  if(provider==='mal') {
    assert.equal(exchange.body.client_secret,'mock')
    assert.equal(exchange.body.code_verifier,auth.searchParams.get('code_challenge'))
    assert.equal(exchange.signature,null)
  } else {
    assert.equal(exchange.url,'https://test.run.app/exchange')
    assert.deepEqual(Object.keys(exchange.body),['time','code'])
    assert.ok(verify('sha256',Buffer.from(JSON.stringify(exchange.body)),
      {key:publicKey,dsaEncoding:'ieee-p1363'},Buffer.from(exchange.signature,'base64')))
  }
  assert.equal((await call(callback,'GET',{cookie})).status,403)
  const results = await Promise.all([poll(s),poll(s)])
  assert.deepEqual(results.map(r=>r.status).sort(),[200,410])
  const result = await results.find(r=>r.status===200).json()
  assert.equal(result.provider,provider)
  assert.equal(result.accessToken,'simulated')
  assert.equal(result.refreshToken,provider==='mal'?'rotated':null)
})
test('PIN retry preserves Origin and untrusted submissions stay blocked',async()=>{
  const s=await start('mal')
  for (const origin of ['null','https://other.invalid']) {
    const r=await call('/pair?id='+s.id,'POST',{origin,'content-type':'application/x-www-form-urlencoded'},'pin='+s.pin)
    assert.equal(r.status,403)
    assert.match(await r.text(),/verify this browser/)
  }
  const retry=await submit({...s,pin:'invalid'})
  assert.equal(retry.headers.get('referrer-policy'),'same-origin')
  assert.equal((await submit(s)).status,200)
})
test('cancel and lockout',async()=>{
  const s=await start('mal')
  assert.equal((await call('/pair?id='+s.id,'DELETE',{authorization:'Bearer '+s.pollKey})).status,200)
  assert.equal((await poll(s)).status,410)
  const t=await start('anilist')
  for(let n=1;n<=5;n++) assert.equal((await submit({...t,pin:'invalid'})).status,n===5?410:400)
  assert.equal((await poll(t)).status,410)
})
test('failed exchange never delivers tokens',async()=>{
  const s=await start('mal')
  const r=await submit(s)
  const state=(await target(r)).searchParams.get('state')
  const cookie=r.headers.get('set-cookie').split(';')[0]
  const result=await call('/callback?code=invalid&state='+state,'GET',{cookie})
  assert.equal(result.status,400)
  const html=await result.text()
  assert.match(html,/rejected or expired/)
  assert.doesNotMatch(html,/private details/)
  assert.equal((await (await poll(s)).json()).status,'failed')
})
test('refresh only goes to MAL',async()=>{
  const r=await call('/refresh/mal','POST',{'content-type':'application/json'},JSON.stringify({refreshToken:'old'}))
  assert.equal((await r.json()).refreshToken,'rotated')
  assert.equal(exchanges.at(-1).url,'https://myanimelist.net/v1/oauth2/token')
  assert.equal(exchanges.at(-1).body.refresh_token,'old')
})
