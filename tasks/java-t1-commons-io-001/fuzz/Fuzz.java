import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.MessageDigest;
import java.util.*;
import org.apache.commons.io.FileUtils;

/** Contract-domain differential generator; no oracle outputs are stored here. */
public class Fuzz {
    static final long SEED = Long.parseLong(System.getenv().getOrDefault("CPB_SEED", "1"));
    static final int[] EDGES = {0, 1, 2, 3, 7, 15, 16, 17, 31, 255, 256,
        4095, 4096, 4097, 8191, 8192, 8193, 16383, 16384, 16385,
        32767, 32768, 32769, 65535, 65536, 65537, 100003,
        (1 << 20) - 1, 1 << 20, (1 << 20) + 1};
    static final byte[] TEXT = "abcdefgh ABCDEFGH0123456789\n\t".getBytes(StandardCharsets.US_ASCII);
    static final boolean TRACE = "1".equals(System.getenv("CPB_FUZZ_TRACE"));

    static long mix(long z) {
        z = (z ^ (z >>> 30)) * 0xbf58476d1ce4e5b9L;
        z = (z ^ (z >>> 27)) * 0x94d049bb133111ebL;
        return z ^ (z >>> 31);
    }
    static void text(MessageDigest h, String s) {
        byte[] b = s.getBytes(StandardCharsets.UTF_8);
        number(h, b.length); h.update(b);
    }
    static void number(MessageDigest h, long n) {
        for (int k = 0; k < 8; k++) { h.update((byte) n); n >>>= 8; }
    }
    static String hex(byte[] b) {
        StringBuilder out = new StringBuilder();
        for (int k = 0; k < 8; k++) out.append(String.format(Locale.ROOT, "%02x", b[k] & 255));
        return out.toString();
    }
    static String hashText(String s) throws Exception {
        return hex(MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8)));
    }
    static int length(Random r, int i) {
        switch (i % 8) {
            case 0: case 1: case 2: return EDGES[r.nextInt(EDGES.length)];
            case 3: case 4: return r.nextInt(210_001);
            case 5: return (1 << 20) + r.nextInt(1 << 20);
            case 6: return (16 << 20) + r.nextInt(16385) - 8192;
            default: return (24 << 20) + r.nextInt(16385) - 8192;
        }
    }
    static byte[] bytes(Random r, int n) {
        byte[] b = new byte[n];
        switch (r.nextInt(4)) {
            case 0: r.nextBytes(b); break;
            case 1: Arrays.fill(b, (byte) r.nextInt(256)); break;
            case 2:
                for (int j = 0; j < n; j++) b[j] = TEXT[r.nextInt(TEXT.length)];
                break;
            default:
                byte[] block = new byte[1 + r.nextInt(1024)]; r.nextBytes(block);
                for (int j = 0; j < n; j += block.length)
                    System.arraycopy(block, 0, b, j, Math.min(block.length, n - j));
        }
        return b;
    }
    static int offset(Random r, int n) {
        switch (r.nextInt(6)) {
            case 0: return 0;
            case 1: return n - 1;
            case 2: return n / 2;
            case 3:
                int[] edges = {4095, 4096, 4097, 8191, 8192, 8193, 16383, 16384, 16385};
                return Math.min(n - 1, edges[r.nextInt(edges.length)]);
            case 4: return Math.max(0, n - 1 - r.nextInt(Math.min(n, 1000)));
            default: return r.nextInt(n);
        }
    }
    static void call(MessageDigest h, String label, File a, File b, boolean directoryError) throws Exception {
        text(h, label);
        String result;
        try {
            result = FileUtils.contentEquals(a, b) ? "T" : "F";
        } catch (IllegalArgumentException e) {
            if (!directoryError) throw e;
            result = "E:" + e.getClass().getName();
        }
        text(h, result);
        if (TRACE) System.err.println(label + "=" + result);
    }
    static void pair(MessageDigest h, String label, Path a, Path b) throws Exception {
        call(h, label + "/ab", a.toFile(), b.toFile(), false);
        call(h, label + "/ba", b.toFile(), a.toFile(), false);
    }
    static void snapshot(MessageDigest h, String label, Path... paths) throws Exception {
        text(h, label);
        byte[] buffer = new byte[65536];
        for (Path p : paths) {
            if (!Files.exists(p)) { text(h, "missing"); continue; }
            if (Files.isDirectory(p)) { text(h, "directory"); continue; }
            text(h, "file"); number(h, Files.size(p));
            try (InputStream in = Files.newInputStream(p)) {
                int count;
                while ((count = in.read(buffer)) != -1) h.update(buffer, 0, count);
            }
        }
    }
    static void patch(Path p, int offset, byte b) throws Exception {
        try (RandomAccessFile f = new RandomAccessFile(p.toFile(), "rw")) {
            f.seek(offset); f.write(b);
        }
    }
    static void truncate(Path p, int n) throws Exception {
        try (RandomAccessFile f = new RandomAccessFile(p.toFile(), "rw")) { f.setLength(n); }
    }
    static void cleanup(Path path) throws Exception {
        if (Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS)) {
            try (DirectoryStream<Path> files = Files.newDirectoryStream(path)) {
                for (Path p : files) cleanup(p);
            }
        }
        Files.deleteIfExists(path);
    }
    static String runCase(int i) throws Exception {
        Random r = new Random(mix(SEED ^ (0x9e3779b97f4a7c15L * (i + 1L))));
        Path root = Files.createTempDirectory("cpbfuzz-io-");
        try {
            Path a = root.resolve("a"), b = root.resolve("b"), missing = root.resolve("missing");
            Path missing2 = root.resolve("absent-" + Long.toUnsignedString(r.nextLong()));
            Path sub = Files.createDirectory(root.resolve("sub"));
            Path other = Files.createDirectory(root.resolve("other"));
            byte[] data = bytes(r, length(r, i));
            Files.write(a, data); Files.write(b, data);
            // File accepts ordinary filesystem aliases as well as dot components.
            // All link targets stay inside this case, with no cycles or races.
            Path symbolic = Files.createSymbolicLink(root.resolve("file-alias"), Paths.get("a"));
            Path hard = Files.createLink(root.resolve("hard-alias"), a);
            Files.createDirectory(sub.resolve("nested"));
            Files.createDirectory(other.resolve("nested"));
            Path subPeer = sub.resolve("a"), otherPeer = other.resolve("a");
            byte[] peer = data.clone();
            if (peer.length > 0 && r.nextBoolean()) peer[offset(r, peer.length)] ^= 0x40;
            Files.write(subPeer, peer);
            Files.write(otherPeer, r.nextBoolean() ? data : peer);
            Files.createSymbolicLink(root.resolve("directory-alias"),
                Paths.get(r.nextBoolean() ? "sub/nested" : "other/nested"));
            Path parentAlias = root.resolve("directory-alias/../a");
            MessageDigest h = MessageDigest.getInstance("SHA-256");
            call(h, "null/null", null, null, false);
            call(h, "null/file", null, a.toFile(), false);
            call(h, "file/null", a.toFile(), null, false);
            call(h, "null/missing", null, missing.toFile(), false);
            call(h, "missing/null", missing.toFile(), null, false);
            pair(h, "two-missing", missing, missing2);
            pair(h, "file-missing", a, missing);
            pair(h, "dir-missing", sub, missing);
            call(h, "dir/null", sub.toFile(), null, false);
            call(h, "null/dir", null, sub.toFile(), false);
            call(h, "same-dir", sub.toFile(), sub.toFile(), true);
            call(h, "two-dirs", sub.toFile(), other.toFile(), true);
            call(h, "dir/file", sub.toFile(), a.toFile(), true);
            call(h, "file/dir", a.toFile(), sub.toFile(), true);
            pair(h, "equal", a, b);
            call(h, "self", a.toFile(), a.toFile(), false);
            call(h, "dot-alias", a.toFile(), new File(root.toFile(), "./a"), false);
            call(h, "parent-alias", new File(root.toFile(), "sub/../a"), b.toFile(), false);
            pair(h, "symbolic-alias", symbolic, b);
            call(h, "symbolic-self", a.toFile(), symbolic.toFile(), false);
            pair(h, "hard-alias", hard, b);
            pair(h, "directory-parent-alias", parentAlias, b);
            snapshot(h, "after-equal", a, b, sub, other, missing, missing2);

            if (data.length > 0) {
                int pos = offset(r, data.length);
                byte value = (byte) (data[pos] ^ (1 << r.nextInt(8)));
                patch(b, pos, value);
                pair(h, "one-mismatch", a, b);
                snapshot(h, "after-mismatch", a, b);
                patch(b, pos, data[pos]);
                pair(h, "restored", a, b);
                // Change equal-length content on both existing paths, then mismatch again.
                int edits = 1 + r.nextInt(8);
                for (int k = 0; k < edits; k++) {
                    int p = offset(r, data.length); data[p] ^= (byte) (1 + r.nextInt(255));
                    patch(a, p, data[p]); patch(b, p, data[p]);
                }
                pair(h, "both-edited", a, b);
                pair(h, "symbolic-after-edits", symbolic, b);
                pair(h, "hard-after-edits", hard, b);
                pair(h, "directory-parent-after-edits", parentAlias, b);
                snapshot(h, "after-edits", a, b);
            }
            byte[] tail = bytes(r, 1 + r.nextInt(33));
            Files.write(b, tail, StandardOpenOption.APPEND);
            pair(h, "different-length", a, b);
            Files.write(a, tail, StandardOpenOption.APPEND);
            pair(h, "same-appended", a, b);
            pair(h, "parent-sub-peer-after-append", parentAlias, subPeer);
            pair(h, "parent-other-peer-after-append", parentAlias, otherPeer);
            snapshot(h, "after-append", a, b);
            int shortened = r.nextInt(data.length + tail.length + 1);
            truncate(a, shortened); truncate(b, shortened);
            pair(h, "both-truncated", a, b);
            if (shortened > 0) truncate(b, r.nextInt(shortened));
            pair(h, "one-truncated", a, b);
            pair(h, "parent-sub-peer-after-truncate", parentAlias, subPeer);
            pair(h, "parent-other-peer-after-truncate", parentAlias, otherPeer);
            snapshot(h, "after-truncate", a, b);

            Files.delete(b); pair(h, "one-deleted", a, b);
            Files.delete(a); pair(h, "both-deleted", a, b);
            pair(h, "dangling-alias", symbolic, b);
            byte[] replacement = bytes(r, r.nextInt(4097));
            Files.write(b, replacement); pair(h, "one-recreated", a, b);
            Files.write(a, replacement); pair(h, "both-recreated", a, b);
            Path stage = root.resolve("stage");
            if (replacement.length > 0) replacement[offset(r, replacement.length)] ^= 0x40;
            Files.write(stage, replacement);
            Files.move(stage, b, StandardCopyOption.REPLACE_EXISTING);
            pair(h, "replaced", a, b);
            pair(h, "symbolic-after-recreate", symbolic, b);
            pair(h, "hard-after-recreate", hard, b);
            snapshot(h, "final", a, b, sub, other, missing, missing2, stage);
            snapshot(h, "final-aliases", symbolic, hard, subPeer, otherPeer);
            return hex(h.digest());
        } finally {
            cleanup(root);
        }
    }
    static final class Result {
        final String status, hash;
        Result(String s, String h) { status = s; hash = h; }
    }
    static Result error(String status, Throwable e) {
        try { return new Result(status, hashText(e.getClass().getName())); }
        catch (Exception ignored) { throw new AssertionError(ignored); }
    }
    public static void main(String[] args) throws Exception {
        int start = Integer.parseInt(args[0]), end = Integer.parseInt(args[1]);
        long timeoutMs = Math.max(1L, Long.parseLong(System.getenv().getOrDefault("CPB_CASE_TIMEOUT_S", "30"))) * 1000L;
        PrintStream out = new PrintStream(new FileOutputStream(FileDescriptor.out), true, "UTF-8");
        for (int i = start; i < end; i++) {
            final int index = i;
            final Result[] result = new Result[1];
            Thread worker = new Thread(() -> {
                try { result[0] = new Result("ok", runCase(index)); }
                catch (OutOfMemoryError | StackOverflowError e) { result[0] = error("resource", e); }
                catch (Throwable e) { result[0] = error("uncaught", e); }
            }, "fuzz-case");
            worker.setDaemon(true); worker.start(); worker.join(timeoutMs);
            if (worker.isAlive()) {
                out.println("{\"i\":" + i + ",\"st\":\"timeout\",\"h\":\"" + hashText("timeout") + "\"}");
                out.flush(); Runtime.getRuntime().halt(3);
            }
            Result value = result[0];
            out.println("{\"i\":" + i + ",\"st\":\"" + value.status + "\",\"h\":\"" + value.hash + "\"}");
        }
        out.flush();
    }
}
