// Differential generator for the documented JSON encoder string domain.
// No expected outputs or reference-derived implementation data are used.
package main

import (
	"crypto/sha256"
	"encoding/binary"
	"encoding/json"
	"fmt"
	"hash"
	"os"
	"runtime"
	"strconv"
	"strings"
	"sync"
	"time"

	"go.uber.org/zap"
	"go.uber.org/zap/zapcore"
)

type rng struct{ state uint64 }

func (r *rng) next() uint64 {
	r.state += 0x9e3779b97f4a7c15
	z := r.state
	z = (z ^ (z >> 30)) * 0xbf58476d1ce4e5b9
	z = (z ^ (z >> 27)) * 0x94d049bb133111eb
	return z ^ (z >> 31)
}
func (r *rng) n(n int) int { return int(r.next() % uint64(n)) }

// Lengths include tiny values and transitions around common byte-buffer sizes.
func (r *rng) size(large bool) int {
	small := [...]int{0, 1, 2, 3, 4, 7, 8, 15, 16, 31, 32, 63, 64, 127, 128, 200, 511, 512, 1023, 1024, 2048}
	if large && r.n(8) == 0 {
		big := [...]int{4095, 4096, 8192, 16384, 65536}
		return big[r.n(len(big))]
	}
	return small[r.n(len(small))]
}
func (r *rng) text(n, mode int) string {
	b := make([]byte, 0, n+16)
	unicodeParts := [...]string{"é", "写入失败", "ファイル", "🚀", "ошибка", "\u2028", "\u2029", "�", "\U0010ffff", "\u0080", "\u07ff", "\u0800", "\uffff", "\U00010000"}
	invalid := [...]string{"\x80", "\xff", "\xc0\xaf", "\xe0\x80\x80", "\xed\xa0\x80", "\xf4\x90\x80\x80", "\xc2", "\xe2\x82", "\xf0\x9f\x92", "\xfe\xfd"}
	for len(b) < n {
		switch mode % 7 {
		case 0:
			const alphabet = "abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789 /?=&<>+'-_:.[]{}~!@#$%^*()|;"
			b = append(b, alphabet[r.n(len(alphabet))])
		case 1:
			const special = "\x00\x01\x02\x03\x04\x05\x06\x07\b\t\n\x0b\x0c\r\x0e\x0f\x10\x11\x12\x13\x14\x15\x16\x17\x18\x19\x1a\x1b\x1c\x1d\x1e\x1f\"\\"
			b = append(b, special[r.n(len(special))])
		case 2:
			b = append(b, unicodeParts[r.n(len(unicodeParts))]...)
		case 3:
			b = append(b, byte(r.next()))
		case 4:
			b = append(b, byte('a'+r.n(26)))
			if r.n(97) == 0 {
				b[len(b)-1] = "\n\r\t\"\\\x00"[r.n(6)]
			}
		case 5:
			if r.n(4) == 0 {
				b = append(b, invalid[r.n(len(invalid))]...)
			} else {
				b = append(b, byte(' '+r.n(95)))
			}
		case 6:
			if r.n(4) == 0 {
				b = append(b, byte(r.n(128)))
			} else {
				b = append(b, unicodeParts[r.n(len(unicodeParts))]...)
			}
		}
	}
	// Arbitrary truncation is intentional: malformed UTF-8 is explicitly in
	// the statement's domain for strings and direct byte-string values.
	return string(b[:n])
}
func (r *rng) key() string { return r.text(r.n(33), r.n(7)) }

const (
	textKind = iota
	bytesKind
	stringsKind
	byteStringsKind
	objectKind
	arrayKind
	binaryKind
	reflectedKind
	boolKind
	intKind
	durationKind
)

type node struct {
	id     uint64
	kind   int
	key, s string
	b      []byte
	ss     []string
	bss    [][]byte
	items  []*node
	num    int64
}

