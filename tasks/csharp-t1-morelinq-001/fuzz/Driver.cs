using System;
using System.Buffers.Binary;
using System.Collections;
using System.Collections.Generic;
using System.Globalization;
using System.Linq;
using System.Security.Cryptography;
using System.Threading;
using MoreLinq;

static class Program
{
    static int ActiveCase;
    static string HashError(string type) => Convert.ToHexString(SHA256.HashData(System.Text.Encoding.UTF8.GetBytes(type))).ToLowerInvariant()[..16];
    static void Emit(int i, string st, string h) => Console.WriteLine("{\"i\":" + i + ",\"st\":\"" + st + "\",\"h\":\"" + h + "\"}");
    static int Main(string[] args)
    {
        CultureInfo.CurrentCulture = CultureInfo.InvariantCulture;
        int start = int.Parse(args[0]), end = int.Parse(args[1]);
        ulong seed = ulong.Parse(Environment.GetEnvironmentVariable("CPB_SEED") ?? "1");
        double limit = double.Parse(Environment.GetEnvironmentVariable("CPB_CASE_TIMEOUT_S") ?? "30", CultureInfo.InvariantCulture);
        for (int i = start; i < end; i++)
        {
            ActiveCase = i;
            using var watchdog = new Timer(_ =>
            {
                Emit(ActiveCase, "timeout", HashError("timeout"));
                Environment.Exit(124);
            }, null, TimeSpan.FromSeconds(limit), Timeout.InfiniteTimeSpan);
            try
            {
                using var c = new Canon();
                RunCase(seed, i, c);
                Emit(i, "ok", c.Finish());
            }
            catch (OutOfMemoryException ex) { Emit(i, "resource", HashError(ex.GetType().FullName)); }
            catch (Exception ex) { Emit(i, "uncaught", HashError(ex.GetType().FullName)); }
        }
        return 0;
    }

    static void Validation(Canon c, int facade)
    {
        for (int v = 0; v < 3; v++)
        {
            try
            {
                IEnumerable<int> source = v == 1 ? new[] { 5 } : null;
                Func<int, bool, bool, int> f = v == 0 ? (x, _, _) => x : null;
                var q = facade == 0 ? MoreEnumerable.TagFirstLast(source, f)
                    : MoreLinq.Extensions.TagFirstLastExtension.TagFirstLast(source, f);
                c.Text("accepted");
                // Validate the call itself; never enumerate an invalid-input query.
                GC.KeepAlive(q);
            }
            catch (ArgumentNullException ex) { c.Text(ex.GetType().FullName); c.Text(ex.ParamName); }
            catch (Exception ex) { c.Text(ex.GetType().FullName); }
        }
    }

