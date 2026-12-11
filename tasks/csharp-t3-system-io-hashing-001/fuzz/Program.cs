using System.Buffers.Binary;
using System.IO.Hashing;
using System.Security.Cryptography;
using System.Text;

// A case is entirely determined by (CPB_SEED, i). No expected hashes are stored here.
static class P
{
    struct Rng
    {
        ulong s;
        public Rng(ulong seed) { s = seed; }
        public ulong Next()
        {
            ulong z = (s += 0x9e3779b97f4a7c15UL);
            z = (z ^ (z >> 30)) * 0xbf58476d1ce4e5b9UL;
            z = (z ^ (z >> 27)) * 0x94d049bb133111ebUL;
            return z ^ (z >> 31);
        }
        public int Int(int n) => (int)(Next() % (ulong)n);
    }
    sealed class Record : IDisposable
    {
        readonly IncrementalHash hash = IncrementalHash.CreateHash(HashAlgorithmName.SHA256);
        public void Int(long n)
        {
            Span<byte> b = stackalloc byte[8]; BinaryPrimitives.WriteInt64LittleEndian(b, n); hash.AppendData(b);
        }
        public void Bytes(ReadOnlySpan<byte> b) { Int(b.Length); hash.AppendData(b); }
        public void Text(string s) => Bytes(Encoding.UTF8.GetBytes(s));
        public void Bool(bool b) => Int(b ? 1 : 0);
        public string Finish() => Convert.ToHexString(hash.GetHashAndReset()).ToLowerInvariant()[..16];
        public void Dispose() => hash.Dispose();
    }
    sealed class ShortReadStream : MemoryStream
    {
        readonly int cap;
        public ShortReadStream(byte[] b, int off, int len, int cap) : base(b, off, len, false) { this.cap = cap; }
        public override int Read(byte[] b, int off, int count) => base.Read(b, off, Math.Min(count, cap));
        public override ValueTask<int> ReadAsync(Memory<byte> b, CancellationToken t = default)
        {
            t.ThrowIfCancellationRequested();
            return new ValueTask<int>(base.Read(b.Span[..Math.Min(b.Length, cap)]));
        }
    }
    static readonly int[] Edges = { 0,1,2,3,4,5,6,7,8,9,10,11,12,13,14,15,16,17,31,32,33,63,64,65,95,96,97,
        127,128,129,159,160,161,191,192,193,223,224,225,239,240,241,255,256,257,
        511,512,513,767,768,769,1023,1024,1025,1087,1088,1089,2047,2048,2049,4095,4096,4097,
        65535,65536,65537,1048575,1048576,1048577 };
    static void Fill(Span<byte> b, ref Rng rng, int pattern)
    {
        ulong word = rng.Next();
        for (int p = 0; p < b.Length; p += 8)
        {
            ulong v = pattern switch
            {
                0 => rng.Next(), 1 => 0UL, 2 => ulong.MaxValue,
                3 => word, 4 => 0x0101010101010101UL * (byte)(p / 8),
                5 => (p & 8) == 0 ? word : ~word,
                _ => rng.Next()
            };
            if (b.Length - p >= 8) BinaryPrimitives.WriteUInt64LittleEndian(b.Slice(p, 8), v);
            else for (int j = p; j < b.Length; j++) { b[j] = (byte)v; v >>= 8; }
        }
    }
    static byte[] Destination(ref Rng r, out int off, out int length, bool sufficient)
    {
        off = r.Int(24);
        length = sufficient ? 8 + r.Int(25) : r.Int(8);
        byte[] b = new byte[off + length + 24]; Fill(b, ref r, 0); return b;
    }
    static void Error(Record w, Action call)
    {
        try { call(); w.Text("returned"); }
        catch (OutOfMemoryException) { throw; }
        catch (Exception ex) { w.Text(ex.GetType().FullName!); }
    }
    static void Observe(XxHash3 x, Record w, ref Rng r)
    {
        w.Int(x.HashLengthInBytes);
        w.Bytes(x.GetCurrentHash());
        byte[] b = Destination(ref r, out int off, out int len, true);
        w.Int(x.GetCurrentHash(b.AsSpan(off, len))); w.Bytes(b);
        bool sufficient = r.Int(2) == 0;
        b = Destination(ref r, out off, out len, sufficient);
        bool ok = x.TryGetCurrentHash(b.AsSpan(off, len), out int written);
        w.Bool(ok); w.Int(written); w.Bytes(b);
        w.Bytes(x.GetCurrentHash()); // queries, including failed Try, must not alter state
    }
    static int Length(int i, ref Rng r)
    {
        return (i % 16) switch
        {
            0 or 8 => Edges[(i / 8) % Edges.Length],
            1 or 11 => r.Int(4098),
            2 or 9 => r.Int(65538),
            3 or 7 => (1 << 20) + r.Int(3 << 20),
            4 or 12 => r.Int((1 << 20) + 1),
            5 => Math.Max(0, (1 + r.Int(1024)) * 64 + r.Int(3) - 1),
            6 => (5 << 20) + r.Int(2 << 20),
            10 => (14 << 20) + r.Int(4 << 20),
            13 => (i % 256 == 13) ? (256 << 20) - r.Int(4096) : (24 << 20) + r.Int(8 << 20),
            14 => (i / 16) % 257,
            _ => r.Int(32769)
        };
    }
    static string Case(ulong seed, int i)
    {
        var r = new Rng(seed ^ (0xd1b54a32d192ed03UL * ((ulong)i + 1)));
        int n = Length(i, ref r), off = r.Int(64);
        byte[] data = new byte[n + off + 64];
        Fill(data, ref r, r.Int(8));
        long hashSeed = (i % 8) switch
        { 0 => 0, 1 => 1, 2 => -1, 3 => long.MinValue, 4 => long.MaxValue, _ => (long)r.Next() };
        ReadOnlySpan<byte> src = data.AsSpan(off, n);
        using var w = new Record();
        w.Int(i); w.Int(n); w.Int(off); w.Int(hashSeed);
        w.Bytes(SHA256.HashData(data)); // full read-only input/guards before calls
        byte[] exact = src.ToArray();
        w.Bytes(XxHash3.Hash(exact, hashSeed));
        w.Bytes(XxHash3.Hash(src, hashSeed));
        // These distinct overloads promise default seed zero, independent of hashSeed.
        w.Bytes(XxHash3.Hash(exact)); w.Bytes(XxHash3.Hash(src));
        byte[] dst = Destination(ref r, out int dOff, out int dLen, true);
        w.Int(XxHash3.Hash(src, dst.AsSpan(dOff, dLen), hashSeed)); w.Bytes(dst);
        dst = Destination(ref r, out dOff, out dLen, true);
        w.Int(XxHash3.Hash(src, dst.AsSpan(dOff, dLen))); w.Bytes(dst);
        dst = Destination(ref r, out dOff, out dLen, true);
        w.Bool(XxHash3.TryHash(src, dst.AsSpan(dOff, dLen), out int written, hashSeed));
        w.Int(written); w.Bytes(dst);
        dst = Destination(ref r, out dOff, out dLen, true);
        w.Bool(XxHash3.TryHash(src, dst.AsSpan(dOff, dLen), out written)); w.Int(written); w.Bytes(dst);
        dst = Destination(ref r, out dOff, out dLen, false);
        w.Bool(XxHash3.TryHash(src, dst.AsSpan(dOff, dLen), out written)); w.Int(written); w.Bytes(dst);
        // Documented errors are observations; exact message/parameter text is excluded.
        byte[] shortDst = Destination(ref r, out int shortOff, out int shortLen, false);
        Error(w, () => XxHash3.Hash(data.AsSpan(off, n), shortDst.AsSpan(shortOff, shortLen), hashSeed)); w.Bytes(shortDst);
        if (i % 8 == 0)
        {
            Error(w, () => XxHash3.Hash((byte[])null!));
            Error(w, () => XxHash3.Hash((byte[])null!, hashSeed));
        }
        w.Bytes(SHA256.HashData(exact));
        var x = new XxHash3(hashSeed);
        Observe(x, w, ref r);
        x.Append(ReadOnlySpan<byte>.Empty); x.Append(Array.Empty<byte>());
        int p = 0, chunks = 0;
        int split = Math.Min(n, r.Int(2050));
        if (split > 0) { x.Append(src[..split]); p = split; Observe(x, w, ref r); }
        while (p < n)
        {
            int c;
            if (chunks < 8 && i % 3 != 0) c = Math.Max(1, Edges[r.Int(Edges.Length - 3)]);
            else if (i % 4 == 0) c = n - p;
            else c = 1 + r.Int(n > (1 << 20) ? 1 << 20 : 8192);
            c = Math.Min(c, n - p);
            if (chunks % 7 == 0 && c < 65536) x.Append(src.Slice(p, c).ToArray());
            else x.Append(src.Slice(p, c));
            p += c; chunks++;
            if (chunks == 1) Observe(x, w, ref r);
        }
        Observe(x, w, ref r);
        shortDst = Destination(ref r, out shortOff, out shortLen, false);
        Error(w, () => x.GetCurrentHash(shortDst.AsSpan(shortOff, shortLen))); w.Bytes(shortDst);
        w.Bool(x.TryGetHashAndReset(shortDst.AsSpan(shortOff, shortLen), out written));
        w.Int(written); w.Bytes(shortDst); Observe(x, w, ref r);
        Error(w, () => x.GetHashAndReset(shortDst.AsSpan(shortOff, shortLen))); w.Bytes(shortDst);
        Observe(x, w, ref r);
        if (i % 8 == 0)
        {
            Error(w, () => x.Append((byte[])null!));
            Error(w, () => x.Append((Stream)null!));
            Error(w, () => x.AppendAsync(null!).GetAwaiter().GetResult());
            Observe(x, w, ref r);
        }
        dst = Destination(ref r, out dOff, out dLen, true);
        switch (i % 3)
        {
            case 0: w.Bytes(x.GetHashAndReset()); break;
            case 1: w.Int(x.GetHashAndReset(dst.AsSpan(dOff, dLen))); w.Bytes(dst); break;
            default:
                w.Bool(x.TryGetHashAndReset(dst.AsSpan(dOff, dLen), out written)); w.Int(written); w.Bytes(dst); break;
        }
        Observe(x, w, ref r);
        // Reuse after reset, then explicit reset discards a different prefix.
        byte[] tail = new byte[1 + r.Int(8192)]; Fill(tail, ref r, 0);
        x.Append(tail); Observe(x, w, ref r);
        x.Reset(); Observe(x, w, ref r);
        x.Append(tail.AsSpan(r.Int(tail.Length))); w.Bytes(x.GetHashAndReset()); Observe(x, w, ref r);
        var zero = new XxHash3(); zero.Append(exact); w.Bytes(zero.GetHashAndReset()); w.Bytes(zero.GetCurrentHash());
        // Stream origins and initial positions exercise remaining bytes and varied short reads.
        int pos = r.Int(Math.Min(n, 1024) + 1);
        using (var stream = new ShortReadStream(data, off, n, 1 + r.Int(n > 65536 ? 4096 : 257)))
        {
            x.Append(src[..pos]); stream.Position = pos;
            x.Append(stream); w.Int(stream.Position); Observe(x, w, ref r); x.Reset();
        }
        using (var stream = new ShortReadStream(data, off, n, 1 + r.Int(n > 65536 ? 4096 : 257)))
        {
            x.Append(src[..pos]); stream.Position = pos;
            x.AppendAsync(stream, i % 2 == 0 ? default : new CancellationToken(false)).GetAwaiter().GetResult();
            w.Int(stream.Position); Observe(x, w, ref r); w.Bytes(x.GetHashAndReset()); Observe(x, w, ref r);
        }
        w.Bytes(SHA256.HashData(data)); w.Bytes(SHA256.HashData(exact)); w.Bytes(tail);
        // Deliberate caller mutation between completed calls is valid: later calls see the new bytes.
        if (n > 0)
        {
            int at = r.Int(n); data[off + at] ^= (byte)(1 + r.Int(255));
            w.Bytes(XxHash3.Hash(data.AsSpan(off, n), hashSeed));
            x.Append(data.AsSpan(off, n)); w.Bytes(x.GetHashAndReset());
            w.Bytes(SHA256.HashData(data));
        }
        return w.Finish();
    }
    static readonly object Gate = new();
    static void Emit(int i, string st, string h) => Console.WriteLine($"{{\"i\":{i},\"st\":\"{st}\",\"h\":\"{h}\"}}");
    static string TypeHash(string name) => Convert.ToHexString(SHA256.HashData(Encoding.UTF8.GetBytes(name))).ToLowerInvariant()[..16];
    static int Main(string[] args)
    {
        ulong seed = ulong.Parse(Environment.GetEnvironmentVariable("CPB_SEED") ?? "1");
        int start = int.Parse(args[0]), end = int.Parse(args[1]);
        double limit = double.Parse(Environment.GetEnvironmentVariable("CPB_CASE_TIMEOUT_S") ?? "30", System.Globalization.CultureInfo.InvariantCulture);
        for (int i = start; i < end; i++)
        {
            int index = i;
            bool done = false;
            using var timer = new Timer(_ =>
            {
                lock (Gate)
                {
                    if (done) return;
                    Emit(index, "timeout", TypeHash("Timeout")); Console.Out.Flush(); Environment.Exit(0);
                }
            }, null, TimeSpan.FromSeconds(limit), Timeout.InfiniteTimeSpan);
            string status = "ok", h;
            try { h = Case(seed, i); }
            catch (OutOfMemoryException ex) { status = "resource"; h = TypeHash(ex.GetType().FullName!); }
            catch (Exception ex) { status = "uncaught"; h = TypeHash(ex.GetType().FullName!); }
            lock (Gate) { done = true; Emit(i, status, h); }
        }
        return 0;
    }
}
