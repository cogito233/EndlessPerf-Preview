// Test-only valid PDF LZW encoder and predictor encoder. No library decoder is used to generate inputs.
using System;
using System.Collections.Generic;
using System.Text;

static class Codec
{
    sealed class Bits
    {
        readonly List<byte> bytes = new();
        ulong pending; int count;
        public void Write(int code, int width)
        {
            pending = (pending << width) | (uint)code; count += width;
            while (count >= 8) { count -= 8; bytes.Add((byte)(pending >> count)); }
        }
        public byte[] End() { if (count > 0) bytes.Add((byte)(pending << (8 - count))); return bytes.ToArray(); }
    }
    static int Width(int next, bool early) => next >= 2047 + (early ? 0 : 1) ? 12 : next >= 1023 + (early ? 0 : 1) ? 11 : next >= 511 + (early ? 0 : 1) ? 10 : 9;
    // clearEvery=0: clear when full; -1: freeze full table; >0: also clear at the chosen emitted-code interval.
    public static byte[] Encode(byte[] data, bool early, int clearEvery = 0, bool literals = false)
    {
        var bits = new Bits();
        var table = new Dictionary<int, int>();
        int encoderNext = 258, decoderNext = 258, sinceClear = 0;
        bool first = true;
        bits.Write(256, 9);
        void Emit(int code)
        {
            bits.Write(code, Width(decoderNext, early));
            if (first) first = false; else if (decoderNext < 4096) decoderNext++;
            sinceClear++;
        }
        void Clear()
        {
            bits.Write(256, Width(decoderNext, early));
            table.Clear(); encoderNext = decoderNext = 258; first = true; sinceClear = 0;
        }
        if (literals)
        {
            foreach (byte b in data) { Emit(b); if (clearEvery > 0 && sinceClear >= clearEvery) Clear(); }
        }
        else
        {
            int prefix = -1;
            foreach (byte b in data)
            {
                if (prefix < 0) { prefix = b; continue; }
                int key = (prefix << 8) | b;
                if (table.TryGetValue(key, out int code)) { prefix = code; continue; }
                Emit(prefix);
                if (encoderNext < 4096) table[key] = encoderNext++;
                prefix = b;
                if ((encoderNext == 4096 && clearEvery != -1) || (clearEvery > 0 && sinceClear >= clearEvery)) Clear();
            }
            if (prefix >= 0) Emit(prefix);
        }
        bits.Write(257, Width(decoderNext, early));
        return bits.End();
    }
    public static byte[] Data(SeededRandom r, int n, int mode)
    {
        var bytes = new byte[n];
        if (mode == 0) r.NextBytes(bytes);
        else if (mode == 1) { byte b = (byte)r.Next(256); Array.Fill(bytes, b); }
        else if (mode == 2)
        {
            byte[] pattern = new byte[1 + r.Next(40)]; r.NextBytes(pattern);
            for (int k = 0; k < n; k++) bytes[k] = pattern[k % pattern.Length];
        }
        else if (mode == 3)
        {
            byte[] words = Encoding.ASCII.GetBytes($"BT /F{r.Next(4)} 12 Tf 33 720 Td (archive report {r.Next(1000000)} data and methods) Tj ET\n");
            for (int k = 0; k < n; k++) bytes[k] = r.Next(15) == 0 ? (byte)r.Next(32, 127) : words[k % words.Length];
        }
        else if (mode == 4)
            for (int k = 0; k < n; k++) bytes[k] = (byte)((k / (1 + (k % 7))) & 255);
        else
            for (int k = 0; k < n; k++) bytes[k] = (byte)r.Next(2 + mode * 5);
        return bytes;
    }
    public static (byte[] raw, byte[] predicted) Image(SeededRandom r, int colors, int bpc, int columns, int rows, int predictor)
    {
        int stride = (colors * bpc * columns + 7) / 8, mask = (1 << bpc) - 1;
        int samples = colors * columns;
        var raw = new byte[stride * rows];
        var predicted = new byte[(stride + (predictor >= 10 ? 1 : 0)) * rows];
        for (int y = 0; y < rows; y++)
        {
            var values = new int[samples];
            for (int k = 0; k < samples; k++)
            {
                values[k] = (r.Next(5) == 0 ? r.Next(mask + 1) : (k * 3 + y * 5)) & mask;
                Pack(raw, y * stride, k, bpc, values[k]);
            }
            if (predictor == 2)
            {
                for (int k = 0; k < samples; k++) Pack(predicted, y * stride, k, bpc, (values[k] - (k >= colors ? values[k - colors] : 0)) & mask);
            }
            else
            {
                int t = predictor == 15 ? r.Next(5) : predictor - 10;
                int pos = y * (stride + 1); predicted[pos++] = (byte)t;
                int bpp = (colors * bpc + 7) / 8;
                for (int x = 0; x < stride; x++)
                {
                    int a = x >= bpp ? raw[y * stride + x - bpp] : 0;
                    int b = y > 0 ? raw[(y - 1) * stride + x] : 0;
                    int c = y > 0 && x >= bpp ? raw[(y - 1) * stride + x - bpp] : 0;
                    int p = t == 0 ? 0 : t == 1 ? a : t == 2 ? b : t == 3 ? (a + b) / 2 : Paeth(a, b, c);
                    predicted[pos + x] = (byte)(raw[y * stride + x] - p);
                }
            }
        }
        return (raw, predicted);
    }
    static int Paeth(int a, int b, int c)
    {
        int p = a + b - c, pa = Math.Abs(p - a), pb = Math.Abs(p - b), pc = Math.Abs(p - c);
        return pa <= pb && pa <= pc ? a : pb <= pc ? b : c;
    }
    static void Pack(byte[] into, int offset, int sample, int bpc, int value)
    {
        if (bpc == 16) { into[offset + sample * 2] = (byte)(value >> 8); into[offset + sample * 2 + 1] = (byte)value; }
        else into[offset + sample * bpc / 8] |= (byte)(value << (8 - bpc - (sample * bpc % 8)));
    }
}
