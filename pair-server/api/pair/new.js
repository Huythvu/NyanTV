// POST /api/pair/new  → mints a pairing code for the TV to display.
// Body/query: { provider?: "anilist" } (defaults to anilist)
import { kv, pairKey, generateCode, generateVerifier, getProvider, PAIR_TTL_SECONDS } from '../_lib.js';

export default async function handler(req, res) {
  if (req.method !== 'POST') {
    res.status(405).json({ error: 'method_not_allowed' });
    return;
  }

  const provider = (req.query.provider || req.body?.provider || 'anilist').toString().toLowerCase();
  const prov = getProvider(provider);
  if (!prov) {
    res.status(400).json({ error: 'unknown_provider' });
    return;
  }

  try {
    await createSession(req, res, provider, prov);
  } catch (error) {
    // Don't return Redis responses, access tokens or environment values to the TV.
    const reason = error.message?.startsWith('KV store not configured')
      ? 'missing_storage_configuration' : 'session_creation_failed';
    console.error('Pairing unavailable', reason);
    res.status(503).json({ error: 'pairing_unavailable' });
  }
}

async function createSession(req, res, provider, prov) {
  // Generate a code that isn't already taken (collisions are astronomically unlikely, but cheap to check).
  let code = '';
  for (let i = 0; i < 5; i++) {
    code = generateCode();
    if (!(await kv.get(pairKey(code)))) break;
    if (i === 4) throw new Error('No unused code');
  }

  // PKCE providers (MAL) need a verifier minted now: its challenge goes into the authorize URL and
  // the verifier travels back to the TV for the exchange.
  const entry = { status: 'pending', provider };
  if (prov.usesPkce) entry.codeVerifier = generateVerifier();
  // "token" mode = the browser/extension client wants the relay to do the token exchange
  // server-side (so the client never holds a secret). Anything else keeps the TV/device flow, where
  // the raw auth code is handed back for on-device exchange.
  const mode = (req.query.mode || req.body?.mode || '').toString().toLowerCase();
  if (mode === 'token') entry.mode = 'token';
  await kv.set(pairKey(code), entry, { ex: PAIR_TTL_SECONDS });

  const base = process.env.PUBLIC_BASE_URL || `https://${req.headers.host}`;
  res.status(200).json({
    code,
    provider,
    verifyUrl: `${base}/api/pair/start?code=${code}`,
    expiresIn: PAIR_TTL_SECONDS,
  });
}
