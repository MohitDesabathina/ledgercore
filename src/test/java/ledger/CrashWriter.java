package ledger;

import java.sql.DriverManager;
import java.util.UUID;

public class CrashWriter {
    public static void main(String[] args) throws Exception {
        var connection=DriverManager.getConnection("jdbc:postgresql://127.0.0.1:"+Integer.parseInt(args[0])+"/postgres","postgres","");
        connection.setAutoCommit(false);
        try(var stmt=connection.prepareStatement("""
            INSERT INTO journal(request,kind,src,dst,currency,units)
            VALUES(?,'TRANSFER','Atlas','Birch','USD',1200)
            """)){
            stmt.setObject(1,UUID.fromString(args[1]));
            if(stmt.executeUpdate()!=1)throw new AssertionError();
        }
        if(Boolean.parseBoolean(args[2]))connection.commit();
        Runtime.getRuntime().halt(73);
    }
}
