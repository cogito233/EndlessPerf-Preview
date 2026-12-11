import java.io.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;
import java.util.concurrent.*;
import kotlin.Unit;
import kotlin.jvm.internal.StringCompanionObject;
import kotlin.jvm.internal.LongCompanionObject;
import kotlin.jvm.internal.BooleanCompanionObject;
import kotlin.sequences.Sequence;
import kotlinx.serialization.KSerializer;
import kotlinx.serialization.SerializationException;
import kotlinx.serialization.builtins.BuiltinSerializersKt;
import kotlinx.serialization.json.*;
import kotlinx.serialization.json.io.IoStreamsKt;
import kotlinx.serialization.json.okio.OkioStreamsKt;
import okio.Okio;

/** Contract-derived differential generator. No output oracle or reference implementation data. */
public final class Fuzz {
    static final KSerializer<JsonElement> TREE = JsonElement.Companion.serializer();
    static final KSerializer<String> STRING = BuiltinSerializersKt.serializer(StringCompanionObject.INSTANCE);
    static final KSerializer<Long> LONG = BuiltinSerializersKt.serializer(LongCompanionObject.INSTANCE);
    static final KSerializer<Boolean> BOOL = BuiltinSerializersKt.serializer(BooleanCompanionObject.INSTANCE);
    static final KSerializer<List<String>> STRINGS = BuiltinSerializersKt.ListSerializer(STRING);
    static final KSerializer<List<Long>> LONGS = BuiltinSerializersKt.ListSerializer(LONG);
    static final KSerializer<Map<String,List<Long>>> MAP = BuiltinSerializersKt.MapSerializer(STRING, LONGS);
    static final String[] ATOMS = {"", "a", "quote\"slash\\", "\t\n\r\b\f\u0000", "éßñø", "Жщ", "漢字東京",
        "😃🚀", "\u007f\u0080\u07ff\u0800\ud7ff\ue000\uffff", "😀x𝄞", "line\u2028separator\u2029"};
    static final int[] SIZES = {0,1,2,7,31,127,128,129,1023,4095,4096,8187,8191,8192,8193,16379,16383,16384,16385,32767,32768,32769};
    static final int[][] BAD_UTF8 = {{0x80},{0xbf},{0xc0,0x80},{0xc1,0xbf},{0xe0,0x80,0x80},
        {0xed,0xa0,0x80},{0xed,0xbf,0xbf},{0xf0,0x80,0x80,0x80},{0xf4,0x90,0x80,0x80},
        {0xf5,0x80,0x80,0x80},{0xff},{0xfe},{0xc2},{0xe1,0x80},{0xf0,0x9f,0x98},
        {0xc2,0xc2,0xa2},{0xe2,0x82,0xc2,0xa2},{0xf0,0x9f,0x80,0xc2,0xa2}};

    static long mix(long z) {
        z = (z ^ (z >>> 30)) * 0xbf58476d1ce4e5b9L;
        z = (z ^ (z >>> 27)) * 0x94d049bb133111ebL;
        return z ^ (z >>> 31);
    }
    static Json config(int flags) {
        return JsonKt.Json(Json.Default, b -> {
            b.setLenient((flags & 1) != 0);
            b.setAllowTrailingComma((flags & 2) != 0);
            b.setAllowComments((flags & 4) != 0);
            return Unit.INSTANCE;
        });
    }

