//go:build windows

package platform

import (
	"bytes"
	"context"
	"encoding/binary"
	"errors"
	"fmt"
	"math"
	"runtime"
	"sync/atomic"
	"syscall"
	"time"
	"unsafe"

	"github.com/Codeleafly/OmniPilot/desktop/internal/human"
	"github.com/Codeleafly/OmniPilot/desktop/internal/protocol"
)

var (
	modWinmm = syscall.NewLazyDLL("winmm.dll")

	procWaveInOpen            = modWinmm.NewProc("waveInOpen")
	procWaveInPrepareHeader   = modWinmm.NewProc("waveInPrepareHeader")
	procWaveInUnprepareHeader = modWinmm.NewProc("waveInUnprepareHeader")
	procWaveInAddBuffer       = modWinmm.NewProc("waveInAddBuffer")
	procWaveInStart           = modWinmm.NewProc("waveInStart")
	procWaveInStop            = modWinmm.NewProc("waveInStop")
	procWaveInReset           = modWinmm.NewProc("waveInReset")
	procWaveInClose           = modWinmm.NewProc("waveInClose")
	procCoTaskMemFree         = modOle32.NewProc("CoTaskMemFree")
)

var (
	clsidMMDeviceEnumerator = winGUID{0xBCDE0395, 0xE52F, 0x467C, [8]byte{0x8E, 0x3D, 0xC4, 0x57, 0x92, 0x91, 0x69, 0x2E}}
	iidIMMDeviceEnumerator  = winGUID{0xA95664D2, 0x9614, 0x4F35, [8]byte{0xA7, 0x46, 0xDE, 0x8D, 0xB6, 0x36, 0x17, 0xE6}}
	iidIAudioClient         = winGUID{0x1CB9AD4C, 0xDBFA, 0x4C32, [8]byte{0xB1, 0x78, 0xC2, 0xF5, 0x68, 0xA7, 0x03, 0xB2}}
	iidIAudioCaptureClient  = winGUID{0xC8ADBD64, 0xE71E, 0x48A0, [8]byte{0xA4, 0xDE, 0x18, 0x5C, 0x39, 0x5C, 0xD3, 0x17}}
)

type winWaveFormatEx struct {
	WFormatTag      uint16
	NChannels       uint16
	NSamplesPerSec  uint32
	NAvgBytesPerSec uint32
	NBlockAlign     uint16
	WBitsPerSample  uint16
	CbSize          uint16
}

// winWaveFormatExPackedSize is C's sizeof(WAVEFORMATEX) under pshpack1 (18 bytes);
// Go rounds unsafe.Sizeof(winWaveFormatEx{}) to 20 for 4-byte uint32 alignment.
const winWaveFormatExPackedSize = unsafe.Offsetof(winWaveFormatEx{}.CbSize) + unsafe.Sizeof(winWaveFormatEx{}.CbSize)

type winWaveHdr struct {
	LpData          uintptr
	DwBufferLength  uint32
	DwBytesRecorded uint32
	DwUser          uintptr
	DwFlags         uint32
	DwLoops         uint32
	LpNext          uintptr
	Reserved        uintptr
}

func (d *WindowsDriver) RecordAudioWAV(ctx context.Context, durationSec int, source string) (protocol.AudioCaptureResult, error) {
	if durationSec < 1 {
		durationSec = 1
	}
	if durationSec > 60 {
		durationSec = 60
	}
	if source == "mic" {
		return recordMicWaveIn(ctx, durationSec)
	}
	return recordWasapiLoopback(ctx, durationSec)
}

