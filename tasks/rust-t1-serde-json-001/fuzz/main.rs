use serde::{Deserialize, Deserializer};
use serde::de::{self, IgnoredAny, Visitor, SeqAccess};
use serde_json::{Value, Error, error::Category};
use std::{fmt, io::{self, Write}, panic::{catch_unwind, AssertUnwindSafe}};

struct Rng(u64);
impl Rng {
    fn next(&mut self) -> u64 {
        self.0 = self.0.wrapping_add(0x9e3779b97f4a7c15);
        let mut x = self.0;
        x = (x ^ (x >> 30)).wrapping_mul(0xbf58476d1ce4e5b9);
        x = (x ^ (x >> 27)).wrapping_mul(0x94d049bb133111eb);
        x ^ (x >> 31)
    }
    fn n(&mut self, n: usize) -> usize { self.next() as usize % n }
    fn yes(&mut self, n: usize) -> bool { self.n(n)==0 }
}

#[derive(Default)]
struct Canon(Vec<u8>);
impl Canon {
    fn tag(&mut self, b: u8) { self.0.push(b); }
    fn u(&mut self, x: u64) { self.0.extend_from_slice(&x.to_le_bytes()); }
    fn bytes(&mut self, b: &[u8]) { self.u(b.len() as u64); self.0.extend_from_slice(b); }
    fn s(&mut self, s: &str) { self.bytes(s.as_bytes()); }
    fn error(&mut self, e: &Error) {
        self.s("serde_json::Error");
        self.tag(match e.classify(){ Category::Io=>0,Category::Syntax=>1,Category::Data=>2,Category::Eof=>3 });
        self.u(e.line() as u64); self.u(e.column() as u64);
        self.tag(e.is_io() as u8); self.tag(e.is_syntax() as u8);
        self.tag(e.is_data() as u8); self.tag(e.is_eof() as u8);
        // The statement explicitly promises the same errors for invalid input.
        // Include Display text for syntax, EOF, and target-type/field errors.
        self.s(&e.to_string());
    }
    fn result<T>(&mut self, r: Result<T,Error>, f: impl FnOnce(&mut Self,&T)) {
        match r {Ok(v)=>{self.tag(1); f(self,&v)},Err(e)=>{self.tag(0); self.error(&e)}}
    }
    fn value(&mut self, v: &Value) {
        match v {
            Value::Null=>self.tag(0),
            Value::Bool(b)=>{self.tag(1);self.tag(*b as u8)},
            Value::Number(n)=>{
                self.tag(2);
                if let Some(i)=n.as_i64(){self.tag(0);self.u(i as u64)}
                else if let Some(u)=n.as_u64(){self.tag(1);self.u(u)}
                else{self.tag(2);self.u(n.as_f64().unwrap().to_bits())}
            },
            Value::String(s)=>{self.tag(3);self.s(s)},
            Value::Array(a)=>{self.tag(4);self.u(a.len() as u64);for v in a{self.value(v)}},
            Value::Object(m)=>{
                self.tag(5);self.u(m.len() as u64);
                let mut entries:Vec<_>=m.iter().collect();entries.sort_unstable_by(|a,b|a.0.cmp(b.0));
                for(k,v)in entries{self.s(k);self.value(v)}
            }
        }
    }
}

