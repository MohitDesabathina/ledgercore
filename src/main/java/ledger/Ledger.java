package ledger;

import java.util.*;
import javax.sql.DataSource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

final class Ledger {
    static final class PostingConflict extends IllegalStateException {
        PostingConflict(String message) { super(message); }
    }
    static final class IntegrityFailure extends IllegalStateException {
        IntegrityFailure() { super("Journal head inconsistent"); }
    }
    record Intent(UUID request,String kind,String src,String dst,String currency,long units,UUID ref) {
        Intent {
            if(request==null || kind==null || src==null || dst==null || currency==null ||
               src.equals(dst) || !Set.of("TRANSFER","HOLD","CAPTURE","RELEASE").contains(kind) ||
               units<1 || units>1_000_000_000 || ((ref!=null)!=Set.of("CAPTURE","RELEASE").contains(kind)))
                throw new IllegalArgumentException("Invalid instruction");
        }
    }
    final JdbcTemplate db;
    final TransactionTemplate tx;

    Ledger(DataSource source) throws Exception {
        db=new JdbcTemplate(source);
        tx=new TransactionTemplate(new DataSourceTransactionManager(source));
        tx.setTimeout(10);
        try(var stream=Ledger.class.getResourceAsStream("/ledger.sql")){
            db.execute(new String(Objects.requireNonNull(stream).readAllBytes(),java.nio.charset.StandardCharsets.UTF_8));
        }
    }

    long post(Intent instruction) {
        return post(instruction, null);
    }

    long post(Intent i, Long expectedSeq) {
        if (expectedSeq != null && expectedSeq < 0) throw new IllegalArgumentException("Invalid expected sequence");
        return tx.execute(status -> {
            // One round trip to the database for the replay check, guard and append.
            // Keep the transaction boundary so callers can include the post in a larger unit.
            long result = db.queryForObject("""
                SELECT post_instruction(?::uuid,?::text,?::text,?::text,?::text,?::bigint,?::uuid,?::bigint)
                """, Long.class, i.request,i.kind,i.src,i.dst,i.currency,i.units,i.ref,expectedSeq);
            if (result == -1) throw new PostingConflict("Request already used");
            if (result == -2) throw new PostingConflict("Stale journal sequence");
            if (result <= 0) throw new IntegrityFailure();
            return result;
        });
    }

    boolean reconciled() {
        return Boolean.TRUE.equals(db.queryForObject("SELECT EXISTS(SELECT 1 FROM integrity WHERE valid)", Boolean.class));
    }
}
