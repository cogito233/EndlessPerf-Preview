using System;
using System.Globalization;

// The entire runtime seed participates; no process entropy or clock.
sealed class SeededRandom : Random
{
    ulong state;
    public static readonly ulong Seed = ulong.Parse(Environment.GetEnvironmentVariable("CPB_SEED") ?? "1", CultureInfo.InvariantCulture);
    public SeededRandom(ulong salt) { state = Seed ^ salt; }
    ulong Word()
    {
        ulong z = (state += 0x9e3779b97f4a7c15UL);
        z = (z ^ (z >> 30)) * 0xbf58476d1ce4e5b9UL;
        z = (z ^ (z >> 27)) * 0x94d049bb133111ebUL;
        return z ^ (z >> 31);
    }
    public override int Next() => (int)(Word() % int.MaxValue);
    public override int Next(int maxValue) => maxValue == 0 ? 0 : (int)(Word() % (uint)maxValue);
    public override int Next(int minValue, int maxValue) => minValue + Next(maxValue - minValue);
    public override double NextDouble() => (Word() >> 11) * (1.0 / 9007199254740992.0);
    protected override double Sample() => NextDouble();
    public override void NextBytes(byte[] buffer) { for (int i = 0; i < buffer.Length; i++) buffer[i] = (byte)Word(); }
    public override void NextBytes(Span<byte> buffer) { for (int i = 0; i < buffer.Length; i++) buffer[i] = (byte)Word(); }
    public static SeededRandom Round(int round) => new SeededRandom(unchecked((ulong)(long)round * 0xd1342543de82ef95UL));
}
