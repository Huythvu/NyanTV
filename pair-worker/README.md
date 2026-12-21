# NyanTV phone pairing

V2 uses this Cloudflare Worker and one short-lived Durable Object per pairing. The old Vercel relay in `pair-server` speaks a different protocol.

## Local verification

Use Node 22.15 or later. Run these commands from this directory.

```sh
npm ci
npm test
npx wrangler deploy --dry-run
```

The tests use Miniflare with ephemeral Durable Objects and mocked outbound OAuth responses. No Cloudflare login or tracker credentials are needed. They exercise both providers, browser binding, failed grants, PIN lockout, cancellation, concurrent collection and MAL refresh. A dry run validates the bindings and bundles the Worker locally. Neither operation tests provider availability or production storage.

## Before live use

1. Choose one HTTPS origin you control. Set `PUBLIC_ORIGIN` to that exact origin, without a trailing slash or path, in the Worker's environment. Requests to other origins fail closed.
2. Register `https://YOUR-HOST/callback` with [AniList](https://anilist.co/settings/developer) and [MyAnimeList](https://myanimelist.net/apiconfig). Use confidential clients for the server-side exchange. Keep the existing provider registrations if possible to avoid invalidating sessions.
3. Configure the following Worker secrets through Cloudflare's dashboard or Wrangler's interactive secret prompts. Never put secret values in Git, an APK or a command line.

   - `ANILIST_CLIENT_ID` and `ANILIST_SIGNING_KEY` (see below)
   - `MAL_CLIENT_ID` and `MAL_CLIENT_SECRET`

4. Review the Worker name, rate limit namespace and SQLite migration in `wrangler.jsonc`. Keep request URLs, headers and bodies out of diagnostics. Deploy only when ready to expose the endpoint. Check `GET /health` on the chosen origin. It checks routing only.
5. Set `PAIR_BASE_URL` to the same origin in the Android project's untracked `local.properties` or the GitHub Actions repository variable. Set `MAL_CLIENT_ID` for signed-out catalog browsing. Build a fresh APK.
6. Test real sign-in on both services, denial, logout and re-login. Verify an approved episode update on each provider. Verify MAL refresh after expiry. No client secret is needed in the TV build for these two providers.

## AniList exchange service

Cloudflare handles pairing, cookies, state, polling and all MyAnimeList exchanges. Only the AniList authorization code and timestamp go to the Cloud Run service, signed with the Worker's P-256 key. The service uses a fixed client and redirect. The AniList bearer token passes back through the Worker to the TV.

1. For a new installation, first configure the target Worker name. Run `node setup-key.cjs` from this directory after installing dependencies and authenticating Wrangler. This **replaces** the Worker signing key and outputs the public verification key. Keep the public key for redeployment. Do not rerun this for routine deployments.
2. Store `ANILIST_CLIENT_SECRET` in Google Secret Manager. Give a dedicated keyless Cloud Run identity Secret Manager Secret Accessor on just that secret. Bind the tested version to the container environment under the same name.
3. Run `node anilist.cjs` with Node 22 or later. Set `PUBLIC_KEY` to the base64 SPKI output above, `CLIENT_ID` to the same AniList client ID and `REDIRECT_URI` to the Worker origin plus `/callback`. The process listens on Cloud Run's PORT. The included Dockerfile can be built from this directory.
4. Configure HTTPS ingress allowing external requests. The handler authenticates the Worker at the application layer. Use request-based billing, minimum 0 and maximum 1 instance, concurrency 8 and a 20-second timeout. Unsigned traffic can still incur charges. Keep a project spending cap and alerts in place. Protect logs from request data.
5. Set `ANILIST_ORIGIN` in the Worker environment alongside `PUBLIC_ORIGIN` to your service's HTTPS run.app origin without a trailing slash. Deploy with `wrangler deploy --keep-vars`. Verify unsigned POST /exchange returns 403, then verify both phone logins. A health check alone cannot verify OAuth. Existing APKs keep their current Worker URL.

## Provider settings

The deployed client IDs are dashboard bindings. Use `wrangler deploy --keep-vars` to preserve them. Check the exact callback in both provider dashboards, including the path and absence of a trailing slash.

## How it works

The TV creates a session and receives an opaque session ID, a six-digit PIN and a separate bearer credential. The QR URL contains only the ID. The phone must submit the PIN to start OAuth. Five incorrect PINs invalidate the session. The callback validates the state and browser cookie. The Worker exchanges the provider code and the TV retrieves tokens once over HTTPS. Losing the response requires a fresh pairing.

Sessions expire after ten minutes. Completed credentials expire after at most one minute. Alarms clean up abandoned records. The TV can cancel with its private credential. The Worker sees bearer tokens during exchange and MAL refresh. Only use a trusted origin.

The Android app verifies the profile before replacing its saved account. It encrypts tracker sessions with Android Keystore and calls tracker APIs directly. Existing access tokens continue working while the relay is offline. New sign-ins and MAL refresh need the Worker. A legacy MAL session without an associated trusted origin needs a new pairing when its access token expires. AniList requires reauthorization after expiration.

Before distributing publicly, review provider registration and usage terms, abuse limits, logging, privacy disclosures and deployment ownership.
