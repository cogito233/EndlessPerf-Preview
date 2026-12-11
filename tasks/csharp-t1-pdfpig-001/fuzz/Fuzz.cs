using System;
using System.Buffers.Binary;
using System.Collections.Generic;
using System.Globalization;
using System.IO;
using System.Security.Cryptography;
using System.Text;
using System.Threading;
using UglyToad.PdfPig.Filters;
using UglyToad.PdfPig.Tokens;

static class Fuzz
{
    sealed record TestInput(byte[] Encoded, DictionaryToken Dictionary, int Index, byte[] Plain);
    sealed class Canonical : IDisposable
    {
        readonly IncrementalHash hash = IncrementalHash.CreateHash(HashAlgorithmName.SHA256);
        public void Number(int n) { Span<byte> b = stackalloc byte[4]; BinaryPrimitives.WriteInt32LittleEndian(b, n); hash.AppendData(b); }
        public void Bytes(ReadOnlySpan<byte> b) { Number(b.Length); hash.AppendData(b); }
        public void Text(string s) => Bytes(Encoding.UTF8.GetBytes(s));
        public string Finish() => Convert.ToHexString(hash.GetHashAndReset()).ToLowerInvariant().Substring(0, 16);
        public void Dispose() => hash.Dispose();
    }
    static (DictionaryToken, int) Dict(SeededRandom r, bool early, int predictor, int colors, int bpc, int columns)
    {
        var p = new Dictionary<NameToken, IToken>();
        if (!early || r.Next(2) == 0) p[NameToken.EarlyChange] = new NumericToken(early ? 1 : 0);
        if (predictor != -1) p[NameToken.Predictor] = new NumericToken(predictor);
        if (colors != 1 || r.Next(2) == 0) p[NameToken.Colors] = new NumericToken(colors);
        if (bpc != 8 || r.Next(2) == 0) p[NameToken.BitsPerComponent] = new NumericToken(bpc);
        if (columns != 1 || r.Next(2) == 0) p[NameToken.Columns] = new NumericToken(columns);
        var parms = new DictionaryToken(p);
        bool abbreviated = r.Next(2) == 0;
        var filterKey = abbreviated ? NameToken.F : NameToken.Filter;
        var parmKey = abbreviated ? NameToken.Dp : NameToken.DecodeParms;
        var name = abbreviated ? NameToken.LzwDecodeAbbreviation : NameToken.LzwDecode;
        var d = new Dictionary<NameToken, IToken>();
        int index = 0;
        if (r.Next(3) == 0)
        {
            index = r.Next(3);
            IToken[] filters = new IToken[index + 1], parameters = new IToken[index + 1];
            for (int k = 0; k < index; k++) { filters[k] = NameToken.FlateDecode; parameters[k] = NullToken.Instance; }
            filters[index] = name; parameters[index] = parms;
            d[filterKey] = new ArrayToken(filters); d[parmKey] = new ArrayToken(parameters);
        }
        else
        {
            d[filterKey] = name;
            if (p.Count != 0) d[parmKey] = parms;
        }
        return (new DictionaryToken(d), index);
    }
    static TestInput Make(SeededRandom r, int i, int call)
    {
        int kind = call == 0 ? i % 20 : r.Next(8);
        bool early = r.Next(2) == 0;
        int predictor = r.Next(2) == 0 ? -1 : 1, colors = 1, bpc = 8, columns = 1;
        byte[] data, plain;
        bool literals = false;
        int[] resetChoices = { 0, -1, 1, 7, 253, 254, 255, 766, 1790, 3838 };
        int clearEvery = resetChoices[r.Next(resetChoices.Length)];
        if (kind >= 10 && kind <= 18)
        {
            int[] predictors = { 2, 10, 11, 12, 13, 14, 15, 2, 15 };
            predictor = predictors[kind - 10];
            int[] depths = { 1, 2, 4, 8, 16 }, components = { 1, 2, 3, 4, 7, 16, 32 };
            bpc = depths[r.Next(depths.Length)]; colors = components[r.Next(components.Length)];
            columns = 1 + r.Next(128);
            if (predictor == 2 && bpc < 8) columns = ((columns + 7) / 8) * 8;
            int rows = 1 + r.Next(30);
            if (i % 37 == 0) { columns = 800; rows = Math.Max(1, 1_500_000 / ((columns * colors * bpc + 7) / 8)); }
            (plain, data) = Codec.Image(r, colors, bpc, columns, rows, predictor);
        }
        else
        {
            int n;
            if (kind == 0) n = r.Next(33);
            else if (kind <= 3)
            {
                int[] lengths = { 0, 1, 2, 7, 8, 15, 16, 17, 252, 253, 254, 255, 256, 764, 765, 766, 1788, 1789, 1790, 3837, 3838, 4096, 8192 };
                n = lengths[r.Next(lengths.Length)]; literals = true;
            }
            else if (kind == 8 || kind == 9) { n = 1_200_000 + r.Next(600_001); clearEvery = r.Next(2) == 0 ? 0 : -1; }
            else n = 1 + r.Next(80_000);
            int mode = kind == 8 ? 1 + r.Next(2) : kind == 9 ? 0 : kind == 7 ? 3 : r.Next(8);
            plain = data = Codec.Data(r, n, mode);
        }
        var (dict, index) = Dict(r, early, predictor, colors, bpc, columns);
        byte[] encoded = Codec.Encode(data, early, clearEvery, literals);
        if (Environment.GetEnvironmentVariable("CPB_FUZZ_DETAIL") == "1")
            Console.Error.WriteLine($"i={i} call={call} plain={plain.Length} encoded={encoded.Length} early={early} predictor={predictor} colors={colors} bpc={bpc} columns={columns} clearEvery={clearEvery} literals={literals}");
        return new TestInput(encoded, dict, index, plain);
    }
    static string Run(int i)
    {
        var r = new SeededRandom(unchecked((ulong)(uint)i * 0xd1342543de82ef95UL));
        using var hash = new Canonical();
        IFilter filter = new LzwFilter();
        hash.Number(filter.IsSupported ? 1 : 0);
        var held = new List<Memory<byte>>();
        int calls = i % 20 == 19 ? 4 : 2;
        for (int j = 0; j < calls; j++)
        {
            var input = Make(r, i, j);
            int offset = r.Next(17), suffix = r.Next(17);
            byte[] storage = new byte[offset + input.Encoded.Length + suffix];
            r.NextBytes(storage); input.Encoded.CopyTo(storage, offset);
            var output = filter.Decode(storage.AsMemory(offset, input.Encoded.Length), input.Dictionary, DefaultFilterProvider.Instance, input.Index);
            hash.Bytes(output.Span);
            held.Add(output);
            if (Environment.GetEnvironmentVariable("CPB_FUZZ_VALIDATE") == "1" && !output.Span.SequenceEqual(input.Plain))
                throw new InvalidDataException("Independent encoder round-trip failed");
        }
        // Retained results must still contain their decoded bytes after subsequent calls on the same filter.
        foreach (var output in held) hash.Bytes(output.Span);
        hash.Number(filter.IsSupported ? 1 : 0);
        if (i % 32 == 0)
        {
            void Error(DictionaryToken dict, int index)
            {
                try { var output = filter.Decode(new byte[] { 128, 64, 64 }, dict, DefaultFilterProvider.Instance, index); hash.Text("returned"); hash.Bytes(output.Span); }
                catch (Exception e) { hash.Text(e.GetType().FullName); }
            }
            Error(null, 0);
            Error(new DictionaryToken(new Dictionary<NameToken, IToken>()), -1);
        }
        return hash.Finish();
    }
    static string ErrorHash(string type) => Convert.ToHexString(SHA256.HashData(Encoding.UTF8.GetBytes(type))).ToLowerInvariant().Substring(0, 16);
    public static int Main(string[] args)
    {
        CultureInfo.DefaultThreadCurrentCulture = CultureInfo.InvariantCulture;
        int start = int.Parse(args[0]), end = int.Parse(args[1]);
        double limit = double.Parse(Environment.GetEnvironmentVariable("CPB_CASE_TIMEOUT_S") ?? "30", CultureInfo.InvariantCulture);
        for (int i = start; i < end; i++)
        {
            int ci = i;
            string status = "ok", hex = null;
            var worker = new Thread(() =>
            {
                try { hex = Run(ci); }
                catch (OutOfMemoryException e) { status = "resource"; hex = ErrorHash(e.GetType().FullName); }
                catch (Exception e) { status = "uncaught"; hex = ErrorHash(e.GetType().FullName); if (Environment.GetEnvironmentVariable("CPB_FUZZ_DETAIL") == "1") Console.Error.WriteLine(e); }
            }, 8 * 1024 * 1024) { IsBackground = true };
            worker.Start();
            if (!worker.Join(TimeSpan.FromSeconds(limit)))
            {
                Console.WriteLine("{\"i\":" + i + ",\"st\":\"timeout\",\"h\":\"" + ErrorHash("timeout") + "\"}");
                Console.Out.Flush(); Environment.Exit(3);
            }
            Console.WriteLine("{\"i\":" + i + ",\"st\":\"" + status + "\",\"h\":\"" + hex + "\"}");
        }
        return 0;
    }
}