    static void RunCase(ulong seed, int i, Canon c)
    {
        var r = new Rng(seed ^ unchecked((ulong)(i + 1) * 0xd1342543de82ef95UL));
        Validation(c, i % 2);
        int n = (i % 12) switch
        {
            0 => 0, 1 => 1, 2 => 2, 3 => 3 + r.Int(4), 4 => 7 + r.Int(58),
            5 => 65 + r.Int(4032), 6 => 4096 + r.Int(28673),
            7 => 32768 + r.Int(32769), 8 => 1 + r.Int(7),
            9 => 1 + r.Int(257), 10 => 1 + r.Int(4096),
            _ => 2_400_000 + r.Int(1_600_001)
        };
        int shape = (i / 12 + r.Int(10)) % 10;
        int selector = r.Int(4);
        int type = (i / 12) % 5;
        c.Num((ulong)type);
        switch (type)
        {
            case 0:
            {
                var a = new int[n];
                for (int j = 0; j < n; j++) a[j] = j % 19 == 0 ? int.MinValue : j % 23 == 0 ? int.MaxValue : (int)r.Next();
                Exercise(a, shape, selector, ref r, c, (w, x) => w.Num(unchecked((ulong)x)));
                break;
            }
            case 1:
            {
                var a = new double[n];
                for (int j = 0; j < n; j++) a[j] = j % 17 == 0 ? -0.0 : ((long)r.Next() % 1_000_000_000) / 1024.0;
                Exercise(a, shape, selector, ref r, c, (w, x) => w.Num((ulong)BitConverter.DoubleToInt64Bits(x)));
                break;
            }
            case 2:
            {
                var pool = new string[64];
                for (int j = 1; j < pool.Length; j++)
                {
                    var chars = new char[r.Int(25)];
                    for (int k = 0; k < chars.Length; k++) chars[k] = (char)r.Int(65536);
                    pool[j] = new string(chars);
                }
                var a = new string[n];
                for (int j = 0; j < n; j++) a[j] = pool[r.Int(pool.Length)];
                Exercise(a, shape, selector, ref r, c, (w, x) => w.Text(x));
                break;
            }
            case 3:
            {
                var a = new int?[n];
                for (int j = 0; j < n; j++) a[j] = r.Int(4) == 0 ? null : (int)r.Next();
                Exercise(a, shape, selector, ref r, c, (w, x) => { w.Bool(x.HasValue); if (x.HasValue) w.Num(unchecked((ulong)x.Value)); });
                break;
            }
            default:
            {
                var pool = new Item[128];
                for (int j = 1; j < pool.Length; j++) pool[j] = new Item((int)r.Next(), new string((char)r.Int(65536), r.Int(12)));
                var a = new Item[n];
                for (int j = 0; j < n; j++) a[j] = pool[r.Int(pool.Length)];
                Exercise(a, shape, selector, ref r, c, (w, x) => { w.Bool(x != null); if (x != null) { w.Num(unchecked((ulong)x.Id)); w.Text(x.Text); } });
                break;
            }
        }
        // A deterministic unbounded iterator; the operation is a streaming prefix.
        int take = r.Int(65), reads = 0, disposed = 0;
        IEnumerable<int> Infinite()
        {
            try { for (int x = 0; ; x++) { reads++; yield return x; } }
            finally { disposed++; }
        }
        var infinite = Infinite().TagFirstLast((x, first, last) => (x, first, last));
        c.Bool(reads == 0);
        foreach (var (x, f, l) in infinite.Take(take)) { c.Num((ulong)x); c.Bool(f); c.Bool(l); }
        c.Bool(reads <= take + 1);
        c.Bool(take == 0 ? disposed == 0 : disposed > 0);
    }

    static IEnumerable<T> Shape<T>(T[] a, int shape) => shape switch
    {
        0 => a, 1 => a.ToList(), 2 => new HashSet<T>(a), 3 => Lazy(a),
        4 => new ListOnly<T>(a), 5 => new ReadOnlyOnly<T>(a),
        6 => new CollectionOnly<T>(a), 7 => new LinkedList<T>(a),
        8 => new Queue<T>(a), _ => new Plain<T>(a)
    };
    static IEnumerable<T> Lazy<T>(IEnumerable<T> a) { foreach (var x in a) yield return x; }

