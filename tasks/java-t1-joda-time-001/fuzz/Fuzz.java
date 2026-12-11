import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;
import java.util.concurrent.*;
import org.joda.time.*;
import org.joda.time.chrono.*;
import org.joda.time.tz.FixedDateTimeZone;

/** Differential generator derived from the public API and base documentation. */
public class Fuzz {
    static final long SEED = Long.parseLong(System.getenv().getOrDefault("CPB_SEED", "1"));
    static final long TIMEOUT = Long.parseLong(System.getenv().getOrDefault("CPB_CASE_TIMEOUT_S", "30"));
    static class API {
    static final List<String> IDS = new ArrayList<String>(DateTimeZone.getAvailableIDs());
    static { Collections.sort(IDS); }
    static final IslamicChronology.LeapYearPatternType[] LEAP = {
        IslamicChronology.LEAP_YEAR_15_BASED, IslamicChronology.LEAP_YEAR_16_BASED,
        IslamicChronology.LEAP_YEAR_INDIAN, IslamicChronology.LEAP_YEAR_HABASH_AL_HASIB
    };
    static final DateTimeFieldType[] FIELDS = {
        DateTimeFieldType.era(), DateTimeFieldType.centuryOfEra(), DateTimeFieldType.yearOfCentury(),
        DateTimeFieldType.yearOfEra(), DateTimeFieldType.year(), DateTimeFieldType.monthOfYear(),
        DateTimeFieldType.dayOfMonth(), DateTimeFieldType.dayOfYear(), DateTimeFieldType.dayOfWeek(),
        DateTimeFieldType.weekyear(), DateTimeFieldType.weekyearOfCentury(), DateTimeFieldType.weekOfWeekyear(),
        DateTimeFieldType.hourOfDay(), DateTimeFieldType.clockhourOfDay(), DateTimeFieldType.halfdayOfDay(),
        DateTimeFieldType.hourOfHalfday(), DateTimeFieldType.clockhourOfHalfday(),
        DateTimeFieldType.minuteOfHour(), DateTimeFieldType.minuteOfDay(),
        DateTimeFieldType.secondOfMinute(), DateTimeFieldType.secondOfDay(),
        DateTimeFieldType.millisOfSecond(), DateTimeFieldType.millisOfDay()
    };

    }

    // Canonical big-endian signed integers, length-prefixed UTF-8 strings.
    static class Canon {
        final MessageDigest md;
        final byte[] buffer = new byte[8192];
        int used;
        Canon() throws Exception { md = MessageDigest.getInstance("SHA-256"); }
        void byteValue(int x) {
            buffer[used++] = (byte)x;
            if (used == buffer.length) flush();
        }
        void flush() { md.update(buffer, 0, used); used = 0; }
        void number(long x) { for (int k = 7; k >= 0; k--) byteValue((int)(x >>> (k*8))); }
        void bool(boolean b) { byteValue(b ? 1 : 0); }
        void bytes(byte[] x) { number(x.length); for (byte b : x) byteValue(b); }
        void text(String x) { bytes(x.getBytes(StandardCharsets.UTF_8)); }
        byte[] finish() { flush(); return md.digest(); }
    }
    static String hex(byte[] b) {
        char[] digits = "0123456789abcdef".toCharArray();
        StringBuilder out = new StringBuilder(16);
        for (int k = 0; k < 8; k++) { out.append(digits[(b[k] & 255) >>> 4]); out.append(digits[b[k] & 15]); }
        return out.toString();
    }
    static String errorHash(Throwable e) throws Exception {
        Canon h = new Canon(); h.text(e.getClass().getName()); return hex(h.finish());
    }

