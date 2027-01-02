# Worker job durations — reference sample

One-off observations from a stall reproduction on 2026-11-02 on a local Windows setup. Two new photo files were
copied into the media folder to trigger ingest while the existing collection was present. The durations are elapsed
wall-clock time recorded from the job start and completion timestamps; jobs could overlap, so these are not
measurements of isolated CPU time.

| Job                | Scope                 | Observed duration |
|--------------------|-----------------------|------------------:|
| `IngestMetadata`   | One media item        |          42–44 ms |
| `IngestThumbnails` | One media item        |               5 s |
| `IngestAnalysis`   | One media item        |         94–143 ms |
| `ClusterFaces`     | One user's face data  |       34.6–35.5 s |
| `ClusterPhotos`    | One user's photo data |       24.5–25.7 s |

The ingest jobs process an individual item, while clustering jobs can process a user's broader collection. Their
durations therefore are not directly comparable. Treat these values as observations from that specific dataset,
hardware, cache state, and concurrent workload, not as normal limits or service-level expectations. When diagnosing a
current run, use its own job timestamps and dataset size.