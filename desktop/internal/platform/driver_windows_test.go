//go:build windows

package platform

import (
	"testing"
	"unsafe"
)

func TestWindowsStructsAndVirtualKeys(t *testing.T) {
	if unsafe.Sizeof(uintptr(0)) == 8 {
		if sz := unsafe.Sizeof(winInput{}); sz != 40 {
			t.Fatalf("expected sizeof(INPUT)=40 on 64-bit Windows, got %d", sz)
		}
		if sz := unsafe.Sizeof(winPointerTouchInfo{}); sz != 144 {
			t.Fatalf("expected sizeof(POINTER_TOUCH_INFO)=144 on 64-bit Windows, got %d", sz)
		}
	}
	if sz := winWaveFormatExPackedSize; sz != 18 {
		t.Fatalf("expected packed WAVEFORMATEX byte size=18, got %d", sz)
	}
	if off := unsafe.Offsetof(winWaveFormatEx{}.NSamplesPerSec); off != 4 {
		t.Fatalf("expected WAVEFORMATEX.nSamplesPerSec offset=4, got %d", off)
	}
	if off := unsafe.Offsetof(winWaveFormatEx{}.CbSize); off != 16 {
		t.Fatalf("expected WAVEFORMATEX.cbSize offset=16, got %d", off)
	}
	if sz := unsafe.Sizeof(winWaveFormatEx{}); sz != 20 {
		t.Fatalf("expected Go 4-byte-aligned sizeof(winWaveFormatEx)=20, got %d", sz)
	}
	for _, k := range []string{"CTRL", "W", "UP", "DOWN", "LEFT", "RIGHT", "F12", "META", "DELETE", "ESCAPE"} {
		if vk, _, ok := winVirtualKey(k); !ok || vk == 0 {
			t.Fatalf("missing virtual key mapping for %q", k)
		}
	}
	if _, ext, ok := winVirtualKey("UP"); !ok || !ext {
		t.Fatal("expected UP arrow to set extended key flag")
	}
}
