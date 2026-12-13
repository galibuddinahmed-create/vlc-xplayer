# Velo 2.2.1 audit follow-up

> Historical audit of the previous app. Vault findings below apply only to builds that still include it.

Baseline [69e11e8](https://github.com/galibuddinahmed-create/vlc-xplayer/tree/69e11e857ba66a66bb6bca45d5dcbc75f483f50d). Each row separates what the source establishes from the changes in 2.3.0. Device-dependent effects require testing with Android storage providers and LibVLC. This is not a security certification.

## Vault and Android

| ID | Finding in 2.2.1 | 2.3.0 change or remaining limit |
| --- | --- | --- |
| A1 | Already fixed. Setup refuses to overwrite credentials. | Preserved. Shared files now wait for unlock. |
| A2 | Already fixed for the reported mid-batch zeroing. | Imports use a separate key copy. Lock revokes playback. |
| A3 | Real. Length alone misses equal-size damage. | New imports require known length and a verified external backup matching the source digest before deletion is offered. Unhide retains the encrypted copy in trash. Old undetected damage cannot be reversed retroactively. |
| A4 | Real. A PIN check and device-bound wrapping are distinct. Local VLT1 uses unauthenticated CTR. | Added a delay after failed unlocks and removed locked import key access. Portable backups use authenticated GCM frames. Local VLT1, the four-digit PIN and the existing Keystore wrapping remain. No automatic destructive key migration. |
| A5 | Real. A restored database or preferences file alone cannot restore device keys. | Added independent recovery, transfer exclusions and removed destructive migration fallback. API fields are masked. API secrets still exist in local preferences and SubDL uses a query parameter. |
| A6 | Real size risk. Actual failure depends on the serialized playlist. | Pass an in-process token. If Android kills the process the current URI survives, but playlist navigation may need reopening. |
| A7 | Partial. A pending seek was indeed conditional, but it was already overwritten on each new load. Native event reordering is device-dependent. | Consume a seek once and ignore callbacks queued under a previous generation. A late native event without a source ID remains hard to attribute. |
| A8 | Permission gap confirmed. The exact UI varies with OS compatibility behavior. | Request and check selected visual media access on Android 14 and newer. |
| A9 | Confirmed full ciphertext and plaintext allocations before sampling. | Decode through two bounded streaming passes. Test covers streaming bytes, not Android bitmap decoding. |
| A10 | Confirmed debug certificate. | Retained for in-place updates. A new unrelated signer would endanger access if users uninstalled to work around an update rejection. A signing transition needs a separate migration plan. |

## Subtitles

| ID | Finding in 2.2.1 | 2.3.0 change or remaining limit |
| --- | --- | --- |
| S1 | Real missing rejection gate. The word always is too broad because some paths already returned early. | Normalize across overlap, reject weak or ambiguous peaks and keep current timing when inconclusive. Thresholds are heuristics, not calibrated probabilities. |
| S2 | Confirmed dropped sequel numbers. | Preserve numbers and reject conflicting numeric titles. |
| S3 | Real for mixed path types, not every folder. | Normalize common primary storage prefixes and use the SAF root path when available. Opaque provider IDs may not map. |
| S4 | Real Windows-1252 fallback. | Strict UTF-8, UTF-16 heuristic and language-dependent fallbacks. Unknown or wrongly labeled encodings can still fail. |
| S5 | Confirmed first-SRT selection and format mismatch. | Rank ZIP entries by episode and language and preserve ASS and WebVTT for VLC. ASS dialogue is not converted for the SRT timing editor. |
| S6 | Real overlapping work and unordered saves. | Cancel superseded jobs, retain revision guards and serialize playback writes. A blocking HTTP call may still finish. |
| S7 | Confirmed external path survived Disable. | Store explicit track choice including Off. Embedded track IDs can vary after decoder changes. |
| S8 | Real aggregate expansion and cache risks despite existing per-file limits. | Added ZIP entry, total expansion and cue limits. No automatic disk eviction yet. |
| S9 | Confirmed skipped zero writes. Actual carry-over depends on VLC. | Consume nullable one-shot delays including zero. |
| S10 | Confirmed forced-title type, weighting and URL encoding issues. | Honor forced titles, prioritize exact names and encode spaces in paths. Fuzzy ranking remains heuristic. |
| S11 | Mixed. First-file selection and placeholder dedup were real. Provider language was already used in some paths. | Expand file IDs, deduplicate by provider and ID and invalidate search results on edits. Provider error reporting and scoring remain partial. |
| S12 | Confirmed examples. | Recognize four-digit episodes and the first episode of a combined name, preserve leading Web and exclude 16x9. No full episode-set model. |
| S13 | Comparison signs and invalid scale are real issues. Blank lines delimit SRT blocks and zero-duration cues have no visible interval. | Strip known tags and validate scale. Retain standard block and duration rules. |
| S14 | Confirmed fixed threshold misses fractional drift. | Relative threshold covers 23.976 vs 24 and 29.97 vs 30. The metadata must still be correct. |
| S15 | Overlap and offset issues confirmed. Short reads actually summed only available complete words. | Require two full chunks, respect the descriptor offset and reject short reads. |
| S16 | Real collisions and in-place cache writes. | Use unique app-local files and attach after writing. |
| S17 | Confirmed loose language bonus. | Inspect suffixes and reduce known conflicting matches. Ambiguous tags such as hi remain context-dependent. |
