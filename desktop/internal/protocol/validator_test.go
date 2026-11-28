package protocol

import (
	"encoding/json"
	"testing"
)

func TestParseKeyCombo(t *testing.T) {
	toks, canon, err := ParseKeyCombo("ctrl+shift+w")
	if err != nil {
		t.Fatalf("unexpected error: %v", err)
	}
	if canon != "CTRL+SHIFT+W" || len(toks) != 3 {
		t.Fatalf("got %q (%v)", canon, toks)
	}

	toks2, canon2, err := ParseKeyCombo("cmd+space")
	if err != nil || canon2 != "META+SPACE" || toks2[0] != "META" {
		t.Fatalf("unexpected cmd+space parse: %v %q %v", err, canon2, toks2)
	}

	for _, bad := range []string{"", "ALT_F4", "CTRL+", "CTRL+A+B"} {
		if _, _, err := ParseKeyCombo(bad); err == nil {
			t.Fatalf("expected error for %q", bad)
		}
	}
}

func TestParseDesktopCommands(t *testing.T) {
	click, err := ParseClick(json.RawMessage(`{"x":100,"y":200,"button":"right","clicks":2}`))
	if err != nil || click.Button != "right" || click.Clicks != 2 {
		t.Fatalf("unexpected click parse: %+v err=%v", click, err)
	}
	if _, err := ParseClick(json.RawMessage(`{"x":-1,"y":10}`)); err == nil {
		t.Fatal("expected negative x failure")
	}
	if _, err := ParseScroll(json.RawMessage(`{"direction":"down","amount":5}`)); err != nil {
		t.Fatalf("unexpected scroll failure: %v", err)
	}
	if _, err := ParseWindows(json.RawMessage(`{"action":"focus"}`)); err == nil {
		t.Fatal("expected focus without target failure")
	}
	if _, err := ParseShell(json.RawMessage(`{"command":"echo hi"}`)); err != nil {
		t.Fatalf("unexpected shell parse failure: %v", err)
	}
}