func recordMicWaveIn(ctx context.Context, durationSec int) (protocol.AudioCaptureResult, error) {
	const sampleRate = 44100
	const channels = 1
	const bits = 16
	wfx := winWaveFormatEx{
		WFormatTag:      1, // WAVE_FORMAT_PCM
		NChannels:       channels,
		NSamplesPerSec:  sampleRate,
		NAvgBytesPerSec: sampleRate * channels * (bits / 8),
		NBlockAlign:     channels * (bits / 8),
		WBitsPerSample:  bits,
	}

	var hWaveIn uintptr
	mmres, _, _ := procWaveInOpen.Call(
		uintptr(unsafe.Pointer(&hWaveIn)),
		^uintptr(0), // WAVE_MAPPER
		uintptr(unsafe.Pointer(&wfx)),
		0, 0, 0,
	)
	if mmres != 0 || hWaveIn == 0 {
		return protocol.AudioCaptureResult{}, fmt.Errorf("waveInOpen mic failed (mmresult=%d)", mmres)
	}

	targetBytes := sampleRate * channels * (bits / 8) * durationSec
	buf := make([]byte, targetBytes)
	hdr := winWaveHdr{
		LpData:         uintptr(unsafe.Pointer(&buf[0])),
		DwBufferLength: uint32(len(buf)),
	}
	var pinner runtime.Pinner
	pinner.Pin(&buf[0])
	pinner.Pin(&hdr)
	defer pinner.Unpin()
	defer procWaveInClose.Call(hWaveIn)

	if r, _, _ := procWaveInPrepareHeader.Call(hWaveIn, uintptr(unsafe.Pointer(&hdr)), unsafe.Sizeof(hdr)); r != 0 {
		return protocol.AudioCaptureResult{}, fmt.Errorf("waveInPrepareHeader failed (%d)", r)
	}
	defer procWaveInUnprepareHeader.Call(hWaveIn, uintptr(unsafe.Pointer(&hdr)), unsafe.Sizeof(hdr))

	if r, _, _ := procWaveInAddBuffer.Call(hWaveIn, uintptr(unsafe.Pointer(&hdr)), unsafe.Sizeof(hdr)); r != 0 {
		return protocol.AudioCaptureResult{}, fmt.Errorf("waveInAddBuffer failed (%d)", r)
	}
	if r, _, _ := procWaveInStart.Call(hWaveIn); r != 0 {
		return protocol.AudioCaptureResult{}, fmt.Errorf("waveInStart failed (%d)", r)
	}

	deadline := time.Now().Add(time.Duration(durationSec)*time.Second + 500*time.Millisecond)
	for time.Now().Before(deadline) {
		if ctx.Err() != nil {
			break
		}
		if atomic.LoadUint32(&hdr.DwFlags)&0x00000001 != 0 { // WHDR_DONE
			break
		}
		if sleepCtx(ctx, 25*time.Millisecond) != nil {
			break
		}
	}
	_, _, _ = procWaveInStop.Call(hWaveIn)
	_, _, _ = procWaveInReset.Call(hWaveIn)
	if ctx.Err() != nil {
		return protocol.AudioCaptureResult{}, ctx.Err()
	}

	recorded := int(atomic.LoadUint32(&hdr.DwBytesRecorded))
	if recorded > len(buf) {
		recorded = len(buf)
	}
	pcm := buf[:recorded]
	header := human.BuildWavHeader(len(pcm), sampleRate, channels, bits)
	wav := append(header, pcm...)

	return protocol.AudioCaptureResult{
		WavBytes:           wav,
		DurationSec:        durationSec,
		Source:             "mic",
		SampleRate:         sampleRate,
		Channels:           channels,
		DrmOrOptOutWarning: false,
	}, nil
}

