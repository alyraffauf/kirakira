# Testing Luma

Run from the repository root with JDK 21 and Android SDK Platform 35. The tests use temporary files on the host. They need no device, ROMs, account or API key. On first use, `test.sh` uses curl to download QuickTheories, kXML and Android JSON from Maven Central. It checks their SHA-256 digests with shasum on every run. The cache lives under `build/test-deps`. The APK build uses none of these libraries.

```sh
./test.sh
./test.sh --unit
./test.sh --properties
SEED=31415926 CASES=20000 ./test.sh --properties navigation
```

Each run prints a command for each selected property suite. To investigate a failure, first check out the failing revision and run the printed command. QuickTheories shrinks the failure. Look for the shortest reported inputs and the first divergent step in the output. Save the actual failing sequence as a small example in `tests/*Test.java` before changing the implementation. The generator can change even when the seed stays the same.

The default seed is 46133 and the example budget is 1,000. Increasing `CASES` increases the search budget, without guaranteeing that every combination will occur. The runner saves failing reports as `build/failure-*.log`. GitHub Actions runs that default search and a second pass using the workflow run ID as the seed with a budget of 3,000. Failed property reports are available as artifacts for 14 days.

## What each suite checks

| Suite | Inputs and expected behavior |
| --- | --- |
| `navigation` | Home and folder histories of up to 90 actions. Reconstruct each move from the saved order and check cursor, tile keys, page boundaries, layout changes, cancellation and the latest artwork snapshot. |
| `shelf` | Pin, unpin, swap, lose media, recover media, delete a folder and restart. Compare the complete slot order and the visible tray. Round-trip the production JSON through an in-memory preferences adapter. |
| `input` | Press and release histories at the stick thresholds, with simultaneous D-pad signals. Compare the chosen direction to the closest cardinal direction with hat priority. |
| `art` | Shared image paths, partial coverage, explicit choices, resets, removals and reorders. Independently rank the candidates for the tile, banner and four previews. |
| `hash` | Synthesize cartridges with header, byte order and block boundary variations. Compare raw and ZIP digests with the expected logical bytes. Each of three file-heavy properties gets one tenth of the budget, between 1 and 200 examples. |
| `scan` | Exhaust all 96 combinations of two ROM metadata states, XML record ordering and cover source types. Include a nested namesake, save files and a hidden file. This suite ignores the random seed and budget. |

## Investigation notes

The initial baseline was `3a6cd00`. The standalone regressions cover these small witnesses.

- Two sibling ROMs share a stem. Hiding the ZIP must leave the raw cartridge's title and favorite state intact.
- A directory called `Twin.png` cannot supply artwork. The next available file should win.
- A 520-byte DS image has both programs and a pointer to an optional icon beyond EOF. Its ZIP and raw digests should agree. Truncated programs still fail.
- Move the first game past the second in a custom folder. The tray and Home should immediately agree on the new preview.
- Remove a shortcut chosen as a system tile. The default symbol should look the same whether the shortcut is still available elsewhere or disappears from storage.

Seed 1234 exposed the DS ZIP case. Seed 20261211 exercised the stale folder previews. Seed 46133 exposed the directory fallback before the scanner checks became exhaustive. Temporary mutations to cancellation, visible-slot replacement, artwork deduplication and the stick release threshold each triggered a failure. These mutations are absent from the repository.

Host tests cover Java logic. They cannot verify Android input dispatch, storage grants, asynchronous bitmap delivery, real emulator launches, or the remote achievement catalog. See [device measurements](../BENCHMARKS.md) for the separate rendering checks.
