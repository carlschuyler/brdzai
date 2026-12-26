# Developers

## Layout

- `api/openapi.yaml`: the wire contract (spec-first). The server's `wire` types, the Swift client
  and the web client follow it.
- `server/`: Gradle (Kotlin DSL) multi-module build; run Gradle from here.
  - `wire` wire types · `core` schema, migrations, jOOQ repositories · `search` the search index
    (Lucene behind a facade) · `sources` external metadata clients (TMDB, IMDb datasets, Open
    Library, Hardcover) · `assist` interpreter, resolvers, ranker, actions · `app` Ktor server ·
    `importer` Morsor troves into Postgres · `cli` chat REPL
- `apple/`: SwiftUI iOS and macOS apps and the BrdzaiKit package. See [APPLE.md](APPLE.md).
- `web/`: the web page (TypeScript, Vite, no framework), made to look and work like the iPhone app.
- `deploy/`: local Postgres (`compose.yaml`) and the image build script.

## Requirements

Java 21, Docker (for Postgres), Node (for the web page), and a running
[Morsor](https://github.com/carlschuyler/morsor): brdzai signs users in through it and reads its
troves.

## Running

The scripts in `bin/` build incrementally first and pass their arguments on:

- `bin/terminal/brdzai-dev [--import] [query]`: all of it. Starts Postgres, imports from Morsor if
  the catalog is empty (or with `--import`), starts the server in the background, runs the CLI
  (which asks you to sign in), and stops the server when the CLI exits.
- `bin/terminal/brdzai [query]`: the CLI. `bin/terminal/brdzai-server`: the server.
  `bin/terminal/clean-build`: delete all build output and rebuild (stop the server first).
- `bin/macos/run`, `bin/macos/clean-build`, `bin/ios/clean-build`: the Apple apps.

By hand, from `server/`:

- Server: `./gradlew :app:installDist`, then `app/build/install/brdzai-server/bin/brdzai-server`.
  It needs Postgres (from the repo root: `docker compose -f deploy/compose.yaml up -d`) and builds its search index in
  memory from the catalog at startup.
- CLI: `./gradlew :cli:installDist`, then `cli/build/install/brdzai/bin/brdzai [query]`.
  `brdzai login` / `brdzai logout` keep the token in `~/.config/brdzai/token` (or set `BRDZAI_TOKEN`).

Web page, from `web/`: `npm install` once, then `npm run dev` (http://localhost:5173, passing calls
on to the server at `BRDZAI_DEV_SERVER`, default http://localhost:8080). `npm run build` builds it
to `dist/`; the server serves that at `/` when `BRDZAI_WEB_ROOT` points to it.

## Configuration

Server (environment):

- `BRDZAI_DATABASE_URL`: a JDBC URL, or a hosted database's `postgres://USER:PASSWORD@HOST/DB`.
- `BRDZAI_MORSOR_URL` (required): Morsor signs users in, and each user's vids wish list lives
  there. `BRDZAI_MORSOR_VIDS_WISHLIST_TROVE_ID` (required): that wish list's trove id.
- `BRDZAI_TMDB_KEY`: enables posters and online search.
- `BRDZAI_MEDIA_ROOT`: where the NAS share is mounted; enables play and download.
  `BRDZAI_MEDIA_SECRET` (optional) keeps play/download links valid across restarts.
- `BRDZAI_WEB_ROOT`: the built web page.

CLI: `BRDZAI_URL` (the server), `BRDZAI_THUMB_PX` (thumbnail size, default 500),
`BRDZAI_IMAGE_COLS` / `BRDZAI_IMAGE_ROWS` (on-screen image box in cells, default 19 x 13).

## Tests

- Server, one module: `./gradlew :core:test` (from `server/`).
- Web page: `npm test` (from `web/`).
- Apple kit: `(cd apple/BrdzaiKit && swift test)`.

## Importing the catalog

The importer reads Morsor's troves into Postgres; restart the server afterwards so its index
includes the import. From `server/`:

```
./gradlew :importer:installDist
BRDZAI_MORSOR_TOKEN=$(cat ~/.config/brdzai/token) importer/build/install/brdzai-import/bin/brdzai-import import
```

It reads the IMDb list troves (`imdb-*`), the NAS video troves named in
`importer/src/main/resources/nas-categories.tsv`, and the Amazon wish-list troves named in
`amazon-lists.tsv` next to it. Point `--nas-map FILE` / `--amazon-map FILE` (or `BRDZAI_NAS_MAP` /
`BRDZAI_AMAZON_MAP`) at your own files to read your troves.

## Database

Postgres is the source of truth; the search index is rebuilt from it. Schema changes go only in new
Flyway migrations (`server/core/src/main/resources/db/migration`, portable SQL for Postgres and H2).
jOOQ classes are generated from the migrations, with no database needed. Every database object is
prefixed `brdzai_`, so the database can be shared with other apps.

## Deploying

The server runs as a Docker image (linux/amd64), e.g. on Render. `deploy/image.sh [-f]
[--skip-tests]` runs the server tests, builds the image from the root `Dockerfile`, pushes it to
`BRDZAI_REGISTRY` (required, e.g. `your-dockerhub-user/brdzai`) as `:<version>` and `:latest`, tags
the commit `release-v<version>` and pushes the tag and branch. Then redeploy the service.

The service needs `BRDZAI_DATABASE_URL`, `BRDZAI_MORSOR_URL`, `BRDZAI_MORSOR_VIDS_WISHLIST_TROVE_ID`
and `BRDZAI_TMDB_KEY`; port 8080, health check `/health`. Without `BRDZAI_MEDIA_ROOT` there is no
play or download. To fill a hosted database, run the importer locally with `BRDZAI_DATABASE_URL`
set to its external connection string (plus `?sslmode=require`), then restart the service.
