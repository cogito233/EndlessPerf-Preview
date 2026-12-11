import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.*;
import java.util.*;
import java.util.concurrent.*;
import com.puppycrawl.tools.checkstyle.*;
import com.puppycrawl.tools.checkstyle.api.*;
import com.puppycrawl.tools.checkstyle.utils.TokenUtil;

/** Contract-driven valid-source generator. No expected values and no implementation-private API. */
public final class Fuzz {
    static final long SEED = Long.parseLong(System.getenv().getOrDefault("CPB_SEED", "1"));
    static final boolean DEBUG = "1".equals(System.getenv("CPB_FUZZ_DEBUG"));
    static final long TIMEOUT = Long.parseLong(System.getenv().getOrDefault("CPB_CASE_TIMEOUT_S", "30"));
    static long mix(long x) {
        x = (x ^ (x >>> 30)) * 0xbf58476d1ce4e5b9L;
        x = (x ^ (x >>> 27)) * 0x94d049bb133111ebL;
        return x ^ (x >>> 31);
    }
    static String hash(byte[] bytes) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes)).substring(0, 16);
    }
    static final class Canon {
        final MessageDigest md;
        final DataOutputStream out;
        Canon() throws Exception {
            md = MessageDigest.getInstance("SHA-256");
            out = new DataOutputStream(new DigestOutputStream(OutputStream.nullOutputStream(), md));
        }
        void n(int value) throws IOException { out.writeInt(value); }
        void s(String value) throws IOException {
            if (value == null) { n(-1); return; }
            byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
            n(bytes.length); out.write(bytes);
        }
        String finish() throws IOException { out.flush(); return HexFormat.of().formatHex(md.digest()).substring(0, 16); }
    }
    static void tree(Canon c, DetailAST ast) throws Exception {
        // Delimit both sibling lists and child lists; retain all ordered node data.
        for (DetailAST node = ast; node != null; node = node.getNextSibling()) {
            c.n(1); c.s(TokenUtil.getTokenName(node.getType())); c.s(node.getText());
            c.n(node.getLineNo()); c.n(node.getColumnNo()); c.n(node.getChildCount());
            c.n(node.hasChildren() ? 1 : 0);
            c.n(node.getChildCount(TokenTypes.IDENT));
            c.s(node.getParent() == null ? null : TokenUtil.getTokenName(node.getParent().getType()));
            c.s(node.getPreviousSibling() == null ? null : TokenUtil.getTokenName(node.getPreviousSibling().getType()));
            c.s(node.getLastChild() == null ? null : TokenUtil.getTokenName(node.getLastChild().getType()));
            c.n(node.findFirstToken(TokenTypes.IDENT) == null ? 0 : 1);
            tree(c, node.getFirstChild());
        }
        c.n(0);
    }
    static void textBlock(Canon c, TextBlock t) throws Exception {
        c.n(t.getStartLineNo()); c.n(t.getEndLineNo()); c.n(t.getStartColNo()); c.n(t.getEndColNo());
        String[] text = t.getText(); c.n(text.length);
        for (String line : text) c.s(line);
    }
    static void comments(Canon c, FileContents fc) throws Exception {
        Map<Integer, TextBlock> single = new TreeMap<>(fc.getSingleLineComments());
        c.n(single.size());
        for (Map.Entry<Integer, TextBlock> e : single.entrySet()) { c.n(e.getKey()); textBlock(c, e.getValue()); }
        Map<Integer, List<TextBlock>> blocks = new TreeMap<>(fc.getBlockComments());
        c.n(blocks.size());
        for (Map.Entry<Integer, List<TextBlock>> e : blocks.entrySet()) {
            c.n(e.getKey()); c.n(e.getValue().size());
            for (TextBlock b : e.getValue()) textBlock(c, b);
        }
    }
    static final class Gen {
        final Random r;
        final int family;
        int serial;
        Gen(Random r, int family) { this.r = r; this.family = family; }
        String id() { return "v" + serial++ + "x" + r.nextInt(1000); }
        String word() { return new String[]{"alpha", "beta", "café", "中", "value", "brace{}", "quote\\\"", "slash\\\\"}[r.nextInt(8)]; }
        String atom() {
            return switch (r.nextInt(10)) {
                case 0 -> "n";
                case 1 -> "0x" + Integer.toHexString(r.nextInt(65536));
                case 2 -> "0b" + Integer.toBinaryString(r.nextInt(256));
                case 3 -> "\"" + word() + "\"";
                case 4 -> "'" + new String[]{"x", "é", "\\n", "\\t", "\\\\", "\\'"}[r.nextInt(6)] + "'";
                case 5 -> r.nextBoolean() ? "true" : "false";
                case 6 -> "null";
                case 7 -> "1_" + (100 + r.nextInt(900)) + "L";
                default -> Integer.toString(r.nextInt(10000));
            };
        }
        String expression(int depth) {
            if (depth > 2) return atom();
            return switch (r.nextInt(8)) {
                case 0, 1 -> atom();
                case 2 -> "(" + expression(depth + 1) + " + " + expression(depth + 1) + ")";
                case 3 -> "Math.max(" + expression(depth + 1) + ", " + expression(depth + 1) + ")";
                case 4 -> "(n > " + r.nextInt(10) + " ? " + expression(depth + 1) + " : " + expression(depth + 1) + ")";
                case 5 -> "((int) " + r.nextInt(100) + ")";
                case 6 -> "Objects.hash(" + atom() + ", " + atom() + ")";
                default -> family >= 6 ? template(depth + 1) : atom();
            };
        }
        String embedded(int depth) {
            // Newlines after nested block braces are normal pretty-printed Java and keep
            // these expressions in the accepted base grammar (which excludes multiline fragments).
            if (depth > 2) return expression(3);
            return switch (r.nextInt(8)) {
                case 0 -> "((java.util.function.Supplier<Integer>) () -> {\nreturn n;\n}\n).get()";
                case 1 -> "new Object() {\npublic String toString() {\nreturn \"" + word() + "\";\n}\n}\n.toString()";
                case 2 -> "new int[] {" + r.nextInt(100) + ", 2, 3}\n.length";
                case 3 -> "(switch (n) {\ncase 0 -> {\nyield 1;\n}\ndefault -> {\nyield 2;\n}\n}\n)";
                default -> expression(depth + 1);
            };
        }
        String template(int depth) {
            StringBuilder b = new StringBuilder("STR.\"").append(word());
            int fragments = 1 + r.nextInt(3);
            for (int j = 0; j < fragments; j++) b.append("\\{").append(embedded(depth)).append("}").append(word());
            return b.append('"').toString();
        }
        String statement(int depth) {
            String a = id();
            int k = r.nextInt(depth < 3 ? 16 : 4);
            return switch (k) {
                case 0 -> "int " + a + "=" + r.nextInt(10000) + ";\n";
                case 1 -> "Object " + a + " = " + expression(0) + "; // " + word() + "\n";
                case 2 -> "String " + a + " = \"" + word() + "\";\n";
                case 3 -> "n += " + r.nextInt(100) + ";\n";
                case 4 -> "if(n>" + r.nextInt(20) + "){\n" + statement(depth + 1) + "} else {\n" + statement(depth + 1) + "}\n";
                case 5 -> "for(int " + a + "=0;" + a + "<" + r.nextInt(40) + ";" + a + "++){\n" + statement(depth + 1) + "}\n";
                case 6 -> "Runnable " + a + " = () -> {\n" + statement(depth + 1) + statement(depth + 1) + "};\n";
                case 7 -> "try {\n" + statement(depth + 1) + "} catch (RuntimeException " + a + ") {\n;\n} finally {\nn++;\n}\n";
                case 8 -> "int[][] " + a + "={{1,2},{" + r.nextInt(100) + "},{}};\n";
                case 9 -> "String " + a + " = \"\"\"\ntext { } " + word().replace("\\\"", "quote") + "\n  second line\\tend\n  \"\"\";\n";
                case 10 -> "Object " + a + " = new Object() {\n@Override public String toString() {\nreturn \"" + word() + "\";\n}\n};\n";
                case 11 -> "Object " + a + " = switch(value) {\ncase Integer x when x>" + r.nextInt(10) + " -> { yield x; }\ncase String s -> s.length();\ndefault -> 0;\n};\n";
                case 12 -> "do {\nn--;\n} while(n>" + r.nextInt(100) + ");\n";
                case 13 -> "switch(n) {\ncase 0: n++; break;\ncase 1: n--; break;\ndefault: ;\n}\n";
                case 14 -> "synchronized(this) {\n" + statement(depth + 1) + "}\n";
                default -> family >= 6 ? "String " + a + " = " + template(0) + ";\n" : "assert n >= 0 : \"n\";\n";
            };
        }
        String source(int fileIndex, boolean tiny) {
            String tag = Long.toUnsignedString(r.nextLong(), 36);
            String pre = "// case text " + tag + "\n" + "\n".repeat(r.nextInt(3));
            if (tiny) return r.nextBoolean() ? pre : pre + "/* " + word() + " */\n";
            if (family == 1) return pre + "package p.a;\n@interface Config" + tag + " {\nint value() default " + r.nextInt(100) + ";\nint[] numbers() default {1,2,3};\nClass<?> type() default String.class;\n}\ninterface Service" + tag + "<T> { T apply(T t); default int size(){return 1;} }\n";
            if (family == 2) return pre + "/** Package documentation {@code value}.\n * @since 1.0\n */\n@Deprecated\npackage p.a;\n";
            StringBuilder b = new StringBuilder(pre).append("package p.a;\nimport java.util.*;\nimport java.util.function.*;\n");
            if (family == 3) {
                return b + "@interface Ann" + tag + " { String value() default \"" + word() + "\"; }\n"
                    + "enum E" + tag + " { A(1), B(2); private final int x; E" + tag + "(int x) { this.x=x; } }\n"
                    + "interface I" + tag + "<T> { T run(T t); default int count(){return " + r.nextInt(100) + ";} }\n";
            }
            b.append("/** Generated type {@code C}. */\npublic class Case").append(fileIndex).append("<T extends Number> {\n");
            b.append("int n=").append(r.nextInt(1000)).append(";\nObject value;\nchar ch='\\n';\nString s=\"").append(word()).append("\";\n");
            b.append("/* block { } */ int x; /* same-line comment */\n");
            if (family >= 5) b.append("record Pair(int a, String b) { Pair { Objects.requireNonNull(b); } }\n"
                    + "sealed interface Shape permits Square, Circle {}\nrecord Square(int size) implements Shape {}\nrecord Circle(int size) implements Shape {}\n");
            if (family == 11) b.append("@Deprecated interface Inner<U> { U run(U v); }\n"
                    + "@interface Marker { int value() default 1; }\n@Marker(2) static class Nested { int[] a={1,2}; }\n");
            int methods = family == 9 ? 25 + r.nextInt(40) : 1 + r.nextInt(7);
            for (int m = 0; m < methods; m++) {
                b.append("/** Method.\n * @param n number\n * @return result\n */\npublic int m").append(m).append("(int n) {\n");
                int statements = 2 + r.nextInt(family == 9 ? 12 : 6);
                for (int s = 0; s < statements; s++) b.append(statement(0));
                if (family == 6) b.append("String template").append(m).append(" = ").append(template(0)).append(";\n");
                b.append("return ").append(r.nextInt(100)).append(";\n}\n");
            }
            b.append("}\n");
            String result = b.toString();
            // Vary line terminators and tabs without touching Java string contents.
            if (r.nextBoolean()) result = result.replace("public int m", "\tpublic int m");
            return switch (r.nextInt(3)) {
                case 1 -> result.replace("\n", "\r\n");
                case 2 -> result.replace("\n", "\r");
                default -> result;
            };
        }
    }
    static DefaultConfiguration child(DefaultConfiguration parent, String name) {
        DefaultConfiguration child = new DefaultConfiguration(name); parent.addChild(child); return child;
    }
    static Configuration config(Random r, int family) throws Exception {
        if (family == 7 || family == 9) return ConfigurationLoader.loadConfiguration(
            family == 7 ? "/google_checks.xml" : "/sun_checks.xml", new PropertiesExpander(new Properties()));
        DefaultConfiguration root = new DefaultConfiguration("Checker");
        root.addProperty("severity", r.nextBoolean() ? "error" : "warning");
        root.addProperty("charset", "UTF-8");
        child(root, "FileLength").addProperty("max", Integer.toString(50 + r.nextInt(200)));
        child(root, "LineLength").addProperty("max", Integer.toString(40 + r.nextInt(120)));
        child(root, "FileTabCharacter");
        DefaultConfiguration walker = child(root, "TreeWalker");
        child(walker, "AvoidStarImport");
        child(walker, "EmptyBlock").addProperty("option", r.nextBoolean() ? "text" : "statement");
        child(walker, "NeedBraces").addProperty("allowSingleLineStatement", Boolean.toString(r.nextBoolean()));
        child(walker, "LeftCurly").addProperty("option", new String[]{"eol", "nl", "nlow"}[r.nextInt(3)]);
        child(walker, "RightCurly").addProperty("option", new String[]{"same", "alone", "alone_or_singleline"}[r.nextInt(3)]);
        child(walker, "EmptyStatement");
        child(walker, "WhitespaceAround"); child(walker, "WhitespaceAfter");
        child(walker, "TypeName");
        child(walker, "MethodName").addProperty("format", r.nextBoolean() ? "^[a-z][a-zA-Z0-9]*$" : "^[a-z][a-zA-Z0-9_]*$");
        return root;
    }
    static final class EventLog implements AuditListener {
        final List<String> events = new ArrayList<>();
        final Path dir;
        EventLog(Path dir) { this.dir = dir; }
        void event(String kind, AuditEvent e) {
            events.add(kind);
            events.add(e.getFileName() == null ? null : e.getFileName().replace(dir.toString(), "<case>"));
            events.add(e.getSeverityLevel().name());
            if (e.getViolation() != null) {
                events.add(Integer.toString(e.getLine()));
                events.add(Integer.toString(e.getColumn()));
                events.add(e.getMessage());
                events.add(e.getSourceName());
                events.add(e.getModuleId());
            }
        }
        public void auditStarted(AuditEvent e) { event("auditStarted", e); }
        public void auditFinished(AuditEvent e) { event("auditFinished", e); }
        public void fileStarted(AuditEvent e) { event("fileStarted", e); }
        public void fileFinished(AuditEvent e) { event("fileFinished", e); }
        public void addError(AuditEvent e) { event("addError", e); }
        public void addException(AuditEvent e, Throwable t) {
            event("addException", e); events.add(t.getClass().getName());
        }
    }
    static void checker(Canon c, List<File> files, Random r, int family, Path dir) throws Exception {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        Checker checker = new Checker();
        EventLog events = new EventLog(dir);
        try {
            checker.setModuleClassLoader(Checker.class.getClassLoader());
            checker.configure(config(r, family));
            checker.setBasedir(dir.toString());
            checker.addListener(new DefaultLogger(bytes, AbstractAutomaticBean.OutputStreamOptions.NONE));
            checker.addListener(events);
            c.s("Checker"); c.n(checker.process(files));
        }
        finally { checker.destroy(); }
        c.s(bytes.toString(StandardCharsets.UTF_8).replace(dir.toString(), "<case>"));
        c.n(events.events.size());
        for (String event : events.events) c.s(event);
    }
    static String runCase(int i) throws Exception {
        Random r = new Random(mix(SEED ^ mix(i + 0x9e3779b97f4a7c15L)));
        int family = i % 12;
        Path dir = Files.createTempDirectory("cpbfuzz-case-");
        try {
            Canon c = new Canon();
            List<File> files = new ArrayList<>();
            int count = family == 9 ? 1 : 1 + r.nextInt(3);
            for (int j = 0; j < count; j++) {
                Gen g = new Gen(r, family);
                String source = g.source(j, family == 0);
                String name = family == 2 ? "package-info.java" : "Case" + j + ".java";
                Path path = dir.resolve("p" + j).resolve(name); Files.createDirectories(path.getParent());
                Files.writeString(path, source, StandardCharsets.UTF_8); files.add(path.toFile());
                if (DEBUG) System.err.println("CASE " + i + " SOURCE " + j + "\n" + source);
                FileText text = new FileText(path.toFile(), "UTF-8");
                for (JavaParser.Options option : JavaParser.Options.values()) {
                    c.s("parseFileText:" + option); tree(c, JavaParser.parseFileText(text, option));
                    c.s("printAst:" + option); c.s(AstTreeStringPrinter.printAst(text, option));
                }
                FileContents contents = new FileContents(text);
                c.s("parse:bare"); DetailAST ast = JavaParser.parse(contents); tree(c, ast); comments(c, contents);
                c.s("appendComments"); tree(c, JavaParser.appendHiddenCommentNodes(ast));
                c.s("parseFile"); tree(c, JavaParser.parseFile(path.toFile(), JavaParser.Options.WITH_COMMENTS));
                c.s("printFileAst"); c.s(AstTreeStringPrinter.printFileAst(path.toFile(), JavaParser.Options.WITHOUT_COMMENTS));
                c.s("printJavaAndJavadocTree"); c.s(AstTreeStringPrinter.printJavaAndJavadocTree(path.toFile()));
                FileText fromLines = new FileText(path.toFile(), Arrays.asList(source.split("\\r\\n|\\r|\\n", -1)));
                c.s("lineBacked"); tree(c, JavaParser.parseFileText(fromLines, JavaParser.Options.WITH_COMMENTS));
            }
            Collections.shuffle(files, r);
            checker(c, files, r, family, dir);
            // Change source contents at an already-used path and parse again in the same process.
            File file = files.get(0);
            String changed = "// state change " + Long.toUnsignedString(r.nextLong(), 36) + "\n" + Files.readString(file.toPath());
            Files.writeString(file.toPath(), changed);
            c.s("changedFile"); tree(c, JavaParser.parseFile(file, JavaParser.Options.WITH_COMMENTS));
            return c.finish();
        }
        finally {
            try (var paths = Files.walk(dir)) {
                for (Path p : paths.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(p);
            }
        }
    }
    public static void main(String[] args) throws Exception {
        Locale.setDefault(Locale.US);
        int start = Integer.parseInt(args[0]), end = Integer.parseInt(args[1]);
        ExecutorService worker = Executors.newSingleThreadExecutor(r -> { Thread t = new Thread(r); t.setDaemon(true); return t; });
        for (int i = start; i < end; i++) {
            final int index = i;
            Future<String> future = worker.submit(() -> runCase(index));
            String status = "ok", h;
            boolean quit = false;
            try { h = future.get(TIMEOUT, TimeUnit.SECONDS); }
            catch (TimeoutException ex) { status = "timeout"; h = hash(status.getBytes(StandardCharsets.UTF_8)); quit = true; future.cancel(true); }
            catch (ExecutionException ex) {
                Throwable cause = ex.getCause();
                status = cause instanceof OutOfMemoryError || cause instanceof StackOverflowError ? "resource" : "uncaught";
                if (DEBUG) cause.printStackTrace(System.err);
                h = hash(cause.getClass().getName().getBytes(StandardCharsets.UTF_8));
                quit = status.equals("resource");
            }
            System.out.printf("{\"i\":%d,\"st\":\"%s\",\"h\":\"%s\"}%n", i, status, h);
            System.out.flush();
            if (quit) { worker.shutdownNow(); return; }
        }
        worker.shutdownNow();
    }
}
