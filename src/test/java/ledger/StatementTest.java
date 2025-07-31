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

    @Test void pinnedPagesStayConsistentAfterNewPosts(){
        ledger.tx.executeWithoutResult(tx->{
            for(int n=0;n<55;n++)post("TRANSFER","Atlas","Cedar","USD",7,null);
        });
        var first=service.page("Atlas","USD",0,null,0,40);
        post("TRANSFER","Atlas","Cedar","USD",900,null);
        var tail=service.page("Atlas","USD",0,first.to(),40,40);
        assertEquals(56,tail.head());
        assertEquals(55,tail.matching());
        assertEquals(15,tail.entries().size());
        assertEquals(100000-41*7,tail.entries().getFirst().posted());
        assertEquals(first.closing(),tail.closing());
        assertEquals(385,tail.debits());
        assertTrue(tail.reconciled());
        var past=service.page("Atlas","USD",0,first.to(),55,40);
        assertTrue(past.entries().isEmpty());
        assertEquals(first.closing(),past.closing());
    }

    @Test void validatesBoundsAndDetectsWalletDamage(){
        var genesis=service.page("Atlas","USD",0,0L,0,1);
        assertEquals(genesis.opening(),genesis.closing());
        assertTrue(genesis.reconciled());
        assertThrows(IllegalArgumentException.class,()->service.page("Unknown","USD",0,null,0,1));
        assertThrows(IllegalArgumentException.class,()->service.page("Atlas","USD",0,1L,0,10));
        assertThrows(IllegalArgumentException.class,()->service.page("Atlas","USD",1,0L,0,10));
        assertThrows(IllegalArgumentException.class,()->service.page("Atlas","USD",0,null,-1,1));
        assertThrows(IllegalArgumentException.class,()->service.page("Atlas","USD",0,null,0,201));
        ledger.db.update("UPDATE wallet SET book=book+1 WHERE owner_id='Atlas' AND currency='EUR'");
        assertFalse(service.page("Atlas","USD",0,null,0,1).reconciled());
    }
}
