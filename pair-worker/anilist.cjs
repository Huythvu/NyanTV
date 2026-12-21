// Cloud Run entry point. The Worker signs the exact body, including a short-lived timestamp.
const {createServer} = require('node:http')
const {createPublicKey, verify} = require('node:crypto')
const {PUBLIC_KEY, CLIENT_ID, REDIRECT_URI, ANILIST_CLIENT_SECRET, PORT} = process.env
const key = createPublicKey({key:Buffer.from(PUBLIC_KEY,'base64'),format:'der',type:'spki'})
const secret = ANILIST_CLIENT_SECRET.trim()
if (!secret || !CLIENT_ID || !REDIRECT_URI) throw Error('Missing configuration')
const seen = new Set()
createServer(async (req,res)=>{
  const send = (status,data={})=>{
    res.writeHead(status,{'content-type':'application/json','cache-control':'no-store'})
    res.end(JSON.stringify(data))
  }
  try {
    if(req.method!=='POST' || req.url!=='/exchange') return send(404)
    const sig = req.headers['x-nyan-signature']
    if(!sig || sig.length!==88) return send(403)
    let body=''
    req.setEncoding('utf8')
    for await(const part of req){
      body+=part
      if(body.length>16384) return send(413)
    }
    if(!verify('sha256',Buffer.from(body),{key,dsaEncoding:'ieee-p1363'},Buffer.from(sig,'base64'))) return send(403)
    const {time,code}=JSON.parse(body)
    if(!Number.isSafeInteger(time)||Math.abs(Date.now()-time)>60000||typeof code!=='string'||!code||seen.has(code)) return send(403)
    seen.add(code)
    setTimeout(()=>seen.delete(code),121000).unref()
    const response=await fetch('https://anilist.co/api/v2/oauth/token',{
      method:'POST',redirect:'error',signal:AbortSignal.timeout(12000),
      headers:{'Content-Type':'application/json',Accept:'application/json','User-Agent':'NyanTV/2.0'},
      body:JSON.stringify({client_id:CLIENT_ID,client_secret:secret,grant_type:'authorization_code',redirect_uri:REDIRECT_URI,code})
    })
    const data=await response.json()
    if(!response.ok||typeof data.access_token!=='string'||!data.access_token){
      const error=['invalid_client','invalid_grant','invalid_request'].includes(data.error)?data.error:'exchange_failed'
      return send(400,{error})
    }
    send(200,{access_token:data.access_token})
  } catch {
    send(502)
  }
}).listen(PORT||8080)
