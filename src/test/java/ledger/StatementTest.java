package ledger;

import java.nio.file.*;
import java.util.*;
import io.zonky.test.db.postgres.embedded.EmbeddedPostgres;
import org.junit.jupiter.api.*;
import static org.junit.jupiter.api.Assertions.*;

class StatementTest {
    static EmbeddedPostgres pg;
    static Ledger ledger;
    static Statement service;

    @BeforeAll static void open() throws Exception {
        pg=Database.open(Files.createTempDirectory(Path.of("target"),"statements"));
        ledger=new Ledger(pg.getPostgresDatabase());
        service=new Statement(ledger);
    }
    @AfterAll static void close() throws Exception {if(pg!=null)pg.close();}
    @BeforeEach void reset(){
        ledger.db.execute("TRUNCATE journal; UPDATE head SET seq=0,digest='genesis'; UPDATE wallet SET book=opening,reserved=0");
    }

    UUID post(String kind,String src,String dst,String code,long units,UUID ref){
        var id=UUID.randomUUID();
        ledger.post(new Ledger.Intent(id,kind,src,dst,code,units,ref));
        return id;
    }

    @Test void includesOnlyWalletEffectsAndReplaysHeldOpening(){
        UUID h=post("HOLD","Atlas","Birch","USD",1500,null);
        post("TRANSFER","Birch","Atlas","EUR",123,null);
        post("CAPTURE","Atlas","Birch","USD",1500,h);
        var h2=post("HOLD","Atlas","Cedar","USD",600,null);
        post("RELEASE","Atlas","Cedar","USD",600,h2);
        post("TRANSFER","Cedar","Atlas","USD",250,null);
        var a=service.page("Atlas","USD",1,null,0,10);
        assertTrue(a.reconciled());
        assertEquals(new Statement.Balance(100000,1500,98500),a.opening());
        assertEquals(new Statement.Balance(98750,0,98750),a.closing());
        assertEquals(1500,a.debits());
        assertEquals(250,a.credits());
        assertEquals(4,a.matching());
        assertEquals(98500,a.entries().getFirst().available());
        assertEquals(-1500,a.entries().getFirst().reservedDelta());
        assertEquals(97900,a.entries().get(1).available());
        var b=service.page("Birch","USD",0,5L,0,10);
        assertEquals(1,b.matching());
        assertEquals(0,b.entries().getFirst().reservedDelta());
        assertEquals(1500,b.credits());
        assertEquals(101500,b.closing().available());
        assertEquals(0,service.page("Cedar","USD",0,5L,0,10).matching());
    }

    

    
}
