# Proposal: capture and read larger files in a stream

**Approved on 2026-12-31 and built.** What exists is described in [ingestion](../ingestion.md#large-files-added-2026-12-31), which wins where the two differ. This is
kept for its reasons. Differences: interrupted downloads are resumed, the hash is taken from the finished file and not on the way, and partial
files live in `incoming`, beside the artifact store.

When this was written an answer was held whole in memory, up to 32 MiB, by `HttpFetcher`, `FileFetcher`, `ArtifactStore` and every reader. That limit stays
as the default. Raising it for everyone would let any source exhaust memory.

| Waiting for this | Size |
|---|---|
| A recent Novo CAGED workbook | Reported as 45 MB |
| SCR.data, yearly files | 57 to 180 MB zipped, 2.07 GB in all |
| Mapa de Empresas, several years in one export | 34 MB. Not needed: one year at a time is better |

## Capture

1. **Per-source allowance.** A distribution may declare `maxBytes` above the default, up to a hard ceiling of 512 MiB in code. Without one, nothing changes.
2. **To disk, not memory.** The body is written in chunks to a `.tmp` file in the artifact store's own directory and hashed on the way, then flushed and moved to its hash,
   as `FileArtifactStore` does now. The limit is checked on every chunk, and `Content-Length` before the first.
3. **Integrity.** Declared length equals received length. A caller may give an expected SHA-256, and a mismatch keeps nothing. No resuming at first: a failed download
   starts again.
4. **Time.** A total timeout by size, and a minimum speed, so that a slow server cannot hold the writer lock. Large captures never run in the nightly job, and
   take the lock only to record the retrieval, after the download.
5. **`verify`** hashes in chunks too. It now reads each file whole.

## Disk budget

| Limit | Proposal |
|---|---|
| Free space that must remain | 20 GB, checked before starting and while writing |
| Per run | 1 GB |
| Per distribution, all editions | Declared with its allowance: CAGED 1 GB, SCR.data 3 GB |
| When one is reached | Refuse and say so. Never delete an artifact to make room |

On 2026-12-30 the artifacts take 1.5 GB and the disk has 85 GB free. Backups copy every artifact, so count each twice.

## Reading

- `Artifact` gains a way to open a stream. Services that want bytes keep them, within today's limit.
- **Archives:** limits on entries, bytes unzipped per entry and in total, and ratio, counted while unzipping and not taken from the header. Entry names are never used as
  paths. Nested archives are refused, except one level when a source declares it (two CAGED editions are a workbook in a zip). Encrypted entries, links and duplicates are refused.
- **Spreadsheets:** read one sheet row by row. Shared strings are the part that stays in memory, with a limit of their own. `Xlsx.Limits` stays for the present reader.
- **CSV:** row by row, with a limit on line length.
- An interpretation is still all or nothing: a file that fails half way publishes nothing.

## Order

Stream to the store and `verify`; then allowances and budget; then the archive reader; then rows of a sheet. Each step is useful alone. Tests: a file one byte over; a
length that lies; a connection cut half way; a zip bomb; a disk "full" by budget; the process killed while writing; and memory that stays flat on a 200 MB file.

**Approved:** the 512 MiB ceiling, the 20 GB floor, and CAGED and SCR.data as the first two allowances.

Legacy `.xls` needs none of this: CONFAZ's is 2.6 MB. It needs a reader of its own (OLE2 container and BIFF8), with the same rules as `Xlsx`: limits, no formulas run, refuse what is
not understood. It unlocks CONFAZ 1997–2023, SENATRAN 2015–2023 and the monthly social security bulletin.
