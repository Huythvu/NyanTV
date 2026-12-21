const {test} = require('node:test')
const assert = require('node:assert/strict')
const {generateKeyPairSync,sign} = require('node:crypto')
const http = require('node:http')
const {once} = require('node:events')

test('exchange enforces signature and freshness and returns only the access token',async t=>{
  const {publicKey,privateKey}=generateKeyPairSync('ec',{namedCurve:'prime256v1'})
  const realFetch=global.fetch
  const createServer=http.createServer
  let server, payload
  t.mock.method(http,'createServer',handler=>server=createServer(handler))
  t.mock.method(global,'fetch',async(url,options)=>{
    payload={url,...JSON.parse(options.body)}
    return Response.json({access_token:'test-only',other:'omit'})
  })
  Object.assign(process.env,{
    PUBLIC_KEY:publicKey.export({format:'der',type:'spki'}).toString('base64'),
    PORT:'0',CLIENT_ID:'mock',ANILIST_CLIENT_SECRET:'fixture',
    REDIRECT_URI:'https://test.invalid/callback'
  })
  require('./anilist.cjs')
  t.after(()=>server.close())
  await once(server,'listening')
  const url='http://127.0.0.1:'+server.address().port+'/exchange'
  function send(time,change=false) {
    const body=JSON.stringify({time,code:'example'})
    const signature=sign('sha256',Buffer.from(body),{key:privateKey,dsaEncoding:'ieee-p1363'})
    return realFetch(url,{method:'POST',headers:{'X-Nyan-Signature':signature.toString('base64')},
      body:change?body+' ':body})
  }
  assert.equal((await realFetch(url,{method:'POST'})).status,403)
  assert.equal((await send(Date.now(),true)).status,403)
  assert.equal((await send(Date.now()-120000)).status,403)
  assert.equal(payload,undefined)
  assert.deepEqual(await (await send(Date.now())).json(),{access_token:'test-only'})
  assert.equal(payload.url,'https://anilist.co/api/v2/oauth/token')
  assert.equal(payload.redirect_uri,'https://test.invalid/callback')
  assert.equal(payload.client_secret,'fixture')
  assert.equal((await send(Date.now())).status,403)
})
