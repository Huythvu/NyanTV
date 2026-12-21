// Install the private key directly via Wrangler stdin. Print only the public SPKI.
const {generateKeyPairSync} = require('node:crypto')
const {spawnSync} = require('node:child_process')
const {publicKey, privateKey} = generateKeyPairSync('ec',{namedCurve:'prime256v1'})
const publicValue = publicKey.export({format:'der',type:'spki'}).toString('base64')
const result = spawnSync(process.execPath,['node_modules/wrangler/bin/wrangler.js','secret','put','ANILIST_SIGNING_KEY'],{
  input:privateKey.export({format:'der',type:'pkcs8'}).toString('base64'),
  stdio:['pipe','inherit','inherit']
})
if(result.status!==0) process.exit(1)
console.log('PUBLIC_KEY='+publicValue)
