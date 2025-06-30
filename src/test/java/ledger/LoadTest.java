package ledger;

import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.*;
import static org.junit.jupiter.api.Assertions.*;

@org.junit.jupiter.api.condition.EnabledIfSystemProperty(named="full",matches="true")
class LoadTest {
    @Test void contention()throws Exception{
        try(var pg=Database.open(Files.createTempDirectory(Path.of("target"),"load"));
            var pool=new com.zaxxer.hikari.HikariDataSource();
            var workers=Executors.newFixedThreadPool(8)){
            pool.setDataSource(pg.getPostgresDatabase());
            pool.setMaximumPoolSize(8);
            var ledger=new Ledger(pool);
            ledger.tx.executeWithoutResult(s->{
                for(int i=0;i<2000;i++)ledger.post(payment());
            });
            var samples=new ArrayList<Future<Long>>();
            for(int i=0;i<1000;i++)samples.add(workers.submit(()->{
                var item=payment();
                long start=System.nanoTime();
                ledger.post(item);
                return System.nanoTime()-start;
            }));
            var rows=new ArrayList<String>();
            rows.add("elapsed_ns");
            for(var sample:samples)rows.add(sample.get().toString());
            Files.write(Path.of("target","hot.csv"),rows);
            assertEquals(3000L,ledger.db.queryForObject("SELECT seq FROM head",Long.class));
            assertTrue(ledger.reconciled());
        }
    }
    Ledger.Intent payment(){return new Ledger.Intent(UUID.randomUUID(),"TRANSFER","Atlas","Birch","USD",1,null);}
}
