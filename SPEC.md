# LedgerCore | acceptance contract
Java 21, Spring Boot 4 and embedded PostgreSQL for local use. Docker PostgreSQL for full profile. Synthetic accounts only.
1. One immutable database event produces equal opposite postings in a single currency. Reject invalid identities, currencies, self payments and nonpositive or excessive minor units.
2. Reusing a UUID with identical intent returns the original result. Conflicting reuse fails. A hold reduces available funds until exactly one capture or release. Reject overdrafts under competing writes.
3. Reconstruct balances and open holds at a committed sequence. Independently compare postings against materialized totals and verify the hash chain.
4. Exercise seeded property sequences, contention, aborted transactions and process death around commit. Restart and reconcile. Measure hot-account tails.
5. Local accessible console and HTTP API, setup, offline launch, keyboard and theme evidence, clean deterministic release and dependency review required before handoff.
