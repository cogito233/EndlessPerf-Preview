import java.io.*;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;
import java.util.concurrent.*;
import org.apache.commons.codec.CodecPolicy;
import org.apache.commons.codec.binary.Base58;
import org.apache.commons.codec.binary.Base58InputStream;
import org.apache.commons.codec.binary.Base58OutputStream;

/** Contract differential driver. No expected results or reference implementation data. */
public final class Fuzz {
    static final byte[] BITCOIN = "123456789ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnopqrstuvwxyz"
            .getBytes(StandardCharsets.US_ASCII);
    static final int[] BOUNDARIES = {0,1,2,3,4,5,7,8,9,15,16,17,31,32,33,63,64,65,
            127,128,129,255,256,257,511,512,513,1023,1024,1025,2047,2048,2049,
            4095,4096,4097,8191,8192,8193,9215,9216};
    static final long SEED = Long.parseLong(System.getenv().getOrDefault("CPB_SEED", "1"));
    static final long TIMEOUT_MS = 1000L * Long.parseLong(
            System.getenv().getOrDefault("CPB_CASE_TIMEOUT_S", "30"));

    static long mix(long z) {
        z = (z ^ (z >>> 30)) * 0xbf58476d1ce4e5b9L;
        z = (z ^ (z >>> 27)) * 0x94d049bb133111ebL;
        return z ^ (z >>> 31);
    }

    static final class Transcript {
        final MessageDigest md;
        Transcript() throws Exception { md = MessageDigest.getInstance("SHA-256"); }
        void integer(int x) {
            md.update((byte)(x >>> 24)); md.update((byte)(x >>> 16));
            md.update((byte)(x >>> 8)); md.update((byte)x);
        }
        void bytes(byte[] b) {
            integer(b == null ? -1 : b.length);
            if (b != null) md.update(b);
        }
        void text(String s) { bytes(s == null ? null : s.getBytes(StandardCharsets.UTF_8)); }
        void bool(boolean b) { md.update((byte)(b ? 1 : 0)); }
        void value(Object v) {
            if (v == null) text("null");
            else if (v instanceof byte[]) { text("bytes"); bytes((byte[])v); }
            else if (v instanceof String) { text("string"); text((String)v); }
            else if (v instanceof Boolean) { text("boolean"); bool((Boolean)v); }
            else { throw new IllegalArgumentException("Unexpected driver result type"); }
        }
        String finish() { return hex16(md.digest()); }
    }

    @FunctionalInterface interface Operation { Object get() throws Exception; }

    // Documented rejections are observations within otherwise successful cases.
    // If a rejected operation instead returns, its complete return value is hashed.
    static void rejection(Transcript t, String tag, Operation op) throws Exception {
        t.text(tag);
        try { Object result = op.get(); t.text("returned"); t.value(result); }
        catch (Exception e) { t.text("exception"); t.text(e.getClass().getName()); }
    }

    static String hex16(byte[] h) {
        char[] digits = "0123456789abcdef".toCharArray(), out = new char[16];
        for (int j=0; j<8; j++) { out[2*j]=digits[(h[j] & 255) >>> 4]; out[2*j+1]=digits[h[j]&15]; }
        return new String(out);
    }

    static String classHash(String type) throws Exception {
        return hex16(MessageDigest.getInstance("SHA-256").digest(type.getBytes(StandardCharsets.UTF_8)));
    }

    static void shuffle(byte[] a, SplittableRandom r) {
        for (int j=a.length-1; j>0; j--) { int k=r.nextInt(j+1); byte b=a[j]; a[j]=a[k]; a[k]=b; }
    }

    static byte[] alphabet(SplittableRandom r, int kind) {
        if (kind < 2) {
            byte[] a=BITCOIN.clone(); if (kind==1) shuffle(a,r); return a;
        }
        int size = kind==2 ? 94 : kind==3 ? 128 : 256;
        int first = kind==2 ? 33 : 0;
        byte[] universe=new byte[size];
        for (int j=0; j<size; j++) universe[j]=(byte)(first+j);
        shuffle(universe,r);
        return Arrays.copyOf(universe,58);
    }

    static boolean ascii(byte[] a) {
        for (byte b:a) if ((b&255)>127) return false;
        return true;
    }

    static int length(SplittableRandom r, boolean large) {
        switch (r.nextInt(large ? 8 : 6)) {
            case 0: return r.nextInt(9);
            case 1: return BOUNDARIES[r.nextInt(large ? BOUNDARIES.length : 27)];
            case 2: return r.nextInt(16,256);
            case 3: return r.nextInt(300,701);
            case 4: return r.nextInt(701,2501);
            case 5: return large ? r.nextInt(3072,9217) : r.nextInt(65);
            case 6: return r.nextInt(8192,12801);
            default: return r.nextInt(2501,8193);
        }
    }

