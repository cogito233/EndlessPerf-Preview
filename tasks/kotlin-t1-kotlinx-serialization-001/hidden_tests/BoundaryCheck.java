import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import kotlinx.serialization.json.Json;
import kotlinx.serialization.json.JsonElement;
import kotlinx.serialization.json.io.IoStreamsKt;
import kotlinx.serialization.json.okio.OkioStreamsKt;
import okio.Buffer;
import okio.Okio;

public class BoundaryCheck {
    public static void main(String[] a) {
        String[] probes = {"\uD83D\uDE03", "é", "漢", "\uD83D\uDE80x\uD83D\uDE03", "ß€", "\\u00e9\uD83D\uDE03"};
        int checked = 0, bad = 0;
        int[][] ranges = {{8170, 8200}, {16360, 16400}, {32750, 32790}};
        for (int[] rg : ranges) {
            for (int pad = rg[0]; pad < rg[1]; pad++) {
                for (String p : probes) {
                    StringBuilder b = new StringBuilder("{\"k\":\"");
                    for (int i = 0; i < pad; i++) b.append((char) ('a' + i % 26));
                    b.append(p).append("tail\",\"n\":[1,2.5,\"").append(p).append("\"]}");
                    String s = b.toString();
                    byte[] bytes = s.getBytes(StandardCharsets.UTF_8);
                    JsonElement exp = Json.Default.parseToJsonElement(s);
                    JsonElement e1 = OkioStreamsKt.decodeFromBufferedSource(Json.Default, JsonElement.Companion.serializer(), new Buffer().write(bytes));
                    JsonElement e2 = OkioStreamsKt.decodeFromBufferedSource(Json.Default, JsonElement.Companion.serializer(),
                            Okio.buffer(Okio.source(new ByteArrayInputStream(bytes))));
                    kotlinx.io.Buffer kb = new kotlinx.io.Buffer();
                    kb.write(bytes, 0, bytes.length);
                    JsonElement e3 = IoStreamsKt.decodeFromSource(Json.Default, JsonElement.Companion.serializer(), kb);
                    checked++;
                    if (!exp.equals(e1) || !exp.equals(e2) || !exp.equals(e3)) {
                        if (bad++ < 5) System.err.println("mismatch: pad=" + pad + " probe=" + p);
                    }
                }
            }
        }
        System.out.println("checked " + checked + " documents, mismatches " + bad);
        if (bad > 0) System.exit(1);
    }
}
