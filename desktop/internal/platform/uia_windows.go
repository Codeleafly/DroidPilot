//go:build windows

package platform

import (
	"context"
	"runtime"
	"strings"
	"syscall"
	"unsafe"

	"github.com/Codeleafly/OmniPilot/desktop/internal/protocol"
)

var (
	modOle32    = syscall.NewLazyDLL("ole32.dll")
	modOleAut32 = syscall.NewLazyDLL("oleaut32.dll")

	procCoInitializeEx   = modOle32.NewProc("CoInitializeEx")
	procCoUninitialize   = modOle32.NewProc("CoUninitialize")
	procCoCreateInst     = modOle32.NewProc("CoCreateInstance")
	procSysFreeString    = modOleAut32.NewProc("SysFreeString")
	procSysStringByteLen = modOleAut32.NewProc("SysStringByteLen")
)

type winGUID struct {
	Data1 uint32
	Data2 uint16
	Data3 uint16
	Data4 [8]byte
}

var (
	clsidCUIAutomation = winGUID{0xFF48DBA4, 0x60EF, 0x4201, [8]byte{0xAA, 0x87, 0x54, 0x10, 0x3E, 0xEF, 0x59, 0x4E}}
	iidIUIAutomation   = winGUID{0x30CBE57D, 0xD9D0, 0x452A, [8]byte{0xAB, 0x13, 0x7A, 0xC5, 0xAC, 0x48, 0x25, 0xEE}}
)

func comMethod(obj uintptr, index int) uintptr {
	if obj == 0 {
		return 0
	}
	var vtbl uintptr
	copyMemory(unsafe.Pointer(&vtbl), obj, unsafe.Sizeof(vtbl))
	if vtbl == 0 {
		return 0
	}
	var method uintptr
	copyMemory(unsafe.Pointer(&method), vtbl+uintptr(index)*unsafe.Sizeof(method), unsafe.Sizeof(method))
	return method
}

func comRelease(obj uintptr) {
	if fn := comMethod(obj, 2); fn != 0 {
		_, _, _ = syscall.SyscallN(fn, obj)
	}
}

func bstrToString(bstr uintptr) string {
	if bstr == 0 {
		return ""
	}
	defer procSysFreeString.Call(bstr)
	byteLen, _, _ := procSysStringByteLen.Call(bstr)
	if byteLen < 2 || byteLen > 1024*1024 {
		return ""
	}
	units := make([]uint16, byteLen/2)
	copyMemory(unsafe.Pointer(&units[0]), bstr, uintptr(len(units)*2))
	return syscall.UTF16ToString(units)
}

func (d *WindowsDriver) DumpUITree(ctx context.Context, includeAll bool) ([]protocol.UiElementDto, string, error) {
	fg, _, _ := procGetForegroundWindow.Call()
	activeTitle := ""
	if fg != 0 {
		activeTitle = getWindowTitle(fg)
	}

	runtime.LockOSThread()
	defer runtime.UnlockOSThread()

	hrInit, _, _ := procCoInitializeEx.Call(0, 2) // COINIT_APARTMENTTHREADED
	if hrInit == 0 || hrInit == 1 {
		defer procCoUninitialize.Call()
	}

	var uia uintptr
	hr, _, _ := procCoCreateInst.Call(
		uintptr(unsafe.Pointer(&clsidCUIAutomation)),
		0,
		1|4, // CLSCTX_INPROC_SERVER | CLSCTX_LOCAL_SERVER
		uintptr(unsafe.Pointer(&iidIUIAutomation)),
		uintptr(unsafe.Pointer(&uia)),
	)
	if hr == 0 && uia != 0 {
		defer comRelease(uia)
		if elems := collectUIAElements(ctx, uia, fg, includeAll); len(elems) > 0 {
			return elems, activeTitle, nil
		}
	}

	// Fallback to Win32 EnumChildWindows when UIA returns no elements (e.g. elevated/legacy window)
	return collectChildHWNDTree(fg, includeAll), activeTitle, nil
}