    static byte[] payload(SplittableRandom r, int n) {
        byte[] b=new byte[n];
        for (int j=0; j<n;) {
            long v=r.nextLong();
            for (int k=0; k<8 && j<n; k++,j++,v>>>=8) b[j]=(byte)v;
        }
        switch (r.nextInt(8)) {
            case 0: Arrays.fill(b,(byte)0); break;
            case 1: Arrays.fill(b,(byte)255); break;
            case 2: Arrays.fill(b,(byte)r.nextInt(256)); break;
            case 3:
                Arrays.fill(b,(byte)0);
                for (int j=0; j<Math.min(n,12); j++) b[r.nextInt(n)]=(byte)(1<<r.nextInt(8));
                break;
            case 4:
                int start=r.nextInt(256);
                for (int j=0; j<n; j++) b[j]=(byte)(j+start);
                break;
            case 5: for (int j=1; j<n; j+=2) b[j]=(byte)~b[j-1]; break;
            case 6: Arrays.fill(b,0,n==0 ? 0 : r.nextInt(n+1),(byte)0); break;
            case 7: if(n>0) Arrays.fill(b,r.nextInt(n),n,(byte)0); break;
            default: break;
        }
        return b;
    }

    static byte[] digits(SplittableRandom r, byte[] a, int n) {
        byte[] b=new byte[n];
        int pattern=r.nextInt(6), digit=r.nextInt(58);
        for (int j=0; j<n; j++) {
            int d=pattern==0 ? 0 : pattern==1 ? 57 : pattern==2 ? digit
                    : pattern==3 ? (digit+j)%58 : r.nextInt(58);
            b[j]=a[d];
        }
        if (n>0 && r.nextBoolean()) Arrays.fill(b,0,r.nextInt(n+1),a[0]);
        return b;
    }

    // Input construction is independent of the library under test.
    static byte[] encodeInput(byte[] b, byte[] a) {
        int zeros=0;
        while(zeros<b.length && b[zeros]==0) zeros++;
        BigInteger v=b.length==0 ? BigInteger.ZERO : new BigInteger(1,b);
        BigInteger base=BigInteger.valueOf(58);
        byte[] reversed=new byte[b.length*2+1]; int n=0;
        while(v.signum()!=0) {
            BigInteger[] qr=v.divideAndRemainder(base);
            reversed[n++]=a[qr[1].intValue()]; v=qr[0];
        }
        byte[] out=new byte[zeros+n];
        Arrays.fill(out,0,zeros,a[0]);
        for(int j=0; j<n; j++) out[zeros+j]=reversed[n-1-j];
        return out;
    }

    static void decode(Transcript t, Base58 c, byte[] b, int mode) throws Exception {
        t.text("decode"); t.integer(mode);
        switch(mode) {
            case 0: t.bytes(c.decode(b)); break;
            case 1: t.bytes(c.decode(new String(b,StandardCharsets.US_ASCII))); break;
            case 2: t.value(c.decode((Object)b)); break;
            default: t.value(c.decode((Object)new String(b,StandardCharsets.US_ASCII))); break;
        }
    }

    static byte invalid(SplittableRandom r, byte[] a, boolean asciiOnly) {
        boolean[] present=new boolean[256];
        for(byte b:a) present[b&255]=true;
        int b;
        do { b=r.nextInt(asciiOnly ? 128 : 256); } while(present[b]);
        return (byte)b;
    }

    static final class ShortInput extends ByteArrayInputStream {
        final SplittableRandom r;
        ShortInput(byte[] b,long seed) { super(b); r=new SplittableRandom(seed); }
        @Override public synchronized int read(byte[] b,int off,int len) {
            return super.read(b,off,Math.min(len,1+r.nextInt(1024)));
        }
    }

    static byte[] streamRead(Base58 c, byte[] data, boolean encode, boolean defaults,
                             SplittableRandom r) throws Exception {
        // Reading output cannot advance the parent case's input generator.
        SplittableRandom local=new SplittableRandom(r.nextLong());
        InputStream source=new ShortInput(data,local.nextLong());
        try (Base58InputStream in=defaults && !encode ? new Base58InputStream(source)
                : Base58InputStream.builder().setInputStream(source).setBaseNCodec(c).setEncode(encode).get()) {
            ByteArrayOutputStream out=new ByteArrayOutputStream();
            byte[] buffer=new byte[local.nextInt(8,2050)];
            while(true) {
                if(local.nextInt(5)==0) {
                    int b=in.read(); if(b<0) break; out.write(b);
                } else {
                    int n=in.read(buffer,1,buffer.length-2);
                    if(n<0) break;
                    out.write(buffer,1,n);
                }
            }
            return out.toByteArray();
        }
    }

