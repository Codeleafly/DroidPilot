package main

import (
	"bufio"
	"context"
	"encoding/json"
	"flag"
	"fmt"
	"os"
	"os/signal"
	"strings"
	"syscall"

	"github.com/Codeleafly/OmniPilot/desktop/internal/agent"
	"github.com/Codeleafly/OmniPilot/desktop/internal/auth"
	"github.com/Codeleafly/OmniPilot/desktop/internal/files"
	"github.com/Codeleafly/OmniPilot/desktop/internal/platform"
	"github.com/Codeleafly/OmniPilot/desktop/internal/protocol"
	"github.com/Codeleafly/OmniPilot/desktop/internal/safety"
	"github.com/Codeleafly/OmniPilot/desktop/internal/ws"
)

func main() {
	urlFlag := flag.String("url", "", "Smart connect URL from `omnipilot serve` or `omnipilot pair`")
	allowInsecure := flag.Bool("allow-insecure-ws", false, "Allow cleartext ws:// connections (local/testing only)")
	allowShell := flag.Bool("allow-shell", false, "Enable remote `shell` command execution (protected by safety confirmation)")
	confirmSensitive := flag.Bool("confirm-sensitive", true, "Require native OS approval prompt before file writes and shell commands")
	includeAll := flag.Bool("include-all", false, "Include non-interactive container nodes in UI tree dumps")
	rootDir := flag.String("root-dir", "", "Root directory accessible to `files` commands (default: user home)")
	deviceName := flag.String("name", "", "Custom device display name")
	stateDir := flag.String("state-dir", "", "Directory to persist agent device ID (default: ~/.omnipilot)")
	showVersion := flag.Bool("version", false, "Print agent version and exit")
	flag.Parse()

	if *showVersion {
		fmt.Printf("omnipilot-agent v%s (%s)\n", protocol.AppVersion, platform.NewDriver().Platform())
		return
	}

	connectURL := strings.TrimSpace(*urlFlag)
	if connectURL == "" && flag.NArg() > 0 {
		connectURL = strings.TrimSpace(flag.Arg(0))
	}
	if connectURL == "" {
		fmt.Fprintln(os.Stderr, "Usage: omnipilot-agent --url \"wss://.../?code=XXXX-XXXX\" [options]")
		flag.PrintDefaults()
		os.Exit(2)
	}

	drv := platform.NewDriver()
	fileBridge, err := files.NewBridge(*rootDir)
	if err != nil {
		fmt.Fprintf(os.Stderr, "Error initializing file bridge: %v\n", err)
		os.Exit(1)
	}
	deviceID, err := auth.LoadOrCreateDeviceID(*stateDir)
	if err != nil {
		fmt.Fprintf(os.Stderr, "Error initializing device ID: %v\n", err)
		os.Exit(1)
	}

	hostName := strings.TrimSpace(*deviceName)
	if hostName == "" {
		if h, herr := os.Hostname(); herr == nil && h != "" {
			hostName = h
		} else {
			hostName = drv.Platform() + "-desktop"
		}
	}

	gate := safety.NewGate(*confirmSensitive, *allowShell)
	gate.SetIncludeAllNodes(*includeAll)
	gate.SetPromptFunc(platform.ShowConfirmDialog)

	disp := &agent.Dispatcher{
		Driver:     drv,
		Gate:       gate,
		Files:      fileBridge,
		DeviceName: hostName,
	}

	var client *ws.Client
	client = ws.NewClient(
		deviceID,
		hostName,
		drv.Platform(),
		drv.OsVersion(),
		drv.Capabilities(),
		func(ctx context.Context, id, command string, rawParams json.RawMessage, uploaded []byte) {
			disp.Handle(ctx, client, id, command, rawParams, uploaded)
		},
		func(st ws.StatusUpdate) {
			if st.ErrorMessage != "" {
				fmt.Printf("[status] %s (%s): %s\n", st.State, st.Host, st.ErrorMessage)
			} else {
				fmt.Printf("[status] %s (%s)\n", st.State, st.Host)
			}
			if st.State == ws.StateConnected {
				screen, _ := drv.GetScreenInfo()
				_ = client.SendDeviceStatus(protocol.DeviceStatusMsg{
					Paused:       gate.IsPaused(),
					Permissions:  drv.Permissions(gate.AllowShell()),
					Screen:       screen,
					ActiveWindow: drv.ActiveWindowTitle(),
					Platform:     drv.Platform(),
					OsVersion:    drv.OsVersion(),
					DeviceName:   hostName,
					AppVersion:   protocol.AppVersion,
				})
			}
		},
	)

	if err := client.Connect(connectURL, *allowInsecure); err != nil {
		fmt.Fprintf(os.Stderr, "Connection failed: %v\n", err)
		os.Exit(1)
	}

	ctx, cancel := context.WithCancel(context.Background())
	defer cancel()

	platform.StartGlobalHotkeyMonitor(
		ctx,
		func() {
			paused := gate.TogglePaused()
			fmt.Printf("[safety] %s (via global hotkey)\n", map[bool]string{true: "PAUSED", false: "RESUMED"}[paused])
		},
		func() {
			fmt.Println("[safety] Disconnect requested via global hotkey")
			client.Disconnect(true)
			cancel()
		},
	)

	// Interactive terminal safety kill-switch controls (p=pause/resume, q=quit)
	go func() {
		scanner := bufio.NewScanner(os.Stdin)
		fmt.Println("Safety controls: press 'p' + Enter to Pause/Resume, 'q' + Enter (or Ctrl+C) to Disconnect.")
		for scanner.Scan() {
			switch strings.ToLower(strings.TrimSpace(scanner.Text())) {
			case "p", "pause":
				paused := gate.TogglePaused()
				fmt.Printf("[safety] %s\n", map[bool]string{true: "PAUSED", false: "RESUMED"}[paused])
			case "q", "quit", "exit":
				client.Disconnect(true)
				cancel()
				return
			}
		}
	}()

	sigCh := make(chan os.Signal, 2)
	signal.Notify(sigCh, os.Interrupt, syscall.SIGTERM)
	go func() {
		<-sigCh
		fmt.Println("\n[safety] Shutting down OmniPilot desktop agent...")
		client.Disconnect(true)
		cancel()
	}()

	client.Wait()
}
