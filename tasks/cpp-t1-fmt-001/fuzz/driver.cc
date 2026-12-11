// Contract differential generator. No expected results or reference-derived data.
#include <fmt/format.h>
#include <fmt/xchar.h>
#include <fmt/compile.h>
#include <openssl/sha.h>
#include <algorithm>
#include <array>
#include <bit>
#include <cerrno>
#include <chrono>
#include <climits>
#include <cmath>
#include <cstdint>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <iterator>
#include <limits>
#include <list>
#include <locale>
#include <sstream>
#include <string>
#include <type_traits>
#include <typeinfo>
#include <vector>
#include <signal.h>
#include <sys/resource.h>
#include <unistd.h>

struct Random {
  uint64_t s;
  uint64_t next() {
    uint64_t z = (s += UINT64_C(0x9e3779b97f4a7c15));
    z = (z ^ (z >> 30)) * UINT64_C(0xbf58476d1ce4e5b9);
    z = (z ^ (z >> 27)) * UINT64_C(0x94d049bb133111eb);
    return z ^ (z >> 31);
  }
  size_t n(size_t limit) { return next() % limit; }
};

struct Transcript {
  SHA256_CTX ctx;
  Transcript() { SHA256_Init(&ctx); }
  void u64(uint64_t v) {
    unsigned char b[8];
    for (unsigned j=0; j<8; ++j) b[j] = static_cast<unsigned char>(v >> (8*j));
    SHA256_Update(&ctx, b, sizeof b);
  }
  template<class Char> void text(const Char* p, size_t n) {
    u64(n);
    if constexpr (std::is_same_v<Char,char>) {
      SHA256_Update(&ctx, p, n);
    } else {
      unsigned char b[1024];
      while (n) {
        size_t take = std::min(n, size_t(256));
        for (size_t j=0; j<take; ++j) {
          uint32_t v = static_cast<uint32_t>(p[j]);
          for (unsigned k=0; k<4; ++k) b[j*4+k] = static_cast<unsigned char>(v >> (8*k));
        }
        SHA256_Update(&ctx, b, take*4); p += take; n -= take;
      }
    }
  }
  template<class Char> void text(const std::basic_string<Char>& s) { text(s.data(),s.size()); }
  std::string finish() {
    unsigned char out[SHA256_DIGEST_LENGTH]; SHA256_Final(out, &ctx);
    static const char hex[]="0123456789abcdef";
    std::string s;
    for (int j=0; j<8; ++j) { s += hex[out[j] >> 4]; s += hex[out[j] & 15]; }
    return s;
  }
};

template<class Char> std::basic_string<Char> ascii(const char* p) {
  std::basic_string<Char> s;
  while (*p) s += Char(static_cast<unsigned char>(*p++));
  return s;
}

template<class Char> struct CustomOut {
  using iterator_category=std::output_iterator_tag;
  using value_type=void;
  using difference_type=std::ptrdiff_t;
  using pointer=void;
  using reference=void;
  Char* p;
  CustomOut& operator*() { return *this; }
  CustomOut& operator=(Char c) { *p=c; return *this; }
  CustomOut& operator++() { ++p; return *this; }
  CustomOut operator++(int) { auto old=*this; ++p; return old; }
};

template<class Char> struct Punct : std::numpunct<Char> {
  Char do_decimal_point() const override { return Char(','); }
  Char do_thousands_sep() const override { return Char('_'); }
  std::string do_grouping() const override { return "\3"; }
};

template<class Char> std::basic_string<Char> fill(Random& r) {
  static const char* narrow[]={" ",".","_","-","#","*","=","0","\t",":","é","Ω","中","😀","\x7f"};
  static const wchar_t* wide[]={L" ",L".",L"_",L"-",L"#",L"*",L"=",L"0",L"\t",L":",L"é",L"Ω",L"中",L"😀",L"\x7f"};
  size_t k=r.n(std::size(narrow));
  if constexpr (std::is_same_v<Char,char>) return narrow[k];
  else return wide[k];
}

template<class Char> std::basic_string<Char> text_value(Random& r, size_t row) {
  static const char* atoms[]={"a","Z","7"," ","-","{","}","\n","\t","é","中","😀","Ω"};
  static const wchar_t* watoms[]={L"a",L"Z",L"7",L" ",L"-",L"{",L"}",L"\n",L"\t",L"é",L"中",L"😀",L"Ω"};
  size_t n = row%17 == 0 ? r.n(1025) : r.n(65);
  std::basic_string<Char> s;
  for (size_t j=0; j<n; ++j) {
    size_t a=r.n(std::size(atoms)+1);
    if (a==std::size(atoms)) s += Char(0); // sized string: NUL is valid data
    else if constexpr (std::is_same_v<Char,char>) s += atoms[a];
    else s += watoms[a];
  }
  return s;
}

