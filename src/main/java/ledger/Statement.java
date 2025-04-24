package ledger;

import java.sql.Connection;
import java.util.*;
import org.springframework.jdbc.core.RowCallbackHandler;
import org.springframework.transaction.support.TransactionTemplate;

/** The opening balance is after 'from'. Movements cover (from,to]. */
final class Statement {
    record Balance(long posted, long reserved, long available) {
        Balance(long posted, long reserved) {
            this(posted, reserved, Math.subtractExact(posted,reserved));
        }
        boolean valid() {return posted>=0 && reserved>=0 && available>=0;}
    }

    record Entry(long seq, UUID request, String kind, UUID ref, String src, String dst, long units,
                 long postedDelta, long reservedDelta, long posted, long reserved, long available) {}
    record Page(long head, String account, String currency, long from, long to,
                Balance opening, Balance closing, long debits, long credits,
                long matching, boolean reconciled, List<Entry> entries) {}

    private final Ledger ledger;
    private final TransactionTemplate read;

    Statement(Ledger ledger) {
        this.ledger=ledger;
        read=new TransactionTemplate(ledger.tx.getTransactionManager());
        read.setIsolationLevel(Connection.TRANSACTION_REPEATABLE_READ);
        read.setReadOnly(true);
        read.setTimeout(15);
    }

    private Balance balance(long at, String account, String currency) {
        return ledger.db.queryForObject("""
                SELECT posted,held FROM balances(?) WHERE account=? AND code=?
                """, (r,i)->new Balance(r.getBigDecimal(1).longValueExact(),r.getBigDecimal(2).longValueExact()),
                at,account,currency);
    }

    Page page(String account, String currency, long from, Long to, long offset, int limit) {
        if (account==null || !Set.of("Atlas","Birch","Cedar").contains(account)
                || currency==null || !Set.of("USD","EUR").contains(currency) || from<0
                || offset<0 || limit<1 || limit>200) throw new IllegalArgumentException();
        return read.execute(tx->{
            long head=ledger.db.queryForObject("SELECT seq FROM head WHERE singleton",Long.class);
            long end=to==null?head:to;
            if (from>end || end>head) throw new IllegalArgumentException();
            var opening=balance(from,account,currency);
            var closing=balance(end,account,currency);
            var running=new Running(opening,offset,limit);
            // Consume bounded JDBC batches so report totals remain independent of
            // pagination, including when a request starts beyond the final entry.
            ledger.db.query("""
                SELECT seq,request,kind,ref,src,dst,units FROM journal
                WHERE currency=? AND seq>? AND seq<=?
                  AND (src=? OR (dst=? AND kind IN ('TRANSFER','CAPTURE')))
                ORDER BY seq
                """, ps->{
                    ps.setFetchSize(256);
                    ps.setString(1,currency);
                    ps.setLong(2,from);
                    ps.setLong(3,end);
                    ps.setString(4,account);
                    ps.setString(5,account);
                }, (RowCallbackHandler)r->running.add(account,r.getLong(1),r.getObject(2,UUID.class),
                        r.getString(3),r.getObject(4,UUID.class),r.getString(5),r.getString(6),r.getLong(7)));
            boolean valid=running.valid && closing.equals(running.balance) &&
                    Math.addExact(opening.posted,Math.subtractExact(running.credits,running.debits))==closing.posted &&
                    ledger.reconciled();
            return new Page(head,account,currency,from,end,opening,closing,running.debits,running.credits,
                    running.count,valid,List.copyOf(running.entries));
        });
    }

    private static final class Running {
        final long offset;
        final int limit;
        final List<Entry> entries=new ArrayList<>();
        Balance balance;
        boolean valid;
        long count, debits, credits;

        Running(Balance opening,long offset,int limit){
            this.offset=offset;
            this.limit=limit;
            this.balance=opening;
            valid=opening.valid();
        }

        void add(String account,long seq,UUID request,String kind,UUID ref,String src,String dst,long units){
            boolean outgoing=account.equals(src);
            long posted=switch(kind){
                case "TRANSFER","CAPTURE" -> outgoing?-units:units;
                case "HOLD","RELEASE" -> 0;
                default -> throw new IllegalStateException("Unexpected journal kind");
            };
            long held=outgoing ? switch(kind){
                case "HOLD" -> units;
                case "RELEASE","CAPTURE" -> -units;
                default -> 0;
            } : 0;
            if(posted>0)credits=Math.addExact(credits,posted);
            if(posted<0)debits=Math.subtractExact(debits,posted);
            balance=new Balance(Math.addExact(balance.posted,posted),Math.addExact(balance.reserved,held));
            valid &= balance.valid();
            if(count>=offset && entries.size()<limit)
                entries.add(new Entry(seq,request,kind,ref,src,dst,units,posted,held,
                    balance.posted,balance.reserved,balance.available));
            count++;
        }
    }
}
