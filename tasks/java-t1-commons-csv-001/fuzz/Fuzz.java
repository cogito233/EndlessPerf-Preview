import java.io.*;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.util.*;
import org.apache.commons.csv.*;

/** Public-API differential driver. Input generation never invokes CSVPrinter or a parser. */
public final class Fuzz {
    static final long SEED = Long.parseLong(System.getenv().getOrDefault("CPB_SEED", "1"));
    static final String[] DELIMS = {",", ";", "\t", "|", "~|", "::", "[|]", "abc", "||"};
    static final String[] EOLS = {"\n", "\r\n", "\r"};
    static final String[] ATOMS = {"", "x", "data", "123", "  spaces  ", "\t", "naïve", "café", "中", "😀", "x,y", "a\"b", "a'b", "line\nnext", "line\r\nnext", "line\rnext", "NULL", "\\N", "a\\b", "#hash", "!bang", "~", "[", "::"};
    enum Col { C0, C1, C2 }
    static long mix(long x) {
        x = (x ^ (x >>> 30)) * 0xbf58476d1ce4e5b9L;
        x = (x ^ (x >>> 27)) * 0x94d049bb133111ebL;
        return x ^ (x >>> 31);
    }
    static final class Plan {
        CSVFormat f;
        String delim, nullString;
        Character quote, escape, comment;
        boolean spaces, empty, trim, lenient, trailing, skip, ignoreCase;
        int headerMode, width;
        String[] names;
    }
    static Plan plan(Random r, int i) {
        CSVFormat[] presets = {CSVFormat.DEFAULT, CSVFormat.RFC4180, CSVFormat.EXCEL, CSVFormat.TDF,
            CSVFormat.MYSQL, CSVFormat.POSTGRESQL_CSV, CSVFormat.POSTGRESQL_TEXT,
            CSVFormat.INFORMIX_UNLOAD, CSVFormat.INFORMIX_UNLOAD_CSV, CSVFormat.ORACLE};
        CSVFormat initial = presets[Math.floorMod(i, presets.length)];
        Plan p = new Plan();
        p.delim = initial.getDelimiterString(); p.quote = initial.getQuoteCharacter();
        p.escape = initial.getEscapeCharacter(); p.comment = null;
        // Half retain the dialect's delimiter/quoting/escape combination, half use custom settings.
        if (r.nextBoolean()) {
            p.delim = DELIMS[r.nextInt(DELIMS.length)];
            p.quote = new Character[]{'"', '\'', null}[r.nextInt(3)];
            p.escape = r.nextBoolean() ? Character.valueOf('\\') : null;
        }
        if (r.nextInt(3) != 0) p.comment = r.nextBoolean() ? '#' : '!';
        p.spaces = r.nextBoolean(); p.empty = r.nextBoolean(); p.trim = r.nextBoolean();
        p.lenient = r.nextBoolean(); p.trailing = r.nextBoolean();
        p.ignoreCase = r.nextBoolean(); p.skip = r.nextBoolean();
        p.nullString = new String[]{null, "", "NULL", "\\N"}[r.nextInt(4)];
        p.width = 1 + r.nextInt(12); p.headerMode = r.nextInt(3);
        p.names = new String[p.width]; for (int k = 0; k < p.width; k++) p.names[k] = "C" + k;
        DuplicateHeaderMode duplicates = DuplicateHeaderMode.values()[r.nextInt(3)];
        boolean missing = r.nextBoolean();
        if (p.width > 1 && duplicates == DuplicateHeaderMode.ALLOW_ALL && r.nextBoolean()) p.names[p.width-1] = "C0";
        if (missing && r.nextBoolean()) {
            p.names[0] = "";
            if (p.width > 1 && duplicates != DuplicateHeaderMode.DISALLOW && r.nextBoolean()) p.names[1] = "";
        }
        CSVFormat.Builder b = initial.builder().setDelimiter(p.delim).setQuote(p.quote).setEscape(p.escape)
            .setCommentMarker(p.comment).setIgnoreEmptyLines(p.empty).setIgnoreSurroundingSpaces(p.spaces)
            .setTrim(p.trim).setNullString(p.nullString).setIgnoreHeaderCase(p.ignoreCase)
            .setLenientEof(p.lenient).setTrailingData(p.trailing).setAllowMissingColumnNames(missing)
            .setDuplicateHeaderMode(duplicates).setSkipHeaderRecord(p.skip);
        if (p.headerMode == 0) b.setHeader((String[])null);
        else if (p.headerMode == 1) b.setHeader();
        else b.setHeader(p.names);
        p.f = b.build(); return p;
    }
    static String safeUnquoted(String v, Plan p) {
        // With neither quoting nor escaping, choose a syntactically simple value.
        StringBuilder s = new StringBuilder();
        for (int k = 0; k < v.length(); k++) {
            char c = v.charAt(k);
            if (c == '\r' || c == '\n' || p.delim.indexOf(c) >= 0 || (p.comment != null && c == p.comment)) s.append('z');
            else s.append(c);
        }
        return s.toString();
    }
    static void field(StringBuilder out, String v, Plan p, Random r, boolean header, boolean permissiveLast) {
        boolean quoted = p.quote != null && (header || r.nextBoolean() || v.contains(p.delim) || v.indexOf(p.quote) >= 0
            || v.indexOf('\r') >= 0 || v.indexOf('\n') >= 0 || (p.comment != null && v.indexOf(p.comment) >= 0));
        if (!quoted && p.escape == null) v = safeUnquoted(v, p);
        // An unquoted one-column empty header must be a record, even when blank lines are skipped.
        if (header && p.width == 1 && p.quote == null && v.isEmpty()) out.append(' ');
        if (p.spaces && r.nextInt(4) == 0) out.append(' ');
        if (quoted) out.append(p.quote);
        for (int j = 0; j < v.length(); j++) {
            char c = v.charAt(j);
            if (p.escape != null && c == p.escape) out.append(p.escape).append(c);
            else if (quoted && c == p.quote) {
                out.append(p.escape != null && r.nextBoolean() ? p.escape : p.quote).append(c);
            } else if (!quoted && p.escape != null && v.startsWith(p.delim, j)) {
                // Escape every character of a multi-character delimiter, the documented escape-delimiter syntax.
                for (int k = 0; k < p.delim.length(); k++) out.append(p.escape).append(p.delim.charAt(k));
                j += p.delim.length() - 1;
            } else if (p.escape != null && (c == '\n' || c == '\r' || c == '\t')) {
                out.append(p.escape).append(c == '\n' ? 'n' : c == '\r' ? 'r' : 't');
            } else if (!quoted && p.escape != null && p.comment != null && c == p.comment) out.append(p.escape).append(c);
            else out.append(c);
        }
        if (quoted) {
            boolean omit = permissiveLast && p.lenient && r.nextBoolean();
            if (!omit) {
                out.append(p.quote);
                if (!header && p.trailing && r.nextInt(8) == 0) out.append("tail");
            }
        }
        if (!permissiveLast && p.spaces && r.nextInt(4) == 0) out.append(' ');
    }
    static void comment(StringBuilder out, Plan p, Random r, String eol) {
        if (p.comment != null) out.append(p.comment).append(" comment ").append(r.nextLong()).append(eol);
    }
    static String text(Plan p, Random r, int i) {
        int bucket = i & 15;
        int target = bucket == 0 ? 7_200_000 + r.nextInt(1_600_001) : bucket == 1 ? 8190 + r.nextInt(9)
            : bucket == 2 ? 80_000 + r.nextInt(40_001) : bucket == 3 ? 800_000 + r.nextInt(400_001) : r.nextInt(4097);
        if ((i & 63) == 31) target = 0;
        if ((i & 63) == 47) target = 1;
        String eol = EOLS[r.nextInt(3)]; StringBuilder s = new StringBuilder(target + 256);
        if (r.nextBoolean()) comment(s, p, r, eol);
        if (p.headerMode == 1 || (p.headerMode == 2 && p.skip)) {
            for (int k = 0; k < p.width; k++) { if (k > 0) s.append(p.delim); field(s, p.names[k], p, r, true, false); }
            s.append(eol);
        }
        int row = 0;
        while (s.length() < target) {
            if (r.nextInt(16) == 0) comment(s, p, r, eol);
            if (r.nextInt(20) == 0) s.append(eol);
            int fields = r.nextInt(8) == 0 ? 1 + r.nextInt(14) : p.width;
            for (int k = 0; k < fields; k++) {
                if (k > 0) s.append(p.delim);
                String v = ATOMS[r.nextInt(ATOMS.length)];
                if (r.nextInt(3) == 0) v += Long.toUnsignedString(r.nextLong(), 36);
                if (bucket == 1 && row == 0 && k == 0) {
                    StringBuilder large = new StringBuilder(); while (large.length() < target) large.append(v.isEmpty() ? "x" : v); v = large.toString();
                }
                // Optional lenient EOF is always the final field of the final record.
                boolean last = s.length() >= target && k == fields - 1 && r.nextInt(5) == 0;
                field(s, v, p, r, false, last);
                if (last) return s.toString();
            }
            row++;
            if (s.length() >= target && r.nextBoolean()) break;
            s.append(r.nextInt(8) == 0 ? EOLS[r.nextInt(3)] : eol);
        }
        if (p.comment != null && r.nextInt(3) == 0) {
            if (s.length() > 0 && s.charAt(s.length()-1) != '\n' && s.charAt(s.length()-1) != '\r') s.append(eol);
            comment(s, p, r, eol); if (r.nextBoolean()) comment(s, p, r, "");
        }
        return s.toString();
    }
    static final class ChunkReader extends Reader {
        final String text; final Random r; int pos; boolean closed;
        ChunkReader(String text, long seed) { this.text = text; r = new Random(seed); }
        @Override public int read(char[] b, int off, int len) throws IOException {
            if (closed) throw new IOException();
            if (len == 0) return 0;
            if (pos == text.length()) return -1;
            int n = Math.min(len, Math.min(text.length() - pos, 1 + r.nextInt(23)));
            text.getChars(pos, pos + n, b, off); pos += n; return n;
        }
        @Override public void close() { closed = true; }
    }
    static final class Canon {
        final MessageDigest md; final byte[] buffer = new byte[32768]; int used;
        Canon() throws Exception { md = MessageDigest.getInstance("SHA-256"); }
        void b(int x) { if (used == buffer.length) flush(); buffer[used++] = (byte)x; }
        void flush() { md.update(buffer, 0, used); used = 0; }
        void n(long x) { for (int k = 0; k < 8; k++) { b((int)x); x >>>= 8; } }
        void bool(boolean b) { b(b ? 1 : 0); }
        void s(String s) { n(s == null ? -1 : s.length()); if (s != null) for (int k = 0; k < s.length(); k++) { char c = s.charAt(k); b(c); b(c >>> 8); } }
        void strings(Collection<String> ss) { n(ss.size()); for (String s : ss) s(s); }
        void map(Map<String,?> m) {
            n(m == null ? -1 : m.size());
            if (m != null) for (String key : new TreeSet<>(m.keySet())) {
                s(key); Object v = m.get(key); if (v instanceof Integer) n((Integer)v); else s((String)v);
            }
        }
        String finish() { flush(); byte[] b = md.digest(); StringBuilder s = new StringBuilder(); for (int k = 0; k < 8; k++) s.append(String.format(Locale.ROOT, "%02x", b[k] & 255)); return s.toString(); }
    }
    interface Call { void run(); }
    static void exception(Canon out, Call f) { try { f.run(); out.s("returned"); } catch (RuntimeException x) { out.s(x.getClass().getName()); } }
    static void meta(Canon out, CSVParser p, boolean skipLineNumber) {
        // Corpus v2 contract-ambiguity exclusion (CONTRACT.md §5.6, G23):
        // Upstream Javadoc/tests do not specify getCurrentLineNumber() at EOF on empty (0-byte) input (0 vs 1).
        if (!skipLineNumber) out.n(p.getCurrentLineNumber());
        out.n(p.getRecordNumber()); out.s(p.getFirstEndOfLine());
        out.s(p.getHeaderComment()); out.bool(p.hasHeaderComment()); out.s(p.getTrailerComment()); out.bool(p.hasTrailerComment()); out.bool(p.isClosed());
    }
    static void record(Canon out, CSVParser p, CSVRecord rec, List<String> keys, int mode) {
        out.n(rec.size()); out.n(rec.getCharacterPosition()); out.n(rec.getRecordNumber());
        out.s(rec.getComment()); out.bool(rec.hasComment()); out.bool(rec.isConsistent()); out.bool(rec.getParser() == p);
        switch (mode) {
            case 0: for (int k = 0; k < rec.size(); k++) out.s(rec.get(k)); break;
            case 1: for (String v : rec) out.s(v); break;
            case 2: out.strings(rec.toList()); break;
            case 3: rec.stream().forEachOrdered(out::s); break;
            default: for (String v : rec.values()) out.s(v); break;
        }
        // A small selection exercises views and named access without making large cases pure serialization tests.
        if (rec.getRecordNumber() % 29 == 0) {
            out.strings(rec.toList()); out.map(rec.toMap());
            Map<String,String> m = new HashMap<>(); m.put("sentinel", "keep"); out.bool(rec.putIn(m) == m); out.map(m);
            for (String key : keys) {
                out.bool(rec.isMapped(key)); out.bool(rec.isSet(key));
                if (rec.isSet(key)) out.s(rec.get(key)); else exception(out, () -> rec.get(key));
                String lower = key.toLowerCase(Locale.ROOT); out.bool(rec.isMapped(lower));
                if (rec.isSet(lower)) out.s(rec.get(lower));
            }
            for (Col c : Col.values()) if (rec.isSet(c.name())) out.s(rec.get(c));
            out.bool(rec.isMapped("MISSING_COLUMN")); out.bool(rec.isSet("MISSING_COLUMN"));
            exception(out, () -> rec.get("MISSING_COLUMN"));
            out.bool(rec.isSet(-1)); out.bool(rec.isSet(0)); out.bool(rec.isSet(rec.size()));
            List<String> copy = rec.toList(); copy.clear(); out.n(rec.size());
            Map<String,String> copyMap = rec.toMap(); copyMap.clear(); out.map(rec.toMap());
        }
    }
    static String run(int i) throws Exception {
        Random r = new Random(mix(SEED + 0x9e3779b97f4a7c15L * (i + 1L)));
        Plan p = plan(r, i); String input = text(p, r, i); int source = r.nextInt(6);
        Reader reader;
        if (source == 2) reader = new InputStreamReader(new ByteArrayInputStream(input.getBytes(StandardCharsets.UTF_8)), StandardCharsets.UTF_8);
        // Corpus v2 domain restriction (CONTRACT.md §5.5): exclude deliberately short-reading ChunkReader
        // because base ExtendedBufferedReader.peek(char[]) issues a single super.read() violating its Javadoc.
        else if (source == 3) { r.nextLong(); reader = new StringReader(input); }
        else if (source == 4) reader = new BufferedReader(new StringReader(input), 1 + r.nextInt(31));
        else reader = new StringReader(input);
        CSVParser parser;
        if (source == 0) parser = CSVParser.parse(input, p.f);
        else if (source == 1) parser = p.f.parse(reader);
        else if (source == 2) parser = CSVParser.parse(new ByteArrayInputStream(input.getBytes(StandardCharsets.UTF_8)), StandardCharsets.UTF_8, p.f);
        else if (source == 5) parser = new CSVParser(reader, p.f, r.nextInt(100_000), 1 + r.nextInt(10_000));
        else parser = CSVParser.parse(reader, p.f);
        Canon out = new Canon(); int mode = r.nextInt(5), sequence = r.nextInt(5);
        boolean emptyInput = input.isEmpty();
        try (CSVParser close = parser) {
            out.strings(parser.getHeaderNames()); out.map(parser.getHeaderMap()); meta(out, parser, emptyInput);
            Map<String,Integer> hm = parser.getHeaderMap(); List<String> keys = hm == null ? Collections.emptyList() : new ArrayList<>(new TreeSet<>(hm.keySet()));
            if (hm != null) { hm.clear(); out.map(parser.getHeaderMap()); }
            Iterator<CSVRecord> it = parser.iterator();
            int prefix = r.nextInt(6);
            for (int k = 0; k < prefix && it.hasNext(); k++) {
                out.bool(it.hasNext()); out.bool(it.hasNext());
                record(out, parser, it.next(), keys, mode); meta(out, parser, emptyInput);
            }
            if (sequence == 0) {
                for (CSVRecord rec : parser.getRecords()) record(out, parser, rec, keys, mode);
            } else if (sequence == 1) {
                parser.stream().forEachOrdered(rec -> record(out, parser, rec, keys, mode));
            } else if (sequence == 2) {
                while (true) {
                    CSVRecord rec;
                    try { rec = it.next(); } catch (NoSuchElementException end) { out.s(end.getClass().getName()); break; }
                    record(out, parser, rec, keys, mode); meta(out, parser, emptyInput);
                }
            } else if (sequence == 3) {
                while (it.hasNext()) { record(out, parser, it.next(), keys, mode); meta(out, parser, emptyInput); }
            } else { parser.close(); }
            meta(out, parser, emptyInput); out.bool(it.hasNext()); out.bool(it.hasNext());
            // Every chosen sequence has reached EOF or explicitly closed the parser.
            exception(out, it::next);
        }
        out.bool(parser.isClosed()); out.bool(parser.iterator().hasNext()); exception(out, () -> parser.iterator().next());
        return out.finish();
    }
    static String classHash(String name) {
        try { Canon c = new Canon(); c.s(name); return c.finish(); } catch (Exception x) { throw new RuntimeException(x); }
    }
    // Compute these while memory/stack are available, before any case starts.
    static final String OOM_HASH = classHash("java.lang.OutOfMemoryError");
    static final String STACK_HASH = classHash("java.lang.StackOverflowError");
    public static void main(String[] args) throws Exception {
        int start = Integer.parseInt(args[0]), end = Integer.parseInt(args[1]);
        long timeoutMs = 1000L * Long.parseLong(System.getenv().getOrDefault("CPB_CASE_TIMEOUT_S", "30"));
        for (int i = start; i < end; i++) {
            final int index = i; final String[] result = new String[2];
            Thread worker = new Thread(() -> {
                try { result[1] = run(index); result[0] = "ok"; }
                catch (OutOfMemoryError x) { result[0] = "resource"; result[1] = OOM_HASH; }
                catch (StackOverflowError x) { result[0] = "resource"; result[1] = STACK_HASH; }
                catch (Throwable x) { if (Boolean.getBoolean("cpbfuzz.debug")) x.printStackTrace(System.err); result[0] = "uncaught"; result[1] = classHash(x.getClass().getName()); }
            }, "case");
            worker.setDaemon(true); worker.start(); worker.join(timeoutMs);
            if (worker.isAlive()) {
                System.out.println("{\"i\":" + i + ",\"st\":\"timeout\",\"h\":\"" + classHash("timeout") + "\"}");
                System.out.flush(); System.exit(0);
            }
            System.out.println("{\"i\":" + i + ",\"st\":\"" + result[0] + "\",\"h\":\"" + result[1] + "\"}");
        }
    }
}