    static byte[] streamWrite(Base58 c, byte[] data, boolean encode, boolean defaults,
                              SplittableRandom r) throws Exception {
        ByteArrayOutputStream out=new ByteArrayOutputStream();
        try(Base58OutputStream stream=defaults && encode ? new Base58OutputStream(out)
                : Base58OutputStream.builder().setOutputStream(out).setBaseNCodec(c).setEncode(encode).get()) {
            stream.write(data,0,0);
            for(int j=0; j<data.length;) {
                if(r.nextInt(5)==0) { stream.write(data[j]&255); j++; }
                else {
                    int n=Math.min(data.length-j,1+r.nextInt(1024));
                    // Vary valid source slice offsets as well as write chunk lengths.
                    byte[] slice=new byte[n+5]; System.arraycopy(data,j,slice,3,n);
                    stream.write(slice,3,n); j+=n;
                }
                if(r.nextInt(7)==0) stream.flush();
            }
            if(r.nextBoolean()) stream.eof();
        }
        return out.toByteArray();
    }

    static String runCase(int i) throws Exception {
        SplittableRandom r=new SplittableRandom(mix(SEED ^ mix(i+0x632be59bd9b4e019L)));
        Transcript t=new Transcript(); t.text("base58-contract-v1");
        byte[] a=alphabet(r,r.nextInt(5)); boolean isAscii=ascii(a);
        CodecPolicy policy=r.nextInt(3)==0 ? null : r.nextBoolean() ? CodecPolicy.STRICT : CodecPolicy.LENIENT;
        Base58.Builder builder=Base58.builder().setEncodeTable(a).setDecodingPolicy(policy);
        Base58 c=r.nextBoolean() ? builder.get() : new Base58(builder);
        t.text("policy"); t.bool(c.isStrictDecoding());

        for(int j=0; j<12; j++) {
            int n=j==0 ? length(r,true) : j==1 ? BOUNDARIES[i%BOUNDARIES.length] : length(r,false);
            byte[] b=j%3==1 ? encodeInput(payload(r,Math.min(n,9216)),a) : digits(r,a,n);
            int mode=isAscii ? r.nextInt(4) : 2*r.nextInt(2);
            decode(t,c,b,mode);
            t.text("membership"); t.bool(c.isInAlphabet(b,false)); t.bool(c.isInAlphabet(b,true));
            if(isAscii) t.bool(c.isInAlphabet(new String(b,StandardCharsets.US_ASCII)));
            if(j==0 && isAscii) for(int k=0; k<4; k++) decode(t,c,b,k);
            // A completed call may be followed by a call after changing caller-owned content.
            if(j==2 && b.length>0) { b[r.nextInt(b.length)]=a[r.nextInt(58)]; decode(t,c,b,mode); }
        }

        t.text("encode");
        byte[] raw=payload(r,Math.min(length(r,i%8==0),9216));
        t.bytes(c.encode(raw)); t.value(c.encode((Object)raw));
        t.text(c.encodeAsString(raw)); t.text(c.encodeToString(raw));
        int prefix=r.nextInt(9), suffix=r.nextInt(9);
        byte[] framed=payload(r,prefix+raw.length+suffix);
        System.arraycopy(raw,0,framed,prefix,raw.length);
        t.bytes(c.encode(framed,prefix,raw.length));
        t.text("typed-null-and-empty");
        t.bytes(c.decode((byte[])null)); t.bytes(c.decode((String)null));
        t.bytes(c.encode((byte[])null)); t.text(c.encodeAsString(null)); t.text(c.encodeToString(null));
        t.bytes(c.decode(new byte[0])); t.bytes(c.decode("")); t.bytes(c.encode(new byte[0]));
        rejection(t,"object-decode-null",()->c.decode((Object)null));
        rejection(t,"object-decode-type",()->c.decode(Integer.valueOf(r.nextInt())));
        rejection(t,"object-encode-type",()->c.encode((Object)"unsupported"));
        rejection(t,"object-encode-null",()->c.encode((Object)null));

        t.text("membership-universe");
        for(int b=0; b<256; b++) {
            byte[] one={(byte)b};
            t.bool(c.isInAlphabet(one,false)); t.bool(c.isInAlphabet(one,true));
        }
        t.bool(c.isInAlphabet(new byte[0],false));
        t.bool(c.isInAlphabet(" \t\n\r="));
        for(int j=0; j<4; j++) {
            byte[] bad=digits(r,a,1+r.nextInt(1024));
            int count=1+r.nextInt(4);
            for(int k=0; k<count; k++) bad[r.nextInt(bad.length)]=invalid(r,a,isAscii);
            rejection(t,"invalid-bytes",()->c.decode(bad));
            rejection(t,"invalid-object-bytes",()->c.decode((Object)bad));
            if(isAscii) {
                String s=new String(bad,StandardCharsets.US_ASCII);
                rejection(t,"invalid-string",()->c.decode(s));
                rejection(t,"invalid-object-string",()->c.decode((Object)s));
            }
        }

        byte[] wrongLength=new byte[r.nextBoolean() ? r.nextInt(58) : r.nextInt(59,80)];
        rejection(t,"table-length",()->Base58.builder().setEncodeTable(wrongLength).get().decode(""));
        byte[] duplicate=a.clone(); int index=r.nextInt(1,58); duplicate[index]=duplicate[0];
        rejection(t,"table-duplicate",()->Base58.builder().setEncodeTable(duplicate).get().decode(""));
        byte[] small=digits(r,a,r.nextInt(129));
        byte[] nextTable=alphabet(r,1);
        Base58 next=builder.setEncodeTable(nextTable).get();
        decode(t,c,small,0);
        decode(t,next,digits(r,nextTable,r.nextInt(129)),0);
        Base58 reset=builder.setEncodeTable((byte[])null).setDecodingPolicy(null).get();
        byte[] defaultDigits=digits(r,BITCOIN,r.nextInt(129));
        decode(t,reset,defaultDigits,0); decode(t,new Base58(),defaultDigits,0);
        decode(t,c,small,0); t.bool(reset.isStrictDecoding());

        if(isAscii && i%3==0) {
            boolean defaults=Arrays.equals(a,BITCOIN);
            byte[] enc=digits(r,a,length(r,i%9==0));
            byte[] binary=payload(r,Math.min(length(r,false),2048));
            t.text("stream-input-decode"); t.bytes(streamRead(c,enc,false,defaults,r));
            t.text("stream-output-decode"); t.bytes(streamWrite(c,enc,false,defaults,r));
            t.text("stream-input-encode"); t.bytes(streamRead(c,binary,true,defaults,r));
            t.text("stream-output-encode"); t.bytes(streamWrite(c,binary,true,defaults,r));
        }
        if(i%32==0) {
            List<FutureTask<byte[]>> tasks=new ArrayList<>();
            for(int j=0; j<3; j++) {
                byte[] b=digits(r,a,1+r.nextInt(1500));
                FutureTask<byte[]> task=new FutureTask<>(()->c.decode(b)); tasks.add(task);
                Thread thread=new Thread(task,"codec-reader"); thread.setDaemon(true); thread.start();
            }
            t.text("shared-codec");
            for(FutureTask<byte[]> task:tasks) {
                try { t.bytes(task.get()); }
                catch(ExecutionException e) {
                    Throwable x=e.getCause();
                    if(x instanceof Error) throw (Error)x;
                    if(x instanceof Exception) throw (Exception)x;
                    throw e;
                }
            }
        }
        return t.finish();
    }