    /** Canonical output stream. Strings are UTF-16 units, not lossy UTF-8 conversions. */
    static final class Canon {
        final MessageDigest md;
        final byte[] buf = new byte[16384];
        int used;
        Canon() throws Exception { md = MessageDigest.getInstance("SHA-256"); }
        void octet(int x) { if (used == buf.length) flush(); buf[used++] = (byte)x; }
        void flush() { if (used != 0) { md.update(buf, 0, used); used = 0; } }
        void integer(int x) { for (int k=0;k<4;k++) { octet(x); x >>>= 8; } }
        void longValue(long x) { for (int k=0;k<8;k++) { octet((int)x); x >>>= 8; } }
        void string(String s) {
            integer(s.length());
            for (int k=0;k<s.length();k++) { int c=s.charAt(k); octet(c); octet(c>>>8); }
        }
        void value(Object x) {
            if (x == null) { octet(0); }
            else if (x instanceof JsonObject) {
                octet(1); JsonObject o=(JsonObject)x;
                String[] keys=o.keySet().toArray(new String[0]); Arrays.sort(keys); integer(keys.length);
                for (String key:keys) { string(key); value(o.get(key)); }
            } else if (x instanceof JsonArray) {
                octet(2); JsonArray a=(JsonArray)x; integer(a.size());
                for (JsonElement e:a) value(e);
            } else if (x instanceof JsonNull) { octet(3); }
            else if (x instanceof JsonPrimitive) {
                JsonPrimitive p=(JsonPrimitive)x; octet(p.isString()?4:5); string(p.getContent());
            } else if (x instanceof String) { octet(6); string((String)x); }
            else if (x instanceof Long) { octet(7); longValue((Long)x); }
            else if (x instanceof Boolean) { octet(8); octet((Boolean)x?1:0); }
            else if (x instanceof List) {
                octet(9); List<?> a=(List<?>)x; integer(a.size()); for (Object v:a) value(v);
            } else if (x instanceof Map) {
                octet(10); Map<?,?> m=(Map<?,?>)x;
                String[] keys=m.keySet().toArray(new String[0]); Arrays.sort(keys); integer(keys.length);
                for (String key:keys) { string(key); value(m.get(key)); }
            } else throw new IllegalArgumentException("Unsupported canonical type");
        }
        String hex() {
            flush(); byte[] h=md.digest(); char[] out=new char[16]; String digits="0123456789abcdef";
            for (int k=0;k<8;k++) { out[2*k]=digits.charAt((h[k]>>>4)&15); out[2*k+1]=digits.charAt(h[k]&15); }
            return new String(out);
        }
    }

    static String quote(String s, Random r) {
        StringBuilder b=new StringBuilder(s.length()+16).append('"');
        for (int i=0;i<s.length();i++) {
            char c=s.charAt(i);
            if (c=='"' || c=='\\') b.append('\\').append(c);
            else if (c<32 || (r.nextInt(12)==0 && c<128)) {
                b.append("\\u");
                for (int shift=12;shift>=0;shift-=4) b.append("0123456789abcdef".charAt((c>>>shift)&15));
            } else b.append(c);
        }
        return b.append('"').toString();
    }
    static String text(Random r, int n) {
        StringBuilder b=new StringBuilder(n+16);
        while (b.length()<n) {
            int t=r.nextInt(24);
            if (t==0) b.append(ATOMS[r.nextInt(ATOMS.length)]);
            else if (t==1) {
                int cp;
                do { cp=r.nextInt(0x110000); } while (cp>=0xd800 && cp<=0xdfff);
                b.appendCodePoint(cp);
            } else b.append((char)(' '+r.nextInt(95)));
        }
        return b.toString();
    }
    // Input construction is independent of every API in the repository under test.
    static String inputJson(Object x) {
        if(x instanceof String) {
            StringBuilder b=new StringBuilder().append('"');String s=(String)x;
            for(int i=0;i<s.length();i++) {
                char ch=s.charAt(i);
                switch(ch) {
                    case '"': b.append("\\\"");break;
                    case '\\': b.append("\\\\");break;
                    case '\b': b.append("\\b");break;
                    case '\f': b.append("\\f");break;
                    case '\n': b.append("\\n");break;
                    case '\r': b.append("\\r");break;
                    case '\t': b.append("\\t");break;
                    default:
                        if(ch<32) {
                            b.append("\\u00").append("0123456789abcdef".charAt(ch>>>4))
                                .append("0123456789abcdef".charAt(ch&15));
                        } else b.append(ch);
                }
            }
            return b.append('"').toString();
        }
        if(x instanceof List) {
            StringJoiner b=new StringJoiner(",","[","]");for(Object v:(List<?>)x)b.add(inputJson(v));return b.toString();
        }
        if(x instanceof Map) {
            StringJoiner b=new StringJoiner(",","{","}");
            for(Map.Entry<?,?> e:((Map<?,?>)x).entrySet())b.add(inputJson(e.getKey())+":"+inputJson(e.getValue()));
            return b.toString();
        }
        if(x==null||x instanceof Long||x instanceof Boolean)return String.valueOf(x);
        throw new IllegalArgumentException("Unsupported input type");
    }
    static String ws(Random r) { return new String[]{"", " ", "\n", "\r\n\t", "  "}[r.nextInt(5)]; }
    static String comment(Random r, int flags) {
        return (flags&4)!=0 && r.nextBoolean() ? "/*seed"+r.nextInt(100000)+"é😃*/\n" : ws(r);
    }
    static String number(Random r) {
        switch(r.nextInt(7)) {
            case 0: return "-0";
            case 1: return Long.toString(r.nextBoolean()?Long.MIN_VALUE:Long.MAX_VALUE);
            case 2: return r.nextInt(10000)+"."+r.nextInt(100000);
            case 3: return (r.nextBoolean()?"-":"")+(1+r.nextInt(9))+"."+r.nextInt(10000)+"e"+(r.nextBoolean()?"+":"-")+r.nextInt(300);
            default: return Long.toString(r.nextLong());
        }
    }
    static String tree(Random r, int depth, int flags) {
        int kind=depth==0?r.nextInt(5):r.nextInt(8);
        if (kind==0) return "null";
        if (kind==1) return r.nextBoolean()?"true":"false";
        if (kind==2) return number(r);
        if (kind==3) return quote(text(r,r.nextInt(100)),r);
        if (kind==4) return "\"\\ud83d\\ude03\\u0000\\ud800\\udc00\\uDFFF\"";
        boolean object=kind==5;
        int n=r.nextInt(7);
        StringBuilder b=new StringBuilder().append(object?'{':'[').append(comment(r,flags));
        for(int k=0;k<n;k++) {
            if(k>0)b.append(',').append(comment(r,flags));
            if(object) {
                String key="k"+k+"_"+r.nextInt(1000);
                b.append((flags&1)!=0&&r.nextBoolean()?key:quote(key+text(r,r.nextInt(8)),r));
                b.append(':').append(comment(r,flags));
            }
            if ((flags&1)!=0&&r.nextInt(12)==0) b.append("word_").append(r.nextInt(100000));
            else b.append(tree(r,depth-1,flags));
        }
        if(n>0&&(flags&2)!=0&&r.nextBoolean())b.append(',');
        return b.append(comment(r,flags)).append(object?'}':']').toString();
    }

