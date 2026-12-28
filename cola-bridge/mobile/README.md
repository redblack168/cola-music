# Cola Music mobile bridge

This is the Python 3.12 service for the Android 0.4.12 test client. It runs independently of the older bridge in the parent directory. It uses only the Python standard library.

The app searches its own library first. When the listener requests more sources, the server queries configured catalogs concurrently and returns up to three ranked matches. Quality comes from provider metadata. The app separately reports the format observed during playback. The phone can collect choices across searches. Each confirmed selection is submitted separately, using a short-lived opaque selection ID.

## Scope

- M-Team and DIC Music adapters require provider-approved API access. The site may require a separate login or reject API requests. A failed provider leaves the other results visible. A metadata hit does not establish permission to retrieve an item.
- Only use this with material you are authorized to download and share. The server also accepts explicitly confirmed private v1 torrent files, up to 4 MiB, with allowlisted HTTPS trackers and audio plus permitted sidecars. It rejects web seeds, traversal, symlinks, unsupported files and existing destination names.
- The service passes an incomplete path and a final music path per task to qBittorrent 4.6.4. It never sets global preferences. Both paths must already exist and be writable by qBittorrent. The temporary location must be outside the scanned library. The bridge needs only read access to both locations.
- The queue reconciles submissions using the info hash and waits for qBittorrent completion. It validates the final file type and length. A separate process looks up the exact path and byte count in the first Navidrome library. Playback uses that track's ID through the listener's signed-in music server. A scan may be needed before the ID appears.

## Operations

Use a private LAN or a trusted encrypted transport. Keep this service off the public Internet. The built-in HTTP server does not terminate TLS. Each client needs its own trusted copy of the pairing information. Keep pairing files and all provider and WebUI credentials outside the repository. The app never receives qBittorrent or provider credentials.

Run the catalog with this directory on the module path and `python -B -c 'import catalog; catalog.main()'`. Run `python -B library.py` as a separate unprivileged account with read-only database access and no external network. Keep its local socket directory writable by the helper, accessible to the catalog's group, and private to these processes.

| Mount | Purpose |
| --- | --- |
| `/config/service.json` | Private settings with `bind`, `lan`, `enable`, `qbit_port`, `incoming`, `destination`, `alias` and optional `limit_bytes`. Paths use qBittorrent's namespace. |
| `/config/digest` | SHA-256 hex digest of a high-entropy pairing key. |
| `/config/catalog.json` | Provider API credentials keyed by provider ID. |
| `/config/qbit.json` | Loopback WebUI credentials. Use owner-only permissions. |
| `/state` | Persistent private job ledger. |
| `/incoming` and `/music` | Read-only views of the incomplete and final directories. |
| `/index` | Helper-only read-only Navidrome database and SQLite sidecar files. Set `LIBRARY_ALIAS` to the directory prefix in the library. |
| `/lookup` | Shared Unix socket directory for the lookup helper and the catalog. |

The phone sends `X-Bridge-Key` on every request. The server also requires `X-Cola-Confirm: 1` for selection and file import. It rejects browser-originated writes. The queue reports `queued`, `downloading`, `indexing`, `ready` or `error`. Check the job list after an uncertain submission before retrying.

Run the offline tests from this directory with `python3.12 -B -m unittest discover -v`. The tests use synthetic metainfo, a mock download client, an isolated SQLite fixture and an in-memory HTTP transport. No live site or media is required.