// Evaluate real public formatting calls at compile time; their actual results
// are serialized per case. Preparation fails if constant evaluation regresses.
struct ConstResult { std::array<char,2048> data{}; size_t size=0; size_t counted=0; };
consteval ConstResult constexpr_probe(int value, int width) {
  ConstResult result;
  fmt::basic_memory_buffer<char,2048> b;
  fmt::format_to(fmt::appender(b), FMT_COMPILE("[{:*^{}}]|{:=>{}}"), value,width,value,width+1);
  result.size=b.size();
  for (size_t j=0;j<b.size();++j) result.data[j]=b[j];
  result.counted=fmt::formatted_size(FMT_COMPILE("[{:*^{}}]|{:=>{}}"),value,width,value,width+1);
  return result;
}
constexpr auto probes=std::array{constexpr_probe(-42,0),constexpr_probe(17,41),
                                 constexpr_probe(0,100),constexpr_probe(902,600)};
constexpr auto wide_probe=[] {
  std::array<wchar_t,128> out{};
  fmt::format_to(out.data(),FMT_COMPILE(L"{:Ω^47}"),42);
  return out;
}();

int width(Random& r, size_t row) {
  static const int edges[]={0,1,2,3,7,8,15,16,31,32,39,40,41,63,64,65,99,100,101,
                            255,256,257,499,500,501,511,512,513,599,600,601,1023,1024,
                            1025,1999,2000,2999,3000,4095,4096};
  if (row%3==0) return edges[r.n(std::size(edges))];
  if (row%3==1) return int(r.n(121));
  return int(r.n(4097));
}

template<class Char, class T>
void exercise(const std::basic_string<Char>& spec, const T& value, int w, int precision,
              Random& r, Transcript& tr, size_t row) {
  auto f=fmt::runtime(spec);
  auto full=fmt::format(f,value,w,precision);
  tr.text(full);
  if constexpr (std::is_same_v<Char,char>) tr.u64(fmt::formatted_size(f,value,w,precision));
  else tr.u64(fmt::formatted_size(spec,value,w,precision));
  // Limits and destination sizes depend only on generated inputs, never on
  // output from the library under test. A 4096-column field, four-byte fill
  // and fixed framing fit in 16448 initialized code units.
  size_t limit;
  switch (row%7) {
    case 0: limit=0; break;
    case 1: limit=1; break;
    case 2: limit=40; break;
    case 3: limit=size_t(w)/2; break;
    case 4: limit=size_t(w)+10; break; // literal framing plus common padded width
    case 5: limit=16416; break; // above the largest valid output in this generator
    default: limit=r.n(4097); break;
  }
  // The complete initialized destination is observable: no automatic NUL and
  // untouched prefix/suffix guards, including a zero-sized output range.
  std::vector<Char> raw(limit+32,Char('~'));
  auto nr=fmt::format_to_n(raw.data()+8,limit,f,value,w,precision);
  tr.u64(nr.size); tr.u64(nr.out-(raw.data()+8)); tr.text(raw.data(),raw.size());

  const auto prefix=ascii<Char>("prefix|");
  switch (row%8) {
    case 0: {
      fmt::basic_memory_buffer<Char,32> b;
      b.append(prefix.data(),prefix.data()+prefix.size());
      if (r.n(2)) b.reserve(r.n(2049));
      auto end=fmt::format_to(fmt::basic_appender<Char>(b),f,value,w,precision);
      tr.text(b.data(),b.size());
      // Use the returned appender to observe its promised destination state.
      *end++=Char('!'); tr.text(b.data(),b.size());
      b.clear();
      fmt::format_to(fmt::basic_appender<Char>(b),f,value,w,precision);
      fmt::format_to(fmt::basic_appender<Char>(b),f,value,w+1,precision);
      tr.text(b.data(),b.size());
      b.resize(b.size()/2); tr.text(b.data(),b.size());
      break;
    }
    case 1: {
      std::basic_string<Char> b=prefix;
      auto end=fmt::format_to(std::back_inserter(b),f,value,w,precision);
      tr.text(b); *end++=Char('!'); tr.text(b);
      auto n=fmt::format_to_n(std::back_inserter(b),limit,f,value,w+1,precision);
      tr.u64(n.size); *n.out++=Char('?'); tr.text(b);
      break;
    }
    case 2: {
      std::vector<Char> b(prefix.begin(),prefix.end());
      auto end=fmt::format_to(std::back_inserter(b),f,value,w,precision);
      *end++=Char('!'); tr.text(b.data(),b.size());
      auto n=fmt::format_to_n(std::back_inserter(b),limit,f,value,w,precision);
      tr.u64(n.size); *n.out++=Char('?'); tr.text(b.data(),b.size());
      break;
    }
    case 3: {
      std::list<Char> b(prefix.begin(),prefix.end());
      auto end=fmt::format_to(std::back_inserter(b),f,value,w,precision);
      *end++=Char('!'); tr.text(std::basic_string<Char>(b.begin(),b.end()));
      auto n=fmt::format_to_n(std::back_inserter(b),limit,f,value,w,precision);
      tr.u64(n.size); *n.out++=Char('?'); tr.text(std::basic_string<Char>(b.begin(),b.end()));
      break;
    }
    case 4: {
      std::basic_ostringstream<Char> stream;
      stream << prefix;
      auto end=fmt::format_to(std::ostreambuf_iterator<Char>(stream),f,value,w,precision);
      *end++=Char('!'); tr.text(stream.str());
      auto n=fmt::format_to_n(std::ostreambuf_iterator<Char>(stream),limit,f,value,w,precision);
      tr.u64(n.size); *n.out++=Char('?'); tr.text(stream.str());
      break;
    }
    case 5: {
      std::vector<Char> b(16448,Char('~'));
      CustomOut<Char> start{b.data()+8};
      auto end=fmt::format_to(start,f,value,w,precision);
      tr.u64(end.p-start.p); tr.text(b.data(),b.size());
      auto n=fmt::format_to_n(start,limit,f,value,w,precision);
      tr.u64(n.size); tr.u64(n.out.p-start.p); tr.text(b.data(),b.size());
      break;
    }
    case 6: {
      std::vector<Char> b(16448,Char('~'));
      auto end=fmt::format_to(b.data()+8,f,value,w,precision);
      tr.u64(end-(b.data()+8)); tr.text(b.data(),b.size());
      break;
    }
    case 7: {
      fmt::basic_memory_buffer<Char> b;
      b.append(prefix.data(),prefix.data()+prefix.size());
      fmt::format_to(std::back_inserter(b),f,value,w,precision);
      tr.text(b.data(),b.size());
      fmt::format_to(std::back_inserter(b),f,value,w+1,precision);
      tr.text(b.data(),b.size());
      break;
    }
  }
}

