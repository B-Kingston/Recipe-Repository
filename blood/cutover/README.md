# Moving the live app to Blood, and back

Two switches of the compose project `recipe-repository` on the same data volume:

1. **step1**: the Rust app of `main` plus migration `0100`. It looks the same. It exists so that
   there is a Rust app that can open the database after Blood has used it.
2. **step2**: the Blood image, any time later.

| File | Does |
|---|---|
| `cutover.py` | `switch`, `back`, `recover`, `status`. Dry run unless `--really` is given. |
| `fingerprint.py` | Counts and keyed hashes of every row and column; compares two states and names differences by table, id and column. Never shows content. |
| `pages.py` | Reads every page, photo, version, note, chat and export of every account; used by the trial. |
| `build-step1.sh` | Builds the step 1 image from a clean export. |
| `test_fingerprint.py` | Tests of the comparison on a made-up database. |
| `faults.py` | Breaks the switch at every step in a rehearsal project. Refuses the live one. |

Needs Docker with compose and Python 3.11 or newer on the host. Images are parameters.

## Before the day

- **Select the API key in Settings.** Blood has no ChatGPT or Claude subscription login. An account
  whose AI choice is a subscription sees "An API key is needed", and an account that borrows that AI
  is sent from the library to the onboarding page until it skips it. Select an API-key service
  (add one if there is none), test it, and generate something while the Rust app still runs.
  Otherwise step 2 refuses, because its trial sees the different page.
- **Commit migration 0100 to `main` together with step 1**, and the Blood `compose.yaml` and
  `Dockerfile.blood` with step 2. This machine is normally deployed with
  `docker compose up --build -d` in the repository. After step 1 that command, run on a `main`
  without 0100, builds an app that stops at once with `VersionMissing(100)`. The data is not
  harmed, but the app is down until the right image runs again.
- `Dockerfile.blood` is self-contained: it starts from pinned public base images and downloads
  the checksummed Blood 0.0.22 release from GitHub, so it rebuilds after a prune or on another
  machine. Keep the built step 1 and step 2 images, or build them again before switching.

## The switches

```sh
cd blood/cutover
./build-step1.sh recipe-step1:1
./cutover.py switch --step step1 --image recipe-step1:1 --stop-timeout 2            # dry run
./cutover.py switch --step step1 --image recipe-step1:1 --stop-timeout 2 --really

docker build -t recipe-blood:1 -f ../../Dockerfile.blood ../..
./cutover.py switch --step step2 --image recipe-blood:1 --stop-timeout 2            # dry run
./cutover.py switch --step step2 --image recipe-blood:1 --stop-timeout 2 --really
```

The Rust app does not react to a stop request, so Docker ends it after the stop timeout; two seconds
lose nothing, SQLite's log is applied on the next start. Finish running imports first: a stop ends them.

What a real run does:

1. **check**: one container, one volume, both images present, healthy, enough free disk.
2. **backup**: SQLite online backup into `~/recipe-backups/cutover` (mode 0700), `integrity_check`, fingerprint.
3. **trial**: old and new image each start on a copy without network; data and every page are compared.
   A dry run ends here. `--accept-pages` allows understood page differences, never data differences.
4. **stop**: offline from here. The old image gets the tag `recipe-repository-recipes:cutover-old-STEP`.
5. **final copy** of the stopped database, outside and as `/data/recipes.sqlite3.before-STEP-TIME`.
6. **closed doors**: the new app starts on the real volume with no network, is stopped, and the
   database is compared with the final copy; the volume must still have room. Nobody can write anything that a return would lose.
7. **open**: compose starts the new image; health; a last look for vanished rows.

Any failure from 4 on returns to the old image and the old database by itself, also when the script
is interrupted or killed. The state it leaves is kept, never deleted. Allowed changes are listed in
`fingerprint.py` (`may_vanish`, `may_change`): expired drafts, sessions, links and codes, sync
counters going up, an unfinished chat answer marked failed, and what migration 0100 adds.

Exit codes: 0 done, 1 refused and untouched, 2 returned to the old app, 3 needs a person.
After 3, or if the machine or both processes died in the middle: `./cutover.py recover`. It may be
run any number of times. If the new app had already opened and is healthy, it stays.

## The way back

```sh
./cutover.py back --step step2 --stop-timeout 2            # dry run
./cutover.py back --step step2 --stop-timeout 2 --really   # Rust again, everything made in Blood is kept
```

The step 1 app opens the same database, so recipes, notes, photos and chat made in Blood stay. It is
the same switch with the same checks. This is the way to use, also weeks later.

Only if the database itself is bad: `back --step step2 --old-data`. The app then has the data from
the moment of step 2. The dry run lists the ids made since. They are not lost: the newer database
stays as `/data/recipes.sqlite3.newer-TIME` and as `*-back-step2-final.sqlite3` outside. To carry
recipes over, start the Blood image on a copy of that file at another port, open each listed recipe
there (`/recipes/ID/export` gives its file with versions, notes, chat and photos), and import the
files in the live app under Settings → Library data. Exporting everything would import every old
recipe a second time.

`back --step step1` alone is refused by its trial: the image from before step 1 cannot open a database
with 0100. Use `--old-data`, or stay on step 1, which is the same app.

## Variables

Names in the live container against `blood/ENV.md`. Nothing has to be added.

| Name | Set by | With Blood |
|---|---|---|
| `EMBEDDING_URL`, `DATABASE_URL` | compose | same |
| `APP_BIND`, `MEDIA_MODEL_CACHE`, `HF_HOME`, `XDG_CACHE_HOME`, `PATH` | image | same, set by the Blood image |
| `PI_CODING_AGENT_DIR` | image | dropped; `/data/pi-agent` stays in the volume, unused |
| `NODE_VERSION`, `YARN_VERSION` | Node base image | dropped |
| `BACKUP_DIR` | not set | default `/data/backups`: daily copies, at most 30 |
| `RESEND_API_KEY` | not set | must stay unset: Blood refuses to start with it |
| `CLOUD_SYNC_URL` | not set | must stay unset |

The only compose change is `build:` with `dockerfile: Dockerfile.blood`; ports, volume, health check and
the `embeddings` service stay. The switch replaces the container of `recipes` only.

## Rehearse

Create a compose project with another name and port, put a copy of the data in its volume, start the
old image, then use the same commands with `--project`, `--compose-dir` and `--state-dir`, and
`faults.py`. Give the lab no DNS (`dns: ["127.0.0.1"]`): the copy holds real logins, and a token
refreshed by the copy could end the live one.

Rehearsed on 2026-12-24 with `main` a22df27 plus 0100 and the Blood image of 17299c9: offline 8 to 13
seconds in either direction. The `embeddings` service was a stand-in, so search by meaning was not compared.

## Afterwards

`~/recipe-backups/cutover` holds complete databases with logins and the fingerprint key. Keep the
folder private. Delete it, the `cutover-old-*` tags and `/data/recipes.sqlite3.before-*` only when
no way back is wanted any more.
