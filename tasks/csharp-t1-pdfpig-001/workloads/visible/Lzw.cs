// Shared workload helpers (copied into every workload dir): a plain LZW encoder that produces PDF LZWDecode
// streams (MSB-first codes, 9..12 bits, clear code when the table fills, EOD at the end) and data generators.
// The encoder follows the one in PdfPig's own LZW tests (Apache-2.0); it is only used outside timed regions.
using System;
using System.Collections.Generic;
using System.Text;
using UglyToad.PdfPig.Filters;
using UglyToad.PdfPig.Tokens;

static class Lzw
{
    const int ClearTable = 256, EodMarker = 257, FirstFreeCode = 258, MaxCodes = 4096;

    public static byte[] Encode(byte[] data, bool earlyChange)
    {
        var codeOffset = earlyChange ? 0 : 1;
        var w = new BitWriter();
        var table = new Dictionary<int, int>();          // key = prefix << 8 | next byte
        int encoderNext = FirstFreeCode, decoderNext = FirstFreeCode;
        bool firstAfterClear = true;
        w.Write(ClearTable, 9);
        int prefix = -1;
        foreach (var b in data)
        {
            if (prefix < 0) { prefix = b; continue; }
            if (table.TryGetValue((prefix << 8) | b, out var code)) { prefix = code; continue; }
            Emit(prefix);
            table[(prefix << 8) | b] = encoderNext++;
            prefix = b;
            if (encoderNext == MaxCodes)
            {
                w.Write(ClearTable, Width(decoderNext, codeOffset));
                table.Clear(); encoderNext = FirstFreeCode; decoderNext = FirstFreeCode; firstAfterClear = true;
            }
        }
        if (prefix >= 0) Emit(prefix);
        w.Write(EodMarker, Width(decoderNext, codeOffset));
        return w.ToArray();

        void Emit(int c)
        {
            w.Write(c, Width(decoderNext, codeOffset));
            if (firstAfterClear) firstAfterClear = false;
            else if (decoderNext < MaxCodes) decoderNext++;
        }
    }

    static int Width(int n, int off) => n >= 2047 + off ? 12 : n >= 1023 + off ? 11 : n >= 511 + off ? 10 : 9;

    sealed class BitWriter
    {
        readonly List<byte> bytes = new List<byte>();
        ulong acc; int bits;
        public void Write(int value, int n)
        {
            acc = (acc << n) | (uint)value; bits += n;
            while (bits >= 8) { bits -= 8; bytes.Add((byte)(acc >> bits)); }
        }
        public byte[] ToArray()
        {
            if (bits > 0) { bytes.Add((byte)(acc << (8 - bits))); bits = 0; }
            return bytes.ToArray();
        }
    }

    public static DictionaryToken Dict(int earlyChange = -1, int predictor = -1, int colors = -1, int columns = -1)
    {
        var parms = new Dictionary<NameToken, IToken>();
        if (earlyChange >= 0) parms[NameToken.EarlyChange] = new NumericToken(earlyChange);
        if (predictor >= 0) parms[NameToken.Predictor] = new NumericToken(predictor);
        if (colors >= 0) parms[NameToken.Colors] = new NumericToken(colors);
        if (columns >= 0) parms[NameToken.Columns] = new NumericToken(columns);
        var d = new Dictionary<NameToken, IToken> { { NameToken.Filter, NameToken.LzwDecode } };
        if (parms.Count > 0) d[NameToken.DecodeParms] = new DictionaryToken(parms);
        return new DictionaryToken(d);
    }

    public static readonly LzwFilter Filter = new LzwFilter();

    public static byte[] Decode(byte[] encoded, DictionaryToken dict) =>
        Filter.Decode(encoded, dict, DefaultFilterProvider.Instance, 0).ToArray();

    static readonly string[] Words = ("the of and to in is that for it as with was on be by this are or from at an which have " +
        "not page section figure table report data value total annual result method system model analysis process level " +
        "design control energy water market price growth rate service public national health research development " +
        "information management program project quality standard").Split(' ');

