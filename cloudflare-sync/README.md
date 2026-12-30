# MUTACABIZ — Cloudflare Sync API

This directory contains the independent incremental synchronization API for MUTACABIZ.

## Architecture

- Cloudflare Worker: stateless HTTPS API.
- Cloudflare D1: persistent SQLite database.
- The app's local database and existing Bluetooth/Wi-Fi Mesh remain independent.
- The API stores only incremental operations (one changed field per operation), with stable operation IDs and duplicate protection.
- Image payloads, data URLs, and image-like fields are rejected by the API. Images stay on each device.
- Company isolation is enforced on every authenticated operation.
- Deletions are represented as operations with `deleted: true`; clients must preserve these tombstones.

## API

- `GET /health`
- `POST /v1/company/enroll` — one-time company enrollment, ADMIN role only.
- `POST /v1/sync/push` — accepts 1–50 incremental operations.
- `GET /v1/sync/pull?since=<cursor>&limit=200` — incremental pull; maximum 500.

Authenticated requests use headers:

- `x-mcb-company`
- `x-mcb-device`
- `x-mcb-key` — existing company mesh key; never put the enrollment secret in the APK.

Enrollment additionally uses `x-mcb-enrollment`. This is a server-only secret and must not be committed or embedded in the APK.

## One-time Cloudflare setup

1. Create a Cloudflare account and activate the Workers `workers.dev` subdomain.
2. Install Wrangler locally, authenticate with `npx wrangler login`, then run:
   `cd cloudflare-sync && npx wrangler d1 create mutacabiz-sync-db`
3. Copy the returned D1 database ID.
4. In the GitHub repository, open **Settings → Secrets and variables → Actions → New repository secret** and add:
   - `CLOUDFLARE_API_TOKEN` — token with Workers Scripts: Edit and D1: Edit permissions.
   - `CLOUDFLARE_ACCOUNT_ID` — Cloudflare account ID.
   - `CLOUDFLARE_D1_DATABASE_ID` — ID returned by `wrangler d1 create`.
   - `MCB_SYNC_ENROLLMENT_KEY` — a newly generated random value of at least 32 characters. Generate and keep it private; do not send it in chat or add it to source code.
5. Push to `main` or manually run **Deploy MUTACABIZ Sync API to Cloudflare** under GitHub Actions.

The workflow applies the D1 migration, stores the enrollment secret as a Worker secret, and deploys the Worker. The resulting endpoint is:
`https://mutacabiz-sync-api.<your-workers-subdomain>.workers.dev`

## Important deployment boundary

The Worker and D1 backend are provisioned by this repository, but the APK must not be pointed at the new endpoint until the Android client has been integrated and tested. The current APK's Mesh transport is separate and must continue working offline. Do not remove the existing Render service/database until:
1. Cloudflare deployment reports healthy;
2. company enrollment is tested;
3. two devices successfully push/pull changes and tombstones;
4. offline queue/retry and duplicate handling are verified;
5. Vitrine, Estoque, Caixa and Perfil remain responsive during synchronization.

Back up data before migrating any existing Render records. Do not copy the Render enrollment secret or database credentials into the APK.