func collectUIAElements(ctx context.Context, uia uintptr, fg uintptr, includeAll bool) []protocol.UiElementDto {
	var rootElem uintptr
	if fg != 0 {
		// IUIAutomation::ElementFromHandle (slot 6)
		hr, _, _ := syscall.SyscallN(comMethod(uia, 6), uia, fg, uintptr(unsafe.Pointer(&rootElem)))
		if hr != 0 {
			rootElem = 0
		}
	}
	if rootElem == 0 {
		// IUIAutomation::GetRootElement (slot 5)
		hr, _, _ := syscall.SyscallN(comMethod(uia, 5), uia, uintptr(unsafe.Pointer(&rootElem)))
		if hr != 0 || rootElem == 0 {
			return nil
		}
	}
	defer comRelease(rootElem)

	var walker uintptr
	// IUIAutomation::get_ControlViewWalker (slot 14)
	hr, _, _ := syscall.SyscallN(comMethod(uia, 14), uia, uintptr(unsafe.Pointer(&walker)))
	if hr != 0 || walker == 0 {
		return nil
	}
	defer comRelease(walker)

	out := make([]protocol.UiElementDto, 0, 64)
	walkUIA(ctx, walker, rootElem, 0, includeAll, &out)
	return out
}

func walkUIA(ctx context.Context, walker, elem uintptr, depth int, includeAll bool, out *[]protocol.UiElementDto) {
	if ctx.Err() != nil || depth > 24 || len(*out) >= 600 || elem == 0 {
		return
	}

	if dto, ok := readUIAElement(elem, len(*out), includeAll); ok {
		*out = append(*out, dto)
	}

	var child uintptr
	// IUIAutomationTreeWalker::GetFirstChildElement (slot 4)
	hr, _, _ := syscall.SyscallN(comMethod(walker, 4), walker, elem, uintptr(unsafe.Pointer(&child)))
	if hr != 0 || child == 0 {
		return
	}
	for child != 0 {
		if ctx.Err() != nil || len(*out) >= 600 {
			comRelease(child)
			return
		}
		walkUIA(ctx, walker, child, depth+1, includeAll, out)

		var next uintptr
		// IUIAutomationTreeWalker::GetNextSiblingElement (slot 6)
		hrNext, _, _ := syscall.SyscallN(comMethod(walker, 6), walker, child, uintptr(unsafe.Pointer(&next)))
		comRelease(child)
		if hrNext != 0 {
			break
		}
		child = next
	}
}