    static Chronology explicit(int kind, DateTimeZone z, int p, Long cutover) {
        switch (kind) {
            case 0: return ISOChronology.getInstance(z);
            case 1: return GregorianChronology.getInstance(z, p + 1);
            case 2: return JulianChronology.getInstance(z, p + 1);
            case 3: return BuddhistChronology.getInstance(z);
            case 4: return CopticChronology.getInstance(z, p + 1);
            case 5: return EthiopicChronology.getInstance(z, p + 1);
            case 6: return IslamicChronology.getInstance(z, API.LEAP[p % 4]);
            default:
                if (p == 3) return GJChronology.getInstance(z, cutover == null ? null : new Instant(cutover));
                if (cutover != null && p % 3 == 0) return GJChronology.getInstance(z, cutover.longValue(), p + 1);
                return GJChronology.getInstance(z, cutover == null ? null : new Instant(cutover), p + 1);
        }
    }
    static Chronology basic(int kind, DateTimeZone z, int mode) {
        // Exercise no-argument, UTC and zone-only overloads as well as explicit parameters.
        switch (kind) {
            case 0: return mode == 2 ? ISOChronology.getInstance() : mode == 3 ? ISOChronology.getInstanceUTC() : ISOChronology.getInstance(z);
            case 1: return mode == 2 ? GregorianChronology.getInstance() : mode == 3 ? GregorianChronology.getInstanceUTC() : GregorianChronology.getInstance(z);
            case 2: return mode == 2 ? JulianChronology.getInstance() : mode == 3 ? JulianChronology.getInstanceUTC() : JulianChronology.getInstance(z);
            case 3: return mode == 2 ? BuddhistChronology.getInstance() : mode == 3 ? BuddhistChronology.getInstanceUTC() : BuddhistChronology.getInstance(z);
            case 4: return mode == 2 ? CopticChronology.getInstance() : mode == 3 ? CopticChronology.getInstanceUTC() : CopticChronology.getInstance(z);
            case 5: return mode == 2 ? EthiopicChronology.getInstance() : mode == 3 ? EthiopicChronology.getInstanceUTC() : EthiopicChronology.getInstance(z);
            case 6: return mode == 2 ? IslamicChronology.getInstance() : mode == 3 ? IslamicChronology.getInstanceUTC() : IslamicChronology.getInstance(z);
            default: return mode == 2 ? GJChronology.getInstance() : mode == 3 ? GJChronology.getInstanceUTC() : GJChronology.getInstance(z);
        }
    }
    static class Input {
        final int size, workers;
        final DateTimeZone[] zones;
        final byte[] kinds, params, modes, ops;
        final short[] zi;
        final long[][] millis;
        final Long cutover;
        final int days, months, years;
        Input(int index) {
            SplittableRandom r = new SplittableRandom(SEED ^ mix(index + 0x9e3779b97f4a7c15L));
            workers = index % 4 == 0 ? 1 : 4;
            int[] sizes = {1,2,7,32,128,512,2048,8192};
            size = index % 32 == 31 ? 150_000 : sizes[r.nextInt(sizes.length)];
            int[] counts = {1,2,6,32,150};
            zones = new DateTimeZone[counts[r.nextInt(counts.length)]];
            for (int k = 0; k < zones.length; k++) {
                if (k == 0 && index % 3 == 0) zones[k] = DateTimeZone.UTC;
                else if (index % 3 == 1 || r.nextInt(5) == 0) {
                    SplittableRandom zoneRandom = new SplittableRandom(SEED ^ mix((index % 16) * 151L + k));
                    int offset = zoneRandom.nextInt(-64_800_000, 64_800_001);
                    zones[k] = new FixedDateTimeZone("CPBFuzz/" + SEED + "/" + (index % 16) + "/" + k, null, offset, offset);
                } else if (r.nextInt(4) == 0) zones[k] = DateTimeZone.forOffsetMillis(new SplittableRandom(SEED ^ mix((index % 16) * 151L + k)).nextInt(-64_800_000,64_800_001));
                else zones[k] = DateTimeZone.forID(API.IDS.get(r.nextInt(API.IDS.size())));
            }
            cutover = index % 3 == 0 ? null : java.time.LocalDate.of(1200 + r.nextInt(801), 1 + r.nextInt(12), 1).toEpochDay() * 86_400_000L;
            days = r.nextInt(-40,41); months = r.nextInt(-12,13); years = r.nextInt(-4,5);
            kinds = new byte[size]; params = new byte[size]; modes = new byte[size]; ops = new byte[size];
            zi = new short[size]; millis = new long[workers][size];
            for (int j = 0; j < size; j++) {
                int kind = (j + index) % 8;
                kinds[j] = (byte)kind; params[j] = (byte)r.nextInt(7);
                modes[j] = (byte)r.nextInt(5); ops[j] = (byte)r.nextInt(6); zi[j] = (short)r.nextInt(zones.length);
                boolean historical = (kind < 3 || kind == 7) && r.nextInt(5) == 0;
                int year = historical ? r.nextInt(-4000,2401) : r.nextInt(1000,2401);
                int month = 1 + r.nextInt(12), day = 1 + r.nextInt(28);
                if (r.nextInt(5) == 0) { month = r.nextBoolean() ? 1 : 12; day = r.nextBoolean() ? 1 : 28; }
                // A fixed UTC Gregorian constructor makes input generation independent of tested calendar factories.
                long m = java.time.LocalDate.of(year, month, day).toEpochDay() * 86_400_000L;
                m += r.nextInt(86_400_000);
                if (j % 31 == 0 && (kind < 3 || kind == 7)) {
                    long[] boundaries = {-12219292800000L, 0, 951782400000L, 1451606400000L, 1585443600000L, 1603587600000L};
                    m = boundaries[r.nextInt(boundaries.length)] + r.nextInt(-172_800_000,172_800_001);
                }
                for (int t = 0; t < workers; t++) millis[t][j] = m + t * 997;
            }
        }
        Chronology get(int j) {
            int mode = modes[j]; DateTimeZone z = mode == 4 ? null : zones[zi[j]];
            if (mode == 0 || mode == 4) return explicit(kinds[j], z, params[j], cutover);
            return basic(kinds[j], z, mode);
        }
    }
    static long mix(long z) {
        z = (z ^ (z >>> 30)) * 0xbf58476d1ce4e5b9L;
        z = (z ^ (z >>> 27)) * 0x94d049bb133111ebL;
        return z ^ (z >>> 31);
    }

