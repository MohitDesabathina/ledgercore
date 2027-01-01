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
    @Test void hotAccount() throws Exception {
        try(var pool=Executors.newFixedThreadPool(8)){
            var tasks=new ArrayList<Future<Integer>>();
            for(int n=0;n<24;n++)tasks.add(pool.submit(()->{
                try {ledger.post(move("TRANSFER",10000,null));return 1;}
                catch(DataIntegrityViolationException rejected){return 0;}
            }));
            int accepted=0;
            for(var f:tasks)accepted+=f.get();
            assertEquals(10,accepted);
            assertEquals(20,value("SELECT count(*) FROM legs"));
            assertTrue(ledger.reconciled());
        }
    }
    @Test void duplicateRace() throws Exception {
        var i=move("TRANSFER",123,null);
        try(var pool=Executors.newFixedThreadPool(6)){
            var calls=new ArrayList<Future<Long>>();
            for(int n=0;n<12;n++)calls.add(pool.submit(()->ledger.post(i)));
            for(var call:calls)assertEquals(1L,call.get());
        }
        assertThrows(IllegalStateException.class,()->ledger.post(new Intent(i.request(),"TRANSFER","Atlas","Birch","USD",124,null)));
        assertEquals(1,value("SELECT count(*) FROM journal"));
    }
    @Test void property(){
        Random random=new Random(3107);
        String[] owners={"Atlas","Birch","Cedar"};
        long[][] expected={{100000,100000,100000},{100000,100000,100000}};
        ledger.tx.executeWithoutResult(status->{
            for(int n=0;n<250;n++){
                int c=random.nextInt(2),a=random.nextInt(3),b=(a+1+random.nextInt(2))%3;
                long amount=1+random.nextInt(500);
                ledger.post(new Intent(UUID.randomUUID(),"TRANSFER",owners[a],owners[b],c==0?"USD":"EUR",amount,null));
                expected[c][a]-=amount;expected[c][b]+=amount;
                if(n%25==0)assertTrue(ledger.reconciled());
            }
        });
        for(int c=0;c<2;c++)for(int a=0;a<3;a++)
            assertEquals(expected[c][a],ledger.db.queryForObject("SELECT book FROM wallet WHERE owner_id=? AND currency=?",
                Long.class,owners[a],c==0?"USD":"EUR"));
        assertEquals(0,value("SELECT sum(delta) FROM legs"));
        assertTrue(ledger.reconciled());
    }
    @Test void rollbackAndCorruption(){
        ledger.tx.executeWithoutResult(status->{ledger.post(move("TRANSFER",1,null));status.setRollbackOnly();});
        assertEquals(0,value("SELECT seq FROM head"));
        ledger.post(move("TRANSFER",1,null));
        assertThrows(DataIntegrityViolationException.class,()->ledger.db.execute("UPDATE journal SET units=10"));
        ledger.db.execute("UPDATE wallet SET book=book+1 WHERE owner_id='Atlas'");
        assertFalse(ledger.reconciled());
        ledger.db.execute("UPDATE wallet SET book=book-1 WHERE owner_id='Atlas';UPDATE head SET digest='changed'");
        assertFalse(ledger.reconciled());
    }
    @Test void writerCrash() throws Exception {
        var payment=move("TRANSFER",1200,null);
        for(boolean commit:new boolean[]{false,true}){
            var child=new ProcessBuilder(Path.of(System.getProperty("java.home"),"bin","java").toString(),
                "-cp",System.getProperty("surefire.test.class.path",System.getProperty("java.class.path")),
                CrashWriter.class.getName(),String.valueOf(pg.getPort()),payment.request().toString(),String.valueOf(commit))
                .redirectErrorStream(true).redirectOutput(Path.of("target","writer-"+commit+".log").toFile()).start();
            assertTrue(child.waitFor(30,TimeUnit.SECONDS));
            assertEquals(73,child.exitValue());
            assertEquals(commit?1:0,value("SELECT seq FROM head FOR UPDATE"));
            assertTrue(ledger.reconciled());
        }
        assertEquals(1,ledger.post(payment));
        assertEquals(98800,value("SELECT book FROM wallet WHERE owner_id='Atlas' AND currency='USD'"));
    }

    @Test void captureRetryCannotBeRedirectedToAnEqualHold() {
        var first = move("HOLD", 500, null);
        var second = move("HOLD", 500, null);
        ledger.post(first);
        ledger.post(second);
        var capture = move("CAPTURE", 500, first.request());
        assertEquals(3, ledger.post(capture));
        var redirected = new Intent(capture.request(), "CAPTURE", "Atlas", "Birch",
                "USD", 500, second.request());
        assertThrows(IllegalStateException.class, () -> ledger.post(redirected));
        assertEquals(3, ledger.post(capture));
        assertEquals(500, value("SELECT held FROM balances(3) WHERE account='Atlas' AND code='USD'"));
        assertEquals(4, ledger.post(move("RELEASE", 500, second.request())));
        assertEquals(99500, value("SELECT book FROM wallet WHERE owner_id='Atlas' AND currency='USD'"));
        assertTrue(ledger.reconciled());
    }

    @Test void competingCaptureAndReleaseSettleOneHold() throws Exception {
        var hold = move("HOLD", 500, null);
        assertEquals(1, ledger.post(hold));
        var capture = move("CAPTURE", 500, hold.request());
        var release = move("RELEASE", 500, hold.request());
        var start = new CyclicBarrier(2);
        try (var pool = Executors.newFixedThreadPool(2)) {
            var results = new ArrayList<Future<Boolean>>();
            for (var instruction : List.of(capture, release)) {
                results.add(pool.submit(() -> {
                    start.await(10, TimeUnit.SECONDS);
                    try {
                        assertEquals(2, ledger.post(instruction));
                        return true;
                    } catch (DataIntegrityViolationException alreadySettled) {
                        // A different constraint failure must not count as a correctly rejected settlement.
                        var cause = assertInstanceOf(org.postgresql.util.PSQLException.class,
                                alreadySettled.getMostSpecificCause());
                        assertEquals("23505", cause.getSQLState());
                        assertNotNull(cause.getServerErrorMessage());
                        assertEquals("journal_ref_key", cause.getServerErrorMessage().getConstraint());
                        return false;
                    }
                }));
            }
            boolean captured = results.get(0).get(30, TimeUnit.SECONDS);
            assertNotEquals(captured, results.get(1).get(30, TimeUnit.SECONDS).booleanValue());
            // A lost response must not make the winning instruction settle twice.
            assertEquals(2, ledger.post(captured ? capture : release));
            assertEquals(captured ? 99500 : 100000,
                    value("SELECT book FROM wallet WHERE owner_id='Atlas' AND currency='USD'"));
            assertEquals(captured ? 100500 : 100000,
                    value("SELECT book FROM wallet WHERE owner_id='Birch' AND currency='USD'"));
            assertEquals(0, value("SELECT reserved FROM wallet WHERE owner_id='Atlas' AND currency='USD'"));
            assertEquals(captured ? capture.request() : release.request(),
                    ledger.db.queryForObject("SELECT request FROM journal WHERE ref=?", UUID.class, hold.request()));
        }
        assertEquals(2, value("SELECT count(*) FROM journal"));
        assertEquals(0, value("SELECT held FROM balances(2) WHERE account='Atlas' AND code='USD'"));
        assertTrue(ledger.reconciled());
    }
}