    static final class Result { String st, h; }
    static void emit(PrintStream out,int i,String st,String h) {
        out.println("{\"i\":"+i+",\"st\":\""+st+"\",\"h\":\""+h+"\"}"); out.flush();
    }
    public static void main(String[] args) throws Exception {
        int start=Integer.parseInt(args[0]), end=Integer.parseInt(args[1]);
        PrintStream out=new PrintStream(new FileOutputStream(FileDescriptor.out),true,"UTF-8");
        for(int i=start; i<end; i++) {
            final int ci=i; Result result=new Result();
            Thread worker=new Thread(()-> {
                try { result.h=runCase(ci); result.st="ok"; }
                catch(OutOfMemoryError | StackOverflowError e) {
                    result.st="resource";
                    try { result.h=classHash(e.getClass().getName()); } catch(Exception ignored) {}
                } catch(Throwable e) {
                    result.st="uncaught";
                    try { result.h=classHash(e.getClass().getName()); } catch(Exception ignored) {}
                }
            },"fuzz-case");
            worker.setDaemon(true); worker.start(); worker.join(Math.max(1,TIMEOUT_MS));
            if(worker.isAlive()) {
                emit(out,i,"timeout",classHash("java.util.concurrent.TimeoutException"));
                Runtime.getRuntime().halt(124);
            }
            emit(out,i,result.st,result.h==null ? "0000000000000000" : result.h);
            if("resource".equals(result.st)) Runtime.getRuntime().halt(77);
        }
    }
}
