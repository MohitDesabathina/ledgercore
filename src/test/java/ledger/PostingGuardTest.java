package ledger;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;
import java.util.concurrent.*;
import io.zonky.test.db.postgres.embedded.EmbeddedPostgres;
import org.junit.jupiter.api.*;
import static org.junit.jupiter.api.Assertions.*;

class PostingGuardTest {
    static EmbeddedPostgres pg;
    static Ledger ledger;

    @BeforeAll static void start() throws Exception {
        pg=Database.open(Files.createTempDirectory(Path.of("target"),"guard"));
        ledger=new Ledger(pg.getPostgresDatabase());
    }

    @AfterAll static void close() throws Exception {
        if(pg!=null) pg.close();
    }

    @BeforeEach void reset() {
        ledger.db.execute("""
            TRUNCATE journal;
            UPDATE wallet SET opening=100000,book=100000,reserved=0;
            UPDATE head SET seq=0,digest='genesis'
            """);
    }

    private Ledger.Intent transfer() {
        return new Ledger.Intent(UUID.randomUUID(),"TRANSFER","Atlas","Birch","EUR",100,null);
    }

    @Test void staleGuardAllowsOnlyIdenticalReplays() {
        var first=transfer();
        assertEquals(1L,ledger.post(first,0L));
        assertEquals(2L,ledger.post(transfer(),1L));
        assertEquals(1L,ledger.post(first,0L));
        var changed=new Ledger.Intent(first.request(),"TRANSFER","Atlas","Birch","EUR",101,null);
        assertThrows(Ledger.PostingConflict.class,()->ledger.post(changed,2L));
        assertThrows(Ledger.PostingConflict.class,()->ledger.post(transfer(),1L));
        assertThrows(IllegalArgumentException.class,()->ledger.post(transfer(),-1L));
        assertEquals(2L,ledger.db.queryForObject("SELECT seq FROM head",Long.class));
    }

    @Test void oneWriterPerExpectedSequence() throws Exception {
        var start = new CountDownLatch(1);
        Callable<Integer> submit = () -> {
            start.await();
            try {ledger.post(transfer(),0L);return 1;}
            catch (IllegalStateException stale){return 0;}
        };
        try (var workers=Executors.newFixedThreadPool(2)) {
            var a=workers.submit(submit);
            var b=workers.submit(submit);
            start.countDown();
            assertEquals(1,a.get(20,TimeUnit.SECONDS)+b.get(20,TimeUnit.SECONDS));
        }
        assertTrue(ledger.reconciled());
    }

    @Test void simultaneousOpeningAndBookDriftFailsReconciliation() {
        ledger.db.update("UPDATE wallet SET opening=opening+1,book=book+1 WHERE owner_id='Cedar' AND currency='USD'");
        assertFalse(ledger.reconciled());
    }

    @Test void headDisagreementBlocksNewEntries() {
        ledger.post(transfer());
        ledger.db.update("UPDATE head SET seq=2");
        assertFalse(ledger.reconciled());
        assertThrows(Ledger.IntegrityFailure.class,()->ledger.post(transfer()));
        assertEquals(1L,ledger.db.queryForObject("SELECT count(*) FROM journal",Long.class));
    }

    @Test void distinguishBrokenHeadFromStaleRequestOverHttp() throws Exception {
        var mvc = org.springframework.test.web.servlet.setup.MockMvcBuilders
                .standaloneSetup(new Console(ledger)).build();
        ledger.post(transfer());
        var payload = """
                {"request":"abc01234-1234-4234-a234-123456789012","kind":"TRANSFER",
                 "src":"Atlas","dst":"Birch","currency":"EUR","units":100}
                """;
        var post = org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                .post("/api/instructions").contentType("application/json").header("X-Lab","local").content(payload);
        assertEquals(409, mvc.perform(post.header("X-Expected-Seq","0")).andReturn().getResponse().getStatus());

        ledger.db.update("UPDATE head SET digest='damaged'");
        var response = mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                .post("/api/instructions").contentType("application/json").header("X-Lab","local").content(payload))
                .andReturn().getResponse();
        assertEquals(500, response.getStatus());
        assertTrue(response.getContentAsString().contains("JOURNAL_INCONSISTENT"));
        assertEquals(1L, ledger.db.queryForObject("SELECT count(*) FROM journal", Long.class));
    }
}