// All input serialization is independent of serde_json, including Unicode escapes.
fn quoted(s: &str, r: &mut Rng, escaped: bool) -> String {
    let mut o=String::from("\"");
    for c in s.chars() {
        match c {
            '"'=>o.push_str("\\\""),'\\'=>o.push_str("\\\\"),
            '\n'=>o.push_str("\\n"),'\r'=>o.push_str("\\r"),'\t'=>o.push_str("\\t"),
            '\x08'=>o.push_str("\\b"),'\x0c'=>o.push_str("\\f"),
            c if (c as u32)<32 => o.push_str(&format!("\\u{:04x}",c as u32)),
            '/' if escaped && r.yes(2)=>o.push_str("\\/"),
            c if escaped && r.yes(5)=>{
                let mut buf=[0u16;2];
                for n in c.encode_utf16(&mut buf){o.push_str(&format!("\\u{:04X}",n));}
            },
            c=>o.push(c)
        }
    }
    o.push('"');o
}
fn text(r: &mut Rng, n: usize, controls: bool) -> String {
    let pieces=["a","Z","0"," ","~","/","_","é","中","😀","\u{7f}","\u{80}","\u{7ff}","\u{800}","\u{ffff}","\u{10ffff}","\"","\\","\n","\t","\r","\0","\x08","\x0c"];
    let k=if controls {pieces.len()} else {16};
    let mut s=String::new();for _ in 0..n{s.push_str(pieces[r.n(k)])}s
}
fn size(r: &mut Rng) -> usize {
    let edges=[0,1,2,3,7,8,9,15,16,17,31,32,33,63,64,65,127,128,129,255,256,257,1023,4095,8192];
    if r.yes(2){edges[r.n(edges.len())]}else{r.n(2048)}
}
fn json_value(r: &mut Rng, depth: usize) -> String {
    match r.n(if depth==0{5}else{8}) {
        0=>"null".into(),1=>if r.yes(2){"true".into()}else{"false".into()},
        2=>format!("{}",r.next() as i64 / 8),
        3=>format!("{}.5", r.n(20000) as i64-10000),
        4=>{let n=r.n(128);let s=text(r,n,true);quoted(&s,r,true)},
        5=>{let n=r.n(7);let v:Vec<_>=(0..n).map(|_|json_value(r,depth-1)).collect();format!("[{}]",v.join(", \n"))},
        _=>{
            let n=r.n(6);let mut v=Vec::new();
            for j in 0..n {let k=format!("key{}-{}",j,text(r,3,false));v.push(format!("{}: {}",quoted(&k,r,true),json_value(r,depth-1)));}
            format!("{{{}}}",v.join(",\t"))
        }
    }
}
fn all_values(c: &mut Canon, doc: &[u8]) {
    c.result(serde_json::from_slice::<Value>(doc),|c,v|c.value(v));
    c.result(serde_json::from_reader::<_,Value>(io::Cursor::new(doc)),|c,v|c.value(v));
    c.result(serde_json::from_slice::<IgnoredAny>(doc),|c,_|c.tag(7));
    if let Ok(s)=std::str::from_utf8(doc) {
        c.result(serde_json::from_str::<Value>(s),|c,v|c.value(v));
        c.result(serde_json::from_str::<IgnoredAny>(s),|c,_|c.tag(7));
    }
}
fn all_strings(c: &mut Canon, doc: &[u8]) {
    c.result(serde_json::from_slice::<String>(doc),|c,v|c.s(v));
    c.result(serde_json::from_reader::<_,String>(io::Cursor::new(doc)),|c,v|c.s(v));
    c.result(serde_json::from_slice::<&str>(doc),|c,v|c.s(v));
    if let Ok(s)=std::str::from_utf8(doc) {
        c.result(serde_json::from_str::<String>(s),|c,v|c.s(v));
        c.result(serde_json::from_str::<&str>(s),|c,v|c.s(v));
    }
    all_values(c,doc);
}