    static void Exercise<T>(T[] a, int shape, int selector, ref Rng r, Canon c, Action<Canon,T> write)
    {
        IEnumerable<T> source = Shape(a, shape);
        int calls = 0;
        long order = 0;
        Projected<T> Select(T x, bool f, bool l)
        {
            calls++;
            int flags = (f ? 1 : 0) | (l ? 2 : 0);
            return selector switch
            {
                0 => new Projected<T>(x, flags, null, 0),
                1 => new Projected<T>(x, flags, f && l ? "single" : f ? "[" : l ? "]" : ",", ++order),
                2 => null,
                _ => new Projected<T>(x, flags, null, (long)flags * 104729 + ++order)
            };
        }
        void Output(Projected<T> x)
        {
            c.Bool(x != null);
            if (x == null) return;
            write(c, x.Value); c.Num((ulong)x.Flags); c.Text(x.Text); c.Num((ulong)x.Number);
        }
        void Pass(IEnumerable<Projected<T>> sequence)
        {
            ulong count = 0;
            foreach (var x in sequence) { Output(x); count++; }
            c.Num(count); c.Num((ulong)calls);
        }
        var q = source.TagFirstLast(Select);
        c.Bool(calls == 0);
        Pass(q);
        Pass(q); // Same query, fresh source enumeration and selector effects.
        c.Num((ulong)q.Count());
        // Interleaved independent enumerators; each is disposed after a finite prefix.
        using (var e1 = q.GetEnumerator())
        using (var e2 = q.GetEnumerator())
        {
            for (int j = 0; j < 3; j++)
            {
                bool m = e1.MoveNext(); c.Bool(m); if (m) Output(e1.Current);
                if ((j & 1) == 0) { m = e2.MoveNext(); c.Bool(m); if (m) Output(e2.Current); }
            }
        }
        // Mutation between enumerations, plus mutation before first enumeration.
        // Keep this probe short even when the main source has millions of elements.
        var list = a.Take(8).ToList();
        var mutable = list.TagFirstLast(Select);
        list.Add(a.Length == 0 ? default : a[r.Int(a.Length)]);
        Pass(mutable);
        if (list.Count > 1) list.RemoveAt(r.Int(list.Count));
        list.Add(default);
        Pass(mutable);
        foreach (var (value, first, last) in list.TagFirstLast((x, f, l) => (x, f, l)))
        { write(c, value); c.Bool(first); c.Bool(last); }
        foreach (var value in list.TagFirstLast((x, f, l) => f && l ? -7 : f ? 3 : l ? 5 : 1))
            c.Num(unchecked((ulong)value));
        foreach (var text in list.TagFirstLast((x, f, l) => f && l ? null : f ? "first" : l ? "last" : "middle"))
            c.Text(text);

        int prefix = Math.Min(a.Length, r.Int(17));
        var tracked = new Tracked<T>(a);
        int selected = 0;
        var deferred = tracked.TagFirstLast((x, f, l) => { selected++; return new Projected<T>(x, (f ? 1 : 0) | (l ? 2 : 0), null, 0); });
        c.Bool(tracked.Opened == 0 && selected == 0);
        using (var e = deferred.GetEnumerator())
        {
            for (int j = 0; j < prefix; j++)
            {
                bool m = e.MoveNext(); c.Bool(m);
                if (m) Output(e.Current);
                c.Bool(tracked.Read <= j + 2); // Hash the upper-bound predicate only.
            }
        }
        c.Bool(tracked.Active == 0);
        c.Num((ulong)selected);
        // Full completion and empty-source disposal, without hashing internal event counts.
        var small = new Tracked<T>(a.Take(8).ToArray());
        Pass(small.TagFirstLast(Select));
        c.Bool(small.Active == 0);
    }
}

sealed record Item(int Id, string Text);
sealed record Projected<T>(T Value, int Flags, string Text, long Number);

sealed class Canon : IDisposable
{
    readonly IncrementalHash hash = IncrementalHash.CreateHash(HashAlgorithmName.SHA256);
    readonly byte[] buffer = new byte[65536];
    int used;
    public void Num(ulong value)
    {
        if (used > buffer.Length - 8) Flush();
        BinaryPrimitives.WriteUInt64LittleEndian(buffer.AsSpan(used), value); used += 8;
    }
    public void Bool(bool x) => Num(x ? 1UL : 0UL);
    public void Text(string x)
    {
        if (x == null) { Num(ulong.MaxValue); return; }
        Num((ulong)x.Length);
        foreach (char ch in x) Num(ch);
    }
    void Flush() { hash.AppendData(buffer, 0, used); used = 0; }
    public string Finish() { Flush(); return Convert.ToHexString(hash.GetHashAndReset()).ToLowerInvariant()[..16]; }
    public void Dispose() => hash.Dispose();
}