func (r *rng) value(kind, depth int, big bool) *node {
	v := &node{id: r.next(), kind: kind, key: r.key(), num: int64(r.next()%1000000000) - 500000000}
	switch kind {
	case textKind, bytesKind, binaryKind, reflectedKind:
		v.s = r.text(r.size(big), r.n(7))
		v.b = []byte(v.s)
		if len(v.b) == 0 && r.n(2) == 0 {
			v.b = nil
		}
	case stringsKind, byteStringsKind:
		count := r.n(40)
		if big && r.n(2) == 0 {
			count = 5000
		}
		for j := 0; j < count; j++ {
			s := r.text(r.n(129), r.n(7))
			v.ss = append(v.ss, s)
			// ByteStrings explicitly requires valid UTF-8 text.
			v.bss = append(v.bss, []byte(strings.ToValidUTF8(s, "�")))
		}
	case objectKind, arrayKind:
		count := r.n(8)
		for j := 0; j < count; j++ {
			k := r.n(durationKind + 1)
			if depth >= 3 && (k == objectKind || k == arrayKind) {
				k = textKind
			}
			// Large structures are selected at top level, avoiding explosion.
			v.items = append(v.items, r.value(k, depth+1, false))
		}
	}
	return v
}

type object struct {
	v *node
}

func (o object) MarshalLogObject(e zapcore.ObjectEncoder) error {
	for _, v := range o.v.items {
		v.field().AddTo(e)
	}
	return nil
}

type array struct {
	v *node
}