func recordWasapiLoopback(ctx context.Context, durationSec int) (protocol.AudioCaptureResult, error) {
	runtime.LockOSThread()
	defer runtime.UnlockOSThread()

	hrInit, _, _ := procCoInitializeEx.Call(0, 0) // COINIT_MULTITHREADED
	if hrInit == 0 || hrInit == 1 {
		defer procCoUninitialize.Call()
	}

	var enumPtr uintptr
	hr, _, _ := procCoCreateInst.Call(
		uintptr(unsafe.Pointer(&clsidMMDeviceEnumerator)),
		0,
		1|4,
		uintptr(unsafe.Pointer(&iidIMMDeviceEnumerator)),
		uintptr(unsafe.Pointer(&enumPtr)),
	)
	if hr != 0 || enumPtr == 0 {
		return protocol.AudioCaptureResult{}, fmt.Errorf("IMMDeviceEnumerator creation failed (hr=0x%x)", hr)
	}
	defer comRelease(enumPtr)

	var devPtr uintptr
	// GetDefaultAudioEndpoint(eRender=0, eConsole=0) -> slot 4
	hr, _, _ = syscall.SyscallN(comMethod(enumPtr, 4), enumPtr, 0, 0, uintptr(unsafe.Pointer(&devPtr)))
	if hr != 0 || devPtr == 0 {
		return protocol.AudioCaptureResult{}, fmt.Errorf("no default render audio endpoint (hr=0x%x)", hr)
	}
	defer comRelease(devPtr)

	var clientPtr uintptr
	// IMMDevice::Activate -> slot 3
	hr, _, _ = syscall.SyscallN(comMethod(devPtr, 3), devPtr, uintptr(unsafe.Pointer(&iidIAudioClient)), 1|4, 0, uintptr(unsafe.Pointer(&clientPtr)))
	if hr != 0 || clientPtr == 0 {
		return protocol.AudioCaptureResult{}, fmt.Errorf("IAudioClient Activate failed (hr=0x%x)", hr)
	}
	defer comRelease(clientPtr)

	var fmtPtr uintptr
	// IAudioClient::GetMixFormat -> slot 8
	hr, _, _ = syscall.SyscallN(comMethod(clientPtr, 8), clientPtr, uintptr(unsafe.Pointer(&fmtPtr)))
	if hr != 0 || fmtPtr == 0 {
		return protocol.AudioCaptureResult{}, fmt.Errorf("GetMixFormat failed (hr=0x%x)", hr)
	}
	defer procCoTaskMemFree.Call(fmtPtr)

	var mixFmt winWaveFormatEx
	copyMemory(unsafe.Pointer(&mixFmt), fmtPtr, winWaveFormatExPackedSize)
	isFloat := mixFmt.WFormatTag == 3 // WAVE_FORMAT_IEEE_FLOAT
	if mixFmt.WFormatTag == 0xFFFE {  // WAVE_FORMAT_EXTENSIBLE
		var subFmt winGUID
		copyMemory(unsafe.Pointer(&subFmt), fmtPtr+24, unsafe.Sizeof(subFmt))
		// KSDATAFORMAT_SUBTYPE_IEEE_FLOAT: 00000003-...
		isFloat = subFmt.Data1 == 3
	}

	// IAudioClient::Initialize(SHARED=0, LOOPBACK=0x00020000, 1sec=10_000_000, 0, fmtPtr, nil) -> slot 3
	hr, _, _ = syscall.SyscallN(comMethod(clientPtr, 3), clientPtr, 0, 0x00020000, 10_000_000, 0, fmtPtr, 0)
	if hr != 0 {
		return protocol.AudioCaptureResult{}, fmt.Errorf("IAudioClient Initialize loopback failed (hr=0x%x)", hr)
	}

	var capPtr uintptr
	// IAudioClient::GetService(IID_IAudioCaptureClient) -> slot 14
	hr, _, _ = syscall.SyscallN(comMethod(clientPtr, 14), clientPtr, uintptr(unsafe.Pointer(&iidIAudioCaptureClient)), uintptr(unsafe.Pointer(&capPtr)))
	if hr != 0 || capPtr == 0 {
		return protocol.AudioCaptureResult{}, fmt.Errorf("GetService IAudioCaptureClient failed (hr=0x%x)", hr)
	}
	defer comRelease(capPtr)

	// Start() -> slot 10
	hr, _, _ = syscall.SyscallN(comMethod(clientPtr, 10), clientPtr)
	if hr != 0 {
		return protocol.AudioCaptureResult{}, fmt.Errorf("IAudioClient Start failed (hr=0x%x)", hr)
	}
	defer syscall.SyscallN(comMethod(clientPtr, 11), clientPtr) // Stop()

	var monoPcm bytes.Buffer
	deadline := time.Now().Add(time.Duration(durationSec) * time.Second)
	bytesPerSample := int(mixFmt.WBitsPerSample) / 8
	chans := max(1, int(mixFmt.NChannels))
	frameSize := chans * max(1, bytesPerSample)

	var rawScratch []byte
	for time.Now().Before(deadline) {
		if ctx.Err() != nil {
			return protocol.AudioCaptureResult{}, ctx.Err()
		}
		var packetFrames uint32
		// GetNextPacketSize -> slot 5
		hr, _, _ = syscall.SyscallN(comMethod(capPtr, 5), capPtr, uintptr(unsafe.Pointer(&packetFrames)))
		if hr != 0 || packetFrames == 0 {
			if sleepCtx(ctx, 10*time.Millisecond) != nil {
				return protocol.AudioCaptureResult{}, ctx.Err()
			}
			continue
		}
		for packetFrames > 0 {
			var dataPtr uintptr
			var framesRead uint32
			var flags uint32
			// GetBuffer -> slot 3
			hr, _, _ = syscall.SyscallN(comMethod(capPtr, 3), capPtr, uintptr(unsafe.Pointer(&dataPtr)), uintptr(unsafe.Pointer(&framesRead)), uintptr(unsafe.Pointer(&flags)), 0, 0)
			if hr != 0 {
				break
			}
			nFrames := int(framesRead)
			if flags&0x2 != 0 || dataPtr == 0 { // AUDCLNT_BUFFERFLAGS_SILENT
				zeros := make([]byte, nFrames*2)
				monoPcm.Write(zeros)
			} else {
				rawLen := nFrames * frameSize
				if cap(rawScratch) < rawLen {
					rawScratch = make([]byte, rawLen)
				}
				raw := rawScratch[:rawLen]
				if rawLen > 0 {
					copyMemory(unsafe.Pointer(&raw[0]), dataPtr, uintptr(rawLen))
				}
				appendMono16(&monoPcm, raw, nFrames, chans, bytesPerSample, isFloat)
			}
			// ReleaseBuffer -> slot 4
			_, _, _ = syscall.SyscallN(comMethod(capPtr, 4), capPtr, uintptr(framesRead))
			hr, _, _ = syscall.SyscallN(comMethod(capPtr, 5), capPtr, uintptr(unsafe.Pointer(&packetFrames)))
			if hr != 0 {
				break
			}
		}
	}

	rawPcm := monoPcm.Bytes()
	if len(rawPcm) == 0 {
		// Pad expected silent PCM if Windows mix emitted zero packets while muted
		rawPcm = make([]byte, int(mixFmt.NSamplesPerSec)*2*durationSec)
	}
	resamp := resampleMono16(rawPcm, int(mixFmt.NSamplesPerSec), 44100)
	if len(resamp) == 0 {
		return protocol.AudioCaptureResult{}, errors.New("no loopback audio samples captured")
	}

	header := human.BuildWavHeader(len(resamp), 44100, 1, 16)
	wav := append(header, resamp...)
	return protocol.AudioCaptureResult{
		WavBytes:           wav,
		DurationSec:        durationSec,
		Source:             "internal",
		SampleRate:         44100,
		Channels:           1,
		DrmOrOptOutWarning: human.IsPcm16Silent(resamp),
	}, nil
}