    // A PDF page content stream: text objects with font/position operators, some path drawing, numbers.
    public static byte[] ContentStream(Random r, int approxBytes)
    {
        var sb = new StringBuilder(approxBytes + 256);
        double y = 760;
        while (sb.Length < approxBytes)
        {
            int k = r.Next(10);
            if (k < 7)
            {
                sb.Append("BT\n/F").Append(1 + r.Next(4)).Append(' ').Append(8 + r.Next(6)).Append(" Tf\n")
                  .Append(36 + r.Next(40)).Append(' ').Append(y.ToString("F2")).Append(" Td\n[(");
                int n = 4 + r.Next(14);
                for (int i = 0; i < n; i++)
                {
                    // Zipf-ish word choice so that the stream compresses like real text
                    int wi = (int)(Words.Length * Math.Pow(r.NextDouble(), 2.2));
                    sb.Append(Words[wi]);
                    if (r.Next(9) == 0) sb.Append(")-").Append(r.Next(300)).Append("(");
                    else sb.Append(' ');
                }
                sb.Append(")] TJ\nET\n");
                y -= 11 + r.Next(4); if (y < 40) y = 760;
            }
            else if (k < 9)
            {
                sb.Append(r.Next(600)).Append('.').Append(r.Next(100)).Append(' ').Append(r.Next(800)).Append(' ')
                  .Append(r.Next(200)).Append(' ').Append(r.Next(20)).Append(" re\n").Append(r.Next(2) == 0 ? "S\n" : "f\n");
            }
            else
            {
                sb.Append("q ").Append((r.NextDouble()).ToString("F3")).Append(" 0 0 ").Append(r.NextDouble().ToString("F3"))
                  .Append(' ').Append(r.Next(500)).Append(' ').Append(r.Next(700)).Append(" cm /Im").Append(r.Next(9)).Append(" Do Q\n");
            }
        }
        return Encoding.ASCII.GetBytes(sb.ToString());
    }

    // An RGB raster with smooth gradients, edges and noise, PNG-predicted row by row (filter types Sub/Up/Paeth),
    // i.e. the bytes a producer LZW-encodes for /DecodeParms << /Predictor 15 /Colors 3 /Columns w >>.
    public static (byte[] raw, byte[] predicted) Raster(Random r, int w, int h)
    {
        var raw = new byte[w * h * 3];
        int cx = r.Next(w), cy = r.Next(h);
        for (int yy = 0; yy < h; yy++)
            for (int xx = 0; xx < w; xx++)
            {
                int o = (yy * w + xx) * 3;
                int d = Math.Abs(xx - cx) + Math.Abs(yy - cy);
                bool band = ((xx / 37) + (yy / 29)) % 5 == 0;
                raw[o] = (byte)(band ? 230 : (xx * 255 / w));
                raw[o + 1] = (byte)(band ? 230 : (yy * 255 / h));
                raw[o + 2] = (byte)((d / 3) + (r.Next(8) == 0 ? r.Next(6) : 0));
            }
        int stride = w * 3;
        var pred = new byte[h * (stride + 1)];
        for (int yy = 0; yy < h; yy++)
        {
            int t = 1 + (yy % 4 == 3 ? 3 : yy % 3);     // 1 Sub, 2 Up, 3 Average, 4 Paeth
            if (t == 3) t = 4;
            pred[yy * (stride + 1)] = (byte)t;
            for (int i = 0; i < stride; i++)
            {
                int a = i >= 3 ? raw[yy * stride + i - 3] : 0;
                int b = yy > 0 ? raw[(yy - 1) * stride + i] : 0;
                int c = (i >= 3 && yy > 0) ? raw[(yy - 1) * stride + i - 3] : 0;
                int x = raw[yy * stride + i];
                int p;
                if (t == 1) p = a;
                else if (t == 2) p = b;
                else { int pp = a + b - c, pa = Math.Abs(pp - a), pb = Math.Abs(pp - b), pc = Math.Abs(pp - c); p = (pa <= pb && pa <= pc) ? a : (pb <= pc ? b : c); }
                pred[yy * (stride + 1) + 1 + i] = (byte)(x - p);
            }
        }
        return (raw, pred);
    }
}
