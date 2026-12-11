// Supplemental public-API diagnostic; not used by the timed or fuzz drivers.
// Run explicitly: go run fuzz/table_api_probe.go. No expected values embedded.
package main

import (
	"crc32"
	"fmt"
)

func probe(poly uint32) {
	defer func() {
		if p := recover(); p != nil {
			fmt.Printf("poly=%08x reading/copying MakeTable result panicked: %T\n", poly, p)
		}
	}()
	tab := crc32.MakeTable(poly)
	fmt.Printf("poly=%08x MakeTable returned nil=%v\n", poly, tab == nil)
	word := tab[1]
	copyTab := *tab
	fmt.Printf("poly=%08x table[1]=%08x copy checksum=%08x\n", poly, word, crc32.Checksum([]byte("public table value copy"), &copyTab))
}

func main() {
	for _, poly := range []uint32{crc32.Castagnoli, crc32.IEEE, crc32.Koopman, 0xd5828281} {
		probe(poly)
	}
}
