# Cola Music mobile bridge

This is the Python 3.12 service for the Android 0.4.12 through 0.4.18 test clients. It runs independently of the older bridge in the parent directory. The catalog and queue use the Python standard library. The optional DIC browser is a separate, isolated process.

The app searches its own library first. When the listener requests more sources, the server queries configured catalogs concurrently and returns up to ten ranked matches overall in `results` and up to ten for each provider in `site_results`. Built-in IDs are `mteam`, `dic`, `1ptba`, `52pt`, `lunacd`, `pthive`, `uhd` and `nhd`. Android 0.4.17 discovers additional source filters from the server. Empty providers have an empty list. The app can change tabs without another upstream query. The overall and per-provider lists share the same selection ID for a given release. Quality comes from provider metadata. The app separately reports the format observed during playback. Android 0.4.18 starts with no downloads selected and retains the listener's explicit choices across searches. Each confirmed selection is submitted separately, using a short-lived opaque selection ID.

Slow RSS requests continue in the background after 1.2 seconds. Repeated searches share the same pending request. A failed feed cools down separately so a timeout on one site does not stall the others. The status field `recent_only` distinguishes cached listings from title search.

### Adding a compatible NexusPHP site

1. Open the existing private `/config/catalog.json` on the NAS. Keep a single JSON object. Add a field whose name is the exact HTTPS hostname and whose value is the site's own API token or RSS passkey. The bridge uses this hostname to send the credential. Verify its spelling before saving. Do not include a password or cookies.
2. Save and run a fresh extended search. Changes take effect on the next request. Removing that field removes the custom site. Only JSON is read. Old text files are ignored.
3. Up to eight extra compatible NexusPHP hosts are supported. Each hostname can have up to 48 characters. The short label uses the first six characters after `www.`, with numeric suffixes for collisions. The full hostname remains the stable internal ID. A site with a different API, login or category scheme can require a dedicated adapter.

UHD Dolby accepts the `uhddolby.com` field. Use the complete current RSS key or the site's generated subscription URL. Even if the link starts with HTTP, the bridge only parses it locally. The key goes directly to the fixed HTTPS search endpoint on `www.uhddolby.com`. Searches use HQ Audio category 408 to exclude films with FLAC soundtracks. Expired credentials are reported on the UHD tab, and an updated key bypasses the five-minute cooldown. [Integration reference](https://github.com/sunerpy/pt-tools/blob/main/site/v2/hddolby_driver.go).

For NexusHD, set `v6.nexushd.org` to the RSS passkey. NHD searches the most recent 50 HQ Audio entries in category 108. Both the feed and selected file requests use IPv6 connections to that exact hostname, without redirects or IPv4 fallback. qBittorrent controls subsequent peer connections separately.

## Scope

- M-Team uses its API key for search and the initial authorization POST. Signed file requests omit credentials. Only the signed M-Team API can redirect the final HTTPS GET to its regional file service. Other redirects remain restricted. A failed provider leaves the other results visible.
- 1PTBA and 52PT use separate, private RSS feeds. The bridge requests up to 50 items in the music category from each site, caches them in memory for an hour and filters titles locally. Older items outside those feeds cannot be found this way. Each selection keeps the original enclosure in memory on the server.
- LunaCD uses authenticated title search and HQ Audio listings. PTHive uses the private RSS feed and recognizes its album, single and collection categories. Site-issued links stay in memory until selection or expiry. The API authorization header is confined to the listing request.
- DIC Music uses its own persistent browser profile on the NAS. A tracker passkey does not sign in to the web catalog. The browser makes same-site catalog requests and shares only the necessary fields through a private Unix socket. The bridge invalidates outstanding selections when the login changes.
- Only use this with material you are authorized to download and share. The server also accepts explicitly confirmed private v1 torrent files, up to 4 MiB, with allowlisted HTTPS trackers and audio plus permitted sidecars. It rejects web seeds, traversal, symlinks, unsupported files and existing destination names.
- The service passes an incomplete path and a final music path per task to qBittorrent 4.6.4. It never sets global preferences. Both paths must already exist and be writable by qBittorrent. The temporary location must be outside the scanned library. The bridge needs only read access to both locations.
- The queue reconciles submissions using the info hash and waits for qBittorrent completion. It validates the final file type and length. A separate process looks up the exact path and byte count in the first Navidrome library. Playback uses that track's ID through the listener's signed-in music server. A scan may be needed before the ID appears.

## Indexing completed downloads

The bridge wakes on submission, polls every two seconds for queued and indexing jobs, and checks file paths and sizes before accepting the music server's track IDs. It uses a four-second interval during downloads and thirty seconds when idle. The Android client can request an incremental scan using the current music server account.

For a native fnOS installation, the optional host-side `auto_index.py` can run once per minute as the library owner. Use its `--help` to see the required paths. Keep the script, ledger and retry state private. It checks only jobs already marked indexing, waits 18 seconds for the watcher or phone, verifies the library and file sizes and asks Navidrome to scan pending album directories. A single file at the music root uses a quick scan. A private temporary directory isolates the metadata helper. The fallback makes at most three attempts per job, at least five minutes apart. Only Navidrome writes to its catalog. No background transfer or playback is initiated.

## Operations

