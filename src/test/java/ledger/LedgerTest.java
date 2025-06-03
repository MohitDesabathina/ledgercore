package ledger;

import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import io.zonky.test.db.postgres.embedded.EmbeddedPostgres;
import org.junit.jupiter.api.*;
import org.springframework.dao.DataIntegrityViolationException;
import static org.junit.jupiter.api.Assertions.*;
import static ledger.Ledger.Intent;

class LedgerTest {
    static EmbeddedPostgres pg;
    static Ledger ledger;
    @BeforeAll static void start() throws Exception {
        pg=Database.open(Files.createTempDirectory(Path.of("target"),"db"));
        ledger=new Ledger(pg.getPostgresDatabase());
    }
    @AfterAll static void end() throws Exception {if(pg!=null)pg.close();}
    @BeforeEach void reset(){
        ledger.db.execute("TRUNCATE journal; UPDATE head SET seq=0,digest='genesis'; UPDATE wallet SET book=opening,reserved=0");
    }
    Intent move(String kind,long units,UUID ref){
        return new Intent(UUID.randomUUID(),kind,"Atlas","Birch","USD",units,ref);
    }
    long value(String query){return ledger.db.queryForObject(query,Long.class);}
    @Test void reservations(){
        var h=move("HOLD",60000,null);
        assertEquals(1,ledger.post(h));
        assertThrows(DataIntegrityViolationException.class,()->ledger.post(move("TRANSFER",40001,null)));
        assertThrows(DataIntegrityViolationException.class,()->ledger.post(move("RELEASE",1,h.request())));
        assertEquals(2,ledger.post(move("CAPTURE",60000,h.request())));
        assertThrows(DataIntegrityViolationException.class,()->ledger.post(move("RELEASE",60000,h.request())));
        assertEquals(60000,value("SELECT held FROM balances(1) WHERE account='Atlas' AND code='USD'"));
        assertEquals(40000,value("SELECT posted FROM balances(2) WHERE account='Atlas' AND code='USD'"));
        var r=move("HOLD",40000,null);ledger.post(r);
        ledger.post(move("RELEASE",40000,r.request()));
        assertTrue(ledger.reconciled());
    }
    
    
    
    
    
}
