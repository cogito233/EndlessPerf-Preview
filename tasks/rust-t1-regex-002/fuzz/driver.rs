// Differential generator: only documented public API results enter the byte stream.
use regex::{Regex, RegexSet};
use regex::bytes::{Regex as ByteRegex, RegexSet as ByteSet};
use regex_syntax::hir::{ClassUnicode, ClassUnicodeRange, ClassBytes, ClassBytesRange};
use std::io::{self, BufRead, Write};

struct Rng(u64);
impl Rng {
    fn next(&mut self) -> u64 {
        self.0 = self.0.wrapping_add(0x9e3779b97f4a7c15);
        let mut z=self.0; z=(z^(z>>30)).wrapping_mul(0xbf58476d1ce4e5b9);
        z=(z^(z>>27)).wrapping_mul(0x94d049bb133111eb); z^(z>>31)
    }
    fn n(&mut self, n: usize) -> usize { (self.next()%(n as u64)) as usize }
    fn yes(&mut self, n: usize) -> bool { self.n(n)==0 }
    fn shuffle<T>(&mut self, v: &mut [T]) { for i in (1..v.len()).rev() { let j=self.n(i+1); v.swap(i,j); } }
}
#[derive(Default)]
struct Out(Vec<u8>);
impl Out {
    fn tag(&mut self, n: u8) { self.0.push(n); }
    fn num(&mut self, n: usize) { self.0.extend_from_slice(&(n as u64).to_le_bytes()); }
    fn bytes(&mut self, b: &[u8]) { self.num(b.len()); self.0.extend_from_slice(b); }
    fn yes(&mut self, b: bool) { self.tag(b as u8); }
    fn opt_num(&mut self, v: Option<usize>) { match v { Some(n)=>{self.tag(1);self.num(n)}, None=>self.tag(0) } }
    fn opt_bytes(&mut self, v: Option<&[u8]>) { match v {Some(b)=>{self.tag(1);self.bytes(b)}, None=>self.tag(0)} }
    fn mat(&mut self, v: Option<(usize,usize,&[u8])>) {
        match v {Some((a,b,s))=>{self.tag(1);self.num(a);self.num(b);self.bytes(s)},None=>self.tag(0)}
    }
    fn intervals(&mut self, input: Vec<(u32,u32)>, unicode: bool) {
        // Check the public ordering promise, then normalize equivalent partitions.
        self.yes(input.windows(2).all(|x| x[0].0<=x[0].1 && x[0].1<x[1].0));
        let mut input=input; input.sort(); let mut merged: Vec<(u32,u32)>=Vec::new();
        for (lo,hi) in input {
            if let Some(last)=merged.last_mut() {
                if lo<=last.1.saturating_add(1) || (unicode && last.1==0xd7ff && lo==0xe000) {
                    last.1=last.1.max(hi); continue;
                }
            }
            merged.push((lo,hi));
        }
        self.num(merged.len()); for (a,b) in merged {self.num(a as usize);self.num(b as usize);}
    }
}
fn scalar(r: &mut Rng) -> u32 {
    const EDGES:&[u32]=&[0,1,9,10,13,32,45,65,90,97,122,127,128,255,256,0x7ff,0x800,0xd7fe,0xd7ff,0xe000,0xffff,0x10000,0x10fffe,0x10ffff,0x130,0x131,0x17f,0x212a,0x3a3,0x3c2,0x3c3];
    if r.yes(3) { EDGES[r.n(EDGES.len())] } else {
        let n=r.n(0x110000-0x800) as u32; if n>=0xd800 {n+0x800} else {n}
    }
}
fn cp(n: u32) -> char { char::from_u32(n).unwrap() }
fn valid_end(a: u32, width: u32) -> u32 {
    let b=(a+width).min(0x10ffff); if (0xd800..0xe000).contains(&b) {0xe000} else {b}
}
fn size(r: &mut Rng) -> usize {
    const S:&[usize]=&[1,2,3,8,16,64,128,500,900,1200,1500,2000];
    S[r.n(S.len())]
}
fn ranges(r: &mut Rng, n: usize, bytes: bool) -> Vec<(u32,u32)> {
    let style=r.n(6); let mut v:Vec<(u32,u32)>=Vec::new();
    let region=if bytes {0} else {[0,0x80,0x370,0x4e00,0xac00,0x10000,0x20000][r.n(7)]};
    for i in 0..n {
        if !v.is_empty() && r.yes(9) {v.push(v[r.n(v.len())]);continue;}
        let a=if bytes {r.n(256) as u32} else {
            match style {
                0=>scalar(r),
                1=>region+(i as u32)*3,
                2=>region+(r.n(128) as u32),
                _=>region+(r.n(11000) as u32),
            }
        };
        // Keep all generated endpoints Unicode scalars, including near surrogate boundaries.
        let a=if (0xd800..0xe000).contains(&a) {a+0x800} else {a};
        let width=if r.yes(3) {r.n(if bytes {16} else {8}) as u32} else {0};
        let b=if bytes {(a+width).min(255)} else {valid_end(a,width)};
        v.push((a,b));
    }
    match r.n(3) {0=>{v.sort();},1=>{v.sort();v.reverse();},_=>r.shuffle(&mut v)}
    v
}
fn class(r: &mut Rng, n: usize, bytes: bool) -> (String,Vec<u32>) {
    let rs=ranges(r,n,bytes); let mut s=String::from("["); let mut pool=Vec::new();
    if r.yes(4) {s.push('^');}
    for &(a,b) in &rs {
        let esc=|x:u32| if bytes {format!("\\x{:02X}",x)} else {format!("\\x{{{:X}}}",x)};
        s.push_str(&esc(a)); if a!=b {s.push('-');s.push_str(&esc(b));}
        if pool.len()<64 {pool.push(a);pool.push(b);}
    }
    s.push(']');
    if r.yes(4) {
        let op=["&&","--","~~",""][r.n(4)];
        let other=if bytes {[r"[\x00-\x7F]",r"[^a-z]",r"[[:alpha:]]",r"[A-Z0-9]"][r.n(4)]}
                  else {[r"[\p{L}]",r"[^a-z]",r"[\x{4E00}-\x{9FFF}]",r"[\p{Greek}\x{212A}]"][r.n(4)]};
        s=format!("[{}{}{}]",s,op,other);
    }
    (s,pool)
}
fn flags(r: &mut Rng, bytes: bool) -> String {
    let mut s=String::from("(?");
    for c in ['i','m','s','R','U','x'] {if r.yes(2) {s.push(c);}}
    if bytes {s.push_str("-u");} else {s.push('u');}
    s.push(')');s
}
fn pattern(r: &mut Rng, n: usize, bytes: bool) -> (String,Vec<u32>) {
    let (c,pool)=class(r,n,bytes);
    let body=match r.n(10) {
        0=>c,
        1=>format!("(?<token>{}+)(?<tail>[a-z]?)",c),
        2=>format!("^{}{{1,3}}$",c),
        3=>format!("(?:{}|[a-z]){{0,4}}?",c),
        4=>format!("(?<outer>(?<token>{})+)?",c),
        5=>format!("(?<token>{}*)(?:[0-9]|$)",c),
        6=>format!("(?:{})|(?<empty>)",c),
        7=>format!("(?<token>{}{{2}})(.{{0,2}})",c),
        8=>format!("\\A(?:{}+)\\z",c),
        _=>format!("(?:{}?)",c),
    };
    let body=if n==1 && r.yes(5) {String::new()} else {body};
    (format!("{}{}",flags(r,bytes),body),pool)
}
fn haystacks(r:&mut Rng,pool:&[u32],bytes:bool) -> Vec<Vec<u8>> {
    let mut out=vec![Vec::new()];
    let mut alphabet=pool.to_vec();
    alphabet.extend_from_slice(if bytes {&[0,9,10,13,32,45,65,90,97,122,127,128,255]} else {&[0,9,10,13,32,45,65,90,97,122,0x130,0x17f,0x212a,0x3a3,0x3c2,0x3c3,0x4e00,0xd7ff,0xe000,0x10ffff]});
    for k in 0..10 {
        let n=if k<3 {k+1} else {r.n(192)};
        let mut hay=Vec::new();
        for _ in 0..n {
            let a=if r.yes(5) {if bytes {r.n(256) as u32} else {scalar(r)}} else {alphabet[r.n(alphabet.len())]};
            if bytes {hay.push(a as u8);} else {hay.extend_from_slice(cp(a).encode_utf8(&mut [0;4]).as_bytes());}
        }
        out.push(hay);
    }
    // Membership of endpoints is observed individually as well as in random strings.
    for &a in pool.iter().take(16) {
        out.push(if bytes {vec![a as u8]} else {cp(a).to_string().into_bytes()});
    }
    out
}
fn build_error(e:regex::Error, out:&mut Out) -> bool {
    match e {
        regex::Error::CompiledTooBig(_)=>true,
        regex::Error::Syntax(_)=>{out.bytes(b"regex::Error::Syntax");false},
        _=>{out.bytes(b"regex::Error");false},
    }
}
fn string_results(re:&Regex,hays:&[Vec<u8>],out:&mut Out) {
    out.bytes(re.as_str().as_bytes());out.num(re.captures_len());
    for name in re.capture_names() {out.tag(1);out.opt_bytes(name.map(str::as_bytes));}out.tag(0);
    for hay in hays {
        let hay=std::str::from_utf8(hay).unwrap();
        out.yes(re.is_match(hay)); out.mat(re.find(hay).map(|m|(m.start(),m.end(),m.as_str().as_bytes())));
        for m in re.find_iter(hay) {out.tag(1);out.num(m.start());out.num(m.end());out.bytes(m.as_str().as_bytes());}out.tag(0);
        match re.captures(hay) {None=>out.tag(0),Some(c)=>{out.tag(1);out.num(c.len());for m in c.iter() {out.mat(m.map(|m|(m.start(),m.end(),m.as_str().as_bytes())));}}}
        for caps in re.captures_iter(hay) {
            out.tag(1);out.num(caps.len());for m in caps.iter(){out.mat(m.map(|m|(m.start(),m.end(),m.as_str().as_bytes())));}
        }out.tag(0);
        for part in re.split(hay) {out.tag(1);out.bytes(part.as_bytes());}out.tag(0);
        out.bytes(re.replace_all(hay,"<${token}:$0:$$>").as_bytes());
    }
}
fn byte_results(re:&ByteRegex,hays:&[Vec<u8>],out:&mut Out) {
    out.bytes(re.as_str().as_bytes());out.num(re.captures_len());
    for name in re.capture_names() {out.tag(1);out.opt_bytes(name.map(str::as_bytes));}out.tag(0);
    for hay in hays {
        out.yes(re.is_match(hay));out.mat(re.find(hay).map(|m|(m.start(),m.end(),m.as_bytes())));
        for m in re.find_iter(hay) {out.tag(1);out.num(m.start());out.num(m.end());out.bytes(m.as_bytes());}out.tag(0);
        match re.captures(hay) {None=>out.tag(0),Some(c)=>{out.tag(1);out.num(c.len());for m in c.iter(){out.mat(m.map(|m|(m.start(),m.end(),m.as_bytes())));}}}
        for caps in re.captures_iter(hay) {
            out.tag(1);out.num(caps.len());for m in caps.iter(){out.mat(m.map(|m|(m.start(),m.end(),m.as_bytes())));}
        }out.tag(0);
        for part in re.split(hay) {out.tag(1);out.bytes(part);}out.tag(0);
        out.bytes(&re.replace_all(hay,&b"<${token}:$0:$$>"[..]));
    }
}
fn regex_case(r:&mut Rng,bytes:bool,out:&mut Out) -> bool {
    let n=size(r); let unicode_in_bytes=bytes && r.yes(4);
    let ascii_string=!bytes && r.yes(4);
    let (pat,pool)=if ascii_string {
        let mut body=String::new();
        let mut pool=Vec::new();
        for (a,b) in ranges(r,n,true) {
            let (a,b)=((a&127).min(b&127),(a&127).max(b&127));
            body.push_str(&format!("\\x{:02X}-\\x{:02X}",a,b));
            if pool.len()<64 {pool.push(a);pool.push(b);}
        }
        (format!("{}(?<token>[[{}]&&[\\x00-\\x7F]]+)",flags(r,true),body),pool)
    } else {pattern(r,n,bytes && !unicode_in_bytes)};
    let hays=haystacks(r,&pool,bytes && !unicode_in_bytes);
    if bytes {
        // Unicode-enabled byte regexes also search invalid UTF-8 haystacks.
        let mut hays=hays; if unicode_in_bytes {hays.push(vec![0xff,0xc0,0x80,0,0xe2,0x84,0xaa,0xfe]);}
        match ByteRegex::new(&pat) {Ok(re)=>{out.tag(1);byte_results(&re,&hays,out);byte_results(&re.clone(),&hays,out);false},Err(e)=>{if std::env::var_os("CPB_FUZZ_DIAG").is_some(){eprintln!("pattern: {}\nerror: {}",pat,e);}build_error(e,out)}}
    } else {
        match Regex::new(&pat) {Ok(re)=>{out.tag(1);string_results(&re,&hays,out);string_results(&re.clone(),&hays,out);false},Err(e)=>{if std::env::var_os("CPB_FUZZ_DIAG").is_some(){eprintln!("pattern: {}\nerror: {}",pat,e);}build_error(e,out)}}
    }
}
fn set_case(r:&mut Rng,bytes:bool,out:&mut Out) -> bool {
    let counts=[0,1,2,3,8,16,30];let count=counts[r.n(counts.len())];
    let mut pats:Vec<String>=Vec::new();let mut pool=Vec::new();
    let ns=[1,2,8,24,80,500];let n=ns[r.n(ns.len())];
    for _ in 0..count {
        if !pats.is_empty() && r.yes(6) {pats.push(pats[r.n(pats.len())].clone());continue;}
        let (p,q)=pattern(r,n,bytes);pats.push(p);if pool.len()<128 {pool.extend(q);}
    }
    let hays=haystacks(r,&pool,bytes);
    if bytes {
        match ByteSet::new(&pats) {
            Err(e)=>return build_error(e,out),
            Ok(set)=>{
                out.tag(1);out.num(set.len());out.yes(set.is_empty());for p in set.patterns(){out.bytes(p.as_bytes());}
                for set in [&set,&set.clone()] {for hay in &hays {
                    out.yes(set.is_match(hay));let m=set.matches(hay);out.num(m.len());out.yes(m.matched_any());
                    for k in 0..set.len(){out.yes(m.matched(k));}
                    for i in m {out.tag(1);out.num(i);}out.tag(0);
                }}
            }
        }
    } else {
        match RegexSet::new(&pats) {
            Err(e)=>return build_error(e,out),
            Ok(set)=>{
                out.tag(1);out.num(set.len());out.yes(set.is_empty());for p in set.patterns(){out.bytes(p.as_bytes());}
                for set in [&set,&set.clone()] {for hay in &hays {
                    let hay=std::str::from_utf8(hay).unwrap();out.yes(set.is_match(hay));let m=set.matches(hay);out.num(m.len());out.yes(m.matched_any());
                    for k in 0..set.len(){out.yes(m.matched(k));}
                    for i in m {out.tag(1);out.num(i);}out.tag(0);
                }}
            }
        }
    }
    false
}
fn observe_unicode(c:&ClassUnicode,out:&mut Out) {
    out.intervals(c.ranges().iter().map(|r|(r.start() as u32,r.end() as u32)).collect(),true);
    out.intervals(c.iter().map(|r|(r.start() as u32,r.end() as u32)).collect(),true);
    out.yes(c.is_ascii());out.opt_num(c.minimum_len());out.opt_num(c.maximum_len());out.opt_bytes(c.literal().as_deref());
    match c.to_byte_class(){None=>out.tag(0),Some(b)=>{out.tag(1);out.intervals(b.iter().map(|r|(r.start() as u32,r.end() as u32)).collect(),false);}}
}
fn observe_bytes(c:&ClassBytes,out:&mut Out) {
    out.intervals(c.ranges().iter().map(|r|(r.start() as u32,r.end() as u32)).collect(),false);
    out.intervals(c.iter().map(|r|(r.start() as u32,r.end() as u32)).collect(),false);
    out.yes(c.is_ascii());out.opt_num(c.minimum_len());out.opt_num(c.maximum_len());out.opt_bytes(c.literal().as_deref());
    match c.to_unicode_class(){None=>out.tag(0),Some(u)=>{out.tag(1);out.intervals(u.iter().map(|r|(r.start() as u32,r.end() as u32)).collect(),true);}}
}
fn unicode_state(r:&mut Rng,out:&mut Out) {
    let n=size(r);let rs=ranges(r,n,false);
    let mut c=ClassUnicode::empty();observe_unicode(&c,out);
    if r.yes(2) {
        c=ClassUnicode::new(rs.iter().map(|&(a,b)|ClassUnicodeRange::new(cp(a),cp(b))));
    } else {
        for (i,&(a,b)) in rs.iter().enumerate(){
            c.push(if r.yes(2){ClassUnicodeRange::new(cp(a),cp(b))}else{ClassUnicodeRange::new(cp(b),cp(a))});
            if i%64==0{observe_unicode(&c,out);}
        }
    }
    observe_unicode(&c,out);
    let steps=32+r.n(48);
    for _ in 0..steps {
        let a=scalar(r);let b=valid_end(a,r.n(16) as u32);
        let v=ClassUnicodeRange::new(cp(a),cp(b));
        let op=r.n(10);
        match op {
            0..=2=>c.push(v),
            3=>{c.try_case_fold_simple().unwrap();},
            4=>{
                // CONTRACT out-of-contract 6: base negate is wrong across the surrogate gap; stop the sequence there.
                if c.ranges().windows(2).any(|w| w[0].end()=='\u{D7FF}' && w[1].start()=='\u{E000}') { out.tag(0xEE); break; }
                c.negate()
            },
            5=>{let mut clone=c.clone();clone.push(v);c=clone;},
            _=>{
                let count=r.n(12);let other=ClassUnicode::new(ranges(r,count,false).into_iter().map(|(a,b)|ClassUnicodeRange::new(cp(a),cp(b))));
                match op{6=>c.union(&other),7=>c.intersect(&other),8=>c.difference(&other),_=>c.symmetric_difference(&other)}
            }
        }
        observe_unicode(&c,out);
    }
}
fn byte_state(r:&mut Rng,out:&mut Out) {
    let n=size(r);let rs=ranges(r,n,true);let mut c=ClassBytes::empty();observe_bytes(&c,out);
    if r.yes(2) {c=ClassBytes::new(rs.iter().map(|&(a,b)|ClassBytesRange::new(a as u8,b as u8)));}
    else {for (i,&(a,b)) in rs.iter().enumerate(){c.push(ClassBytesRange::new(b as u8,a as u8));if i%64==0{observe_bytes(&c,out);}}}
    observe_bytes(&c,out);
    let steps=32+r.n(48);
    for _ in 0..steps {
        let a=r.n(256) as u8;let b=r.n(256) as u8;let v=ClassBytesRange::new(a,b);let op=r.n(10);
        match op{
            0..=2=>c.push(v),3=>c.case_fold_simple(),4=>c.negate(),
            5=>{let mut clone=c.clone();clone.push(v);c=clone;},
            _=>{let count=r.n(12);let other=ClassBytes::new(ranges(r,count,true).into_iter().map(|(a,b)|ClassBytesRange::new(a as u8,b as u8)));
                match op{6=>c.union(&other),7=>c.intersect(&other),8=>c.difference(&other),_=>c.symmetric_difference(&other)}
            }
        }
        observe_bytes(&c,out);
    }
}
fn case(seed:u64,i:usize) -> (bool,Vec<u8>) {
    let mut r=Rng(seed ^ (i as u64).wrapping_mul(0xd1342543de82ef95) ^ 0x243f6a8885a308d3);
    let mut out=Out::default();out.tag((i%6) as u8);
    let resource=match i%6 {
        0=>regex_case(&mut r,false,&mut out),1=>regex_case(&mut r,true,&mut out),
        2=>set_case(&mut r,false,&mut out),3=>set_case(&mut r,true,&mut out),
        4=>{unicode_state(&mut r,&mut out);false},_=>{byte_state(&mut r,&mut out);false},
    };
    (resource,out.0)
}
fn main() {
    let seed=std::env::var("CPB_SEED").unwrap_or_else(|_|"1".into()).parse::<u64>().expect("decimal CPB_SEED");
    // Suppress panic prose. Only the panic type is a promised comparison input.
    std::panic::set_hook(Box::new(|_|{}));
    let input=io::stdin();let mut output=io::BufWriter::new(io::stdout());
    for line in input.lock().lines() {
        let i:usize=line.unwrap().parse().unwrap();
        let result=std::panic::catch_unwind(||case(seed,i));
        let (st,data)=match result {
            Ok((false,data))=>("ok",data),Ok((true,_))=>("resource",b"CompiledSizeLimit".to_vec()),
            Err(_)=>("uncaught",b"RustPanic".to_vec()),
        };
        write!(output,"{}\t{}\t",i,st).unwrap();
        for b in data {write!(output,"{:02x}",b).unwrap();}
        writeln!(output).unwrap();output.flush().unwrap();
    }
}
