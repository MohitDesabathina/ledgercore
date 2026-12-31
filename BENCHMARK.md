# Hot account

The [CI workflow](.github/workflows/ci.yml) measures the following operation on a shared GitHub runner.

**Commit a transfer between two contended accounts** · 1,000 samples from `target/hot.csv`.

Open a successful [workflow run](https://github.com/MohitDesabathina/ledgercore/actions/workflows/ci.yml) to see p50, p95 and p99 in milliseconds. The summary sorts nanoseconds and takes one-based rank `ceil(n × p / 100)`. The measurement step also prints the numeric samples in its log. Timing varies with runner load. The check validates the sample count and format, without a latency threshold.

## Historical workstation results

The original raw files are unavailable in this checkout. The figures below describe a separate run and cannot be verified from the new CI timings.

Windows x64, Core i5-12500T, Temurin 21.0.13.1+2, embedded PostgreSQL 14.25.0 with synchronous commit, full-page writes and fsync enabled. LoadTest preloads 2,000 transfers in one transaction and submits 1,000 one-unit transfers from Atlas to Birch in USD through eight workers and eight pooled connections. Every measured call commits independently. Reconciliation and final sequence checked.

New runs write submission-order observations to `target/hot.csv` in nanoseconds. Sorted nearest ranks 500, 950 and 990 give 12.0427, 34.6749 and 112.6139 ms. Includes database lock wait and commit. Excludes worker queue time, HTTP and UUID creation. One run on a shared machine. The global head lock limits parallel writes. No cluster throughput inference.

There is no separate warm-up for the eight-worker phase. `LoadTest.contention` requires a reconciled ledger and a final head of 3,000. The percentiles describe individual calls in this contention scenario.

## Reproduce locally

After setup, run `verify.bat full` in the project root on Windows. The CSV is generated locally. The original run’s `evidence/hot.csv` is absent from this checkout, so the reported figures are historical and cannot be recomputed from the repository alone. To check a new run, sort the nanoseconds, select one-based ranks `ceil(n × p / 100)` for p = 50, 95 and 99, and divide by 1,000,000 for milliseconds.