#[derive(Deserialize)]
struct Owned {id:u64,text:String,tag:String,score:f64,blob:IgnoredAny}
#[derive(Deserialize)]
struct Borrowed<'a>{id:u64,text:&'a str,tag:&'a str,score:f64,blob:IgnoredAny}
#[derive(Deserialize)]
struct Small {id:u64,score:f64,blob:IgnoredAny}
fn own(c:&mut Canon,v:&Owned){c.u(v.id);c.s(&v.text);c.s(&v.tag);c.u(v.score.to_bits());let IgnoredAny=v.blob;c.tag(7)}
fn borrow(c:&mut Canon,v:&Borrowed){c.u(v.id);c.s(v.text);c.s(v.tag);c.u(v.score.to_bits());let IgnoredAny=v.blob;c.tag(7)}
fn small(c:&mut Canon,v:&Small){c.u(v.id);c.u(v.score.to_bits());let IgnoredAny=v.blob;c.tag(7)}
fn records(r:&mut Rng,n:usize,len:usize,esc:bool)->String{
    let mut out=String::from("[");
    for j in 0..n {
        if j>0 {out.push(',')}
        let s=text(r,len,esc);let t=text(r,3,esc);
        let st=quoted(&s,r,esc);let tag=quoted(&t,r,esc);
        let blob=json_value(r,3);let unknown=json_value(r,3);
        let id=r.next()/2;let score=r.n(200) as f64+0.5;
        // Vary key order without changing the target layout.
        if r.yes(2){out.push_str(&format!("{{\"text\":{},\"id\":{},\"blob\":{},\"score\":{},\"tag\":{},\"unknown\":{}}}",st,id,blob,score,tag,unknown))}
        else{out.push_str(&format!("{{\"unknown\":{},\"tag\":{},\"id\":{},\"score\":{},\"text\":{},\"blob\":{}}}",unknown,tag,id,score,st,blob))}
    }
    out.push(']');out
}
fn typed_records(c:&mut Canon,doc:&str,full:bool){
    c.result(serde_json::from_slice::<Vec<Owned>>(doc.as_bytes()),|c,v|{c.u(v.len() as u64);for r in v{own(c,r)}});
    c.result(serde_json::from_str::<Vec<Small>>(doc),|c,v|{c.u(v.len() as u64);for r in v{small(c,r)}});
    c.result(serde_json::from_slice::<Vec<Borrowed>>(doc.as_bytes()),|c,v|{c.u(v.len() as u64);for r in v{borrow(c,r)}});
    if full {
        c.result(serde_json::from_str::<Vec<Owned>>(doc),|c,v|{c.u(v.len() as u64);for r in v{own(c,r)}});
        c.result(serde_json::from_reader::<_,Vec<Small>>(io::Cursor::new(doc)),|c,v|{c.u(v.len() as u64);for r in v{small(c,r)}});
        all_values(c,doc.as_bytes());
    }else{
        c.result(serde_json::from_slice::<Value>(doc.as_bytes()),|c,v|c.value(v));
    }
}