template<class Char> std::basic_string<Char>
make_spec(Random& r, size_t row, const char* suffix, bool numeric, bool signednum=true) {
  auto s=ascii<Char>("{{row}}|");
  bool positional = (row%3!=0);
  s += ascii<Char>(positional ? "{0:" : "{:");
  if (row%5!=0) {
    if (row%7!=0) s+=fill<Char>(r);
    s+=Char("<>^"[r.n(3)]);
  }
  if (numeric) {
    if (signednum) switch (r.n(4)) {case 1:s+=Char('+');break;case 2:s+=Char(' ');break;case 3:s+=Char('-');break;}
    if (r.n(4)==0) s+=Char('#');
    if (r.n(4)==0) s+=Char('0');
  }
  if (row%4==0) {
    int static_width=width(r,row);
    if (static_width!=0) {
      auto digits=std::to_string(static_width);
      for (char c:digits) s+=Char(c);
    }
  } else s+=ascii<Char>(positional ? "{1}" : "{}");
  // Suffix precision uses explicit index for positional calls, automatic for
  // automatic calls; the third argument is precision in both cases.
  std::string tail=suffix;
  if (!positional) {
    size_t at=tail.find("{2}");
    if (at!=std::string::npos) {
      // Static width does not consume argument 1, so use static precision then.
      tail.replace(at,3,row%4==0 ? "3" : "{}");
    }
  }
  for (char c:tail) s+=Char(c);
  s+=ascii<Char>("}|end");
  return s;
}