    static void parameters(Canon h, Chronology c) {
        if (c instanceof GregorianChronology) h.number(((GregorianChronology)c).getMinimumDaysInFirstWeek());
        else if (c instanceof JulianChronology) h.number(((JulianChronology)c).getMinimumDaysInFirstWeek());
        else if (c instanceof CopticChronology) h.number(((CopticChronology)c).getMinimumDaysInFirstWeek());
        else if (c instanceof EthiopicChronology) h.number(((EthiopicChronology)c).getMinimumDaysInFirstWeek());
        else if (c instanceof IslamicChronology) for (IslamicChronology.LeapYearPatternType p : API.LEAP) h.bool(((IslamicChronology)c).getLeapYearPatternType() == p);
        else if (c instanceof GJChronology) {
            h.number(((GJChronology)c).getMinimumDaysInFirstWeek());
            h.number(((GJChronology)c).getGregorianCutover().getMillis());
        }
    }
    static void fields(Canon h, Chronology c, long m) {
        // The declared Chronology interface promises these values, not its concrete wrapper type.
        h.text(c.getZone().getID()); h.number(c.getZone().getOffset(m));
        for (DateTimeFieldType f : API.FIELDS) h.number(f.getField(c).get(m));
    }
    static void dateTime(Canon h, DateTime d) { h.number(d.getMillis()); fields(h, d.getChronology(), d.getMillis()); }
    static void localDate(Canon h, LocalDate d) {
        h.number(d.getYear()); h.number(d.getMonthOfYear()); h.number(d.getDayOfMonth());
        h.number(d.getDayOfYear()); h.number(d.getDayOfWeek()); h.number(d.getWeekyear()); h.number(d.getWeekOfWeekyear());
        h.text(d.getChronology().getZone().getID());
    }
    static void extras(Canon h, Input in, int j, Chronology c, long m) {
        DateTimeZone target = (j & 3) == 0 ? null : in.zones[(in.zi[j] + 1) % in.zones.length];
        switch (in.ops[j]) {
            case 0: dateTime(h, new DateTime(m, target)); break;
            case 1: dateTime(h, new DateTime(m, (j & 7) == 0 ? (Chronology)null : c)); break;
            case 2:
                localDate(h, new LocalDate(m, (j & 7) == 0 ? (Chronology)null : c));
                localDate(h, new LocalDate(m, target)); break;
            case 3:
                DateTime d = new DateTime(m,c);
                dateTime(h, d.plusDays(in.days).plusMonths(in.months).plusYears(in.years));
                dateTime(h, d.withZone(target)); dateTime(h,d); break;
            case 4:
                LocalDate ld = new LocalDate(m,c);
                localDate(h,ld.plusDays(in.days).plusMonths(in.months).plusYears(in.years));
                localDate(h,ld); break;
            default: fields(h,c.withUTC(),m); fields(h,c.withZone(target),m); break;
        }
    }