Use a private LAN or a trusted encrypted transport. Keep this service off the public Internet. The built-in HTTP server does not terminate TLS. Each client needs its own trusted copy of the pairing information. Keep pairing files and all provider and WebUI credentials outside the repository. The app never receives qBittorrent or provider credentials.

Run the catalog with this directory on the module path and `python -B -c 'import catalog; catalog.main()'`. Run `python -B library.py` as a separate unprivileged account with read-only database access and no external network. Keep its local socket directory writable by the helper, accessible to the catalog's group, and private to these processes.

| Mount | Purpose |
| --- | --- |
| `/config/service.json` | Private settings with `bind`, `lan`, `enable`, `qbit_port`, `incoming`, `destination`, `alias` and optional `limit_bytes`. Paths use qBittorrent's namespace. |
| `/config/digest` | SHA-256 hex digest of a high-entropy pairing key. |
| `/config/catalog.json` | M-Team API key and 1PTBA / 52PT RSS passkeys. LunaCD and PTHive support the keys `lunacd.cc` and `pthive.site` or their built-in IDs. Also accepts a host field per compatible NexusPHP site. Old DIC passkey entries are ignored. |
| `/dic` | Optional private directory shared read-only from the browser's `/ipc`. Contains the socket, session generation marker and optional numeric freeleech balance. |
| `/config/qbit.json` | Loopback WebUI credentials. Use owner-only permissions. |
| `/state` | Persistent private job ledger. |
| `/incoming` and `/music` | Read-only views of the incomplete and final directories. |
| `/index` | Helper-only read-only Navidrome database and SQLite sidecar files. Set `LIBRARY_ALIAS` to the directory prefix in the library. |
| `/lookup` | Shared Unix socket directory for the lookup helper and the catalog. |

The phone sends `X-Bridge-Key` on every request. The server also requires `X-Cola-Confirm: 1` for selection and file import. It rejects browser-originated writes. The queue reports `queued`, `downloading`, `indexing`, `ready` or `error`. Check the job list after an uncertain submission before retrying.

Run the offline tests from this directory with `python3.12 -B -m unittest discover -v`. The tests use synthetic metainfo, a mock download client, an isolated SQLite fixture and an in-memory HTTP transport. No live site or media is required.

## Optional DIC login

The example runs a separate Firefox instance on the NAS. Its profile is independent of desktop and phone browsers. Make the profile, IPC and console directories private to the dedicated service user. Only share the IPC directory with the catalog. The browser does not need the music, media database, configuration or transfer mounts. Keep the profile off shared drives and out of version control.

### fnOS desktop sign-in

Use the fnOS App Center package for the owner's interactive sign-in. Open **Cola DIC 登录** on the fnOS desktop over HTTPS. Enter DIC credentials only on the provider's HTTPS page in the displayed NAS Firefox session. The display closes after verification, a disconnect or ten minutes. The persistent profile stays on the NAS. An older SSH viewer remains available for development. It is independent of the desktop app.

With the DIC form in focus, click the destination field, then press Ctrl+V. Alternatively focus **粘贴 · Ctrl + V** after selecting the remote field and press Ctrl+V there. Check the selected field before pasting. The viewer accepts a single line of up to 512 UTF-16 code units on an explicit paste event. It sends printable keys through the existing display connection. It does not request background clipboard access, copy text to the NAS clipboard or submit the form. The local clipboard remains under the operating system's control.

The [gateway service](fnos_viewer/gateway.py) accepts the [fnOS unified gateway](https://developer.fnnas.com/docs/core-concepts/gateway-registration/) through a private Unix socket. The app needs an authenticated owner with admin rights and a validated origin. The viewer issues a single-use ticket and imposes a connection deadline. It has no TCP listener and no profile, library, Docker socket or credentials mount. After binding the private app socket, it relinquishes the privileges used during startup. The display uses a separate owner-only socket in the browser's console directory.

To build for a specific NAS, start with an empty private build directory. Copy this directory into a subdirectory called `source`. Run `fnpack create coladic -t docker`. Set the environment variables `COLA_HOME` to the existing catalog directory containing `dic-console`, `COLA_OWNER` to the owner's numeric UID, and `COLA_HTTPS` to the exact trusted fnOS HTTPS origin without a trailing slash. Run `bash source/fnos_viewer/package.sh`. Install `coladic/coladic.fpk` from App Center. The local `cola-dic-browser:1` image must already exist. The generated package contains machine-specific settings and should stay private.

The session can expire or be revoked by the provider. Successful sign-in enables DIC in subsequent searches. Pending selections from a prior login must be searched again. Only a release ID returned by a recent authorized search may be selected.

### DIC freeleech tokens

The availability signal comes from the site's `canUseToken` field. Free, personal-free and neutral releases do not offer a token. The optional status field `fl_tokens` is the sum of the numeric components displayed by the site. A missing count indicates that the current balance could not be confirmed.

An eligible DIC release has `will_use_coupon` set to true. This lets the app show a confirmation option. Only a confirmed selection with the boolean `use_coupon` set to true asks for a token. Other sites reject this option. Legacy clients and selections with the option off keep their ordinary behavior. Search and status checks never redeem tokens.

At confirmation the NAS browser checks the specific release's offer and balance again. It uses only the matching first-party action. A missing token offer, exhausted balance or uncertain response stops the request. There is no automatic downgrade or retry. A token can be charged by the site before the transfer client accepts a job. Check the site's token record and the app job list before trying again after an interruption.
