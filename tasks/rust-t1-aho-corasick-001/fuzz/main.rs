use aho_corasick::{
    automaton::{Automaton, OverlappingState}, dfa, nfa,
    AhoCorasick, AhoCorasickBuilder, AhoCorasickKind, Anchored, Input,
    Match, MatchError, MatchErrorKind, MatchKind, StartKind,
};
use std::io::{BufRead, Write};

struct Rng(u64);
impl Rng {
    fn next(&mut self) -> u64 {
        self.0 = self.0.wrapping_add(0x9e3779b97f4a7c15);
        let mut z = self.0;
        z = (z ^ (z >> 30)).wrapping_mul(0xbf58476d1ce4e5b9);
        z = (z ^ (z >> 27)).wrapping_mul(0x94d049bb133111eb);
        z ^ (z >> 31)
    }
    fn pick(&mut self, n: usize) -> usize { (self.next() % n as u64) as usize }
    fn bytes(&mut self, n: usize, style: usize) -> Vec<u8> {
        const ASCII: &[u8] = b"abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789_ -:/=";
        (0..n).map(|_| match style {
            0 => self.next() as u8,
            1 => b'a' + self.pick(26) as u8,
            2 | 5 | 6 => ASCII[self.pick(ASCII.len())],
            3 => self.pick(2) as u8,
            _ => b'a' + self.pick(4) as u8,
        }).collect()
    }
}
struct Out(Vec<u8>);
impl Out {
    fn word(&mut self, n: usize) { self.0.extend_from_slice(&(n as u64).to_le_bytes()); }
    fn bytes(&mut self, bytes: &[u8]) { self.word(bytes.len()); self.0.extend_from_slice(bytes); }
    fn boolean(&mut self, b: bool) { self.word(usize::from(b)); }
    fn mat(&mut self, m: Match) { self.word(m.pattern().as_usize()); self.word(m.start()); self.word(m.end()); }
    fn opt(&mut self, m: Option<Match>) { self.boolean(m.is_some()); if let Some(m) = m { self.mat(m); } }
    fn list(&mut self, iter: impl Iterator<Item=Match>) {
        let all: Vec<_> = iter.collect(); self.word(all.len());
        for m in all { self.mat(m); }
    }
    fn err(&mut self, err: MatchError) {
        self.bytes(b"MatchError");
        match err.kind() {
            MatchErrorKind::InvalidInputAnchored => self.word(1),
            MatchErrorKind::InvalidInputUnanchored => self.word(2),
            MatchErrorKind::UnsupportedStream { got } => { self.word(3); self.word(mk_tag(*got)); }
            MatchErrorKind::UnsupportedOverlapping { got } => { self.word(4); self.word(mk_tag(*got)); }
            MatchErrorKind::UnsupportedEmpty => self.word(5),
            _ => self.word(6),
        }
    }
    fn result(&mut self, result: Result<Option<Match>, MatchError>) {
        match result { Ok(m) => { self.word(0); self.opt(m); }, Err(e) => { self.word(1); self.err(e); } }
    }
    fn metadata(&mut self, ac: &AhoCorasick) {
        self.word(match ac.kind() { AhoCorasickKind::DFA => 1, AhoCorasickKind::ContiguousNFA => 2, AhoCorasickKind::NoncontiguousNFA => 3, _ => 4 });
        self.word(mk_tag(ac.match_kind())); self.word(sk_tag(ac.start_kind()));
        self.word(ac.patterns_len());
        // Extrema of an empty collection have no mathematical/documented value.
        if ac.patterns_len() > 0 { self.word(ac.min_pattern_len()); self.word(ac.max_pattern_len()); }
    }
}
fn mk_tag(m: MatchKind) -> usize { match m { MatchKind::Standard => 1, MatchKind::LeftmostFirst => 2, MatchKind::LeftmostLongest => 3, _ => 4 } }
fn sk_tag(s: StartKind) -> usize { match s { StartKind::Unanchored => 1, StartKind::Anchored => 2, StartKind::Both => 3 } }
fn config(b: &mut AhoCorasickBuilder, r: &mut Rng) {
    b.kind([Some(AhoCorasickKind::DFA), None, Some(AhoCorasickKind::ContiguousNFA), Some(AhoCorasickKind::NoncontiguousNFA)][r.pick(4)])
        .match_kind([MatchKind::Standard, MatchKind::LeftmostFirst, MatchKind::LeftmostLongest][r.pick(3)])
        .start_kind([StartKind::Unanchored, StartKind::Anchored, StartKind::Both][r.pick(3)])
        .ascii_case_insensitive(r.pick(2) == 0).byte_classes(r.pick(2) == 0)
        .prefilter(r.pick(2) == 0).dense_depth(r.pick(5));
}
fn patterns(r: &mut Rng, i: usize, style: usize) -> Vec<Vec<u8>> {
    let n = match i % 16 {
        0 => 0, 1 => 1, 2 => 2 + r.pick(4), 3 => 4 + r.pick(13),
        4 => 12 + r.pick(79), 5 => 99, 6 => 100, 7 => 101,
        8 => 200 + r.pick(201), 9 => 1500, 10 => 2500, 11 => 4000,
        12 => r.pick(101), 13 => r.pick(13), 14 => r.pick(81), _ => 100 + r.pick(201),
    };
    let shared = r.bytes(1 + (i % 12), style);
    let mut pats: Vec<Vec<u8>> = Vec::new();
    for j in 0..n {
        let len = if i % 31 == 0 { r.pick(513) } else if n >= 1000 { 4 + r.pick(21) } else { r.pick(33) };
        let mut p = r.bytes(len, style);
        if style == 5 { p.splice(0..0, shared.iter().copied()); }
        if style == 6 && j > 0 {
            p = pats[r.pick(pats.len())].clone();
            match r.pick(4) {
                0 => {}, // duplicate, including repeated empty patterns
                1 => { p.truncate(r.pick(p.len()+1)); },
                2 => { let at = r.pick(p.len()+1); p.drain(..at); },
                _ => p.extend_from_slice(&r.bytes(1 + j % 8, style)),
            }
        }
        // Bound individual signatures even after repeated prefix extensions.
        p.truncate(512);
        pats.push(p);
    }
    // Randomize insertion priority while retaining ordered pattern semantics.
    for j in (1..pats.len()).rev() { let k = r.pick(j+1); pats.swap(j,k); }
    pats
}
fn haystack(r: &mut Rng, pats: &[Vec<u8>], i: usize, style: usize) -> Vec<u8> {
    let mut target = [0, 1, 8, 32, 256, 1024, 4096, 18000][r.pick(8)];
    // Bound output volume for duplicate/empty-heavy collections, rather than
    // treating predictable multi-million-match serializations as resource failures.
    if style == 6 { target = target.min(100_000 / pats.len().max(1)); }
    let mut hay = r.bytes(target, style);
    if i % 7 != 0 && !pats.is_empty() {
        for _ in 0..(1 + r.pick(40)) {
            let p = &pats[r.pick(pats.len())];
            let at = r.pick(hay.len()+1);
            let mut piece = p.clone();
            if i % 2 == 0 { for c in &mut piece { if r.pick(2)==0 { *c=c.to_ascii_uppercase(); } else { *c=c.to_ascii_lowercase(); } } }
            hay.splice(at..at, piece);
        }
    }
    if style == 6 { hay.truncate(100_000 / pats.len().max(1)); }
    hay
}
fn scan(ac: &AhoCorasick, hay: &[u8], out: &mut Out, r: &mut Rng) {
    out.metadata(ac);
    // Both supported and documented rejected anchored modes are observable.
    for anchor in [Anchored::No, Anchored::Yes] {
        let len = hay.len();
        let a = r.pick(len+1); let z = a + r.pick(len-a+1);
        for (start,end) in [(0,len), (a,z), (len,len)] {
            let input = Input::new(hay).range(start..end).anchored(anchor);
            out.result(ac.try_find(input.clone()));
            out.result(ac.try_find(input.clone().earliest(true)));
            match ac.try_find_iter(input.clone()) {
                Ok(it) => { out.word(0); out.list(it); },
                Err(e) => { out.word(1); out.err(e); },
            }
            if (anchor == Anchored::No && ac.start_kind()!=StartKind::Anchored)
                || (anchor == Anchored::Yes && ac.start_kind()!=StartKind::Unanchored) {
                out.boolean(ac.is_match(input));
            }
        }
        // Stateful overlapping calls continue to exhaustion, then a fresh state restarts.
        let input = Input::new(hay).anchored(anchor);
        for _ in 0..2 {
            let mut state = OverlappingState::start();
            let mut all = Vec::new();
            loop {
                match ac.try_find_overlapping(input.clone(), &mut state) {
                    Ok(()) => match state.get_match() {
                        Some(m) => all.push(m),
                        None => { out.word(0); out.list(all.into_iter()); out.opt(None); break; }
                    },
                    Err(e) => { out.word(1); out.err(e); break; }
                }
            }
        }
        match ac.try_find_overlapping_iter(input) {
            Ok(it) => { out.word(0); out.list(it); },
            Err(e) => { out.word(1); out.err(e); },
        }
    }
}
fn replace_and_stream(ac: &AhoCorasick, hay: &[u8], out: &mut Out, r: &mut Rng, no_empty_patterns: bool) {
    let repl: Vec<Vec<u8>> = (0..ac.patterns_len()).map(|_| { let len=r.pick(12); r.bytes(len,0) }).collect();
    if ac.start_kind()!=StartKind::Anchored {
        match ac.try_replace_all_bytes(hay, &repl) {
            Ok(bytes) => { out.word(0); out.bytes(&bytes); },
            Err(e) => { out.word(1); out.err(e); },
        }
        let stop_at = r.pick(8);
        let mut calls=0;
        let mut dst=r.bytes(3, 1);
        let mut callback=Out(Vec::new());
        let res=ac.try_replace_all_with_bytes(hay,&mut dst,|m,text,dst| {
            callback.mat(*m); callback.bytes(text);
            dst.extend_from_slice(&repl[m.pattern().as_usize()]);
            calls+=1; let keep_going=stop_at==0 || calls<stop_at; callback.boolean(keep_going); keep_going
        });
        match res { Ok(())=>out.word(0),Err(e)=>{out.word(1);out.err(e);} }
        out.word(calls); out.bytes(&callback.0); out.bytes(&dst);
    }
    match ac.try_stream_find_iter(hay) {
        Ok(it) => {
            out.word(0);
            let all: Result<Vec<_>,_>=it.collect();
            match all { Ok(ms)=>out.list(ms.into_iter()), Err(e)=>{out.bytes(b"io::Error");out.bytes(format!("{:?}",e.kind()).as_bytes());} }
        },
        Err(e) => { out.word(1); out.err(e); },
    }
    // Only successful I/O on supported configurations; no environment-specific errors.
    if ac.start_kind()!=StartKind::Anchored && ac.match_kind()==MatchKind::Standard && no_empty_patterns {
        let mut dst=Vec::new();
        match ac.try_stream_replace_all(hay,&mut dst,&repl) {
            Ok(())=>out.word(0), Err(e)=>{out.word(1);out.bytes(b"io::Error");out.bytes(format!("{:?}",e.kind()).as_bytes());}
        }
        out.bytes(&dst);
        let mut dst=Vec::new(); let mut callback=Out(Vec::new()); let mut calls=0;
        let res=ac.try_stream_replace_all_with(hay,&mut dst,|m,text,dst| {
            callback.mat(*m); callback.bytes(text); calls+=1;
            dst.write_all(&repl[m.pattern().as_usize()])
        });
        match res { Ok(())=>out.word(0), Err(e)=>{out.word(1);out.bytes(b"io::Error");out.bytes(format!("{:?}",e.kind()).as_bytes());} }
        out.word(calls);out.bytes(&callback.0);out.bytes(&dst);
    }
}
fn direct(pats: &[Vec<u8>], hay: &[u8], r: &mut Rng, out: &mut Out) -> Result<(), &'static str> {
    // The public conversion constructor must honour the source NFA's matching configuration.
    let mk=[MatchKind::Standard,MatchKind::LeftmostFirst,MatchKind::LeftmostLongest][r.pick(3)];
    let sk=[StartKind::Unanchored,StartKind::Anchored,StartKind::Both][r.pick(3)];
    let nn=nfa::noncontiguous::NFA::builder().match_kind(mk).ascii_case_insensitive(r.pick(2)==0).prefilter(r.pick(2)==0).build(pats).map_err(|_|"BuildError")?;
    let d=dfa::DFA::builder().start_kind(sk).byte_classes(r.pick(2)==0).build_from_noncontiguous(&nn).map_err(|_|"BuildError")?;
    out.word(mk_tag(d.match_kind()));out.word(d.patterns_len());
    for p in 0..d.patterns_len() { out.word(d.pattern_len(aho_corasick::PatternID::must(p))); }
    for anchored in [Anchored::No,Anchored::Yes] {
        let input=Input::new(hay).anchored(anchored);
        out.result(d.try_find(&input));
        match d.try_find_iter(input) { Ok(it)=>{out.word(0);out.list(it);},Err(e)=>{out.word(1);out.err(e);} }
    }
    Ok(())
}
fn case(i: usize) -> Result<Vec<u8>, &'static str> {
    let seed=std::env::var("CPB_SEED").unwrap_or_else(|_|"1".into()).parse::<u64>().map_err(|_|"SeedParseError")?;
    let mut r=Rng(seed ^ (i as u64).wrapping_mul(0xd1b54a32d192ed03) ^ 0x853c49e6748fea9b);
    let style=r.pick(7);
    let mut pats=patterns(&mut r,i,style);
    let hay=haystack(&mut r,&pats,i,style);
    let mut builder=AhoCorasick::builder();config(&mut builder,&mut r);
    let mut out=Out(Vec::new());
    let ac=builder.build(&pats).map_err(|_|"BuildError")?;
    scan(&ac,&hay,&mut out,&mut r);
    replace_and_stream(&ac,&hay,&mut out,&mut r,pats.iter().all(|p| !p.is_empty()));
    // Reconfiguration/reuse is public; retain the first automaton and its clone.
    let clone=ac.clone();
    let anchor=if ac.start_kind()==StartKind::Anchored { Anchored::Yes } else { Anchored::No };
    out.opt(clone.find(Input::new(&hay).anchored(anchor)));
    pats.truncate(1+r.pick(24));
    if i%3==0 { pats.reverse(); }
    if i%5==0 { pats.push(r.bytes(1+i%13,style)); }
    config(&mut builder,&mut r);
    let second=builder.build(&pats).map_err(|_|"BuildError")?;
    let hay2=haystack(&mut r,&pats,i+1,style);
    scan(&second,&hay2,&mut out,&mut r);
    out.opt(ac.find(Input::new(&hay).anchored(anchor)));
    direct(&pats,&hay2,&mut r,&mut out)?;
    // Explicit string paths use ASCII to meet UTF-8 boundary preconditions.
    let sp:Vec<String>=pats.iter().map(|p| p.iter().map(|b| (b'a'+b%26) as char).collect()).collect();
    builder.start_kind(StartKind::Unanchored);
    let string_ac=builder.build(&sp).map_err(|_|"BuildError")?;
    let sh:String=hay2.iter().map(|b| (b'a'+b%26) as char).collect();
    let sr:Vec<_>=(0..sp.len()).map(|j|format!("<{j}:{}>",r.pick(999))).collect();
    out.metadata(&string_ac);out.bytes(string_ac.replace_all(&sh,&sr).as_bytes());
    let mut dst=String::new();let mut cb=Out(Vec::new());let mut calls=0;
    string_ac.replace_all_with(&sh,&mut dst,|m,text,dst| { cb.mat(*m);cb.bytes(text.as_bytes());dst.push_str(&sr[m.pattern().as_usize()]);calls+=1;let keep=calls<3;cb.boolean(keep);keep });
    out.word(calls);out.bytes(&cb.0);out.bytes(dst.as_bytes());
    Ok(out.0)
}
fn main() {
    std::panic::set_hook(Box::new(|_| {}));
    let stdin=std::io::stdin();
    let mut stdout=std::io::stdout().lock();
    for line in stdin.lock().lines() {
        let i=line.unwrap().parse::<usize>().unwrap();
        let result=std::panic::catch_unwind(||case(i));
        let (data,tag)=match result {
            Ok(Ok(data))=>(data,0u8),
            Ok(Err(kind))=>(kind.as_bytes().to_vec(),1u8),
            Err(_)=>(b"RustPanic".to_vec(),1u8),
        };
        // A private binary frame carries canonical results to the supervisor.
        stdout.write_all(&[tag]).unwrap();
        stdout.write_all(&(data.len() as u64).to_le_bytes()).unwrap();
        stdout.write_all(&data).unwrap();
        stdout.flush().unwrap();
    }
}
