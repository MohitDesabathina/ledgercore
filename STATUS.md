> **Historical development log.** Checkpoints, pending tasks and artifact paths refer to the local builds described below. Files mentioned here may be absent from this checkout. See the [README](README.md) for usage instructions and notes on reconstructed dates.

# IMPLEMENTING | New app. Approval row inspected. Next implement and test core workflow.
Maven 3.9.11 -B -ntp verify with app-local repository exit 0 35.498s evidence/bootstrap.log, zero tests before implementation. Added PostgreSQL journal and tests. Next execute LedgerTest.
Maven -B -ntp test exit 1 at schema initialization 23.374s evidence/core.log. Correction 1 renamed reserved trigger freeze to prevent_mutation. Same command exit 0 5/5 tests 15.542s evidence/core2.log. Temporary PostgreSQL data retained under target with cleanup warning. Next test writer process death before and after commit.
IMPLEMENTING LedgerCore PostgreSQL checkpoint. Windows Java 21 .runtime/apache-maven-3.9.11/bin/mvn.cmd -B -Dmaven.repo.local=.runtime/repo -ntp test (repository resolved absolute). Exit 0 in 18.682s. 6 passed 0 skipped. See evidence/crash.log and target/surefire-reports/ledger.LedgerTest.txt. Child writer halted with exit 73 on both sides of commit, uncommitted change absent, committed payment retained exactly once on retry. Server remained alive. No power-loss claim. 250 seeded transfers, hold capture and release, duplicate and overspend races, rollback and reconciliation passed. Embedded PG reported cleanup warning. Next implement src/main/java/ledger/Main.java with loopback Spring Boot HTTP POST /api/instructions, GET /api/state?at= and persistent app-local PostgreSQL lifecycle. Then UI, launcher restart, benchmark, Docker, dependency checks, docs and clean release remain. Apps 30 through 21 untouched.
Spring Boot endpoints, startup reconciliation, Hikari lifecycle, lock and optional Docker database implemented. Maven package -DskipTests exit 0 11.958s evidence/api.log. Next contention and launcher.
verify.bat full passed 7/7 evidence/full.log. Hot account p50 12.0427ms p95 34.6749ms p99 112.6139ms. OSV 159 jars 3 flagged. Next probe.ps1 restart and input checks.
Isolated setup.bat online 496 entries exit 0 50.362s .runtime/online-a7462/online.log. setup.bat offline exit 0. cache-test.ps1 missing and modified entries rejected exit 1 each. probe.ps1 -Capture target exit 0 launcher 45.804 and 27.437s, four journal records retained. Inspected both themes. node ../../.tools-reverse/keyboard31.cjs exit 0 evidence/key.log. Added LockTest. Next clean release.
 
## VERIFYING | independent audit pending
Fast 7 passed with load intentionally excluded. Full 8 passed, 0 skipped. Two native launcher runs verified four committed entries, open hold, historical balances, retry and conflict. All 39 ZIP entries checked against before.sha256. No independent score.
Windows Lite via pwsh -NoProfile -File release.ps1 in .release/8f2ff15/Test é. Live STATUS updated after packaging. See FAANG-REVIEW-DRAFT.md for limitations.
setup .\setup.bat offline exit=0 seconds=22.2543296
fast .\verify.bat fast exit=0 seconds=34.1382143
full .\verify.bat full exit=0 seconds=50.634311
launcher powershell -NoProfile -ExecutionPolicy Bypass -File probe.ps1 -Capture target exit=0 seconds=30.8702038
Both ZIPs SHA-256 9788EC29A7EF43E537C3989A502BD5955684B653C8A7653F1DFA98A71389D648
Unchanged source manifest SHA-256 B961620AAF138F1E4BCEEB0673958D7FA7D1F27201E42918456ACD032E1C7489
The original ZIPs and TRANSFER.sha256 predate these changes.
