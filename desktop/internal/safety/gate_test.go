package safety

import (
	"context"
	"testing"
	"time"
)

func TestSafetyGatePauseAndConfirmation(t *testing.T) {
	g := NewGate(true, false)
	g.SetPromptFunc(func(ctx context.Context, title, desc string) bool {
		return title == "AllowMe"
	})

	if !g.RequestConfirmationIfNeeded(context.Background(), "AllowMe", "ok") {
		t.Fatal("expected AllowMe confirmation to succeed")
	}
	if g.RequestConfirmationIfNeeded(context.Background(), "DenyMe", "no") {
		t.Fatal("expected DenyMe confirmation to fail")
	}

	g.SetConfirmSensitive(false)
	if !g.RequestConfirmationIfNeeded(context.Background(), "DenyMe", "auto") {
		t.Fatal("expected bypass when confirmSensitive is false")
	}

	start := time.Now()
	go func() {
		time.Sleep(30 * time.Millisecond)
		g.SetPaused(true)
	}()
	if g.AwaitDelayUnlessPaused(context.Background(), 5*time.Second) {
		t.Fatal("expected pause abort")
	}
	if time.Since(start) > time.Second {
		t.Fatal("pause abort took too long")
	}
}
