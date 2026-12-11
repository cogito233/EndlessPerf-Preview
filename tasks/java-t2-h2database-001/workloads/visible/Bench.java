// Closed-loop JDBC load driver for an H2 TCP server.
// Usage: java -cp h2.jar:<classes> Bench scenario=<Class> url=<jdbc> threads=N warmup=S duration=S seed=N [k=v ...]
// Prints one JSON line: {"metric": tx/s, "unit": "tx/s", "higher_is_better": true, "p50_ms":..., "p99_ms":..., ...}
// Correctness: the scenario's verify() output (deterministic, taken right after load) is hashed into
// "verify_digest"; run.sh compares it with the workload's expected digest. Scenario invariants are
// checked after the timed phase; a violation sets "correct": false.
import java.security.MessageDigest;
import java.sql.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;

public class Bench {
    public interface Scenario {
        void init(Map<String, String> args);
        void load(Connection c) throws SQLException;
        void verify(Connection c, StringBuilder out) throws SQLException;
        String[] txNames();
        int[] txWeights();
        void tx(int type, Connection c, SplittableRandom r) throws SQLException;
        /** returns null if ok, else a description of the violated invariant */
        String invariants(Connection c, long[] committed) throws SQLException;
    }

    static final class Lat { long[] a = new long[1 << 16]; int n; void add(long v) { if (n == a.length) a = Arrays.copyOf(a, n * 2); a[n++] = v; } }

    public static Map<String, String> parse(String[] argv) {
        Map<String, String> m = new HashMap<>();
        for (String s : argv) { int i = s.indexOf('='); m.put(s.substring(0, i), s.substring(i + 1)); }
        return m;
    }

    public static Connection connect(String url) throws Exception {
        long deadline = System.currentTimeMillis() + 60_000;
        while (true) {
            try { return DriverManager.getConnection(url, "sa", ""); }
            catch (SQLException e) {
                if (System.currentTimeMillis() > deadline) throw e;
                Thread.sleep(200); // server JVM still starting (bounded, startup only)
            }
        }
    }

    public static void main(String[] argv) throws Exception {
        Map<String, String> a = parse(argv);
        String url = a.get("url");
        int threads = Integer.parseInt(a.getOrDefault("threads", "32"));
        double warmup = Double.parseDouble(a.getOrDefault("warmup", "10"));
        double duration = Double.parseDouble(a.getOrDefault("duration", "20"));
        long seed = Long.parseLong(a.getOrDefault("seed", "42"));
        Scenario sc = (Scenario) Class.forName(a.get("scenario")).getDeclaredConstructor().newInstance();
        sc.init(a);
        Class.forName("org.h2.Driver");

        long tLoad0 = System.nanoTime();
        try (Connection c = connect(url)) { sc.load(c); }
        double loadS = (System.nanoTime() - tLoad0) / 1e9;

        StringBuilder vb = new StringBuilder();
        long tV0 = System.nanoTime();
        try (Connection c = connect(url)) { sc.verify(c, vb); }
        double verifyS = (System.nanoTime() - tV0) / 1e9;
        String digest = sha256(vb.toString());
        if (a.containsKey("dump_verify")) System.err.print(vb);

        String[] names = sc.txNames();
        int[] w = sc.txWeights();
        int wsum = Arrays.stream(w).sum();
        long[][] committed = new long[threads][names.length];
        long[] errors = new long[threads];
        Lat[] lats = new Lat[threads];
        AtomicInteger phase = new AtomicInteger(0); // 0 warmup, 1 measure, 2 stop
        CountDownLatch ready = new CountDownLatch(threads);
        Thread[] ts = new Thread[threads];
        final Throwable[] fatal = new Throwable[1];
        for (int t = 0; t < threads; t++) {
            final int id = t;
            lats[t] = new Lat();
            ts[t] = new Thread(() -> {
                SplittableRandom r = new SplittableRandom(seed * 1000003L + id);
                try (Connection c = connect(url)) {
                    c.setAutoCommit(false);
                    ready.countDown();
                    int ph;
                    while ((ph = phase.get()) < 2) {
                        int x = r.nextInt(wsum), type = 0;
                        while (x >= w[type]) { x -= w[type]; type++; }
                        long t0 = System.nanoTime();
                        try {
                            sc.tx(type, c, r);
                            c.commit();
                            committed[id][type]++;
                            if (ph == 1 && phase.get() == 1) lats[id].add(System.nanoTime() - t0);
                        } catch (SQLException e) {
                            try { c.rollback(); } catch (SQLException ignore) { }
                            if (ph == 1) errors[id]++;
                        }
                    }
                } catch (Throwable e) { synchronized (fatal) { fatal[0] = e; } ready.countDown(); }
            }, "w" + t);
            ts[t].start();
        }
        ready.await();
        Thread.sleep((long) (warmup * 1000));
        phase.set(1);
        long m0 = System.nanoTime();
        Thread.sleep((long) (duration * 1000));
        phase.set(2);
        long m1 = System.nanoTime();
        for (Thread t : ts) t.join();
        if (fatal[0] != null) { fatal[0].printStackTrace(); System.exit(3); }

        int total = 0; for (Lat l : lats) total += l.n;
        long[] all = new long[total]; int k = 0;
        for (Lat l : lats) { System.arraycopy(l.a, 0, all, k, l.n); k += l.n; }
        Arrays.sort(all);
        double secs = (m1 - m0) / 1e9;
        long errs = Arrays.stream(errors).sum();
        long[] perType = new long[names.length];
        for (long[] row : committed) for (int i = 0; i < names.length; i++) perType[i] += row[i];
        String inv;
        try (Connection c = connect(url)) { inv = sc.invariants(c, perType); }
        boolean correct = inv == null && errs <= Math.max(5, total / 100);
        StringBuilder js = new StringBuilder();
        js.append(String.format(Locale.ROOT,
            "{\"metric\": %.2f, \"unit\": \"tx/s\", \"higher_is_better\": true, \"p50_ms\": %.3f, \"p99_ms\": %.3f, \"n_tx\": %d, \"errors\": %d, \"threads\": %d, \"measure_s\": %.2f, \"load_s\": %.2f, \"verify_s\": %.2f, \"verify_digest\": \"%s\", \"correct\": %s",
            total / secs, pct(all, 0.50), pct(all, 0.99), total, errs, threads, secs, loadS, verifyS, digest, correct));
        if (inv != null) js.append(", \"invariant_violation\": \"").append(inv.replace("\"", "'")).append('"');
        js.append('}');
        System.out.println(js);
    }

    public static double pct(long[] s, double p) { if (s.length == 0) return -1; int i = (int) Math.min(s.length - 1, Math.ceil(p * s.length) - 1); return s[Math.max(0, i)] / 1e6; }

    public static String sha256(String s) throws Exception {
        byte[] d = MessageDigest.getInstance("SHA-256").digest(s.getBytes("UTF-8"));
        StringBuilder b = new StringBuilder(); for (byte x : d) b.append(String.format("%02x", x)); return b.toString().substring(0, 16);
    }

    // helpers for scenarios
    public static void exec(Connection c, String... sql) throws SQLException {
        try (Statement s = c.createStatement()) { for (String q : sql) s.execute(q); }
    }
    public static void dump(ResultSet rs, StringBuilder out) throws SQLException {
        int n = rs.getMetaData().getColumnCount();
        while (rs.next()) { for (int i = 1; i <= n; i++) { if (i > 1) out.append('|'); out.append(rs.getString(i)); } out.append('\n'); }
        rs.close();
    }
}