    static final class ChunkInput extends InputStream {
        final byte[] bytes; final int chunk, failAt; int p; boolean closed;
        ChunkInput(byte[] bytes, int chunk, int failAt) { this.bytes=bytes; this.chunk=chunk; this.failAt=failAt; }
        @Override public int read() throws IOException {
            byte[] one=new byte[1]; int n=read(one,0,1); return n<0?-1:one[0]&255;
        }
        @Override public int read(byte[] dst,int off,int len) throws IOException {
            if(closed)throw new IOException("closed");
            if(len==0)return 0;
            if(failAt>=0&&p>=failAt)throw new IOException("injected read failure");
            if(p>=bytes.length)return -1;
            int n=Math.min(len,Math.min(chunk,bytes.length-p));
            if(failAt>=0)n=Math.min(n,failAt-p);
            System.arraycopy(bytes,p,dst,off,n);p+=n;return n;
        }
        @Override public void close() { closed=true; }
    }
    static final class Sources implements AutoCloseable {
        okio.BufferedSource okio;
        kotlinx.io.Source io;
        ChunkInput input;
        Sources(byte[] bytes,int backend,int chunk,int head,int failAt) throws Exception {
            if(backend==0) {
                okio.Buffer b=new okio.Buffer(); b.write(new byte[head]);b.write(bytes);b.skip(head);okio=b;
            } else if(backend==1) {
                input=new ChunkInput(bytes,chunk,failAt);okio=Okio.buffer(Okio.source(input));
            } else if(backend==2) {
                kotlinx.io.Buffer b=new kotlinx.io.Buffer();byte[] prefix=new byte[head];
                b.write(prefix,0,prefix.length);b.write(bytes,0,bytes.length);b.skip(head);io=b;
            } else {
                input=new ChunkInput(bytes,chunk,failAt);io=kotlinx.io.CoreKt.buffered(kotlinx.io.JvmCoreKt.asSource(input));
            }
        }
        @Override public void close() throws Exception { if(okio!=null)okio.close();else io.close(); }
    }

