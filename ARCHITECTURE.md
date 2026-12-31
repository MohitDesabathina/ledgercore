# LedgerCore
Store amounts as integral minor units. Account identity includes currency. A single journal row represents both legs so a half-transfer cannot be committed. Holds reserve funds without changing book balances. Capture posts both legs and removes the reservation atomically.
Serialize journal appends on a locked head row to impose a deterministic audit and historical order. This bounds throughput even for unrelated accounts. Measure that trade-off under hot-account contention. A transaction rollback leaves the prior head intact. The local chain detects inconsistencies against a trusted head. Database administrators can rewrite history, so it provides no external attestation. The application treats synthetic opening balances as fixed. Reconciliation flags any opening amount other than 100,000 minor units. The database trigger protects journal rows from updates and deletions.

## Posting and retry behavior

```mermaid
flowchart TD
    A[Lock journal head] --> B{Request UUID found?}
    B -->|Same instruction| C[Return original sequence]
    B -->|Different fields| D[Reject conflict]
    B -->|New| E[Check expected sequence and journal tip]
    E -->|Valid| F[Insert journal row]
    F --> G[Update wallets and head in the same transaction]
    G --> H[Commit]
    E -->|Invalid| I[Reject without posting]
    G -->|Constraint failure| J[Roll back transaction]
```

[The posting function](src/main/resources/ledger.sql) checks request identity after acquiring the lock. A competing writer can commit while this caller waits. Under READ COMMITTED, the next query can see that committed request. If the client loses the reply, retrying the same UUID and fields returns the existing sequence even when the original sequence guard has gone stale.

A hold of 500 minor units reduces available funds by 500 without moving the posted balance. Capture removes the reservation and transfers 500. Release only removes the reservation. A unique reference prevents both outcomes from closing the same hold.

The integrity view recomputes posted and reserved amounts from opening balances and journal movements through the head. It compares the results with each wallet and checks the sequence, links and hold references. Reconciliation costs grow with history. [LoadTest](src/test/java/ledger/LoadTest.java) measures concurrent commits against a hot account pair, including time waiting on the shared head. HTTP and worker queue time are outside that measurement.