    static byte[] runCase(int index) throws Throwable {
        final Input in = new Input(index);
        Canon out = new Canon();
        final int saved = Math.min(in.size,256);
        final Chronology[][] before = new Chronology[in.workers][saved];
        for (int phase = 0; phase < 2; phase++) {
            DateTimeZone.setDefault(in.zones[phase == 0 ? 0 : in.zones.length - 1]);
            final int count = phase == 0 ? in.size : Math.min(in.size,16);
            final byte[][] hashes = new byte[in.workers][];
            final Throwable[] errors = new Throwable[in.workers];
            final Chronology[][] got = new Chronology[in.workers][Math.min(count,saved)];
            final CyclicBarrier start = new CyclicBarrier(in.workers);
            Thread[] ts = new Thread[in.workers];
            for (int t = 0; t < ts.length; t++) {
                final int tid = t;
                ts[t] = new Thread(() -> {
                    try {
                        Canon h = new Canon(); start.await();
                        for (int i = 0; i < count; i++) {
                            int j = (i + tid * 17) % count;
                            Chronology c = in.get(j);
                            if (j < got[tid].length) got[tid][j] = c;
                            h.bool(c == in.get(j));
                            // Factory signatures return final public types with these accessors.
                            parameters(h,c);
                            long m = in.millis[tid][j]; fields(h,c,m);
                            if (count <= 128 || i % 64 == 0) extras(h,in,j,c,m);
                        }
                        hashes[tid] = h.finish();
                    } catch (Throwable e) { errors[tid] = e; }
                });
                ts[t].setDaemon(true); ts[t].start();
            }
            for (Thread t : ts) t.join();
            for (int t = 0; t < ts.length; t++) {
                if (errors[t] != null) throw errors[t];
                out.bytes(hashes[t]);
                for (int j = 0; j < got[t].length; j++) {
                    out.bool(got[t][j] == got[0][j]); out.bool(got[t][j] == in.get(j));
                    if (phase == 0) before[t][j] = got[t][j];
                }
            }
        }
        // Observe instances retained across other lookups and a completed default-zone change.
        for (int t = 0; t < in.workers; t++)
            for (int j = 0; j < saved; j++) {
                parameters(out,before[t][j]); fields(out,before[t][j],in.millis[t][j]);
            }
        for (int k = 0; k < 8; k++) {
            Chronology c = explicit(k,DateTimeZone.UTC,index % 7,in.cutover);
            int y = c.year().get(1_400_000_000_000L);
            out.number(c.getDateTimeMillis(y,1,1,43_200_000));
            // Documented invalid components: compare exception type, never message.
            try { out.number(c.getDateTimeMillis(y,0,1,0)); out.text("returned"); }
            catch (IllegalArgumentException e) { out.text(e.getClass().getName()); }
        }
        return out.finish();
    }
    static class Result {
        final String st,h;
        Result(String st,String h) { this.st=st; this.h=h; }
    }
    public static void main(String[] args) throws Exception {
        int start = Integer.parseInt(args[0]), end = Integer.parseInt(args[1]);
        ExecutorService executor = Executors.newSingleThreadExecutor(r -> { Thread t = new Thread(r); t.setDaemon(true); return t; });
        for (int i = start; i < end; i++) {
            final int index = i;
            Future<Result> f = executor.submit(() -> {
                try { return new Result("ok",hex(runCase(index))); }
                catch (OutOfMemoryError | StackOverflowError e) { return new Result("resource",errorHash(e)); }
                catch (Throwable e) { return new Result("uncaught",errorHash(e)); }
            });
            Result result;
            try { result = f.get(Math.max(1,TIMEOUT),TimeUnit.SECONDS); }
            catch (TimeoutException e) {
                f.cancel(true); result = new Result("timeout",errorHash(e));
                System.out.println("{\"i\":"+i+",\"st\":\""+result.st+"\",\"h\":\""+result.h+"\"}");
                System.out.flush(); System.exit(0); return;
            }
            System.out.println("{\"i\":"+i+",\"st\":\""+result.st+"\",\"h\":\""+result.h+"\"}");
            if (result.st.equals("resource")) { System.out.flush(); System.exit(0); }
        }
        executor.shutdownNow();
    }
}
