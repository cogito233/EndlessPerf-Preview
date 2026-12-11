// Differential tests through public APIs only. Each case has an isolated process
// and a real deadline; ephemeral listener addresses never enter its hash.
package main

import (
	"bytes"
	"context"
	"crypto/sha256"
	"encoding/binary"
	"encoding/json"
	"fmt"
	"hash"
	"io"
	"io/ioutil"
	"log"
	"math/rand"
	"net"
	"net/http"
	"net/url"
	"os"
	"os/exec"
	"reflect"
	"runtime"
	"sort"
	"strconv"
	"strings"
	"sync"
	"syscall"
	"time"

	"github.com/caddyserver/caddy/v2"
	_ "github.com/caddyserver/caddy/v2/modules/caddyhttp"
	_ "github.com/caddyserver/caddy/v2/modules/caddyhttp/headers"
	_ "github.com/caddyserver/caddy/v2/modules/caddytls/standardstek"
)

type record struct {
	I  int    `json:"i"`
	St string `json:"st"`
	H  string `json:"h"`
}

func put(h hash.Hash, s string) {
	var b [8]byte
	binary.LittleEndian.PutUint64(b[:], uint64(len(s)))
	h.Write(b[:])
	io.WriteString(h, s)
}
func short(s string) string { h := sha256.Sum256([]byte(s)); return fmt.Sprintf("%x", h[:8]) }
func rngFor(i int) *rand.Rand {
	s := sha256.Sum256([]byte(os.Getenv("CPB_SEED") + ":" + strconv.Itoa(i)))
	return rand.New(rand.NewSource(int64(binary.LittleEndian.Uint64(s[:8]))))
}
func word(r *rand.Rand, n int) string {
	const abc = "abCDef0123456789_-"
	b := make([]byte, n)
	for i := range b {
		b[i] = abc[r.Intn(len(abc))]
	}
	return string(b)
}
func choose(r *rand.Rand, xs []string) string { return xs[r.Intn(len(xs))] }
func template(r *rand.Rand, keys []string, mode, count int) string {
	var b strings.Builder
	for k := 0; k < count; k++ {
		if mode != 1 {
			b.WriteString(choose(r, []string{"|", " / ", "<li>", "\n", "α="}))
		}
		if r.Intn(8) == 0 {
			b.WriteString(word(r, r.Intn(40)))
		}
		b.WriteString("{" + keys[r.Intn(len(keys))] + "}")
	}
	if mode == 2 {
		b.WriteString(" |unknown={unregistered.name}| tail")
	}
	if mode == 3 {
		b.WriteString(" tail{not-closed")
	}
	if mode == 4 {
		b.WriteString(" literal } {{other.literal}} end")
	}
	return b.String()
}