    // 0=valid, 1=documented syntax/type error, 2=explicit malformed-UTF8 promise, 3=read failure.
    static void error(Canon c, Throwable e, int policy) throws Exception {
        if(e instanceof OutOfMemoryError)throw (OutOfMemoryError)e;
        if(e instanceof StackOverflowError)throw (StackOverflowError)e;
        if(policy==2&&e instanceof Exception) {
            c.octet(90);c.string(e.getClass().getName());
        } else if(policy==1&&e instanceof SerializationException) {
            c.octet(91);c.string("kotlinx.serialization.SerializationException");
        } else if(policy==3&&e instanceof IOException) {
            c.octet(92);c.string("java.io.IOException");
        } else if(e instanceof Exception)throw (Exception)e;
        else throw (Error)e;
    }
    static <T> void decode(Canon c, Json json, KSerializer<T> serializer, byte[] bytes,
                           int backend,int chunk,int head,int policy,int failAt) throws Exception {
        c.octet(30+backend);
        try(Sources s=new Sources(bytes,backend,chunk,head,failAt)) {
            try {
                T out=s.okio!=null?OkioStreamsKt.decodeFromBufferedSource(json,serializer,s.okio):
                    IoStreamsKt.decodeFromSource(json,serializer,s.io);
                c.octet(80);c.value(out);
            } catch(Throwable e) { error(c,e,policy); }
        }
    }
    static int chunk(Random r,int size) {
        int[] choices=size>100000?new int[]{127,1024,8191,8192,8193,16384}:new int[]{1,2,3,7,31,127,8191,8192,8193};
        return choices[r.nextInt(choices.length)];
    }
    static <T> void all(Canon c, Json json, KSerializer<T> serializer, String doc, Random r) throws Exception {
        byte[] bytes=doc.getBytes(StandardCharsets.UTF_8);
        for(int backend=0;backend<4;backend++)decode(c,json,serializer,bytes,backend,chunk(r,bytes.length),r.nextInt(8192),0,-1);
    }
    static <T> void sequence(Canon c,Json json,KSerializer<T> serializer,String doc,
                             DecodeSequenceMode mode,int backend,Random r) throws Exception {
        c.octet(50+backend); c.integer(mode.ordinal());
        byte[] bytes=doc.getBytes(StandardCharsets.UTF_8);
        try(Sources s=new Sources(bytes,backend,chunk(r,bytes.length),r.nextInt(8192),-1)) {
            Sequence<T> seq=s.okio!=null?OkioStreamsKt.decodeBufferedSourceToSequence(json,s.okio,serializer,mode):
                IoStreamsKt.decodeSourceToSequence(json,s.io,serializer,mode);
            Iterator<T> it=seq.iterator();int n=0;
            while(it.hasNext()) {
                // Repeated hasNext is part of normal Iterator use; it must not consume an element.
                if(!it.hasNext())throw new AssertionError("unstable hasNext");
                c.value(it.next());n++;
            }
            c.integer(n);c.octet(it.hasNext()?1:0);
            boolean rejected=false;
            // The stream API promises at most one evaluation, not a particular rejection subtype.
            try {
                Iterator<T> again=seq.iterator();
                while(again.hasNext())again.next();
            }catch(Exception e){rejected=true;}
            c.octet(rejected?1:0);
            if(s.input!=null)c.octet(s.input.closed?1:0);
        }
    }
    static String frame(List<String> docs,DecodeSequenceMode mode,boolean autoArray) {
        boolean array=mode==DecodeSequenceMode.ARRAY_WRAPPED||(mode==DecodeSequenceMode.AUTO_DETECT&&autoArray);
        return array?"["+String.join(",\n",docs)+"]":" \n"+String.join("\n\t ",docs)+"\r\n";
    }
    static String numericDoc(Random r) {
        int rows=2500+r.nextInt(6000),cols=8+r.nextInt(8);
        StringBuilder b=new StringBuilder(rows*cols*12);
        b.append("{\"id\":").append(r.nextLong()).append(",\"rows\":[");
        for(int i=0;i<rows;i++) {
            if(i>0)b.append(',');b.append('[').append(1600000000L+i*60L);
            for(int j=1;j<cols;j++)b.append(',').append(j%3==0?Long.toString(r.nextInt(2000000)-1000000):
                Double.toString(Math.round(r.nextGaussian()*1e7)/1e4));
            b.append(']');
        }
        return b.append("]}").toString();
    }
    static byte[] malformed(Random r,int which) throws Exception {
        ByteArrayOutputStream b=new ByteArrayOutputStream();
        int pad=r.nextBoolean()?r.nextInt(32):Math.max(0,SIZES[r.nextInt(SIZES.length)]+r.nextInt(9)-4);
        b.write("{\"text\":\"".getBytes(StandardCharsets.UTF_8));
        for(int i=0;i<pad;i++)b.write('a'+r.nextInt(26));
        int[] seq=BAD_UTF8[which%BAD_UTF8.length];
        for(int v:seq)b.write(v);
        if(r.nextBoolean()) {
            int n=1+r.nextInt(16);for(int i=0;i<n;i++)b.write(0x80+r.nextInt(128));
        }
        if(r.nextInt(3)!=0)b.write("tail\",\"n\":17}".getBytes(StandardCharsets.UTF_8));
        return b.toByteArray();
    }

