// Contract-directed, valid-input differential SQL/JDBC generator. No expected answers.
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.sql.*;
import java.util.*;
import java.util.concurrent.*;
import org.h2.tools.Server;

public class Fuzz {
    static final long SEED=Long.parseLong(System.getenv().getOrDefault("CPB_SEED","1"));
    static final long TIMEOUT=1000L*Long.parseLong(System.getenv().getOrDefault("CPB_CASE_TIMEOUT_S","30"));
    static int port;
    static long mix(long z) { z=(z^(z>>>30))*0xbf58476d1ce4e5b9L;z=(z^(z>>>27))*0x94d049bb133111ebL;return z^(z>>>31); }
    static String hex(byte[] b) { return HexFormat.of().formatHex(b); }
    static final class Sink {
        final MessageDigest md;
        Sink() throws Exception { md=MessageDigest.getInstance("SHA-256"); }
        void number(long n) { for(int k=0;k<8;k++) md.update((byte)(n>>>(8*k))); }
        void bytes(byte[] b) { number(b.length);md.update(b); }
        void field(String s) { if(s==null) number(-1);else bytes(s.getBytes(StandardCharsets.UTF_8)); }
        String finish() { return hex(md.digest()); }
    }
    static byte[] row(ResultSet rs,int columns) throws Exception {
        ByteArrayOutputStream b=new ByteArrayOutputStream();DataOutputStream d=new DataOutputStream(b);
        for(int col=1;col<=columns;col++) {
            String s=rs.getString(col);
            if(s==null) d.writeInt(-1);else { byte[] v=s.getBytes(StandardCharsets.UTF_8);d.writeInt(v.length);d.write(v); }
            // wasNull is a documented separate observation (including for empty strings).
            d.writeBoolean(rs.wasNull());
        }
        d.flush();return b.toByteArray();
    }
    static void dump(ResultSet rs,Sink out,boolean ordered,int limit) throws Exception {
        ResultSetMetaData meta=rs.getMetaData();int columns=meta.getColumnCount();out.number(columns);
        for(int col=1;col<=columns;col++) { out.field(meta.getColumnLabel(col));out.number(meta.getColumnType(col)); }
        ArrayList<byte[]> bag=ordered?null:new ArrayList<>();int n=0;
        while((limit<0||n<limit)&&rs.next()) {
            byte[] v=row(rs,columns);
            if(ordered) { out.number(1);out.bytes(v); }else bag.add(v);
            n++;
        }
        if(!ordered) { bag.sort(Arrays::compareUnsigned);for(byte[] v:bag) { out.number(1);out.bytes(v); } }
        out.number(0);out.number(n);
    }
    static void exec(Connection c,String sql) throws Exception { try(Statement s=c.createStatement()) { s.setQueryTimeout((int)Math.max(1,TIMEOUT/1000));s.execute(sql); } }
    static void query(Connection c,String sql,Sink out,boolean ordered) throws Exception {
        try(Statement s=c.createStatement()) { s.setQueryTimeout((int)Math.max(1,TIMEOUT/1000));try(ResultSet rs=s.executeQuery(sql)) { dump(rs,out,ordered,-1); } }
    }
    static void bind(PreparedStatement p,Object[] args) throws Exception {
        for(int j=0;j<args.length;j++) {
            Object v=args[j];int k=j+1;
            if(v==null) p.setNull(k,Types.INTEGER);
            else if(v instanceof Integer) p.setInt(k,(Integer)v);
            else if(v instanceof Long) p.setLong(k,(Long)v);
            else if(v instanceof Boolean) p.setBoolean(k,(Boolean)v);
            else p.setString(k,(String)v);
        }
    }
    static final class Q {
        final String sql;final Object[] args;final boolean ordered;
        Q(String q,boolean order,Object... values) { sql=q;ordered=order;args=values; }
    }
    static final class Case {
        final int index,n,groups,dimRows,fetch;
        final boolean primary,tcp,initialLazy;
        final SplittableRandom r;
        final String schema,f,d,t,view,log,url;
        final Sink out=new Sink();
        Case(int i) throws Exception {
            index=i;r=new SplittableRandom(mix(SEED^mix(i+0x9e3779b97f4a7c15L)));
            boolean large=i%64==0;
            int size=r.nextInt(12);
            n=large?120000+r.nextInt(60001):size==0?0:size==1?1:size<8?2+r.nextInt(80):700+r.nextInt(5301);
            groups=large?8+r.nextInt(17):i%32==1?320+r.nextInt(681):1+r.nextInt(48);
            dimRows=!large&&r.nextInt(19)==0?0:groups*(1+r.nextInt(2));
            primary=large||r.nextBoolean();tcp=r.nextBoolean();initialLazy=r.nextInt(4)!=0;
            fetch=large?100+r.nextInt(201):new int[]{1,2,7,64,100,200}[r.nextInt(6)];
            schema="S_"+Long.toUnsignedString(r.nextLong(),36);
            f=schema+".FACT_"+r.nextInt(100000);d=schema+".DIM_"+r.nextInt(100000);t=schema+".TARGET_"+r.nextInt(100000);
            view=schema+".V_REPORT";log=schema+".REPORT_LOG";
            url=(tcp?"jdbc:h2:tcp://127.0.0.1:"+port+"/":"jdbc:h2:")+"mem:fuzz_"+i+";LAZY_QUERY_EXECUTION="+(initialLazy?"TRUE":"FALSE");
        }
        String text() {
            String[] vals={"", "a", "b|c", "x\ny", "q'quote", "üλ", "Region north", "z\u0000tail"};
            return r.nextInt(7)==0?null:vals[r.nextInt(vals.length)]+r.nextInt(4);
        }
        void setup(Connection c) throws Exception {
            exec(c,"CREATE SCHEMA "+schema);
            exec(c,"CREATE TABLE "+f+"(id INT"+(primary?" PRIMARY KEY":"")+",k INT,v INT,w BIGINT,label VARCHAR(80))");
            exec(c,"CREATE TABLE "+d+"(id INT,k INT,v INT,label VARCHAR(80),active BOOLEAN)");
            exec(c,"CREATE TABLE "+t+"(k INT,q INT,v INT)");
            exec(c,"CREATE TABLE "+log+"(worker INT,id INT,val BIGINT,PRIMARY KEY(worker,id))");
            c.setAutoCommit(false);
            try(PreparedStatement p=c.prepareStatement("INSERT INTO "+f+" VALUES(?,?,?,?,?)")) {
                boolean grouped=r.nextBoolean();int run=1+r.nextInt(35);Object[] previous=null;
                for(int j=0;j<n;j++) {
                    Object[] values;
                    if(!primary&&previous!=null&&r.nextInt(6)==0) values=previous;
                    else values=new Object[]{primary?j:j/2,r.nextInt(10)==0?null:grouped?(j/run)%groups:r.nextInt(groups+3),r.nextInt(7)==0?null:r.nextInt(10001)-5000,r.nextLong(-1_000_000_000L,1_000_000_001L),text()};
                    bind(p,values);p.addBatch();previous=values;
                    if(j%512==511) p.executeBatch();
                }
                p.executeBatch();
            }
            try(PreparedStatement p=c.prepareStatement("INSERT INTO "+d+" VALUES(?,?,?,?,?)")) {
                for(int j=0;j<dimRows;j++) {
                    bind(p,new Object[]{j,r.nextInt(16)==0?null:j%groups,r.nextInt(9)==0?null:r.nextInt(2001)-1000,text(),r.nextBoolean()});p.addBatch();
                }
                p.executeBatch();
            }
            try(PreparedStatement p=c.prepareStatement("INSERT INTO "+t+" VALUES(?,?,?)")) {
                for(int j=0;j<dimRows*2;j++) { bind(p,new Object[]{r.nextInt(13)==0?null:j%groups,j%4,r.nextInt(8)==0?null:r.nextInt(10000)});p.addBatch(); }
                p.executeBatch();
            }
            c.commit();c.setAutoCommit(true);
            if(r.nextBoolean()) exec(c,"CREATE INDEX "+schema+".F_KEY ON "+f+"(k)");
            if(r.nextBoolean()) exec(c,"CREATE INDEX "+schema+".D_KEY ON "+d+"(k,v)");
            if(r.nextBoolean()) exec(c,"CREATE UNIQUE INDEX "+schema+".D_ID ON "+d+"(id)");
            exec(c,"CREATE VIEW "+view+" AS SELECT k,v,label,active FROM "+d+" WHERE active=TRUE");
        }
        Q makeQuery(int kind) {
            int threshold=r.nextInt(10001)-5000;
            String aggregate="SELECT k,SUM(v) AS z FROM "+t+" GROUP BY k";
            String filter="SELECT k,v,label FROM "+d+" WHERE active=?";
            String order=r.nextBoolean()?" ORDER BY 1 NULLS FIRST,2 NULLS FIRST,3 NULLS FIRST":"";
            switch(kind) {
            case 0:return new Q("SELECT z.label AS LABEL,COUNT(*) AS N,SUM(f.v) AS TOTAL FROM "+f+" f JOIN ("+filter+") z ON z.k=f.k WHERE f.v>? GROUP BY z.label"+order,!order.isEmpty(),r.nextBoolean(),threshold);
            case 1:return new Q("SELECT f.k AS K,SUM(f.v) AS TOTAL,MAX(z.z) AS TARGET FROM "+f+" f JOIN ("+aggregate+") z ON z.k=f.k WHERE f.v>? GROUP BY f.k"+order,!order.isEmpty(),threshold);
            case 2:return new Q("SELECT COUNT(*) AS N,SUM(f.w) AS TOTAL FROM "+f+" f JOIN ("+filter+") a ON a.k=f.k JOIN ("+aggregate+") b ON b.k=f.k WHERE b.z>?",false,r.nextBoolean(),(long)threshold);
            case 3:return new Q("SELECT f.id AS ID,a.v AS V,b.z AS Z FROM "+f+" f LEFT JOIN (("+filter+") a JOIN ("+aggregate+") b ON a.k=b.k) ON a.k=f.k WHERE f.id<?",false,r.nextBoolean(),r.nextInt(Math.max(2,Math.min(n,150))));
            case 4:return new Q("SELECT f.k AS K,a.v AS V,a.label AS LABEL FROM ("+filter+") a "+(r.nextBoolean()?"RIGHT":"INNER")+" JOIN "+f+" f ON f.k=a.k WHERE f.id<?",false,r.nextBoolean(),r.nextInt(Math.max(2,Math.min(n,200))));
            case 5:return new Q("WITH a AS ("+aggregate+") SELECT f.k AS K,COUNT(*) AS N,MAX(a.z) AS Z FROM "+f+" f LEFT JOIN a ON a.k=f.k WHERE f.v>? GROUP BY f.k"+order,!order.isEmpty(),threshold);
            case 6:return new Q("SELECT f.id AS ID,v.v AS V,v.label AS LABEL FROM "+f+" f LEFT JOIN "+view+" v ON v.k=f.k WHERE f.id<?",false,r.nextInt(Math.max(2,Math.min(n,300))));
            case 7:return new Q("SELECT f.id AS ID,f.k AS K,(SELECT MAX(s.v) FROM "+t+" s WHERE s.k=f.k) AS Z FROM "+f+" f WHERE f.id<? AND EXISTS(SELECT 1 FROM "+d+" x WHERE x.k=f.k AND x.v>?)",false,r.nextInt(Math.max(2,Math.min(n,200))),threshold);
            case 8:return new Q("SELECT f.id AS ID,f.k AS K,f.label AS LABEL FROM "+f+" f WHERE f.k IN (SELECT k FROM "+d+" WHERE v>? OR v IS NULL) AND (f.k<>? OR f.k IS NULL)",false,threshold,r.nextInt(4)==0?null:r.nextInt(groups));
            case 9:return new Q("SELECT DISTINCT f.k AS K,z.label AS LABEL,z.v AS V FROM "+f+" f LEFT JOIN (SELECT k,v,label FROM "+d+" WHERE label LIKE ?) z ON z.k=f.k WHERE f.v>?"+order,!order.isEmpty(),r.nextBoolean()?"%":"a%",threshold);
            case 10:return new Q("SELECT f.k AS K,COUNT(*) AS N,SUM(z.v) AS TOTAL FROM "+f+" f JOIN (SELECT k,v FROM "+d+" WHERE active=TRUE UNION ALL SELECT k,v FROM "+d+" WHERE active=FALSE) z ON z.k=f.k WHERE f.v>? GROUP BY f.k"+order,!order.isEmpty(),threshold);
            case 11:return new Q("SELECT f.k AS K,MIN(f.v) AS LO,MAX(f.v) AS HI,CAST(AVG(CAST(f.v AS NUMERIC(18,3))) AS NUMERIC(30,6)) AS AV FROM "+f+" f LEFT JOIN ("+aggregate+") z ON z.k=f.k GROUP BY f.k HAVING COUNT(*)>=? ORDER BY 1 NULLS FIRST",true,r.nextInt(4));
            case 12:return new Q("SELECT f.id AS ID,f.k AS K,z.v AS V,z.label AS LABEL FROM "+f+" f LEFT JOIN ("+filter+") z ON z.k=f.k ORDER BY 1 NULLS FIRST,2 NULLS FIRST,3 NULLS FIRST,4 NULLS FIRST OFFSET ? ROWS FETCH FIRST ? ROWS ONLY",true,r.nextBoolean(),r.nextInt(8),r.nextInt(21));
            case 13:return new Q("SELECT a.k AS K,COUNT(*) AS N,MAX(a.z) AS Z FROM (SELECT k,SUM(v) AS z FROM "+d+" GROUP BY k) a JOIN "+f+" f ON f.k=a.k WHERE f.v>? GROUP BY a.k"+order,!order.isEmpty(),threshold);
            case 14:return new Q("SELECT f.id AS ID,x.v AS V,x.label AS LABEL FROM "+f+" f CROSS JOIN (SELECT v,label FROM "+d+" ORDER BY id FETCH FIRST 2 ROWS ONLY) x WHERE f.id<?",false,r.nextInt(Math.max(2,Math.min(n,80))));
            default:return new Q("SELECT f.k AS K,COUNT(*) AS N,MAX(z.z) AS Z FROM "+f+" f JOIN (SELECT k,SUM(v) AS z FROM (SELECT k,v FROM "+d+" WHERE active=?) x GROUP BY k) z ON z.k=f.k WHERE f.v>? GROUP BY f.k"+order,!order.isEmpty(),r.nextBoolean(),threshold);
            }
        }
        void runQuery(Connection c,Q q,Sink sink) throws Exception {
            try(PreparedStatement p=c.prepareStatement(q.sql)) {
                p.setQueryTimeout((int)Math.max(1,TIMEOUT/1000));p.setFetchSize(fetch);sink.number(p.getFetchSize());bind(p,q.args);
                try(ResultSet rs=p.executeQuery()) { dump(rs,sink,q.ordered,-1); }
            }
        }
        void stateful(Connection c) throws Exception {
            c.setAutoCommit(false);
            int threshold=r.nextInt(2001)-1000, delta=1+r.nextInt(9);
            Q q=new Q("SELECT f.k AS K,COUNT(*) AS N,SUM(f.v) AS TOTAL FROM "+f+" f JOIN (SELECT k,v FROM "+d+" WHERE active=TRUE) z ON z.k=f.k WHERE f.v>? GROUP BY f.k ORDER BY 1 NULLS FIRST",true,threshold);
            try(PreparedStatement p=c.prepareStatement(q.sql);PreparedStatement update=c.prepareStatement("UPDATE "+f+" SET v=COALESCE(v,0)+? WHERE id=?")) {
                p.setFetchSize(fetch);p.setQueryTimeout((int)Math.max(1,TIMEOUT/1000));
                for(int rep=0;rep<3;rep++) {
                    p.setInt(1,rep==2?threshold+delta:threshold);
                    try(ResultSet rs=p.executeQuery()) { dump(rs,out,true,-1); }
                    update.setInt(1,delta);update.setInt(2,r.nextInt(Math.max(1,Math.min(n,30))));out.number(update.executeUpdate());
                    exec(c,"SET LAZY_QUERY_EXECUTION "+(rep%2));
                    if(rep==1) c.rollback();else c.commit();
                    try(ResultSet rs=p.executeQuery()) { dump(rs,out,true,-1); }
                }
            }
            try(PreparedStatement p=c.prepareStatement("INSERT INTO "+d+" VALUES(?,?,?,?,?)")) {
                bind(p,new Object[]{1000001,r.nextInt(groups),r.nextInt(1000),text(),true});out.number(p.executeUpdate());
            }
            c.commit();
            runQuery(c,makeQuery(0),out);
            try(PreparedStatement p=c.prepareStatement("DELETE FROM "+d+" WHERE id=?")) { p.setInt(1,1000001);out.number(p.executeUpdate()); }
            if(r.nextBoolean()) c.commit();else c.rollback();
            c.setAutoCommit(true);
        }
        void streams(Connection c) throws Exception {
            // Deliberately independent of the mode left by transaction tests and
            // of table size: cover both modes, full reads and cancellation.
            exec(c,"SET LAZY_QUERY_EXECUTION "+r.nextInt(2));
            boolean resume=r.nextBoolean();
            String ordering=primary?"id":"id NULLS FIRST,k NULLS FIRST,v NULLS FIRST,w NULLS FIRST,label NULLS FIRST";
            try(PreparedStatement a=c.prepareStatement("SELECT id AS ID,k AS K,v AS V,w AS W,label AS LABEL FROM "+f+" ORDER BY "+ordering);
                PreparedStatement b=c.prepareStatement("SELECT COUNT(*) AS N,SUM(v) AS TOTAL FROM "+f+" WHERE k=?")) {
                a.setFetchSize(fetch);a.setQueryTimeout((int)Math.max(1,TIMEOUT/1000));b.setInt(1,r.nextInt(groups));
                try(ResultSet ra=a.executeQuery()) {
                    dump(ra,out,true,n>10000?200:r.nextInt(8));
                    try(ResultSet rb=b.executeQuery()) { dump(rb,out,true,-1); }
                    if(resume) dump(ra,out,true,-1);
                }
                // A new statement after early close must still produce complete results.
                b.setInt(1,r.nextInt(groups));try(ResultSet rs=b.executeQuery()) { dump(rs,out,true,-1); }
            }
        }
        void concurrent() throws Exception {
            int clients=1+r.nextInt(4);List<Callable<String>> jobs=new ArrayList<>();
            long workerSeed=r.nextLong();
            for(int worker=0;worker<clients;worker++) {
                final int id=worker;
                jobs.add(()->{
                    SplittableRandom wr=new SplittableRandom(mix(workerSeed+id));Sink sink=new Sink();
                    try(Connection c=DriverManager.getConnection(url,"sa","")) {
                        c.setAutoCommit(false);
                        exec(c,"SET LAZY_QUERY_EXECUTION "+(id%2));
                        try(PreparedStatement p=c.prepareStatement("INSERT INTO "+log+" VALUES(?,?,?)")) {
                            for(int j=0;j<3;j++) { p.setInt(1,id);p.setInt(2,j);p.setLong(3,wr.nextLong());sink.number(p.executeUpdate()); }
                        }
                        query(c,"SELECT f.k AS K,COUNT(*) AS N,SUM(f.v) AS TOTAL FROM "+f+" f JOIN (SELECT k,v FROM "+d+" WHERE active=TRUE) z ON z.k=f.k WHERE f.id<200 GROUP BY f.k ORDER BY 1 NULLS FIRST",sink,true);
                        c.commit();
                        try(PreparedStatement p=c.prepareStatement("SELECT worker AS W,id AS ID,val AS V FROM "+log+" WHERE worker=? ORDER BY id")) {
                            p.setInt(1,id);try(ResultSet rs=p.executeQuery()) { dump(rs,sink,true,-1); }
                        }
                    }
                    return sink.finish();
                });
            }
            ExecutorService pool=Executors.newFixedThreadPool(clients);
            try { for(Future<String> v:pool.invokeAll(jobs)) out.field(v.get()); }
            finally { pool.shutdownNow(); }
        }
        String run() throws Exception {
            try(Connection c=DriverManager.getConnection(url,"sa","")) {
                setup(c);
                int statements=12+r.nextInt(9);
                for(int j=0;j<statements;j++) {
                    if(j>0&&j%4==0) exec(c,"SET LAZY_QUERY_EXECUTION "+r.nextInt(2));
                    runQuery(c,makeQuery((index+j)%16),out);
                }
                stateful(c);streams(c);
                if(index%4==0) concurrent();
                query(c,"SELECT id AS ID,k AS K,v AS V,w AS W,label AS LABEL FROM "+f+" ORDER BY id NULLS FIRST,k NULLS FIRST,v NULLS FIRST,w NULLS FIRST,label NULLS FIRST",out,true);
                query(c,"SELECT id AS ID,k AS K,v AS V,label AS LABEL,active AS ACTIVE FROM "+d+" ORDER BY id",out,true);
                query(c,"SELECT k AS K,q AS Q,v AS V FROM "+t+" ORDER BY k NULLS FIRST,q,v NULLS FIRST",out,true);
                query(c,"SELECT worker AS W,id AS ID,val AS V FROM "+log+" ORDER BY worker,id",out,true);
            }
            return out.finish();
        }
    }
    static String errorHash(Throwable e) throws Exception {
        while((e instanceof ExecutionException||e instanceof CompletionException)&&e.getCause()!=null) e=e.getCause();
        Sink s=new Sink();s.field(e.getClass().getName());return s.finish();
    }
    public static void main(String[] args) throws Exception {
        Class.forName("org.h2.Driver");
        Server server=Server.createTcpServer("-tcpPort","0","-ifNotExists").start();port=server.getPort();
        int start=Integer.parseInt(args[0]),end=Integer.parseInt(args[1]);
        try {
            for(int i=start;i<end;i++) {
                final int ci=i;String[] result={"crash","0000000000000000"};
                Thread thread=new Thread(()->{
                    try { result[1]=new Case(ci).run().substring(0,16);result[0]="ok"; }
                    catch(Throwable e) {
                        Throwable root=e;while(root.getCause()!=null&&(root instanceof ExecutionException||root instanceof CompletionException)) root=root.getCause();
                        result[0]=root instanceof OutOfMemoryError||root instanceof StackOverflowError?"resource":root instanceof SQLTimeoutException?"timeout":"uncaught";
                        try { result[1]=errorHash(root).substring(0,16); }catch(Throwable ignored) { result[1]="0000000000000000"; }
                        System.err.println("case="+ci+" "+root.getClass().getName());
                        root.printStackTrace(System.err);
                    }
                },"fuzz-case");
                thread.setDaemon(true);thread.start();thread.join(TIMEOUT);
                if(thread.isAlive()) {
                    Sink timeout=new Sink();timeout.field("timeout");
                    System.out.println("{\"i\":"+i+",\"st\":\"timeout\",\"h\":\""+timeout.finish().substring(0,16)+"\"}");
                    System.out.flush();Runtime.getRuntime().halt(3);
                }
                System.out.println("{\"i\":"+i+",\"st\":\""+result[0]+"\",\"h\":\""+result[1]+"\"}");
            }
        } finally { server.stop(); }
    }
}