// Map's callback shape differs across snapshots. Adapt its function type, not
// its semantics: a provider over disjoint keys whose values change between calls.
func addMap(rep caddy.Replacer, values map[string]string) {
	method := reflect.ValueOf(rep).MethodByName("Map")
	ft := method.Type().In(0)
	fn := reflect.MakeFunc(ft, func(args []reflect.Value) []reflect.Value {
		if len(args) == 0 {
			return []reflect.Value{reflect.ValueOf(values)}
		}
		val, ok := values[args[0].String()]
		return []reflect.Value{reflect.ValueOf(val), reflect.ValueOf(ok)}
	})
	method.Call([]reflect.Value{fn})
}
func apiCase(r *rand.Rand, i int, h hash.Hash) {
	rep := caddy.NewReplacer()
	n := 1 + r.Intn(32)
	var keys []string
	mapped := map[string]string{}
	for k := 0; k < n; k++ {
		key := fmt.Sprintf("custom.k%d", k)
		val := word(r, r.Intn(96))
		if k%2 == 0 {
			rep.Set(key, val)
		} else {
			mapped[key] = val
		}
		keys = append(keys, key)
	}
	addMap(rep, mapped)
	must(os.Setenv("CPB_FUZZ_VALUE", word(r, 24)))
	must(os.Setenv("CPB_FUZZ_EMPTY", ""))
	keys = append(keys, "env.cpb_fuzz_value", "env.cpb_fuzz_empty", "system.os", "system.arch", "system.slash")
	// Include no-token and empty inputs as well as mixed tokens.
	put(h, rep.ReplaceAll("", "fallback"))
	put(h, rep.ReplaceAll("plain α text }", ""))
	for stage := 0; stage < 4; stage++ {
		if stage == 1 {
			for k := 0; k < n; k++ {
				key := fmt.Sprintf("custom.k%d", k)
				if k%2 == 0 {
					rep.Set(key, word(r, r.Intn(24)))
				} else {
					mapped[key] = word(r, r.Intn(24))
				}
			}
			os.Setenv("CPB_FUZZ_VALUE", word(r, 12))
		}
		if stage == 2 {
			for k := 0; k < n; k += 2 {
				rep.Delete(fmt.Sprintf("custom.k%d", k))
			}
		}
		if stage == 3 {
			for k := 0; k < n; k += 2 {
				rep.Set(fmt.Sprintf("custom.k%d", k), "")
			}
		}
		for call := 0; call < 24; call++ {
			count := 1 + r.Intn(128)
			mode := (i/3 + call) % 5
			in := template(r, keys, mode, count)
			if call%11 == 0 {
				in = word(r, r.Intn(64000)) + " " + in
			}
			empty := choose(r, []string{"", "-", "EMPTY", "空"})
			put(h, rep.ReplaceAll(in, empty))
		}
	}
}
func canonicalResponse(resp *http.Response, body []byte) []byte {
	var b bytes.Buffer
	enc := json.NewEncoder(&b)
	enc.Encode(resp.StatusCode)
	enc.Encode(resp.Close)
	enc.Encode(body)
	var keys []string
	for k := range resp.Header {
		switch strings.ToLower(k) {
		case "date", "content-length", "transfer-encoding", "connection":
			continue
		}
		keys = append(keys, k)
	}
	sort.Strings(keys)
	for _, k := range keys {
		enc.Encode(http.CanonicalHeaderKey(k))
		enc.Encode(resp.Header[k])
	}
	return b.Bytes()
}
func must(err error) {
	if err != nil {
		panic(err)
	}
}
func httpCase(r *rand.Rand, i int, h hash.Hash) {
	// One fresh server per case, using the public JSON configuration entry point.
	ln, err := net.Listen("tcp", "127.0.0.1:0")
	must(err)
	addr := ln.Addr().String()
	ln.Close()
	reqHeaders := r.Intn(81)
	queries := r.Intn(65)
	cookies := r.Intn(9)
	keys := []string{"http.request.method", "http.request.uri", "http.request.uri.path", "http.request.uri.path.file", "http.request.uri.path.dir", "http.request.uri.query", "http.request.host", "http.request.hostport", "http.request.port", "http.request.scheme", "http.request.header.x-set-input"}
	for k := 0; k < reqHeaders; k++ {
		keys = append(keys, fmt.Sprintf("http.request.header.x-input-%d", k))
	}
	for k := 0; k < queries; k++ {
		keys = append(keys, fmt.Sprintf("http.request.uri.query.q%d", k))
	}
	for k := 0; k < cookies; k++ {
		keys = append(keys, fmt.Sprintf("http.request.cookie.Cookie%d", k))
	}
	// Indexed labels and path parts are ordinary public placeholder names.
	for k := 0; k < 4; k++ {
		keys = append(keys, fmt.Sprintf("http.request.host.labels.%d", k), fmt.Sprintf("http.request.uri.path.%d", k))
	}
	keys = append(keys, "http.request.header.x-absent", "http.request.uri.query.absent", "http.request.cookie.Absent")
	mode := (i / 3) % 5
	body := template(r, keys, mode, 1+r.Intn(128))
	if i%13 == 0 {
		body = word(r, r.Intn(64000)) + "\n" + body
	}
	if i%17 == 0 {
		body = ""
	}
	if i%19 == 0 {
		body = word(r, 3500)
	}
	status := []int{200, 201, 202, 203, 206, 400, 404, 418}[r.Intn(8)]
	sh := map[string][]string{"Content-Type": {"text/plain; charset=utf-8"}, "X-Static": {word(r, 12)}, "X-Echo": {"{http.request.header.x-request-id}"}}
	// Header templates stay legal field values; body templates can contain UTF-8/newlines.
	for k := 0; k < 1+r.Intn(8); k++ {
		sh[fmt.Sprintf("X-Out-%d", k)] = []string{"start {" + keys[r.Intn(len(keys))] + "} end", "second"}
	}
	sh["X-Remove"] = []string{"remove-value"}
	sh["X-{http.request.header.x-field}"] = []string{"field {http.request.header.x-request-id}"}
	if body != "" {
		body += "\nstatic header:{http.response.header.x-static}"
	}
	sr := map[string]interface{}{"handler": "static_response", "status_code": status, "body": body, "headers": sh, "close": i%11 == 0}
	if i%7 == 0 {
		sr["status_code"] = "{http.request.header.x-status}"
	}
	handles := []interface{}{}
	if i%3 == 2 {
		// Disjoint operations avoid dependence on map order. Request state changes
		// are visible to all later placeholder evaluation in this request.
		middleware := map[string]interface{}{
			"handler": "headers",
			"request": map[string]interface{}{"add": map[string][]string{"X-Changed": {"{http.request.header.x-request-id}"}}, "set": map[string][]string{"X-Set-Input": {"literal", "second"}}, "delete": []string{"X-Delete"}},
			"response": map[string]interface{}{
				"add":    map[string][]string{"X-Added": {"v {http.request.header.x-request-id}", "other"}},
				"set":    map[string][]string{"X-Set": {"set literal", "second"}},
				"delete": []string{"X-Remove"}, "deferred": i%2 == 0,
			},
		}
		if i%4 != 0 {
			required := status
			if i%4 == 1 {
				required = status / 100
			}
			if i%4 == 3 {
				required = 599
			}
			middleware["response"].(map[string]interface{})["require"] = map[string]interface{}{"status_code": []int{required}, "headers": map[string][]string{"X-Static": sh["X-Static"]}}
		}
		handles = append(handles, middleware)
		body += "\nchanged:{http.request.header.x-changed} response:{http.response.header.x-added} set:{http.request.header.x-set-input} deleted:{http.request.header.x-delete}"
		sr["body"] = body
	}
	handles = append(handles, sr)
	cfg := map[string]interface{}{"apps": map[string]interface{}{"http": map[string]interface{}{"servers": map[string]interface{}{"fuzz": map[string]interface{}{"listen": []string{addr}, "automatic_https": map[string]bool{"disable": true}, "routes": []interface{}{map[string]interface{}{"handle": handles}}}}}}}
	raw, err := json.Marshal(cfg)
	must(err)
	must(caddy.Load(bytes.NewReader(raw)))
	defer caddy.Stop()
	// Build all request inputs before concurrency, so RNG order is deterministic.
	clients := []int{1, 2, 4, 8, 24, 32, 40, 48}[r.Intn(8)]
	perClient := 2 + r.Intn(5)
	total := clients * perClient
	requests := make([]*http.Request, total)
	for k := 0; k < total; k++ {
		path := choose(r, []string{"/", "/a/b/file.txt", "/one//two/", "/caf%C3%A9/a%20b", "/./x/../z"})
		path += word(r, 1+r.Intn(18))
		q := url.Values{}
		for n := 0; n < queries; n++ {
			q.Add(fmt.Sprintf("q%d", n), choose(r, []string{"", word(r, 24), "a b+&=é"}))
			if n%5 == 0 {
				q.Add(fmt.Sprintf("q%d", n), word(r, 8))
			}
		}
		method := choose(r, []string{"GET", "POST", "PUT", "PATCH", "DELETE", "OPTIONS", "HEAD"})
		request, err := http.NewRequest(method, "http://"+addr+path+"?"+q.Encode(), nil)
		must(err)
		request.Host = choose(r, []string{"a.b.example.test:8443", "example.test", "[::1]:8088", "127.0.0.1:80", "single"})
		request.Header.Set("X-Request-Id", fmt.Sprintf("%d-%d-%s", i, k, word(r, 12)))
		request.Header.Set("X-Delete", "remove")
		request.Header.Set("X-Set-Input", "before")
		request.Header.Set("X-Field", fmt.Sprintf("F%d", k%7))
		request.Header.Set("X-Status", strconv.Itoa(status))
		for n := 0; n < reqHeaders; n++ {
			name := fmt.Sprintf("X-Input-%d", n)
			request.Header.Add(name, word(r, r.Intn(80)))
			if n%7 == 0 {
				request.Header.Add(name, word(r, 24))
			}
		}
		for n := 0; n < cookies; n++ {
			request.AddCookie(&http.Cookie{Name: fmt.Sprintf("Cookie%d", n), Value: word(r, r.Intn(32))})
		}
		requests[k] = request
	}
	outputs := make([][]byte, total)
	errs := make([]error, total)
	var wg sync.WaitGroup
	for c := 0; c < clients; c++ {
		wg.Add(1)
		go func(c int) {
			defer wg.Done()
			tr := &http.Transport{Proxy: nil, MaxIdleConnsPerHost: 1, DisableCompression: true}
			defer tr.CloseIdleConnections()
			client := &http.Client{Transport: tr, Timeout: 5 * time.Second, CheckRedirect: func(*http.Request, []*http.Request) error { return http.ErrUseLastResponse }}
			for n := 0; n < perClient; n++ {
				k := c*perClient + n
				resp, err := client.Do(requests[k])
				if err != nil {
					errs[k] = err
					continue
				}
				body, err := ioutil.ReadAll(resp.Body)
				resp.Body.Close()
				if err != nil {
					errs[k] = err
					continue
				}
				outputs[k] = canonicalResponse(resp, body)
			}
		}(c)
	}
	wg.Wait()
	for k := range outputs {
		if errs[k] != nil {
			panic(errs[k])
		} else {
			put(h, string(outputs[k]))
		}
	}
}
func caseRecord(i int) (rec record) {
	rec = record{I: i, St: "ok"}
	defer func() {
		if v := recover(); v != nil {
			if os.Getenv("CPB_FUZZ_DEBUG") != "" {
				fmt.Fprintf(os.Stderr, "case %d: %T: %v\n", i, v, v)
			}
			rec.St = "uncaught"
			rec.H = short(fmt.Sprintf("%T", v))
		}
	}()
	r := rngFor(i)
	h := sha256.New()
	if i%3 == 0 {
		apiCase(r, i, h)
	} else {
		httpCase(r, i, h)
	}
	rec.H = fmt.Sprintf("%x", h.Sum(nil)[:8])
	return
}
func main() {
	log.SetOutput(ioutil.Discard)
	runtime.GOMAXPROCS(1)
	if len(os.Args) == 3 && os.Args[1] == "--case" {
		i, _ := strconv.Atoi(os.Args[2])
		home, err := ioutil.TempDir("", "cpbfuzz_home_")
		must(err)
		defer os.RemoveAll(home)
		os.Setenv("XDG_DATA_HOME", home)
		os.Setenv("XDG_CONFIG_HOME", home)
		json.NewEncoder(os.Stdout).Encode(caseRecord(i))
		return
	}
	start, _ := strconv.Atoi(os.Args[1])
	end, _ := strconv.Atoi(os.Args[2])
	seconds, err := strconv.Atoi(os.Getenv("CPB_CASE_TIMEOUT_S"))
	if err != nil || seconds < 1 {
		seconds = 30
	}
	for i := start; i < end; i++ {
		ctx, cancel := context.WithTimeout(context.Background(), time.Duration(seconds)*time.Second)
		cmd := exec.CommandContext(ctx, os.Args[0], "--case", strconv.Itoa(i))
		var out, stderr bytes.Buffer
		cmd.Stdout = &out
		cmd.Stderr = &stderr
		err := cmd.Run()
		rec := record{I: i, St: "crash", H: short("process exit")}
		if ctx.Err() != nil {
			rec.St = "timeout"
			rec.H = short("timeout")
		} else if err == nil {
			if json.Unmarshal(out.Bytes(), &rec) != nil {
				rec = record{I: i, St: "crash", H: short("invalid output")}
			}
		} else if strings.Contains(stderr.String(), "out of memory") || strings.Contains(stderr.String(), "stack overflow") || (cmd.ProcessState != nil && cmd.ProcessState.Sys().(syscall.WaitStatus).Signal() == syscall.SIGKILL) {
			rec.St = "resource"
			rec.H = short("resource")
		}
		cancel()
		json.NewEncoder(os.Stdout).Encode(rec)
	}
}