func (a array) MarshalLogArray(e zapcore.ArrayEncoder) error {
	for _, v := range a.v.items {
		switch v.kind {
		case textKind:
			e.AppendString(v.s)
		case bytesKind:
			e.AppendByteString(v.b)
		case stringsKind:
			for _, s := range v.ss {
				e.AppendString(s)
			}
		case byteStringsKind:
			for _, b := range v.bss {
				e.AppendByteString(b)
			}
		case objectKind:
			if err := e.AppendObject(object{v}); err != nil {
				return err
			}
		case arrayKind:
			if err := e.AppendArray(array{v}); err != nil {
				return err
			}
		case binaryKind:
			e.AppendByteString([]byte(strings.ToValidUTF8(v.s, "�")))
		case reflectedKind:
			if err := e.AppendReflected(v.s); err != nil {
				return err
			}
		case boolKind:
			e.AppendBool(v.num&1 != 0)
		case intKind:
			e.AppendInt64(v.num)
		case durationKind:
			e.AppendDuration(time.Duration(v.num))
		}
	}
	return nil
}
func (v *node) field() zapcore.Field {
	switch v.kind {
	case textKind:
		return zap.String(v.key, v.s)
	case bytesKind:
		return zap.ByteString(v.key, v.b)
	case stringsKind:
		return zap.Strings(v.key, v.ss)
	case byteStringsKind:
		return zap.ByteStrings(v.key, v.bss)
	case objectKind:
		return zap.Object(v.key, object{v})
	case arrayKind:
		return zap.Array(v.key, array{v})
	case binaryKind:
		return zap.Binary(v.key, v.b)
	case reflectedKind:
		switch v.id % 3 {
		case 0:
			return zap.Reflect(v.key, nil)
		case 1:
			return zap.Reflect(v.key, []string{v.s, "", v.key})
		default:
			return zap.Reflect(v.key, map[string]string{"value": v.s, "key": v.key})
		}
	case boolKind:
		return zap.Bool(v.key, v.num&1 != 0)
	case intKind:
		return zap.Int64(v.key, v.num)
	case durationKind:
		return zap.Duration(v.key, time.Duration(v.num))
	}
	panic("unreachable node kind")
}
func makeConfig(r *rng, i int) zapcore.EncoderConfig {
	c := zap.NewProductionEncoderConfig()
	switch i % 9 {
	case 1:
		c.MessageKey = ""
		c.LevelKey = ""
		c.TimeKey = ""
		c.NameKey = ""
		c.StacktraceKey = ""
	case 2:
		c.MessageKey = r.key()
		c.LevelKey = r.key()
		c.TimeKey = r.key()
		c.NameKey = r.key()
		c.CallerKey = r.key()
		c.FunctionKey = r.key()
		c.StacktraceKey = r.key()
	case 3:
		c.LineEnding = "\r\n"
	case 4:
		c.SkipLineEnding = true
	case 5:
		c.LineEnding = "" // documented default
	case 6:
		c.LineEnding = r.text(1+r.n(8), 0)
	case 7:
		prefix := r.text(1+r.n(20), r.n(7))
		c.EncodeName = func(s string, a zapcore.PrimitiveArrayEncoder) { a.AppendString(prefix + s) }
	case 8:
		c.EncodeName = zapcore.FullNameEncoder
		c.FunctionKey = r.key()
	}
	if r.n(2) == 0 {
		c.EncodeLevel = zapcore.CapitalLevelEncoder
	}
	switch r.n(6) {
	case 0:
		c.EncodeTime = zapcore.EpochTimeEncoder
	case 1:
		c.EncodeTime = zapcore.EpochMillisTimeEncoder
	case 2:
		c.EncodeTime = zapcore.EpochNanosTimeEncoder
	case 3:
		c.EncodeTime = zapcore.ISO8601TimeEncoder
	case 4:
		c.EncodeTime = zapcore.RFC3339TimeEncoder
	case 5:
		c.EncodeTime = zapcore.RFC3339NanoTimeEncoder
	}
	switch r.n(3) {
	case 0:
		c.EncodeDuration = zapcore.SecondsDurationEncoder
	case 1:
		c.EncodeDuration = zapcore.NanosDurationEncoder
	case 2:
		c.EncodeDuration = zapcore.StringDurationEncoder
	}
	return c
}
func frame(h hash.Hash, b []byte) {
	var n [8]byte
	binary.LittleEndian.PutUint64(n[:], uint64(len(b)))
	h.Write(n[:])
	h.Write(b)
}
func encode(h hash.Hash, e zapcore.Encoder, ent zapcore.Entry, fields []zapcore.Field) {
	buf, err := e.EncodeEntry(ent, fields)
	if err != nil {
		frame(h, []byte(fmt.Sprintf("error:%T", err)))
	} else {
		frame(h, []byte("ok"))
	}
	if buf != nil {
		frame(h, buf.Bytes())
		buf.Free()
	} else {
		frame(h, nil)
	}
}
func entry(r *rng, large bool) zapcore.Entry {
	e := zapcore.Entry{
		Level:      zapcore.Level(r.n(7) - 1),
		Time:       time.Unix(1500000000+int64(r.next()%500000000), int64(r.next()%1000000000)).UTC(),
		Message:    r.text(r.size(large), r.n(7)),
		LoggerName: r.text(r.n(80), r.n(7)),
		Stack:      r.text(r.n(160), r.n(7)),
	}
	if r.n(2) == 0 {
		// Caller paths are explicit logical paths, unrelated to temp directories.
		e.Caller = zapcore.EntryCaller{Defined: true, File: "service/pkg/" + r.text(1+r.n(40), 0) + ".go", Line: 1 + r.n(2000), Function: r.text(r.n(60), r.n(7))}
	}
	return e
}
func runCase(seed uint64, i int) (status, digest string) {
	h := sha256.New()
	status = "ok"
	defer func() {
		if p := recover(); p != nil {
			status = "uncaught"
			if e, ok := p.(runtime.Error); ok && (strings.Contains(e.Error(), "out of memory") || strings.Contains(e.Error(), "stack overflow")) {
				status = "resource"
			}
			h.Reset()
			frame(h, []byte(fmt.Sprintf("%T", p)))
		}
		digest = fmt.Sprintf("%x", h.Sum(nil))[:16]
	}()
	r := &rng{state: seed ^ (uint64(i)+1)*0xd1342543de82ef95}
	e := zapcore.NewJSONEncoder(makeConfig(r, i))
	// Exercise synchronous additions and accumulated context.
	owned := []byte(r.text(r.n(100), r.n(7)))
	e.AddByteString(r.key(), owned)
	for j, n := 0, 1+r.n(4); j < n; j++ {
		r.value(r.n(durationKind+1), 0, false).field().AddTo(e)
	}
	if i%4 == 0 {
		e.OpenNamespace(r.key())
		e.AddString(r.key(), r.text(r.n(128), r.n(7)))
	}
	clone := e.Clone()
	clone.AddString(r.key(), r.text(r.size(false), r.n(7)))
	clone.AddByteString(r.key(), []byte(r.text(r.size(false), r.n(7))))
	if i%5 == 0 {
		clone.OpenNamespace(r.key())
	}
	count := 3 + r.n(6)
	for call := 0; call < count; call++ {
		fields := make([]zapcore.Field, 0, 12)
		// Cycle the leading public field constructor, plus random companions.
		first := r.value((i+call)%(durationKind+1), 0, i%16 == 0)
		fields = append(fields, first.field())
		for j, n := 0, r.n(6); j < n; j++ {
			v := r.value(r.n(durationKind+1), 0, false)
			if r.n(4) == 0 {
				v.key = first.key
			} // documented duplicate keys
			fields = append(fields, v.field())
		}
		if r.n(4) == 0 {
			fields = append(fields, zap.Namespace(r.key()), zap.String(r.key(), r.text(r.n(200), r.n(7))))
		}
		ent := entry(r, i%16 == 0)
		target := e
		if call%2 == 1 {
			target = clone
		}
		encode(h, target, ent, fields)
		if r.n(3) == 0 {
			// Entry fields must not persist in the target encoder.
			encode(h, target, entry(r, false), nil)
		}
		if call == 1 {
			// A later change to the original must not reach the earlier clone.
			e.AddString(r.key(), r.text(1+r.n(100), r.n(7)))
		}
	}
	// Documented concurrent EncodeEntry / Clone with frozen shared context.
	// Inputs are generated sequentially; each request owns its result.
	if i%4 == 0 {
		n := 2 + r.n(4)
		entries := make([]zapcore.Entry, n)
		fields := make([][]zapcore.Field, n)
		for j := range entries {
			entries[j] = entry(r, false)
			fields[j] = []zapcore.Field{r.value(r.n(durationKind+1), 0, false).field()}
		}
		outputs := make([][]byte, n)
		var wg sync.WaitGroup
		for j := range entries {
			wg.Add(1)
			go func(j int) {
				defer wg.Done()
				sub := sha256.New()
				c := e.Clone()
				c.AddString("request", strconv.Itoa(j))
				encode(sub, c, entries[j], fields[j])
				encode(sub, e, entries[j], nil)
				outputs[j] = sub.Sum(nil)
			}(j)
		}
		wg.Wait()
		for _, out := range outputs {
			frame(h, out)
		}
	}

	return
}
func main() {
	runtime.GOMAXPROCS(1)
	start, err := strconv.Atoi(os.Args[1])
	if err != nil {
		panic(err)
	}
	end, err := strconv.Atoi(os.Args[2])
	if err != nil {
		panic(err)
	}
	seed := uint64(1)
	if s := os.Getenv("CPB_SEED"); s != "" {
		seed, err = strconv.ParseUint(s, 10, 64)
		if err != nil {
			panic(err)
		}
	}
	out := json.NewEncoder(os.Stdout)
	for i := start; i < end; i++ {
		st, h := runCase(seed, i)
		if err := out.Encode(struct {
			I  int    `json:"i"`
			St string `json:"st"`
			H  string `json:"h"`
		}{i, st, h}); err != nil {
			os.Exit(2)
		}
	}
}
