// Contract-directed, seed/case deterministic SQL/JDBC differential generator.
// Values/counts/user-table effects are compared, never plans or statistics.
import java.io.*;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.sql.*;
import java.util.*;
import java.util.concurrent.*;
import org.h2.tools.Server;

public class Fuzz {
    static int port;
    static final long SEED=Long.parseLong(System.getenv().getOrDefault("CPB_SEED","1"));
    static final boolean TRACE="1".equals(System.getenv("CPB_FUZZ_TRACE"));
    static final class Canon {
        final MessageDigest md;
        Canon() throws Exception { md=MessageDigest.getInstance("SHA-256"); }
        void num(long n) { for(int k=0;k<8;k++) { md.update((byte)n); n>>>=8; } }
        void text(String s) { if(s==null) { num(-1); return; } byte[] b=s.getBytes(StandardCharsets.UTF_8); num(b.length); md.update(b); }
        void rows(ResultSet rs, boolean ordered) throws Exception {
            try(rs) {
                ResultSetMetaData m=rs.getMetaData(); int cols=m.getColumnCount(); num(cols);
                // Labels and JDBC type codes are part of the public result metadata.
                for(int c=1;c<=cols;c++) { text(m.getColumnLabel(c)); num(m.getColumnType(c)); }
                List<String> rows=ordered?null:new ArrayList<>(); int n=0;
                while(rs.next()) {
                    StringBuilder row=ordered?null:new StringBuilder();
                    for(int c=1;c<=cols;c++) {
                        String v=rs.getString(c); boolean isNull=rs.wasNull();
                        if(ordered) { text(v); num(isNull?1:0); }
                        else { row.append(v==null?-1:v.length()).append(':'); if(v!=null) row.append(v); row.append(isNull?'N':'V'); }
                    }
                    if(!ordered) rows.add(row.toString()); n++;
                }
                if(!ordered) { Collections.sort(rows); for(String row:rows) text(row); }
                num(n);
                if(TRACE) System.err.println("rows="+n+" cols="+cols);
            }
        }
        String end() { return HexFormat.of().formatHex(md.digest()).substring(0,16); }
    }
    static void bind(PreparedStatement p,Object... a) throws Exception { for(int j=0;j<a.length;j++) p.setObject(j+1,a[j]); }
    static void q(Connection c,Canon h,boolean ordered,String sql,Object... a) throws Exception {
        if(TRACE) System.err.println(sql+" "+Arrays.toString(a));
        try(PreparedStatement p=c.prepareStatement(sql)) { bind(p,a); h.rows(p.executeQuery(),ordered); }
    }
    static void u(Connection c,Canon h,String sql,Object... a) throws Exception {
        if(TRACE) System.err.println(sql+" "+Arrays.toString(a));
        try(PreparedStatement p=c.prepareStatement(sql)) { bind(p,a); h.num(p.executeUpdate()); }
    }
    static long mix(long x) { x=(x^(x>>>30))*0xbf58476d1ce4e5b9L; x=(x^(x>>>27))*0x94d049bb133111ebL; return x^(x>>>31); }
    static Connection open(String url) throws Exception { return DriverManager.getConnection(url,"sa",""); }
    static String run(int i) throws Exception {
        SplittableRandom r=new SplittableRandom(mix(SEED+0x9e3779b97f4a7c15L*(i+1)));
        Canon h=new Canon(); boolean tcp=r.nextBoolean(), lazy=r.nextBoolean();
        int[] analyses={0,32,2000,4096}; int analyze=analyses[r.nextInt(analyses.length)];
        int sample=r.nextBoolean()?128:10000;
        String url="jdbc:h2:"+(tcp?"tcp://127.0.0.1:"+port+"/":"")+"mem:fuzz"+i+";DB_CLOSE_DELAY=0;LAZY_QUERY_EXECUTION="+lazy+";ANALYZE_AUTO="+analyze+";ANALYZE_SAMPLE="+sample;
        int n;
        switch(i%32) {
            case 0:n=0;break; case 1:n=1;break; case 2:n=2;break;
            case 29:n=20000+r.nextInt(10000);break;
            case 30:n=80000+r.nextInt(40001);break;
            case 31:n=400000+r.nextInt(600001);break;
            default:n=r.nextInt(4001);
        }
        int keys=1+r.nextInt(Math.max(1,Math.min(5000,n+1))), salt=r.nextInt(1000000);
        int lines=n==0?0:n/2+r.nextInt(Math.max(1,n/2+1));
        String table="records_"+r.nextInt(1000), child="details_"+r.nextInt(1000), stage="stage_"+r.nextInt(1000);
        if(TRACE) System.err.println("case="+i+" seed="+SEED+" n="+n+" keys="+keys+" tcp="+tcp+" lazy="+lazy+" analyze="+analyze);
        try(Connection c=open(url)) {
            int[] iso={Connection.TRANSACTION_READ_UNCOMMITTED,Connection.TRANSACTION_READ_COMMITTED,Connection.TRANSACTION_REPEATABLE_READ,6,Connection.TRANSACTION_SERIALIZABLE};
            c.setTransactionIsolation(iso[r.nextInt(iso.length)]); h.num(c.getTransactionIsolation()); h.num(c.getAutoCommit()?1:0);
            u(c,h,"CREATE TABLE "+table+"(id INT PRIMARY KEY,account INT,state SMALLINT,amount DECIMAL(12,2),created_day INT,note VARCHAR(80))");
            if(r.nextBoolean()) u(c,h,"CREATE INDEX idx_a ON "+table+"(account)");
            if(r.nextBoolean()) u(c,h,"CREATE INDEX idx_s ON "+table+"(state)");
            if(r.nextBoolean()) u(c,h,"CREATE INDEX idx_d ON "+table+"(created_day)");
            if(r.nextBoolean()) u(c,h,"CREATE INDEX idx_as ON "+table+"(account,state)");
            u(c,h,"CREATE TABLE "+child+"(id INT PRIMARY KEY,parent INT,qty INT,note VARCHAR(80))");
            u(c,h,"CREATE INDEX idx_parent ON "+child+"(parent)");
            u(c,h,"CREATE INDEX idx_qty ON "+child+"(qty)");
            if(n>0) {
                u(c,h,"INSERT INTO "+table+" SELECT X,MOD(X*31+"+salt+","+keys+"),CASE WHEN MOD(X*17+"+salt+",23)=0 THEN NULL WHEN MOD(X*17+"+salt+",100)<8 THEN 0 WHEN MOD(X*17+"+salt+",100)<17 THEN 1 ELSE 2 END,CASE WHEN MOD(X,13)=0 THEN NULL ELSE CAST((MOD(X*101+"+salt+",100000)-50000)/100.0 AS DECIMAL(12,2)) END,MOD(X*7+"+salt+",365),CASE WHEN MOD(X,11)=0 THEN NULL ELSE 'value-"+salt+"-'||X END FROM SYSTEM_RANGE(1,"+n+")");
                if(lines>0) u(c,h,"INSERT INTO "+child+" SELECT X,1+MOD(X*193+"+salt+","+n+"),MOD(X+"+salt+",8),CASE WHEN MOD(X,7)=0 THEN NULL ELSE 'detail-"+salt+"-'||X END FROM SYSTEM_RANGE(1,"+lines+")");
            }
            q(c,h,true,"SELECT COUNT(*) AS n,SUM(amount) AS total,MIN(created_day) AS lo,MAX(created_day) AS hi FROM "+table);
            // Reuse one prepared statement with different parameters, then reuse
            // it after a committed data change later in this same case.
            try(PreparedStatement p=c.prepareStatement("SELECT id,account,state,amount,note FROM "+table+" WHERE account=? AND state=? ORDER BY id")) {
                for(int j=0;j<6;j++) { p.setInt(1,r.nextInt(keys)); p.setInt(2,r.nextInt(3)); p.setFetchSize(1+r.nextInt(100)); h.rows(p.executeQuery(),true); }
                for(int j=0;j<3;j++) {
                    int key=r.nextInt(keys), created_day=r.nextInt(330);
                    q(c,h,true,"SELECT state,COUNT(*) AS n,SUM(amount) AS total FROM "+table+" WHERE account=? AND created_day BETWEEN ? AND ? GROUP BY state ORDER BY state NULLS FIRST",key,created_day,created_day+30);
                    q(c,h,true,"SELECT p.id,d.id,d.qty,p.note FROM "+table+" p JOIN "+child+" d ON d.parent=p.id WHERE p.account=? AND d.qty BETWEEN ? AND ? ORDER BY p.id,d.id",key,j,j+3);
                    q(c,h,false,"SELECT state,COUNT(*) AS n,MIN(amount) AS lo,MAX(amount) AS hi FROM "+table+" WHERE account=? GROUP BY state",key);
                    q(c,h,true,"SELECT id,amount FROM "+table+" p WHERE account=? AND EXISTS(SELECT 1 FROM "+child+" d WHERE d.parent=p.id AND d.qty>?) ORDER BY id",key,j);
                    q(c,h,true,"SELECT id,amount,note FROM "+table+" WHERE account IN (?,?) ORDER BY amount NULLS FIRST,id OFFSET ? ROWS FETCH NEXT ? ROWS ONLY",key,r.nextInt(keys),r.nextInt(4),1+r.nextInt(32));
                }
                c.setAutoCommit(false); h.num(c.getAutoCommit()?1:0);
                int target=n==0?1:1+r.nextInt(n);
                u(c,h,"INSERT INTO "+table+" VALUES(?,?,?,?,?,?)",n+1,r.nextInt(keys),r.nextInt(3),new BigDecimal(r.nextInt(100000)-50000).movePointLeft(2),r.nextInt(365),"new ' \\ café "+salt);
                u(c,h,"UPDATE "+table+" SET amount=COALESCE(amount,0)+?,note=? WHERE id=?",new BigDecimal("1.25"),"changed "+salt,target);
                Savepoint sp=c.setSavepoint("halfway");
                u(c,h,"DELETE FROM "+table+" WHERE id BETWEEN ? AND ?",1,Math.min(n,3));
                q(c,h,true,"SELECT * FROM "+table+" WHERE id<=3 OR id>=? ORDER BY id",Math.max(1,n-2));
                c.rollback(sp);
                q(c,h,true,"SELECT * FROM "+table+" WHERE id<=3 OR id>=? ORDER BY id",Math.max(1,n-2));
                if(r.nextBoolean()) c.rollback(); else if(r.nextBoolean()) c.commit();
                c.setAutoCommit(true); h.num(c.getAutoCommit()?1:0);
                p.setInt(1,r.nextInt(keys)); p.setInt(2,r.nextInt(3)); h.rows(p.executeQuery(),true);
            }
            // Batch return values, merge insert/update, and correlated deletion.
            try(PreparedStatement p=c.prepareStatement("MERGE INTO "+table+" KEY(id) VALUES(?,?,?,?,?,?)")) {
                for(int j=0;j<8;j++) { bind(p,n+2+j,r.nextInt(keys),r.nextInt(3),new BigDecimal(r.nextInt(10000)).movePointLeft(2),r.nextInt(365),j%3==0?null:"batch "+salt+" "+j); p.addBatch(); }
                int[] counts=p.executeBatch(); h.num(counts.length); for(int count:counts) h.num(count);
            }
            u(c,h,"CREATE TABLE "+stage+"(id INT PRIMARY KEY,account INT,state SMALLINT,amount DECIMAL(12,2),created_day INT,note VARCHAR(80))");
            for(int j=0;j<5;j++) u(c,h,"INSERT INTO "+stage+" VALUES(?,?,?,?,?,?)",j<2&&n>=2?j+1:n+20+j,r.nextInt(keys),r.nextInt(3),new BigDecimal(r.nextInt(30000)).movePointLeft(2),r.nextInt(365),"staged "+salt+" "+j);
            c.setAutoCommit(false);
            u(c,h,"MERGE INTO "+table+" t USING "+stage+" s ON t.id=s.id WHEN MATCHED THEN UPDATE SET t.account=s.account,t.state=s.state,t.amount=s.amount,t.created_day=s.created_day,t.note=s.note WHEN NOT MATCHED THEN INSERT VALUES(s.id,s.account,s.state,s.amount,s.created_day,s.note)");
            u(c,h,"DELETE FROM "+table+" t WHERE EXISTS(SELECT 1 FROM "+stage+" s WHERE s.id=t.id AND s.state=? AND s.account=t.account)",r.nextInt(3));
            if(r.nextBoolean()) c.commit(); else c.rollback();
            c.setAutoCommit(true);
            if(i%7==0) u(c,h,"ANALYZE TABLE "+table+" SAMPLE_SIZE "+(r.nextBoolean()?0:100));
            q(c,h,true,"SELECT COUNT(*) AS n,SUM(amount) AS total FROM "+table);
            if(i%16==0) concurrent(url,c,h,r);
            // Whole user tables expose every persistent DML side effect.
            q(c,h,true,"SELECT * FROM "+table+" ORDER BY id");
            q(c,h,true,"SELECT * FROM "+child+" ORDER BY id");
            q(c,h,true,"SELECT * FROM "+stage+" ORDER BY id");
            // Observe completed commits from another connection.
            try(Connection observer=open(url)) { q(observer,h,true,"SELECT COUNT(*) AS n,SUM(amount) AS total FROM "+table); }
        }
        return h.end();
    }
    static void concurrent(String url,Connection root,Canon out,SplittableRandom r) throws Exception {
        int[] ns={2,4,16,32,64}; int workers=ns[r.nextInt(ns.length)], rounds=2+r.nextInt(5);
        u(root,out,"CREATE TABLE events(id BIGINT PRIMARY KEY,worker INT,amount DECIMAL(12,2),note VARCHAR(80))");
        Object[][][] values=new Object[workers][rounds][];
        for(int t=0;t<workers;t++) for(int j=0;j<rounds;j++) values[t][j]=new Object[]{1L+t+(long)workers*j,t,new BigDecimal(r.nextInt(5000)).movePointLeft(2),"event "+r.nextLong()};
        Thread[] ts=new Thread[workers]; String[] hashes=new String[workers]; Throwable[] errors=new Throwable[workers]; CountDownLatch ready=new CountDownLatch(workers),start=new CountDownLatch(1);
        for(int t=0;t<workers;t++) { final int worker=t;
            ts[t]=new Thread(() -> {
                try(Connection c=open(url)) {
                    c.setAutoCommit(false); Canon h=new Canon(); ready.countDown(); start.await();
                    for(int j=0;j<rounds;j++) {
                        u(c,h,"INSERT INTO events VALUES(?,?,?,?)",values[worker][j]);
                        q(c,h,true,"SELECT * FROM events WHERE worker=? ORDER BY id",worker);
                        if(j%3==2) c.rollback(); else c.commit();
                    }
                    hashes[worker]=h.end();
                } catch(Throwable e) { errors[worker]=e; ready.countDown(); }
            },"client-"+t); ts[t].setDaemon(true); ts[t].start();
        }
        ready.await(); start.countDown(); for(Thread t:ts) t.join();
        for(int t=0;t<workers;t++) { if(errors[t]!=null) { if(errors[t] instanceof Error) throw (Error)errors[t]; throw (Exception)errors[t]; } out.text(hashes[t]); }
        q(root,out,true,"SELECT * FROM events ORDER BY id");
    }
    static String errorHash(String type) throws Exception { Canon h=new Canon(); h.text(type); return h.end(); }
    public static void main(String[] a) throws Exception {
        Class.forName("org.h2.Driver");
        Server server=Server.createTcpServer("-tcpPort","0","-ifNotExists").start(); port=server.getPort();
        long timeout=Long.parseLong(System.getenv().getOrDefault("CPB_CASE_TIMEOUT_S","30"))*1000;
        try {
            for(int i=Integer.parseInt(a[0]);i<Integer.parseInt(a[1]);i++) {
                final int ci=i; String[] value=new String[1],status={"ok"};
                Thread t=new Thread(() -> {
                    try { value[0]=run(ci); }
                    catch(OutOfMemoryError|StackOverflowError e) { status[0]="resource"; try { value[0]=errorHash(e.getClass().getName()); } catch(Exception ignored) { value[0]="0000000000000000"; } }
                    catch(Throwable e) { status[0]="uncaught"; try { value[0]=errorHash(e.getClass().getName()); } catch(Exception ignored) { value[0]="0000000000000000"; } if(TRACE) e.printStackTrace(System.err); }
                },"case-"+i); t.setDaemon(true); t.start(); t.join(timeout);
                if(t.isAlive()) {
                    System.out.println("{\"i\":"+i+",\"st\":\"timeout\",\"h\":\""+errorHash("Timeout")+"\"}"); System.out.flush(); Runtime.getRuntime().halt(3);
                }
                System.out.println("{\"i\":"+i+",\"st\":\""+status[0]+"\",\"h\":\""+value[0]+"\"}"); System.out.flush();
            }
        } finally { server.stop(); }
    }
}
