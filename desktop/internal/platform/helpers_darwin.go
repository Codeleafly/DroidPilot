//go:build darwin

package platform

import (
	"bytes"
	"context"
	"errors"
	"fmt"
	"image/png"
	"os"
	"os/exec"
	"path/filepath"
	"strconv"
	"strings"
	"time"

	"github.com/Codeleafly/OmniPilot/desktop/internal/protocol"
)

func macOSVersion() string {
	if out, err := exec.Command("sw_vers").Output(); err == nil {
		return parseMacOSVersion(string(out))
	}
	return "macOS"
}

func captureMacOSScreenshot(ctx context.Context, screen protocol.ScreenInfo, activeWin string) (protocol.CapturedScreen, error) {
	bin := "/usr/sbin/screencapture"
	if _, err := os.Stat(bin); err != nil {
		var lerr error
		bin, lerr = exec.LookPath("screencapture")
		if lerr != nil {
			return protocol.CapturedScreen{}, errors.New("screencapture binary not found on macOS")
		}
	}

	tmpDir, err := os.MkdirTemp("", "omnipilot-shot-*")
	if err != nil {
		return protocol.CapturedScreen{}, err
	}
	defer os.RemoveAll(tmpDir)
	outPath := filepath.Join(tmpDir, "shot.png")

	cmd := exec.CommandContext(ctx, bin, "-x", "-m", "-t", "png", outPath)
	if out, cerr := cmd.CombinedOutput(); cerr != nil {
		return protocol.CapturedScreen{}, fmt.Errorf("screencapture failed: %w (%s)", cerr, strings.TrimSpace(string(out)))
	}
	raw, err := os.ReadFile(outPath)
	if err != nil || len(raw) == 0 {
		return protocol.CapturedScreen{}, errors.New("screencapture produced empty PNG output")
	}

	if screen.Width > 0 && screen.Height > 0 {
		scaled, w, h, serr := scalePngIfNeeded(raw, screen.Width, screen.Height)
		if serr == nil && len(scaled) > 0 {
			raw = scaled
			screen.Width = w
			screen.Height = h
		}
	} else if cfg, derr := png.DecodeConfig(bytes.NewReader(raw)); derr == nil {
		screen = protocol.ScreenInfo{Width: cfg.Width, Height: cfg.Height, DensityDpi: 96}
	}

	return protocol.CapturedScreen{
		PngBytes:     raw,
		Method:       "desktop",
		Screen:       screen,
		ActiveWindow: activeWin,
	}, nil
}

func macOSLaunch(ctx context.Context, p protocol.LaunchParams) (string, error) {
	target := strings.TrimSpace(p.App)
	if target == "" {
		target = strings.TrimSpace(p.PackageName)
	}
	if target == "" {
		target = strings.TrimSpace(p.Component)
	}
	if target == "" {
		return "", errors.New("launch requires app")
	}

	isAppBundle := strings.HasSuffix(strings.ToLower(target), ".app")
	if !isAppBundle {
		if _, err := exec.LookPath(target); err == nil && !strings.Contains(target, " ") {
			cmd := exec.Command(target, p.Args...)
			if serr := cmd.Start(); serr == nil {
				go func() { _ = cmd.Wait() }()
				return target, nil
			}
		}
	}

	args := []string{"-a", target}
	if len(p.Args) > 0 {
		args = append(args, "--args")
		args = append(args, p.Args...)
	}
	if out, err := exec.CommandContext(ctx, "open", args...).CombinedOutput(); err != nil {
		return "", fmt.Errorf("failed to launch %q via open: %w (%s)", target, err, strings.TrimSpace(string(out)))
	}
	return target, nil
}

func macOSOpenURL(ctx context.Context, url string) error {
	if out, err := exec.CommandContext(ctx, "open", url).CombinedOutput(); err != nil {
		return fmt.Errorf("open URL failed: %w (%s)", err, strings.TrimSpace(string(out)))
	}
	return nil
}

func macOSGetClipboard(ctx context.Context) (string, error) {
	cmd := exec.CommandContext(ctx, "pbpaste")
	cmd.Env = append(os.Environ(), "LC_ALL=en_US.UTF-8")
	out, err := cmd.Output()
	if err != nil {
		return "", fmt.Errorf("pbpaste failed: %w", err)
	}
	return string(out), nil
}

func macOSSetClipboard(ctx context.Context, text string) error {
	cmd := exec.CommandContext(ctx, "pbcopy")
	cmd.Env = append(os.Environ(), "LC_ALL=en_US.UTF-8")
	cmd.Stdin = strings.NewReader(text)
	if out, err := cmd.CombinedOutput(); err != nil {
		return fmt.Errorf("pbcopy failed: %w (%s)", err, strings.TrimSpace(string(out)))
	}
	return nil
}

func macOSRecordCliAudio(ctx context.Context, durationSec int, source string) (protocol.AudioCaptureResult, error) {
	if source == "internal" {
		if _, err := exec.LookPath("ffmpeg"); err == nil {
			lctx, lcancel := context.WithTimeout(ctx, 2*time.Second)
			listOut, _ := exec.CommandContext(lctx, "ffmpeg", "-f", "avfoundation", "-list_devices", "true", "-i", "").CombinedOutput()
			lcancel()
			if dev, ok := parseAvfoundationLoopbackDevice(string(listOut)); ok {
				if wav, mono, ferr := recordFfmpegToWav(ctx, "avfoundation", dev, durationSec); ferr == nil {
					return makeAudioResult("internal", durationSec, wav, mono), nil
				}
			}
		}
		return protocol.AudioCaptureResult{}, errors.New("macOS internal audio capture requires a virtual loopback device (e.g. BlackHole) with ffmpeg, or use source \"mic\"")
	}

	if _, err := exec.LookPath("ffmpeg"); err == nil {
		if wav, mono, ferr := recordFfmpegToWav(ctx, "avfoundation", ":0", durationSec); ferr == nil {
			return makeAudioResult("mic", durationSec, wav, mono), nil
		}
	}

	if _, err := exec.LookPath("sox"); err == nil {
		tmpFile, err := os.CreateTemp("", "omnipilot-mac-audio-*.wav")
		if err == nil {
			tmpPath := tmpFile.Name()
			_ = tmpFile.Close()
			defer os.Remove(tmpPath)
			rctx, cancel := context.WithTimeout(ctx, time.Duration(durationSec+4)*time.Second)
			defer cancel()
			cmd := exec.CommandContext(rctx, "sox", "-d", "-r", "44100", "-c", "1", "-b", "16", tmpPath, "trim", "0", strconv.Itoa(durationSec))
			if err := cmd.Run(); err == nil {
				if raw, rerr := os.ReadFile(tmpPath); rerr == nil {
					if wav, mono, nerr := normalizeWavTo44100Mono16(raw); nerr == nil {
						return makeAudioResult("mic", durationSec, wav, mono), nil
					}
				}
			}
		}
	}

	return protocol.AudioCaptureResult{}, errors.New("macOS microphone audio capture unavailable (requires CoreAudio mic access, ffmpeg, or sox)")
}

func ShowConfirmDialog(ctx context.Context, title, description string) bool {
	script := buildMacOSConfirmScript(title, description)
	out, err := exec.CommandContext(ctx, "osascript", "-e", script).Output()
	if err != nil {
		return false
	}
	return isMacOSConfirmApproved(string(out))
}
