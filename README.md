# LedgerCore

LedgerCore records transfers and holds in PostgreSQL. Each posted transfer has one journal entry covering both accounts. You can reconstruct balances at a chosen sequence and compare them with the current wallet totals.

[Implementation](src/main/resources/ledger.sql) · [Tests](src/test/java/ledger/LedgerTest.java) · [Architecture](ARCHITECTURE.md) · [Benchmark](BENCHMARK.md) · [CI runs](https://github.com/MohitDesabathina/ledgercore/actions/workflows/ci.yml)

[Regression test](https://github.com/MohitDesabathina/ledgercore/blob/c32602fb41d2e8f2068dbfcdca59e77256cc9381/src/test/java/ledger/LedgerTest.java#L54) · A six-thread pool handles 12 submissions of the same transfer. The ledger records one entry and rejects a different amount under the same request ID.

> **Project history.** Published on GitHub in December 2026. The commit history includes reconstructed milestones. [Development notes](STATUS.md) explain the dates and the scope of the tests.

Synthetic data for a trusted local workstation. Keep the database and API private. No user authentication.

## Local workflow
Use Temurin 21.0.13.1+2 via JAVA_HOME or .runtime/jdk. On Windows run setup.bat, verify.bat fast, verify.bat full, then run.bat. Open the loopback port printed by Tomcat. Stop with Ctrl+C. The first setup fetches Maven 3.9.11 and locked dependencies from Maven Central. Supply offline to setup with the verified .runtime/m.zip and .runtime/repo caches. The Maven wrapper always works offline. For a failed checksum, preserve the suspect cache and build from a fresh copy.
On macOS use sh setup.sh, sh verify.sh fast, sh verify.sh full and sh run.sh. macOS not runtime-verified. Native platform coverage depends on the locked database binaries. Windows Lite is the target platform. Docker support is unverified.

The embedded server uses .runtime/data. Back up the directory after shutdown. Preserve the original if startup fails. Check for another instance and restore a known good copy separately. Never force a lock open. Test databases are separate. Reproduce Windows packaging with pwsh -NoProfile -File release.ps1 from a Git working tree with JAVA_HOME set, Git, Edge and PowerShell 7 available. The source archives omit runtime and private logs.

## Try it and share feedback

On a fresh local database, send the sample HOLD request below twice with the same request ID. Both responses should return the same sequence number. The balance should show one reservation of 500 units. Change only the amount and retry with that ID. Expect HTTP 409 and no additional reservation.

[Report what happened](https://github.com/MohitDesabathina/ledgercore/issues/new?template=feedback.yml) if a step was confusing or the result differed. Use synthetic data only. Reports are public.

[Weekly checks](https://github.com/MohitDesabathina/ledgercore/actions/workflows/ci.yml?query=event%3Aschedule) are scheduled to run the full Maven test suite every Tuesday at 09:17 UTC. [Recent test runs](https://github.com/MohitDesabathina/ledgercore/actions/workflows/ci.yml) include pushes and pull requests.

## Exercise the ledger
Post a USD transfer, then create a hold. Capture posts the reserved amount, release frees it. View an earlier sequence to check balances. Latest resumes writing. Unknown outcomes keep the same request ID in the current browser tab for safe retries. Currency conversion is out of scope.

POST /api/instructions with JSON and X-Lab header set to local. Example body
```json
{"request":"12345678-1234-4234-a234-123456789012","kind":"HOLD","src":"Atlas","dst":"Birch","currency":"EUR","units":500}
```
Use TRANSFER or HOLD with no ref. CAPTURE or RELEASE needs a new request plus the original hold UUID as ref and identical route and units. Response carries seq. Invalid inputs return 400, conflicts 409, temporary database failures 503. GET /api/state?at=0 returns the opening balances. Omit at for current. The integrity indicator always checks the entire journal.

An inconsistent journal head blocks a new posting with HTTP 500 and code `JOURNAL_INCONSISTENT`. Stop writes and preserve the database for inspection. A stale sequence or reused request with different fields returns 409. The posting guard checks the journal tip. A full reconciliation also compares the wallet balances with journal history.

## Optional Docker
Set LEDGER_PG_PASSWORD locally without storing it in source. Run docker compose up -d, inspect docker compose port postgres 5432, then set LEDGER_PG_PORT to that host port before launching. Use only an empty dedicated ledger database. Compose uses a version tag without a pinned image digest. The full suite uses embedded PostgreSQL.

## Transaction consistency and statement exports
Use Latest before writing. X-Expected-Seq optionally fences new instructions while preserving same-request retries. GET /api/statement?account=Atlas&currency=USD&from=0&to=10&offset=0&limit=40 starts after the opening sequence and includes the ending sequence. Transfers and captures affect posted balances. Holds reduce availability until captured or released. Export verifies every page through the displayed sequence in minor units.