template<class Char> void rows(Random& r, Transcript& tr, size_t n, size_t case_i) {
  for (size_t j=0;j<n;++j) {
    size_t row=j+case_i;
    int w=width(r,row), p=int(r.n(21));
    size_t type=r.n(8);
    if (type==0) {
      static const int64_t edge[]={0,1,-1,INT64_MIN,INT64_MAX,-128,127,255,256,-1000};
      int64_t value = row%3==0 ? edge[r.n(std::size(edge))] : std::bit_cast<int64_t>(r.next());
      const char* types[]={"d","x","X","o","b","B",""};
      auto f=make_spec<Char>(r,row,types[r.n(std::size(types))],true);
      exercise(f,value,w,p,r,tr,row);
    } else if (type==1) {
      uint64_t value = row%9==0 ? UINT64_MAX : r.next();
      const char* types[]={"d","x","X","o","b","B",""};
      // Sign options are reserved for signed numeric types.
      auto f=make_spec<Char>(r,row,types[r.n(std::size(types))],true,false);
      exercise(f,value,w,p,r,tr,row);
    } else if (type==2) {
      double v=std::ldexp(double(int64_t(r.n(2000001))-1000000),int(r.n(101))-50);
      if (row%17==0) v=-0.0;
      const char* types[]={"", ".{2}f", ".{2}F", ".{2}e", ".{2}E", ".{2}g", ".{2}G", ".{2}a", ".{2}A"};
      auto f=make_spec<Char>(r,row,types[r.n(std::size(types))],true);
      exercise(f,v,w,p,r,tr,row);
    } else if (type==3 || type==4) {
      auto v=text_value<Char>(r,row);
      const char* types[]={"","s","?",".{2}s",".{2}"};
      auto f=make_spec<Char>(r,row,types[r.n(std::size(types))],false);
      if (type==3) exercise(f,v,w,p,r,tr,row);
      else exercise(f,fmt::basic_string_view<Char>(v.data(),v.size()),w,p,r,tr,row);
    } else if (type==5) {
      bool v = r.n(2);
      const char* types[]={"","s","d","b","x"};
      auto f=make_spec<Char>(r,row,types[r.n(std::size(types))],false);
      exercise(f,v,w,p,r,tr,row);
    } else if (type==6) {
      Char v=Char(32+r.n(95));
      const char* types[]={"","c","?"};
      auto f=make_spec<Char>(r,row,types[r.n(std::size(types))],false);
      exercise(f,v,w,p,r,tr,row);
    } else {
      const void* v=nullptr;
      auto f=make_spec<Char>(r,row,"p",false);
      exercise(f,v,w,p,r,tr,row);
    }
  }
}

void compiled_and_named(Random& r, Transcript& tr) {
  int64_t v=std::bit_cast<int64_t>(r.next());
  int w=int(r.n(4097));
  int p=int(r.n(21));
  auto s=text_value<char>(r,0);
  fmt::memory_buffer b;
  fmt::format_to(fmt::appender(b),FMT_COMPILE("{0:*^{1}}|{2:_<{1}}|{3:=>{1}.{4}f}"),v,w,s,1234.5,p);
  tr.text(b.data(),b.size());
  tr.text(fmt::format(FMT_COMPILE("{0:*^{1}}|{0:0{1}x}"),v,w));
  tr.u64(fmt::formatted_size(FMT_COMPILE("{0:*^{1}}|{0:0{1}x}"),v,w));
  std::array<char,48> raw; raw.fill('~');
  auto end=fmt::format_to_n(raw.data(),r.n(49),FMT_COMPILE("{0:*^{1}}|{0:0{1}x}"),v,w);
  tr.u64(end.size); tr.u64(end.out-raw.data()); tr.text(raw.data(),raw.size());
  tr.text(fmt::format("{value:*> {width}}",fmt::arg("value",v),fmt::arg("width",w)));
}

std::string run_case(uint64_t seed, size_t i) {
  Random r{seed ^ (UINT64_C(0xd1b54a32d192ed03)*(i+1))};
  Transcript tr;
  const auto& probe=probes[r.n(probes.size())];
  tr.text(probe.data.data(),probe.size); tr.u64(probe.counted);
  tr.text(wide_probe.data(),wide_probe.size());
  size_t n = i%8==0 ? 512+r.n(513) : 32+r.n(97);
  if (i%16==1) n=1+r.n(8);
  if (i%2) rows<char>(r,tr,n,i);
  else rows<wchar_t>(r,tr,n,i);
  compiled_and_named(r,tr);
  std::locale loc(std::locale::classic(),new Punct<char>);
  std::locale wloc(std::locale::classic(),new Punct<wchar_t>);
  long long v=std::bit_cast<int64_t>(r.next());
  int w=int(r.n(4097));
  tr.text(fmt::format(loc,"{:_>{}L}|{:+{}.{}Lf}",v,w,1234567.125,w,int(r.n(21))));
  tr.u64(fmt::formatted_size(loc,"{:_>{}L}",v,w));
  tr.text(fmt::format(wloc,L"{:Ω^{}L}",v,w));
  tr.text(fmt::format("{value:*^{width}}|{value:x}",fmt::arg("value",v),fmt::arg("width",w)));
  tr.text(fmt::format(L"{value:Ω^{width}}|{value:x}",fmt::arg(L"value",v),fmt::arg(L"width",w)));
  return tr.finish();
}