    static String runCase(long seed,int id) throws Exception {
        Random r=new Random(mix(seed^mix(0x9e3779b97f4a7c15L+id)));
        Canon c=new Canon();int family=id%12,flags=(id/12)&7;Json json=config(flags);
        switch(family) {
            case 0:
                for(int n=0;n<8;n++)all(c,json,TREE,ws(r)+tree(r,1+r.nextInt(5),flags)+ws(r),r);
                break;
            case 1:
                for(int n=0;n<6;n++) {
                    int len=Math.max(0,SIZES[r.nextInt(SIZES.length)]+r.nextInt(9)-4);
                    String s=text(r,len)+ATOMS[r.nextInt(ATOMS.length)];
                    all(c,json,TREE,"{\"s\":"+quote(s,r)+",\"tail\":["+quote(text(r,12),r)+",null]}",r);
                }
                break;
            case 2: all(c,json,TREE,numericDoc(r),r);break;
            case 3:
                all(c,json,TREE,"{\"text\":"+quote(text(r,300000+r.nextInt(900000)),r)+",\"tail\":"+quote(text(r,20),r)+"}",r);
                break;
            case 4:
                for(int n=0;n<8;n++) {
                    byte[] bytes=malformed(r,(id/12)*8+n);
                    for(int backend=0;backend<4;backend++)
                        decode(c,json,TREE,bytes,backend,chunk(r,bytes.length),r.nextInt(8192),2,-1);
                }
                break;
            case 5: {
                List<String> strings=new ArrayList<>();int count=r.nextInt(40);
                for(int n=0;n<count;n++)strings.add(text(r,r.nextInt(20)==0?16380+r.nextInt(16):r.nextInt(200)));
                all(c,json,STRINGS,inputJson(strings),r);
                all(c,json,STRING,quote(text(r,r.nextInt(2048)),r),r);
                Map<String,List<Long>> map=new LinkedHashMap<>();
                for(int n=0;n<r.nextInt(20);n++) {
                    List<Long> values=new ArrayList<>();int size=r.nextInt(40);
                    for(int k=0;k<size;k++)values.add(k%7==0?Long.MIN_VALUE:k%7==1?Long.MAX_VALUE:r.nextLong());
                    map.put("k"+n+text(r,r.nextInt(12)),values);
                }
                all(c,json,MAP,inputJson(map),r);
                all(c,json,BuiltinSerializersKt.getNullable(BOOL),r.nextBoolean()?"null":r.nextBoolean()?"true":"false",r);
                break;
            }
            case 6: {
                List<String> docs=new ArrayList<>();int count=r.nextInt(20);
                for(int n=0;n<count;n++)docs.add("{\"id\":"+r.nextLong()+",\"v\":"+tree(r,3,0)+"}");
                for(DecodeSequenceMode mode:DecodeSequenceMode.values()) {
                    String doc=frame(docs,mode,r.nextBoolean());
                    for(int backend=0;backend<4;backend++)sequence(c,json,TREE,doc,mode,backend,r);
                }
                break;
            }
            case 7: {
                boolean lists=r.nextBoolean();List<String> docs=new ArrayList<>();int count=r.nextInt(25);
                for(int n=0;n<count;n++)docs.add(lists?"["+r.nextLong()+","+r.nextLong()+"]":quote(text(r,r.nextInt(400)),r));
                for(DecodeSequenceMode mode:DecodeSequenceMode.values()) {
                    String doc=frame(docs,mode,lists||r.nextBoolean());
                    for(int backend=0;backend<4;backend++) {
                        if(lists)sequence(c,json,LONGS,doc,mode,backend,r);
                        else sequence(c,json,STRING,doc,mode,backend,r);
                    }
                }
                break;
            }
            case 8:
                for(int n=0;n<8;n++) {
                    String key=(flags&1)!=0?"plainKey":quote("key_"+text(r,12),r);
                    String value=(flags&1)!=0?"word_"+r.nextInt(100000):quote(text(r,120),r);
                    String doc=comment(r,flags)+"{"+comment(r,flags)+key+":"+comment(r,flags)+value+
                        ",\"list\":[1,true,null"+((flags&2)!=0?",":"")+"]"+((flags&2)!=0?",":"")+comment(r,flags)+"}"+comment(r,flags);
                    all(c,json,TREE,doc,r);
                }
                break;
            case 9: {
                String q=quote(text(r,20),r);
                String[] invalid={"{\"x\":}","[1,]","{\"x\":"+q+"} {}","\"\\q\"","[1", "{\"x\":1", "[1 2]"};
                for(String doc:invalid)for(int backend=0;backend<4;backend++)
                    decode(c,Json.Default,TREE,doc.getBytes(StandardCharsets.UTF_8),backend,chunk(r,doc.length()),r.nextInt(64),1,-1);
                for(int backend=0;backend<4;backend++)decode(c,Json.Default,LONG,q.getBytes(StandardCharsets.UTF_8),backend,7,0,1,-1);
                break;
            }
            case 10: {
                String doc="{\"text\":"+quote(text(r,16000+r.nextInt(20000)),r)+"}";
                byte[] bytes=doc.getBytes(StandardCharsets.UTF_8);
                for(int n=0;n<4;n++)for(int backend:new int[]{1,3})
                    decode(c,json,TREE,bytes,backend,chunk(r,bytes.length),0,3,n==0?0:r.nextInt(bytes.length));
                all(c,json,TREE,doc,r);
                break;
            }
            case 11:
                for(int n=0;n<24;n++) {
                    String doc="{\"call\":"+n+",\"value\":"+tree(r,1+r.nextInt(4),flags)+",\"text\":"+quote(text(r,r.nextInt(200)),r)+"}";
                    int backend=r.nextInt(4);
                    decode(c,json,TREE,doc.getBytes(StandardCharsets.UTF_8),backend,chunk(r,doc.length()),r.nextInt(8192),0,-1);
                    all(c,json,LONG,Long.toString(r.nextLong()),r);
                    if(n%5==0)for(int b=0;b<4;b++)decode(c,json,TREE,"{\"x\":}".getBytes(StandardCharsets.UTF_8),b,7,0,1,-1);
                }
                break;
            default: throw new AssertionError();
        }
        return c.hex();
    }
    static String classHash(Throwable e) {
        try {Canon c=new Canon();c.string(e.getClass().getName());return c.hex();}
        catch(Exception impossible){throw new AssertionError(impossible);}
    }
    static String record(int id,String status,String hash) {
        return "{\"i\":"+id+",\"st\":\""+status+"\",\"h\":\""+hash+"\"}";
    }
    public static void main(String[] args) throws Exception {
        int start=Integer.parseInt(args[0]),end=Integer.parseInt(args[1]);
        long seed=Long.parseLong(System.getenv().getOrDefault("CPB_SEED","1"));
        long timeout=Long.parseLong(System.getenv().getOrDefault("CPB_CASE_TIMEOUT_S","30"));
        ExecutorService pool=Executors.newSingleThreadExecutor(task->{Thread t=new Thread(task,"case");t.setDaemon(true);return t;});
        try {
            for(int id=start;id<end;id++) {
                final int index=id;
                Future<String> result=pool.submit(()->{
                    try{return record(index,"ok",runCase(seed,index));}
                    catch(OutOfMemoryError|StackOverflowError e){return record(index,"resource",classHash(e));}
                    catch(Throwable e){return record(index,"uncaught",classHash(e));}
                });
                try {System.out.println(result.get(Math.max(1,timeout),TimeUnit.SECONDS));System.out.flush();}
                catch(TimeoutException e) {
                    System.out.println(record(id,"timeout",classHash(e)));System.out.flush();result.cancel(true);
                    // A stuck parser may ignore interruption. End this process; the runner resumes at id+1.
                    System.exit(0);
                }
            }
        } finally {pool.shutdownNow();}
    }
}
