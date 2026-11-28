package files

import (
	"bytes"
	"errors"
	"testing"
)

func TestStorageBridgeRoundTripAndTraversalBlock(t *testing.T) {
	root := t.TempDir()
	b, err := NewBridge(root)
	if err != nil {
		t.Fatal(err)
	}

	if ok, err := b.Mkdir("Docs/Sub"); err != nil || !ok {
		t.Fatalf("Mkdir failed: ok=%v err=%v", ok, err)
	}
	n, err := b.Write("Docs/Sub/hello.txt", []byte("world"))
	if err != nil || n != 5 {
		t.Fatalf("Write failed: n=%d err=%v", n, err)
	}
	got, err := b.Read("Docs/Sub/hello.txt")
	if err != nil || !bytes.Equal(got, []byte("world")) {
		t.Fatalf("Read failed: %q err=%v", got, err)
	}
	entries, err := b.List("Docs")
	if err != nil || len(entries) != 1 || !entries[0].IsDir || entries[0].Name != "Sub" {
		t.Fatalf("List unexpected: %+v err=%v", entries, err)
	}

	if _, err := b.Read("../../etc/passwd"); !errors.Is(err, ErrStoragePermission) {
		t.Fatalf("expected traversal error, got %v", err)
	}
}