struct Bytes(Vec<u8>);
impl<'de> Deserialize<'de> for Bytes {
    fn deserialize<D:Deserializer<'de>>(d:D)->Result<Self,D::Error>{
        struct V;
        impl<'de> Visitor<'de> for V {
            type Value=Bytes;
            fn expecting(&self,f:&mut fmt::Formatter)->fmt::Result{f.write_str("bytes")}
            fn visit_bytes<E:de::Error>(self,v:&[u8])->Result<Bytes,E>{Ok(Bytes(v.to_vec()))}
            fn visit_byte_buf<E:de::Error>(self,v:Vec<u8>)->Result<Bytes,E>{Ok(Bytes(v))}
            fn visit_seq<A:SeqAccess<'de>>(self,mut a:A)->Result<Bytes,A::Error>{let mut v=Vec::new();while let Some(b)=a.next_element::<u8>()?{v.push(b)}Ok(Bytes(v))}
        }
        d.deserialize_byte_buf(V)
    }
}
fn streams(c:&mut Canon,doc:&str){
    macro_rules! one {($s:expr)=>{{
        let mut st=$s.into_iter::<Value>();
        c.u(st.byte_offset() as u64);
        loop{match st.next(){None=>{c.tag(0);break},Some(Ok(v))=>{c.tag(1);c.value(&v);c.u(st.byte_offset() as u64)},Some(Err(e))=>{c.tag(2);c.error(&e);break}}}
    }}}
    one!(serde_json::Deserializer::from_str(doc));
    one!(serde_json::Deserializer::from_slice(doc.as_bytes()));
    one!(serde_json::Deserializer::from_reader(io::Cursor::new(doc)));
}
fn case(seed:u64,i:usize)->Canon{
    let mut r=Rng(seed ^ (i as u64).wrapping_mul(0xd1b54a32d192ed03) ^ 0xa0761d6478bd642f);
    let mut c=Canon::default();
    match i%12 {
        0=>{let n=size(&mut r);let s=text(&mut r,n,true);let q=quoted(&s,&mut r,true);all_strings(&mut c,q.as_bytes());},
        1=>{
            let n=r.n(40);let mut a=Vec::new();let esc=r.yes(2);
            for _ in 0..n{let len=size(&mut r)/4;let s=text(&mut r,len,esc);a.push(quoted(&s,&mut r,esc))}
            let doc=format!(" [ {} ]\r\n",a.join(",\n"));
            c.result(serde_json::from_slice::<Vec<String>>(doc.as_bytes()),|c,v|{c.u(v.len() as u64);for s in v{c.s(s)}});
            c.result(serde_json::from_str::<Vec<&str>>(&doc),|c,v|{c.u(v.len() as u64);for s in v{c.s(s)}});
            all_values(&mut c,doc.as_bytes());
        },
        2=>{let n=r.n(40);let len=size(&mut r)/4;let esc=r.yes(2);let doc=records(&mut r,n,len,esc);typed_records(&mut c,&doc,true);},
        3=>{let depth=1+r.n(6);let doc=json_value(&mut r,depth);all_values(&mut c,doc.as_bytes());},
        4=>{
            let len=size(&mut r);let s=text(&mut r,len,false);let mut doc=String::from("\n\t \"");doc.push_str(&s);
            doc.push(char::from_u32((i/12%32) as u32).unwrap());doc.push_str("tail\"");
            all_strings(&mut c,doc.as_bytes());
            let obj=format!("{{\"id\":{},\"score\":0.5,\"blob\":{},\"unknown\":{}}}",r.n(100000),doc,doc);
            c.result(serde_json::from_str::<Small>(&obj),small);all_values(&mut c,obj.as_bytes());
        },
        5=>{
            let defects=["\\x","\\v","\\a","\\u","\\u0","\\u01","\\u012","\\u12g4","\\uD800","\\uDFFF","\\uDBFF\\u0000","\\uD800\\n","\\uDC00\\uD800","\\", "\\uD800\\u", "\\u000G"];
            let n=r.n(70);let s=text(&mut r,n,false);
            let mut doc=format!("  \"{}{}tail\"",s,defects[(i/12)%defects.len()]);
            if r.yes(3){let mut cut=r.n(doc.len()+1);while !doc.is_char_boundary(cut){cut-=1}doc.truncate(cut);}
            all_strings(&mut c,doc.as_bytes());
            let obj=format!("{{\"id\":1,\"score\":3.5,\"blob\":{}}}",doc);
            c.result(serde_json::from_slice::<Small>(obj.as_bytes()),small);
        },
        6=>{
            let n=size(&mut r);let mut doc=vec![b'"'];
            for _ in 0..n {let b=r.next() as u8;match b{b'"'=>doc.extend_from_slice(b"\\\""),b'\\'=>doc.extend_from_slice(b"\\\\"),_=>doc.push(b)}}
            let suffixes=[b"\\n\\u00e9".as_slice(),b"\\uD801".as_slice(),b"\\uDEAD".as_slice(),b"\\uD83D\\uDE00".as_slice(),b"\\t\\b\\f\\r\\/".as_slice()];
            doc.extend_from_slice(suffixes[(i/12)%suffixes.len()]);doc.push(b'"');
            c.result(serde_json::from_slice::<Bytes>(&doc),|c,v|c.bytes(&v.0));
            c.result(serde_json::from_reader::<_,Bytes>(io::Cursor::new(&doc)),|c,v|c.bytes(&v.0));
            c.result(serde_json::from_slice::<&[u8]>(&doc),|c,v|c.bytes(v));
            all_strings(&mut c,&doc);
        },
        7=>{
            let mut doc=String::new();let n=1+r.n(20);
            for _ in 0..n{let v=json_value(&mut r,3);doc.push_str(&v);doc.push_str(if r.yes(2){"\n"}else{" \t"});}
            if r.yes(3){doc.push_str("[\"unfinished")}
            streams(&mut c,&doc);
        },
        8=>{
            // A single Deserializer alternates scratch-producing and borrowed strings,
            // ignored subtrees and Value, then validates the remaining input with end().
            let n=1+r.n(10);let mut doc=String::new();
            for j in 0..n{
                let len=r.n(500);let s=text(&mut r,len,j%2==0);doc.push_str(&quoted(&s,&mut r,j%2==0));doc.push(' ');
                doc.push_str(&json_value(&mut r,3));doc.push(' ');doc.push_str(&json_value(&mut r,2));doc.push('\n');
            }
            let extra=r.yes(2);if extra{doc.push_str(" true")}
            let mut de=serde_json::Deserializer::from_slice(doc.as_bytes());
            for _ in 0..n{
                c.result(String::deserialize(&mut de),|c,v|c.s(v));
                c.result(IgnoredAny::deserialize(&mut de),|c,_|c.tag(7));
                c.result(Value::deserialize(&mut de),|c,v|c.value(v));
            }
            c.result(de.end(),|c,_|c.tag(7));
        },
        9=>{
            // Large service-like string-heavy documents (about 1-4 MiB), retaining
            // whole payloads or skipping unknown text through the same input.
            let n=500+r.n(800);let len=400+r.n(800);let esc=r.yes(2);
            let doc=records(&mut r,n,len,esc);typed_records(&mut c,&doc,false);
        },
        10=>{
            let s=text(&mut r,16,true);let st=quoted(&s,&mut r,true);
            let variants=[format!("{{\"id\":{},\"text\":{}}}",r.next(),st),
                format!("{{\"id\":1,\"text\":{},\"tag\":\"x\",\"score\":true,\"blob\":null}}",st),
                format!("{{\"id\":1,\"id\":2,\"text\":{},\"tag\":\"x\",\"score\":1.5,\"blob\":null}}",st),
                format!("[{}, false, 3]",st),"null".into(),"42".into(),
                format!("{{\"id\":1,\"text\":{},\"tag\":\"y\",\"score\":0.5,\"blob\":[null]}}",st)];
            let doc=&variants[(i/12)%variants.len()];
            c.result(serde_json::from_str::<Owned>(doc),own);
            c.result(serde_json::from_slice::<Small>(doc.as_bytes()),small);
            all_values(&mut c,doc.as_bytes());
        },
        _=>{
            // Borrowed struct strings without escapes, offset input slices, and
            // changing whitespace/padding. Pointer values never enter Canon.
            let len=size(&mut r);let s=text(&mut r,len,false);let st=quoted(&s,&mut r,false);
            let doc=format!("{{\"id\":{},\"text\":{},\"tag\":\"{}\",\"score\":{}.5,\"blob\":{}}}",r.next()/2,st,r.n(100),r.n(200),json_value(&mut r,3));
            let padding=1+r.n(32);let mut storage=vec![b'!';padding];storage.extend_from_slice(doc.as_bytes());
            let input=&storage[padding..];
            c.result(serde_json::from_slice::<Borrowed>(input),borrow);
            c.result(serde_json::from_slice::<Owned>(input),own);
            c.result(serde_json::from_slice::<Small>(input),small);
            all_values(&mut c,input);
        }
    }
    c
}
fn main(){
    let args:Vec<_>=std::env::args().collect();let start=args[1].parse().unwrap();let end=args[2].parse().unwrap();
    let seed=std::env::var("CPB_SEED").unwrap_or_else(|_|"1".into()).parse::<u64>().unwrap();
    std::panic::set_hook(Box::new(|_|{}));
    let stdout=io::stdout();let mut out=stdout.lock();
    for i in start..end {
        let (st,data)=match catch_unwind(AssertUnwindSafe(||case(seed,i))){Ok(c)=>("ok",c.0),Err(_)=>("uncaught",b"RustPanic".to_vec())};
        writeln!(out,"{{\"i\":{},\"st\":\"{}\",\"n\":{}}}",i,st,data.len()).unwrap();
        out.write_all(&data).unwrap();out.flush().unwrap();
    }
}
