import java.io.*;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.util.*;
import java.util.concurrent.*;
import org.apache.commons.compress.compressors.lz4.*;
import org.apache.commons.compress.compressors.lz77support.Parameters;

/** Differential contract generator. No expected compressed bytes or reference implementation. */
public class Fuzz {
    static final long SEED = Long.parseLong(System.getenv().getOrDefault("CPB_SEED", "1"));
    static final int[] EDGES = {1,2,3,4,5,7,8,11,12,13,14,15,16,17,18,19,20,31,32,63,
        127,128,254,255,256,269,270,271,273,274,275,511,512,1023,4095,4096,
        65520,65534,65535,65536,65537,65548,131071,131072,262143,262144,262145};
    static long mix(long x) {
        x = (x ^ (x >>> 30)) * 0xbf58476d1ce4e5b9L;
        x = (x ^ (x >>> 27)) * 0x94d049bb133111ebL;
        return x ^ (x >>> 31);
    }
    static int choose(Random r, int... values) { return values[r.nextInt(values.length)]; }
    static void bytes(DataOutputStream out, byte[] b) throws IOException {
        out.writeInt(b.length); out.write(b);
    }
    static byte[] content(Random r, int n, int kind) {
        byte[] b = new byte[n];
        String alphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789";
        switch (kind) {
        case 0: r.nextBytes(b); break;
        case 1: for (int j=0;j<n;j++) b[j]=(byte)alphabet.charAt(r.nextInt(alphabet.length())); break;
        case 2: {
            byte[] raw = new byte[n*3/4+16]; r.nextBytes(raw);
            b = Arrays.copyOf(Base64.getMimeEncoder().encode(raw), n); break;
        }
        case 3: {
            StringBuilder s = new StringBuilder(n+512);
            while (s.length()<n) {
                byte[] raw = new byte[8+r.nextInt(160)]; r.nextBytes(raw);
                s.append("{\"id\":").append(r.nextInt(1000000000)).append(",\"data\":\"")
                    .append(Base64.getEncoder().encodeToString(raw)).append("\"}\n");
            }
            b=Arrays.copyOf(s.toString().getBytes(StandardCharsets.UTF_8),n); break;
        }
        case 4: {
            int k=choose(r,1,2,3,4,8,16);
            byte[] alphabetBytes=new byte[k]; r.nextBytes(alphabetBytes);
            for(int j=0;j<n;j++) b[j]=alphabetBytes[r.nextInt(k)]; break;
        }
        case 5: {
            byte[] pattern=new byte[1+r.nextInt(Math.max(1,Math.min(n,4096)))]; r.nextBytes(pattern);
            for(int j=0;j<n;j++) b[j]=pattern[j%pattern.length]; break;
        }
        default: {
            // Random islands interspersed with copies at many legal match offsets.
            r.nextBytes(b);
            for(int j=1;j<n;) {
                int len=Math.min(n-j,1+r.nextInt(1024));
                if(r.nextBoolean()) {
                    int offset=1+r.nextInt(Math.min(j,65535));
                    for(int k=0;k<len;k++) b[j+k]=b[j+k-offset];
                }
                j+=len;
            }
        }
        }
        return b;
    }
    static Parameters parameters(Random r, int mode) {
        Parameters.Builder b=BlockLZ4CompressorOutputStream.createParameterBuilder();
        if(mode==1) b.tunedForSpeed();
        else if(mode==2) b.tunedForCompressionRatio();
        else if(mode>=3) {
            // Start from the format's builder and retain LZ4's minimum match of 4.
            int min=choose(r,4,4,5,8,12,16,32);
            int max=choose(r,0,min,min+1,64,255,4096,65535,65536);
            b.withMinBackReferenceLength(min).withMaxBackReferenceLength(max);
            b.withMaxLiteralLength(choose(r,-1,0,1,2,3,4,7,15,16,31,255,4096,65535,65536));
            b.withMaxOffset(choose(r,-1,0,1,2,4,31,255,4095,65535,65536));
            if(mode==3) b.tunedForSpeed();
            if(mode==4) b.tunedForCompressionRatio();
            b.withMaxNumberOfCandidates(choose(r,1,2,8,32,64,256,512,4096));
            b.withNiceBackReferenceLength(Math.max(min,choose(r,4,8,16,64,255,4096,65535)));
            b.withLazyMatching(r.nextBoolean());
            b.withLazyThreshold(Math.max(min,choose(r,4,8,16,64,255,4096,65535)));
        }
        return b.build();
    }
    static void recordParameters(DataOutputStream out, Parameters p) throws IOException {
        out.writeInt(p.getWindowSize()); out.writeInt(p.getMinBackReferenceLength());
        out.writeInt(p.getMaxBackReferenceLength()); out.writeInt(p.getMaxOffset());
        out.writeInt(p.getMaxLiteralLength()); out.writeInt(p.getMaxCandidates());
        out.writeInt(p.getNiceBackReferenceLength()); out.writeBoolean(p.getLazyMatching());
        out.writeInt(p.getLazyMatchingThreshold());
    }
    static class Sink extends ByteArrayOutputStream {
        boolean closed;
        @Override public void close() { closed=true; }
    }
    static void finish(OutputStream os) throws IOException {
        if(os instanceof BlockLZ4CompressorOutputStream) ((BlockLZ4CompressorOutputStream)os).finish();
        else ((FramedLZ4CompressorOutputStream)os).finish();
    }
    static void write(OutputStream os, byte[] data, Random r, int mode) throws IOException {
        if(mode==0) { os.write(data); return; }
        if(mode==1) { for(byte x:data) os.write((x&255) | (r.nextInt(3)-1)*256); return; }
        int off=0;
        while(off<data.length) {
            int limit=mode==2 ? 97 : mode==3 ? 65536 : 4096;
            int len=Math.min(data.length-off,1+r.nextInt(limit));
            if(r.nextInt(5)==0) os.write(data,off,0);
            if(mode==4) {
                int pad=1+r.nextInt(11);
                byte[] buf=new byte[len+2*pad]; r.nextBytes(buf);
                System.arraycopy(data,off,buf,pad,len); os.write(buf,pad,len);
            } else os.write(data,off,len);
            off+=len;
            if(r.nextInt(8)==0) os.flush();
        }
    }
    static byte[] decode(boolean framed, byte[] c, byte[] dictionary, Random r, int mode) throws IOException {
        InputStream in=framed ? new FramedLZ4CompressorInputStream(new ByteArrayInputStream(c))
            : new BlockLZ4CompressorInputStream(new ByteArrayInputStream(c));
        if(dictionary!=null) ((BlockLZ4CompressorInputStream)in).prefill(dictionary);
        ByteArrayOutputStream decoded=new ByteArrayOutputStream();
        if(mode==1) {
            int x; while((x=in.read())!=-1) decoded.write(x);
        } else {
            byte[] buf=new byte[choose(r,1,7,97,4096,65536)+10];
            int n;
            while((n=in.read(buf,5,buf.length-10))!=-1) if(n>0) decoded.write(buf,5,n);
        }
        if(in.read()!=-1) throw new AssertionError("EOF");
        in.close(); return decoded.toByteArray();
    }
    static byte[] frame(byte[] in, FramedLZ4CompressorOutputStream.Parameters p) throws IOException {
        ByteArrayOutputStream b=new ByteArrayOutputStream();
        try(FramedLZ4CompressorOutputStream os=new FramedLZ4CompressorOutputStream(b,p)) { os.write(in); }
        return b.toByteArray();
    }
    static void concatenated(DataOutputStream out, byte[] a, Random r,
            FramedLZ4CompressorOutputStream.Parameters p) throws Exception {
        byte[] second=content(r,1+r.nextInt(8192),r.nextInt(7));
        byte[] b=frame(second,p);
        bytes(out,b);
        ByteArrayOutputStream all=new ByteArrayOutputStream(); all.write(a); all.write(b);
        for(boolean join:new boolean[]{false,true}) {
            ByteArrayInputStream raw=new ByteArrayInputStream(all.toByteArray());
            FramedLZ4CompressorInputStream in=new FramedLZ4CompressorInputStream(raw,join);
            ByteArrayOutputStream decoded=new ByteArrayOutputStream();
            byte[] buf=new byte[1021]; int n;
            while((n=in.read(buf))!=-1) if(n>0) decoded.write(buf,0,n);
            bytes(out,decoded.toByteArray());
            out.writeInt(raw.available()); out.writeInt(in.read()); in.close();
        }
    }
    static void latePrefill(DataOutputStream out, Random r) throws Exception {
        Sink sink=new Sink();
        BlockLZ4CompressorOutputStream os=new BlockLZ4CompressorOutputStream(sink);
        byte[] data=content(r,32+r.nextInt(200),r.nextInt(7));
        os.write(data);
        try { os.prefill(new byte[]{1,2,3},0,3); out.writeUTF("returned"); }
        catch(IllegalStateException e) { out.writeUTF(e.getClass().getName()); }
        os.close(); bytes(out,sink.toByteArray());
    }
    static void ioFailure(DataOutputStream out, boolean framed, Random r) throws Exception {
        final boolean[] closed={false};
        OutputStream sink=new OutputStream() {
            boolean failing;
            @Override public void write(int b) throws IOException { if(failing) throw new IOException("test"); }
            @Override public void close() { closed[0]=true; }
            // Header construction may succeed, but all subsequent data output fails.
            @Override public void flush() throws IOException { failing=true; }
        };
        OutputStream os=framed ? new FramedLZ4CompressorOutputStream(sink)
            : new BlockLZ4CompressorOutputStream(sink);
        sink.flush();
        String failure="returned";
        try { os.write(content(r,1024,0)); finish(os); }
        catch(IOException e) { failure=e.getClass().getName(); }
        out.writeUTF(failure);
        try { os.close(); out.writeUTF("returned"); }
        catch(IOException e) { out.writeUTF(e.getClass().getName()); }
        out.writeBoolean(closed[0]);
    }
    static byte[] runCase(int i) throws Exception {
        Random r=new Random(mix(SEED + 0x9e3779b97f4a7c15L*(i+1L)));
        MessageDigest md=MessageDigest.getInstance("SHA-256");
        DataOutputStream out=new DataOutputStream(new DigestOutputStream(OutputStream.nullOutputStream(),md));
        out.writeInt(i);
        boolean framed=r.nextBoolean();
        int mode=r.nextInt(6), kind=r.nextInt(7), n;
        // Eight size buckets keep both short streaming cases and the statement's large regime.
        int bucket=i%16;
        if(bucket==0 || bucket==1) n=300000+r.nextInt(500001);
        else if(bucket<6) n=EDGES[r.nextInt(EDGES.length)];
        else if(bucket<12) n=1+r.nextInt(4096);
        else n=4096+r.nextInt(100001);
        if(i%256==255) {
            framed=true; kind=5; mode=r.nextInt(3);
            n=choose(r,1048576,4194304)+choose(r,-1,0,1,17);
        }
        if(framed && i%73==0) n=0;
        // Single-byte writes/reads are sampled at tiny sizes as well as larger boundaries.
        int writeMode=r.nextInt(5);
        if(writeMode==1 && n>131072) writeMode=3;
        int readMode=r.nextInt(4)==0 && n<131072 ? 1 : 0;
        Parameters p=parameters(r,mode);
        // Tiny literal chunks are valid but quadratically expensive in base on
        // incompressible megabyte inputs. Sample these settings on small streams.
        if(p.getMaxLiteralLength()<256 && n>4096) n=1+r.nextInt(4096);
        recordParameters(out,p);
        FramedLZ4CompressorOutputStream.BlockSize bs=
            FramedLZ4CompressorOutputStream.BlockSize.values()[r.nextInt(4)];
        FramedLZ4CompressorOutputStream.Parameters fp;
        int ctor=r.nextInt(5), flags=r.nextInt(8);
        if(ctor==0) fp=FramedLZ4CompressorOutputStream.Parameters.DEFAULT;
        else if(ctor==1) fp=new FramedLZ4CompressorOutputStream.Parameters(bs);
        else if(ctor==2) fp=new FramedLZ4CompressorOutputStream.Parameters(bs,p);
        else if(ctor==3) fp=new FramedLZ4CompressorOutputStream.Parameters(bs,(flags&1)!=0,(flags&2)!=0,(flags&4)!=0);
        else fp=new FramedLZ4CompressorOutputStream.Parameters(bs,(flags&1)!=0,(flags&2)!=0,(flags&4)!=0,p);
        if("1".equals(System.getenv("CPB_FUZZ_DESCRIBE"))) {
            System.err.printf(Locale.ROOT,
                "i=%d framed=%s n=%d kind=%d mode=%d write=%d block=%s ctor=%d flags=%d literal=%d maxMatch=%d offset=%d candidates=%d%n",
                i,framed,n,kind,mode,writeMode,bs,ctor,flags,p.getMaxLiteralLength(),
                p.getMaxBackReferenceLength(),p.getMaxOffset(),p.getMaxCandidates());
        }
        byte[] data=content(r,n,kind), dictionary=null;
        int preOffset=0;
        if(!framed && r.nextInt(4)==0) {
            int preLen=choose(r,1,3,4,12,255,4096,65535,65536,65553,70000);
            dictionary=content(r,preLen,kind);
            if(r.nextBoolean()) {
                int k=Math.min(data.length,Math.min(dictionary.length,8192));
                System.arraycopy(dictionary,dictionary.length-k,data,0,k);
            }
            preOffset=r.nextInt(9);
        }
        Sink sink=new Sink();
        OutputStream os;
        if(framed) os=ctor==0 ? new FramedLZ4CompressorOutputStream(sink)
            : new FramedLZ4CompressorOutputStream(sink,fp);
        else os=mode==0 && r.nextBoolean() ? new BlockLZ4CompressorOutputStream(sink)
            : new BlockLZ4CompressorOutputStream(sink,p);
        if(dictionary!=null) {
            byte[] padded=new byte[preOffset+dictionary.length+7]; r.nextBytes(padded);
            System.arraycopy(dictionary,0,padded,preOffset,dictionary.length);
            ((BlockLZ4CompressorOutputStream)os).prefill(padded,preOffset,dictionary.length);
        }
        write(os,data,r,writeMode);
        boolean explicit=r.nextBoolean();
        if(explicit) {
            finish(os);
            out.writeBoolean(sink.closed);
            byte[] first=sink.toByteArray();
            bytes(out,first);
            finish(os);
            out.writeBoolean(sink.closed);
            bytes(out,sink.toByteArray());
            out.writeBoolean(Arrays.equals(first,sink.toByteArray()));
        }
        os.close();
        out.writeBoolean(sink.closed);
        byte[] c=sink.toByteArray(); bytes(out,c);
        byte[] decoded=decode(framed,c,dictionary,r,readMode); bytes(out,decoded);
        out.writeBoolean(Arrays.equals(data,decoded));
        if(framed && i%19==0) concatenated(out,c,r,fp);
        if(i%23==0) latePrefill(out,r);
        if(i%29==0) ioFailure(out,framed,r);
        out.flush(); return md.digest();
    }
    static String hex(byte[] b) {
        StringBuilder s=new StringBuilder();
        for(int j=0;j<8;j++) s.append(String.format(Locale.ROOT,"%02x",b[j]&255));
        return s.toString();
    }
    static byte[] errorHash(String type) throws Exception {
        return MessageDigest.getInstance("SHA-256").digest(type.getBytes(StandardCharsets.UTF_8));
    }
    static void emit(int i,String st,byte[] h) {
        System.out.println("{\"i\":"+i+",\"st\":\""+st+"\",\"h\":\""+hex(h)+"\"}");
        System.out.flush();
    }
    public static void main(String[] args) throws Exception {
        int start=Integer.parseInt(args[0]),end=Integer.parseInt(args[1]);
        long timeout=Long.parseLong(System.getenv().getOrDefault("CPB_CASE_TIMEOUT_S","30"));
        ExecutorService executor=Executors.newSingleThreadExecutor(r -> {
            Thread t=new Thread(r,"case"); t.setDaemon(true); return t;
        });
        for(int i=start;i<end;i++) {
            final int id=i;
            Future<byte[]> f=executor.submit(() -> runCase(id));
            try { emit(i,"ok",f.get(timeout,TimeUnit.SECONDS)); }
            catch(TimeoutException e) {
                f.cancel(true); emit(i,"timeout",errorHash(e.getClass().getName()));
                System.exit(0); // Discard a possibly uninterruptible worker; harness resumes the next case.
            }
            catch(ExecutionException e) {
                Throwable c=e.getCause();
                if("1".equals(System.getenv("CPB_FUZZ_DESCRIBE"))) c.printStackTrace(System.err);
                boolean resource=c instanceof OutOfMemoryError || c instanceof StackOverflowError;
                emit(i,resource?"resource":"uncaught",errorHash(c.getClass().getName()));
                if(resource) System.exit(0);
            }
        }
        executor.shutdownNow();
    }
}
