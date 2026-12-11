// Contract-derived, runtime-seeded differential serialization generator.
// No expected strings or reference-derived data. See CONTRACT.md.
import org.jsoup.Jsoup;
import org.jsoup.nodes.*;
import org.jsoup.parser.Parser;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;

public class Fuzz {
    static final String[] CHARSETS = {
        "UTF-8", "US-ASCII", "ISO-8859-1", "UTF-16", "UTF-16BE", "UTF-16LE",
        "windows-1252", "Shift_JIS", "EUC-JP", "GBK", "Big5", "KOI8-R", "ISO-8859-7"
    };
    static final String[] TOKENS = {
        "a", "B", "0", " ", "  ", "\t", "\n", "\r\n", "&", "<", ">", "\"", "'", "=",
        "/", "\u0060", "-", "_", ":", ".", "\u0000", "\u0001", "\u001f", "\u007f", "\u0080",
        "\u009f", "\u00a0", "\u00e9", "\u00ff", "\u0100", "\u2028", "\u20ac",
        "\u4e2d", "\uff21", "\ufffd", "\u0301", "\u200d", "😀", "𝄞", "👍", "🚀", "𠀀", "𪚥",
        "&amp;", "&lt;", "&nbsp;", "&#x1F600;", "&#128512;", "&unknown;", "&notit;"
    };
    static final String[] KEYS = {
        "class", "id", "href", "src", "data-x", "aria-label", "CLASS", "xml:lang", "xmlns:a",
        "disabled", "checked", "hidden", "async", "_x", "-x", ".x", "1x", "x1", "a:b:c",
        "a-b.c_9:z", "été", "中", "data-😀", "a b", "a\"b", "a'b", "a/b", "a=b", "a<b",
        "a>b", "\u0000x", "x\u007f", "\u0085", "", " ", "=", "\"\"", "a\tb", "a\nb", "a!b", "\u00a0"
    };
    static final String[] TAGS = {
        "div", "p", "span", "a", "section", "article", "em", "strong", "pre", "textarea",
        "x-card", "ns:item", "h2", "ul", "li", "button"
    };
    static long seed;
    static long mix(long x) {
        x = (x ^ (x >>> 30)) * 0xbf58476d1ce4e5b9L;
        x = (x ^ (x >>> 27)) * 0x94d049bb133111ebL;
        return x ^ (x >>> 31);
    }
    static String text(SplittableRandom r, int max) {
        StringBuilder b = new StringBuilder();
        int n = r.nextInt(max + 1);
        for (int j = 0; j < n; j++) {
            if (r.nextInt(8) == 0) {
                int cp = r.nextInt(0x110000);
                if (cp >= 0xd800 && cp <= 0xdfff) cp = 0xfffd;
                b.appendCodePoint(cp);
            } else b.append(TOKENS[r.nextInt(TOKENS.length)]);
        }
        return b.toString();
    }
    static String key(SplittableRandom r) {
        if (r.nextInt(3) == 0) {
            StringBuilder b = new StringBuilder();
            int n = r.nextInt(25);
            String alphabet = "azBZ09_:.- !\"'/=\t\n\u0000\u001f\u007f\u0080\u009f\u00e9中";
            for (int j = 0; j < n; j++) b.append(alphabet.charAt(r.nextInt(alphabet.length())));
            return b.toString();
        }
        return KEYS[r.nextInt(KEYS.length)] + (r.nextInt(5) == 0 ? KEYS[r.nextInt(KEYS.length)] : "");
    }
    // Build quoted markup independently of jsoup output.
    static String quoted(String s) {
        return s.replace("&", "&amp;").replace("\"", "&quot;").replace("<", "&lt;").replace(">", "&gt;");
    }
    static String markupText(SplittableRandom r, int max, boolean xml) {
        String s = text(r, max);
        if (!xml) return quoted(s);
        StringBuilder b = new StringBuilder();
        s.codePoints().forEach(cp -> b.appendCodePoint(
            cp == 9 || cp == 10 || cp == 13 || (cp >= 0x20 && cp <= 0xd7ff)
            || (cp >= 0xe000 && cp <= 0xfffd) || cp >= 0x10000 ? cp : 0xfffd));
        return quoted(b.toString());
    }
    static String markup(SplittableRandom r, int depth, boolean xml) {
        StringBuilder b = new StringBuilder();
        int n = r.nextInt(depth > 3 ? 3 : 5);
        for (int j = 0; j < n; j++) {
            if (r.nextInt(4) == 0) { b.append(markupText(r, 18, xml)); continue; }
            String tag = TAGS[r.nextInt(TAGS.length)];
            b.append('<').append(tag);
            for (int a = r.nextInt(9); a > 0; a--) {
                String k = xml ? "k" + a + (r.nextBoolean() ? ":x-y.z_9" : "") : key(r);
                if (k.isEmpty()) k = "data-empty";
                b.append(' ').append(k).append("=\"").append(markupText(r, 16, xml)).append('"');
            }
            b.append('>');
            if (depth < 6 && r.nextBoolean()) b.append(markup(r, depth + 1, xml));
            else b.append(markupText(r, 32, xml));
            b.append("</").append(tag).append('>');
        }
        return b.toString();
    }
    static Document programmatic(SplittableRandom r, int count) {
        Document d = Document.createShell("");
        ArrayList<Element> parents = new ArrayList<>();
        parents.add(d.body());
        for (int j = 0; j < count; j++) {
            Element parent = j % 24 == 0 ? d.body() : parents.get(r.nextInt(parents.size()));
            Element e = parent.appendElement(TAGS[r.nextInt(TAGS.length)]);
            for (int a = r.nextInt(16); a > 0; a--) {
                String k = key(r).trim();
                if (k.isEmpty()) k = "data-empty";
                // Leading slash is jsoup's internal-only attribute namespace.
                if (k.startsWith("/")) k = "k" + k;
                e.attributes().put(k, r.nextInt(7) == 0 ? null : text(r, 24));
            }
            e.attr("disabled", r.nextBoolean());
            e.attr("data-state", text(r, 8));
            if (r.nextBoolean()) e.appendText(text(r, 60));
            if (r.nextInt(8) == 0) e.appendChild(new Comment("note " + r.nextLong()));
            if (r.nextInt(8) == 0) e.appendChild(new CDataNode(text(r, 20).replace("]]>", "] ]>")));
            if (r.nextInt(10) == 0) {
                Element script = e.appendElement(r.nextBoolean() ? "script" : "style");
                script.appendChild(new DataNode("/* " + r.nextLong() + " 😀 */ a < b && c > 0;"));
            }
            if (parents.size() < 12 && r.nextInt(3) == 0) parents.add(e);
            if (j % 24 == 23) { parents.clear(); parents.add(d.body()); }
        }
        return d;
    }
    static Document large(SplittableRandom r, int kind, int target) {
        StringBuilder b = new StringBuilder("<!doctype html><html><head><title>Listing</title></head><body>");
        if (kind == 1) b.append("<table>");
        for (int j = 0; b.length() < target; j++) {
            if (kind == 0) {
                b.append("<div class=\"card c").append(r.nextInt(8)).append("\" id=p").append(j)
                 .append(" data-sku=S").append(r.nextInt(100000)).append(" data-price=").append(r.nextInt(5000))
                 .append(" aria-label=\"").append(quoted(text(r, 6))).append("\"><a href=\"/p/").append(j)
                 .append("?ref=list&amp;pos=").append(r.nextInt(40)).append("\" title=\"").append(quoted(text(r, 8)))
                 .append("\" rel=nofollow><img src=\"/img/").append(r.nextInt(10000))
                 .append(".jpg\" alt=\"Item ").append(j).append("\" width=120 height=90 loading=lazy></a>")
                 .append("<span class=price itemprop=price content=").append(r.nextInt(5000)).append(">$")
                 .append(r.nextInt(5000)).append("</span><button type=button class=\"btn add\" data-action=add data-id=")
                 .append(j).append(" disabled>Add</button></div>\n");
            } else if (kind == 1) {
                b.append("<tr id=r").append(j).append(" class=row data-row=").append(j)
                 .append(" data-group=g").append(r.nextInt(17)).append('>');
                for (int c = 0; c < 5; c++)
                    b.append("<td headers=h").append(c).append(" data-v=").append(r.nextInt(100000))
                     .append(" style=\"text-align:right\" tabindex=-1>").append(r.nextInt(100000)).append("</td>");
                b.append("</tr>");
            } else {
                b.append("<p class=msg data-user=u").append(r.nextInt(50)).append(" title=\"")
                 .appendCodePoint(0x1f300 + r.nextInt(0x700)).append("\">user").append(r.nextInt(50)).append(": ");
                for (int k = 0; k < 12; k++) {
                    b.appendCodePoint(r.nextBoolean() ? 0x1f300 + r.nextInt(0x700) : 0x20000 + r.nextInt(0xa6e0));
                    if (k % 3 == 2) b.append(" ok &amp; &lt;yes&gt; ");
                }
                b.append("</p>");
            }
        }
        if (kind == 1) b.append("</table>");
        b.append("</body></html>");
        return Jsoup.parse(b.toString());
    }
    static final class Canon {
        final MessageDigest md;
        final byte[] buf = new byte[8192];
        int used;
        Canon() throws Exception { md = MessageDigest.getInstance("SHA-256"); }
        void octet(int n) { buf[used++] = (byte)n; if (used == buf.length) flush(); }
        void number(int n) { octet(n >>> 24); octet(n >>> 16); octet(n >>> 8); octet(n); }
        void string(String s) {
            if (s == null) { number(-1); return; }
            number(s.length());
            for (int j = 0; j < s.length(); j++) { int c = s.charAt(j); octet(c >>> 8); octet(c); }
        }
        void record(String label, String value) { string(label); string(value); }
        void bool(String label, boolean value) { record(label, Boolean.toString(value)); }
        void flush() { if (used > 0) { md.update(buf, 0, used); used = 0; } }
        String finish() { flush(); return hex16(md.digest()); }
    }
    static String hex16(byte[] bytes) {
        char[] hex = "0123456789abcdef".toCharArray();
        StringBuilder b = new StringBuilder();
        for (int j = 0; j < 8; j++) b.append(hex[(bytes[j] & 255) >>> 4]).append(hex[bytes[j] & 15]);
        return b.toString();
    }
    // Successful non-StringBuilder Appendable.
    static final class Collector implements Appendable {
        final StringBuilder b = new StringBuilder();
        Collector(String prefix) { b.append(prefix); }
        public Appendable append(CharSequence s) { b.append(s); return this; }
        public Appendable append(CharSequence s, int start, int end) { b.append(s, start, end); return this; }
        public Appendable append(char c) { b.append(c); return this; }
        public String toString() { return b.toString(); }
    }
    static void settings(SplittableRandom r, Document d, Canon out, int i, int pass) {
        Document.OutputSettings os = d.outputSettings();
        Document.OutputSettings.Syntax syntax = Document.OutputSettings.Syntax.values()[(i + pass) & 1];
        out.bool("syntax-return", os.syntax(syntax) == os);
        out.record("syntax", os.syntax().name());
        out.record("syntax-escape-mode", os.escapeMode().name());
        Entities.EscapeMode mode = Entities.EscapeMode.values()[Math.floorMod(i / 2 + pass, 3)];
        out.bool("escape-mode-return", os.escapeMode(mode) == os);
        out.bool("charset-return", os.charset(CHARSETS[Math.floorMod(i / 6 + pass * 5, CHARSETS.length)]) == os);
        out.bool("pretty-return", os.prettyPrint(r.nextBoolean()) == os);
        out.bool("outline-return", os.outline(r.nextInt(4) == 0) == os);
        out.bool("indent-return", os.indentAmount(r.nextInt(5)) == os);
        int[] widths = {-1, 0, 1, 8, 30};
        out.bool("padding-return", os.maxPaddingWidth(widths[r.nextInt(widths.length)]) == os);
        out.record("mode", os.escapeMode().name());
        out.record("charset", os.charset().name());
        out.bool("pretty", os.prettyPrint()); out.bool("outline", os.outline());
        out.number(os.indentAmount()); out.number(os.maxPaddingWidth());
    }
    static void element(Canon out, Element e, boolean attributes) {
        out.record("element-outer", e.outerHtml());
        out.record("element-inner", e.html());
        StringBuilder b = new StringBuilder("prefix:");
        out.bool("builder-return", e.html(b) == b);
        out.record("element-builder", b.toString());
        Collector c = new Collector("prefix:");
        out.bool("collector-return", e.html(c) == c);
        out.record("element-collector", c.toString());
        if (attributes) {
            out.record("attributes", e.attributes().html());
            // Iterator order is not separately promised. Canonicalize its observations,
            // while leaving serialized HTML byte order untouched.
            List<Attribute> attrs = new ArrayList<>();
            for (Attribute a : e.attributes()) attrs.add(a);
            attrs.sort(Comparator.comparing(Attribute::getKey).thenComparing(Attribute::getValue)
                .thenComparing(Attribute::hasDeclaredValue));
            for (Attribute a : attrs) {
                out.record("attribute-key", a.getKey());
                out.record("attribute-value", a.getValue());
                out.bool("declared-value", a.hasDeclaredValue());
                out.record("attribute-html", a.html());
            }
        }
    }
    static void snapshot(Canon out, Document d, SplittableRandom r, boolean big) {
        out.record("document-inner", d.html());
        out.record("document-outer", d.outerHtml());
        StringBuffer buf = new StringBuffer("prefix:");
        out.bool("document-appendable-return", d.html(buf) == buf);
        out.record("document-appendable", buf.toString());
        List<Element> all = d.getAllElements();
        int n = big ? 3 : Math.min(20, all.size());
        for (int j = 0; j < n; j++) element(out, all.get(r.nextInt(all.size())), true);
    }
    static void mutate(Canon out, Document d, SplittableRandom r, int pass) {
        List<Element> all = d.getAllElements();
        Element e = all.get(r.nextInt(all.size()));
        out.bool("attr-return", e.attr("data-state", "state-" + pass + text(r, 12)) == e);
        out.bool("boolean-return", e.attr("checked", pass % 2 == 0) == e);
        e.removeAttr("disabled");
        e.appendText(text(r, 36));
        Attribute a = e.attribute("data-state");
        out.record("previous-value", a.setValue(text(r, 18)));
        a.setKey("data-renamed-" + pass);
        out.record("changed-key", a.getKey());
        out.record("changed-value", a.getValue());
        element(out, e, true);
        Element child = e.appendElement("x-changed");
        child.html("<b data-v=\"" + quoted(text(r, 12)) + "\">" + quoted(text(r, 20)) + "</b>");
        element(out, child, true);
    }
    static void primitives(Canon out, SplittableRandom r, Document.OutputSettings os) {
        // getValidKey explicitly accepts candidates requiring coercion.
        for (int j = 0; j < 24; j++) {
            String k = key(r);
            out.record("valid-html", Attribute.getValidKey(k, Document.OutputSettings.Syntax.html));
            out.record("valid-xml", Attribute.getValidKey(k, Document.OutputSettings.Syntax.xml));
            if (!k.trim().isEmpty()) {
                Attribute a = new Attribute(k, j % 7 == 0 ? null : text(r, 24));
                out.record("new-attribute-html", a.html());
                out.record("new-attribute-key", a.getKey());
                out.record("new-attribute-value", a.getValue());
                out.record("attribute-set-value", a.setValue(text(r, 12)));
                a.setKey("x-" + j);
                out.record("changed-attribute-html", a.html());
            }
        }
        String value = text(r, 180);
        out.record("escape-default", Entities.escape(value));
        out.record("escape-settings", Entities.escape(value, os));
        for (Document.OutputSettings.Syntax syntax : Document.OutputSettings.Syntax.values())
            for (Entities.EscapeMode mode : Entities.EscapeMode.values()) {
                Document.OutputSettings opts = new Document.OutputSettings().syntax(syntax).escapeMode(mode)
                    .charset(CHARSETS[r.nextInt(CHARSETS.length)]);
                out.record("escape-sweep", Entities.escape(value, opts));
            }
    }
    static String runCase(int i) throws Exception {
        SplittableRandom r = new SplittableRandom(mix(seed ^ mix(0x9e3779b97f4a7c15L * (i + 1L))));
        Canon out = new Canon();
        boolean big = i % 16 == 0;
        Document d;
        if (big) d = large(r, (i / 16) % 3, 1300000 + r.nextInt(400001));
        else {
            switch (i % 8) {
                case 0: d = Jsoup.parse(""); break;
                case 1: case 2: d = Jsoup.parse(markup(r, 0, false)); break;
                case 3: d = Jsoup.parse("<Root>" + markup(r, 0, true) + "</Root>", Parser.xmlParser()); break;
                case 4: d = programmatic(r, r.nextInt(1, 45)); break;
                case 5: d = programmatic(r, r.nextInt(100, 500)); break;
                case 6: d = large(r, r.nextInt(3), r.nextInt(10000, 80000)); break;
                default: d = Document.createShell("");
            }
        }
        out.record("default-mode", d.outputSettings().escapeMode().name());
        out.record("default-syntax", d.outputSettings().syntax().name());
        out.record("default-charset", d.outputSettings().charset().name());
        for (int pass = 0; pass < 3; pass++) {
            settings(r, d, out, i, pass);
            snapshot(out, d, r, big);
            primitives(out, r, d.outputSettings());
            mutate(out, d, r, pass);
        }
        out.record("final-document", d.html());
        return out.finish();
    }
    static String errorHash(String cls) {
        try { return hex16(MessageDigest.getInstance("SHA-256").digest(cls.getBytes(StandardCharsets.UTF_8))); }
        catch (Exception e) { throw new AssertionError(e); }
    }
    public static void main(String[] args) throws Exception {
        seed = Long.parseLong(System.getenv().getOrDefault("CPB_SEED", "1"));
        int start = Integer.parseInt(args[0]), end = Integer.parseInt(args[1]);
        long timeout = Long.parseLong(System.getenv().getOrDefault("CPB_CASE_TIMEOUT_S", "30")) * 1000L;
        for (int i = start; i < end; i++) {
            final int ci = i;
            final String[] result = new String[2];
            Thread worker = new Thread(null, () -> {
                try { result[1] = runCase(ci); result[0] = "ok"; }
                catch (OutOfMemoryError | StackOverflowError e) { result[0] = "resource"; result[1] = errorHash(e.getClass().getName()); }
                catch (Throwable e) { result[0] = "uncaught"; result[1] = errorHash(e.getClass().getName()); }
            }, "case-" + i, 16L << 20);
            worker.setDaemon(true);
            worker.start();
            worker.join(timeout);
            if (worker.isAlive()) {
                System.out.println("{\"i\":" + i + ",\"st\":\"timeout\",\"h\":\"" + errorHash("java.util.concurrent.TimeoutException") + "\"}");
                System.out.flush();
                Runtime.getRuntime().halt(124);
            }
            System.out.println("{\"i\":" + i + ",\"st\":\"" + result[0] + "\",\"h\":\"" + result[1] + "\"}");
            System.out.flush();
        }
    }
}