func readUIAElement(elem uintptr, idx int, includeAll bool) (protocol.UiElementDto, bool) {
	var rc winRect
	// get_CurrentBoundingRectangle (slot 43)
	hrRect, _, _ := syscall.SyscallN(comMethod(elem, 43), elem, uintptr(unsafe.Pointer(&rc)))
	if hrRect != 0 || rc.Right <= rc.Left || rc.Bottom <= rc.Top {
		return protocol.UiElementDto{}, false
	}

	var isOffscreen int32
	_, _, _ = syscall.SyscallN(comMethod(elem, 38), elem, uintptr(unsafe.Pointer(&isOffscreen)))
	if isOffscreen != 0 {
		return protocol.UiElementDto{}, false
	}

	var ctrlType int32
	_, _, _ = syscall.SyscallN(comMethod(elem, 21), elem, uintptr(unsafe.Pointer(&ctrlType)))

	var isEnabled int32
	_, _, _ = syscall.SyscallN(comMethod(elem, 28), elem, uintptr(unsafe.Pointer(&isEnabled)))

	var isFocusable int32
	_, _, _ = syscall.SyscallN(comMethod(elem, 27), elem, uintptr(unsafe.Pointer(&isFocusable)))

	var hasFocus int32
	_, _, _ = syscall.SyscallN(comMethod(elem, 26), elem, uintptr(unsafe.Pointer(&hasFocus)))

	var nameBstr, autoBstr, classBstr uintptr
	_, _, _ = syscall.SyscallN(comMethod(elem, 23), elem, uintptr(unsafe.Pointer(&nameBstr)))
	_, _, _ = syscall.SyscallN(comMethod(elem, 29), elem, uintptr(unsafe.Pointer(&autoBstr)))
	_, _, _ = syscall.SyscallN(comMethod(elem, 30), elem, uintptr(unsafe.Pointer(&classBstr)))

	name := strings.TrimSpace(bstrToString(nameBstr))
	autoID := strings.TrimSpace(bstrToString(autoBstr))
	className := strings.TrimSpace(bstrToString(classBstr))

	// UIA ControlType IDs: Button=50000, CheckBox=50002, ComboBox=50003, Edit=50004,
	// Hyperlink=50005, ListItem=50007, MenuItem=50011, RadioButton=50013, ScrollBar=50014,
	// TabItem=50019, TreeItem=50024, Document=50030
	clickable := ctrlType == 50000 || ctrlType == 50002 || ctrlType == 50003 || ctrlType == 50005 ||
		ctrlType == 50007 || ctrlType == 50011 || ctrlType == 50013 || ctrlType == 50019 || ctrlType == 50024
	editable := ctrlType == 50004 || ctrlType == 50030
	scrollable := ctrlType == 50014
	checkable := ctrlType == 50002 || ctrlType == 50013

	if !includeAll && name == "" && !clickable && !editable && !scrollable && isFocusable == 0 {
		return protocol.UiElementDto{}, false
	}

	bounds := protocol.BoundsDto{
		Left:   int(rc.Left),
		Top:    int(rc.Top),
		Right:  int(rc.Right),
		Bottom: int(rc.Bottom),
	}
	return protocol.UiElementDto{
		Index:       idx,
		Text:        name,
		ContentDesc: "",
		ResourceID:  autoID,
		ClassName:   className,
		Bounds:      bounds,
		Center:      protocol.PointDto{X: (bounds.Left + bounds.Right) / 2, Y: (bounds.Top + bounds.Bottom) / 2},
		Clickable:   clickable,
		Editable:    editable,
		Scrollable:  scrollable,
		Checkable:   checkable,
		Focused:     hasFocus != 0,
		Enabled:     isEnabled != 0,
	}, true
}

func collectChildHWNDTree(fg uintptr, includeAll bool) []protocol.UiElementDto {
	if fg == 0 {
		return []protocol.UiElementDto{}
	}
	out := make([]protocol.UiElementDto, 0, 32)
	enumWindowsWith(procEnumChildWindows, true, fg, func(hwnd uintptr) bool {
		if len(out) >= 400 {
			return false
		}
		vis, _, _ := procIsWindowVisible.Call(hwnd)
		if vis == 0 {
			return true
		}
		var rc winRect
		_, _, _ = procGetWindowRect.Call(hwnd, uintptr(unsafe.Pointer(&rc)))
		if rc.Right <= rc.Left || rc.Bottom <= rc.Top {
			return true
		}
		title := strings.TrimSpace(getWindowTitle(hwnd))
		cls := strings.TrimSpace(getWindowClass(hwnd))
		if !includeAll && title == "" {
			return true
		}
		bounds := protocol.BoundsDto{Left: int(rc.Left), Top: int(rc.Top), Right: int(rc.Right), Bottom: int(rc.Bottom)}
		out = append(out, protocol.UiElementDto{
			Index:     len(out),
			Text:      title,
			ClassName: cls,
			Bounds:    bounds,
			Center:    protocol.PointDto{X: (bounds.Left + bounds.Right) / 2, Y: (bounds.Top + bounds.Bottom) / 2},
			Clickable: true,
			Enabled:   true,
		})
		return true
	})
	return out
}