std::string exception_hash(const char* type) { Transcript tr; tr.text(type,std::strlen(type)); return tr.finish(); }

// A range runs in one process. Async-signal-safe terminal case records let the
// harness resume the next case after timeout, stack exhaustion or a fault.
static uintptr_t stack_low=0;
static char timeout_line[128], resource_line[128], crash_line[128];
static size_t timeout_len=0, resource_len=0, crash_len=0;
static void deadline(int) {
  ssize_t ignored=write(STDOUT_FILENO,timeout_line,timeout_len); (void)ignored;
  _exit(0);
}
static void fault(int sig,siginfo_t* info,void*) {
  // Alternate-stack handler distinguishes stack exhaustion from other faults.
  auto address=reinterpret_cast<uintptr_t>(info->si_addr);
  bool stack = sig==SIGSEGV && address>=stack_low-(1u<<20) && address<stack_low+(1u<<20);
  const char* line=stack ? resource_line : crash_line;
  size_t len=stack ? resource_len : crash_len;
  ssize_t ignored=write(STDOUT_FILENO,line,len); (void)ignored;
  _exit(0);
}
void driver_limits() {
  rlimit mem{1024ull*1024*1024,1024ull*1024*1024}; setrlimit(RLIMIT_AS,&mem);
  rlimit stack{16ull*1024*1024,16ull*1024*1024}; setrlimit(RLIMIT_STACK,&stack);
  // The active stack is near this local; leave a one-MiB band for the guard.
  char local; stack_low=reinterpret_cast<uintptr_t>(&local)-stack.rlim_cur;
  static char emergency[65536]; stack_t alternate{emergency,0,sizeof emergency};
  sigaltstack(&alternate,nullptr);
  struct sigaction sa{}; sa.sa_sigaction=fault; sa.sa_flags=SA_SIGINFO|SA_ONSTACK;
  sigemptyset(&sa.sa_mask);
  sigaction(SIGSEGV,&sa,nullptr); sigaction(SIGABRT,&sa,nullptr);
  sigaction(SIGFPE,&sa,nullptr); sigaction(SIGBUS,&sa,nullptr);
  struct sigaction timer{}; timer.sa_handler=deadline;
  sigemptyset(&timer.sa_mask); sigaction(SIGALRM,&timer,nullptr);
  rlimit core{0,0}; setrlimit(RLIMIT_CORE,&core);
}
int main(int argc,char** argv) {
  if (argc!=3) return 2;
  const size_t start=std::strtoull(argv[1],nullptr,10), stop=std::strtoull(argv[2],nullptr,10);
  const uint64_t seed=std::getenv("CPB_SEED") ? std::strtoull(std::getenv("CPB_SEED"),nullptr,10) : 1;
  int timeout_s=std::getenv("CPB_CASE_TIMEOUT_S") ? std::atoi(std::getenv("CPB_CASE_TIMEOUT_S")) : 30;
  timeout_s=std::max(1,timeout_s);
  driver_limits();
  const auto timeout_hash=exception_hash("timeout"), resource_hash=exception_hash("resource"), crash_hash=exception_hash("crash");
  for (size_t i=start;i<stop;++i) {
    timeout_len=std::snprintf(timeout_line,sizeof timeout_line,
        "{\"i\":%zu,\"st\":\"timeout\",\"h\":\"%s\"}\n",i,timeout_hash.c_str());
    resource_len=std::snprintf(resource_line,sizeof resource_line,
        "{\"i\":%zu,\"st\":\"resource\",\"h\":\"%s\"}\n",i,resource_hash.c_str());
    crash_len=std::snprintf(crash_line,sizeof crash_line,
        "{\"i\":%zu,\"st\":\"crash\",\"h\":\"%s\"}\n",i,crash_hash.c_str());
    const char* status="ok"; std::string hash;
    alarm(static_cast<unsigned>(timeout_s));
    try { hash=run_case(seed,i); }
    catch (const std::bad_alloc&) { status="resource"; hash=exception_hash("std::bad_alloc"); }
    catch (const std::exception& e) { status="uncaught"; hash=exception_hash(typeid(e).name()); }
    catch (...) { status="uncaught"; hash=exception_hash("non-std-exception"); }
    alarm(0);
    std::printf("{\"i\":%zu,\"st\":\"%s\",\"h\":\"%s\"}\n",i,status,hash.c_str());
    std::fflush(stdout);
  }
}
