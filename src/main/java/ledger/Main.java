package ledger;

import com.zaxxer.hikari.*;
import java.nio.file.*;
import java.util.*;
import javax.sql.DataSource;
import org.springframework.boot.*;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Bean;
import org.springframework.http.*;
import org.springframework.scheduling.annotation.*;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import io.zonky.test.db.postgres.embedded.EmbeddedPostgres;

@SpringBootApplication

public class Main {
    public static void main(String[] args) throws Exception { var context=SpringApplication.run(Main.class,args);
        if(Boolean.getBoolean("ledger.probe")){
            try(context){
                var web=(org.springframework.boot.web.server.context.WebServerApplicationContext)context;
                Path signal=Path.of(".runtime","probe-"+testId()+"-"+ProcessHandle.current().pid());
                Files.writeString(signal,Integer.toString(web.getWebServer().getPort()),StandardOpenOption.CREATE_NEW);
                for(int i=0;i<1200 && !Files.exists(Path.of(signal+".stop"));i++) Thread.sleep(100);
            }
        } }

    static String testId(){
        var id=System.getProperty("ledger.testId","");
        if(!id.matches("[0-9a-f]{32}")) throw new IllegalArgumentException();
        return id;
    }
    @Bean(destroyMethod="close") Database database() throws Exception {return new Database();}
    @Bean(destroyMethod="close") HikariDataSource dataSource(Database database) {
        var config=new HikariConfig();
        config.setDataSource(database.source);
        config.setMaximumPoolSize(8);
        config.setConnectionTimeout(3000);
        return new HikariDataSource(config);
    }
    @Bean Ledger ledger(DataSource ds)throws Exception {
        Ledger l=new Ledger(ds);
        if(!l.reconciled())throw new IllegalStateException("Journal inconsistent. Preserve database for inspection.");
        return l;
    }
}

@RestController
@RequestMapping("/api")
class Console {
    private final Ledger ledger;
    private final Statement statements;
    Console(Ledger ledger){this.ledger=ledger;this.statements=new Statement(ledger);}
    @GetMapping("/statement")
    Statement.Page statement(@RequestParam("account") String account,
                             @RequestParam("currency") String currency,
                             @RequestParam(name="from",defaultValue="0") long from,
                             @RequestParam(name="to",required=false) Long to,
                             @RequestParam(name="offset",defaultValue="0") long offset,
                             @RequestParam(name="limit",defaultValue="40") int limit){
        return statements.page(account,currency,from,to,offset,limit);
    }
    @ExceptionHandler(IllegalArgumentException.class)
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    void invalid(){}
    @PostMapping(value="/instructions",headers="X-Lab=local",consumes="application/json")
    Map<String,Long> submit(@RequestBody Ledger.Intent i,
            @RequestHeader(name="X-Expected-Seq",required=false) Long expected){
        if(!Set.of("Atlas","Birch","Cedar").containsAll(List.of(i.src(),i.dst()))||
          !Set.of("USD","EUR").contains(i.currency()))throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        return Map.of("seq",ledger.post(i,expected));
    }
    @GetMapping("/state")
    Map<String,Object> state(@RequestParam(required=false) Long at){
        var db=ledger.db;
        var read=new org.springframework.transaction.support.TransactionTemplate(ledger.tx.getTransactionManager());
        read.setIsolationLevel(java.sql.Connection.TRANSACTION_REPEATABLE_READ);
        read.setReadOnly(true);
        read.setTimeout(10);
        return read.execute(status->{
            long head=db.queryForObject("select seq from head",Long.class);
            long seq=at==null?head:at;
            if(seq<0||seq>head)throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
            return Map.of("head",head,"at",seq,"valid",ledger.reconciled(),
                "balances",db.queryForList("select * from balances(?) order by code desc,account",seq),
                "events",db.queryForList("select * from journal where seq<=? order by seq desc limit 40",seq),
                "holds",db.queryForList("""
                    select * from journal h where kind='HOLD' and seq<=?
                    and not exists(select from journal r where r.ref=h.request and r.seq<=?)
                    order by seq
                    """,seq,seq));
        });
    }
    @ExceptionHandler({Ledger.PostingConflict.class,org.springframework.dao.DataIntegrityViolationException.class})
    ResponseEntity<?> conflict(){return ResponseEntity.status(409).body(Map.of("message","Check funds, reservation and request identity."));}
    @ExceptionHandler(Ledger.IntegrityFailure.class)
    ResponseEntity<?> integrityFailure(){
        return ResponseEntity.status(500).body(Map.of("code","JOURNAL_INCONSISTENT",
                "message","Stop posting and inspect the journal before retrying."));
    }
    @ExceptionHandler(org.springframework.dao.DataAccessException.class)
    ResponseEntity<?> unavailable(){return ResponseEntity.status(503).body(Map.of("message","Retry the same request."));}
}