struct Rng
{
    ulong state;
    public Rng(ulong seed) { state = seed; }
    public ulong Next()
    {
        unchecked
        {
            ulong z = (state += 0x9e3779b97f4a7c15UL);
            z = (z ^ (z >> 30)) * 0xbf58476d1ce4e5b9UL;
            z = (z ^ (z >> 27)) * 0x94d049bb133111ebUL;
            return z ^ (z >> 31);
        }
    }
    public int Int(int n) => (int)(Next() % (uint)n);
}

sealed class Tracked<T> : IEnumerable<T>
{
    readonly T[] items;
    public int Opened, Active, Read;
    public Tracked(T[] items) { this.items = items; }
    public IEnumerator<T> GetEnumerator() { Opened++; Active++; return new Cursor(this); }
    IEnumerator IEnumerable.GetEnumerator() => GetEnumerator();
    sealed class Cursor : IEnumerator<T>
    {
        readonly Tracked<T> owner; int pos = -1; bool closed;
        public Cursor(Tracked<T> owner) { this.owner = owner; }
        public T Current => owner.items[pos];
        object IEnumerator.Current => Current;
        public bool MoveNext() { if (++pos >= owner.items.Length) return false; owner.Read++; return true; }
        public void Dispose() { if (!closed) { owner.Active--; closed = true; } }
        public void Reset() => throw new NotSupportedException();
    }
}
sealed class Plain<T> : IEnumerable<T>
{
    readonly T[] a;
    public Plain(T[] a) { this.a = a; }
    public IEnumerator<T> GetEnumerator() => ((IEnumerable<T>)a).GetEnumerator();
    IEnumerator IEnumerable.GetEnumerator() => GetEnumerator();
}
sealed class ReadOnlyOnly<T> : IReadOnlyList<T>
{
    readonly T[] a;
    public ReadOnlyOnly(T[] a) { this.a = a; }
    public T this[int i] => a[i]; public int Count => a.Length;
    public IEnumerator<T> GetEnumerator() => ((IEnumerable<T>)a).GetEnumerator();
    IEnumerator IEnumerable.GetEnumerator() => GetEnumerator();
}
sealed class CollectionOnly<T> : ICollection<T>
{
    readonly List<T> a;
    public CollectionOnly(IEnumerable<T> a) { this.a = a.ToList(); }
    public int Count => a.Count; public bool IsReadOnly => false;
    public void Add(T x) => a.Add(x); public void Clear() => a.Clear();
    public bool Remove(T x) => a.Remove(x); public bool Contains(T x) => a.Contains(x);
    public void CopyTo(T[] dst, int i) => a.CopyTo(dst, i);
    public IEnumerator<T> GetEnumerator() => a.GetEnumerator();
    IEnumerator IEnumerable.GetEnumerator() => GetEnumerator();
}
sealed class ListOnly<T> : IList<T>
{
    readonly List<T> a;
    public ListOnly(IEnumerable<T> a) { this.a = a.ToList(); }
    public T this[int i] { get => a[i]; set => a[i] = value; }
    public int Count => a.Count; public bool IsReadOnly => false;
    public void Add(T x) => a.Add(x); public void Clear() => a.Clear(); public bool Remove(T x) => a.Remove(x);
    public bool Contains(T x) => a.Contains(x); public int IndexOf(T x) => a.IndexOf(x);
    public void Insert(int i, T x) => a.Insert(i, x); public void RemoveAt(int i) => a.RemoveAt(i);
    public void CopyTo(T[] dst, int i) => a.CopyTo(dst, i);
    public IEnumerator<T> GetEnumerator() => a.GetEnumerator();
    IEnumerator IEnumerable.GetEnumerator() => GetEnumerator();
}