func appendMono16(dst *bytes.Buffer, raw []byte, nFrames, chans, bps int, isFloat bool) {
	var tmp [2]byte
	for f := 0; f < nFrames; f++ {
		sum := 0.0
		base := f * chans * bps
		for c := 0; c < chans; c++ {
			off := base + c*bps
			if off+bps > len(raw) {
				break
			}
			switch {
			case isFloat && bps == 4:
				bits := binary.LittleEndian.Uint32(raw[off : off+4])
				v := float64(math.Float32frombits(bits))
				sum += human.Clamp(v, -1.0, 1.0) * 32767.0
			case bps == 1:
				sum += (float64(raw[off]) - 128.0) * 256.0
			case bps == 2:
				sum += float64(int16(binary.LittleEndian.Uint16(raw[off : off+2])))
			case bps == 3:
				u := uint32(raw[off]) | uint32(raw[off+1])<<8 | uint32(raw[off+2])<<16
				s := int32(u<<8) >> 8
				sum += float64(s) / 256.0
			case bps == 4:
				s := int32(binary.LittleEndian.Uint32(raw[off : off+4]))
				sum += float64(s) / 65536.0
			}
		}
		avg := int16(human.Clamp(math.Round(sum/float64(chans)), -32768, 32767))
		binary.LittleEndian.PutUint16(tmp[:], uint16(avg))
		dst.Write(tmp[:])
	}
}

func resampleMono16(in []byte, srcRate, dstRate int) []byte {
	if srcRate <= 0 || srcRate == dstRate || len(in) < 4 {
		return in
	}
	srcSamples := len(in) / 2
	dstSamples := int(math.Round(float64(srcSamples) * float64(dstRate) / float64(srcRate)))
	if dstSamples <= 0 {
		return nil
	}
	out := make([]byte, dstSamples*2)
	ratio := float64(srcSamples-1) / float64(max(1, dstSamples-1))
	for i := 0; i < dstSamples; i++ {
		pos := float64(i) * ratio
		idx := int(pos)
		frac := pos - float64(idx)
		s0 := float64(int16(binary.LittleEndian.Uint16(in[idx*2 : idx*2+2])))
		s1 := s0
		if idx+1 < srcSamples {
			s1 = float64(int16(binary.LittleEndian.Uint16(in[(idx+1)*2 : (idx+1)*2+2])))
		}
		val := int16(human.Clamp(math.Round(s0+(s1-s0)*frac), -32768, 32767))
		binary.LittleEndian.PutUint16(out[i*2:i*2+2], uint16(val))
	}
	return out
}
