package files

import (
	"errors"
	"fmt"
	"os"
	"path/filepath"
	"sort"
	"strings"

	"github.com/Codeleafly/OmniPilot/desktop/internal/protocol"
)

var ErrStoragePermission = errors.New("storage permission or path violation")

type Bridge struct {
	root string
}

func NewBridge(rootDir string) (*Bridge, error) {
	if strings.TrimSpace(rootDir) == "" {
		home, err := os.UserHomeDir()
		if err != nil || home == "" {
			home, err = os.Getwd()
			if err != nil {
				return nil, err
			}
		}
		rootDir = home
	}
	abs, err := filepath.Abs(rootDir)
	if err != nil {
		return nil, err
	}
	resolved, err := filepath.EvalSymlinks(abs)
	if err != nil {
		resolved = filepath.Clean(abs)
	}
	return &Bridge{root: resolved}, nil
}

func (b *Bridge) Root() string { return b.root }

func (b *Bridge) withinRoot(target string) bool {
	rel, err := filepath.Rel(b.root, target)
	return err == nil && rel != ".." && !strings.HasPrefix(rel, ".."+string(filepath.Separator)) && !filepath.IsAbs(rel)
}

func (b *Bridge) resolveSafe(relativePath string, checkExistingSymlinks bool) (string, error) {
	if strings.ContainsRune(relativePath, '\x00') {
		return "", fmt.Errorf("%w: NUL byte in path", ErrStoragePermission)
	}
	normalized := strings.ReplaceAll(strings.TrimSpace(relativePath), "\\", "/")
	normalized = strings.TrimLeft(normalized, "/")

	candidate := b.root
	if normalized != "" {
		candidate = filepath.Join(b.root, filepath.FromSlash(normalized))
	}
	clean := filepath.Clean(candidate)

	if !b.withinRoot(clean) {
		return "", fmt.Errorf("%w: path escapes root directory: %s", ErrStoragePermission, relativePath)
	}

	if linfo, lerr := os.Lstat(clean); lerr == nil {
		realTarget, rerr := filepath.EvalSymlinks(clean)
		if rerr != nil {
			if linfo.Mode()&os.ModeSymlink != 0 {
				return "", fmt.Errorf("%w: dangling symlink not allowed: %s", ErrStoragePermission, relativePath)
			}
		} else {
			if !b.withinRoot(realTarget) {
				return "", fmt.Errorf("%w: symlink escapes root directory: %s", ErrStoragePermission, relativePath)
			}
			if checkExistingSymlinks || linfo.Mode()&os.ModeSymlink != 0 {
				return realTarget, nil
			}
		}
	}

	// Walk nearest existing ancestor to prevent reading/writing through an escaping or dangling symlink.
	cur := filepath.Dir(clean)
	for b.withinRoot(cur) {
		if _, lerr := os.Lstat(cur); lerr == nil {
			realAncestor, rerr := filepath.EvalSymlinks(cur)
			if rerr != nil || !b.withinRoot(realAncestor) {
				return "", fmt.Errorf("%w: ancestor symlink escapes root: %s", ErrStoragePermission, relativePath)
			}
			break
		}
		if cur == b.root {
			break
		}
		parent := filepath.Dir(cur)
		if parent == cur {
			break
		}
		cur = parent
	}

	return clean, nil
}

func (b *Bridge) List(relativePath string) ([]protocol.FileEntryDto, error) {
	dir, err := b.resolveSafe(relativePath, true)
	if err != nil {
		return nil, err
	}
	entries, err := os.ReadDir(dir)
	if err != nil {
		return nil, err
	}
	out := make([]protocol.FileEntryDto, 0, len(entries))
	for _, ent := range entries {
		info, ierr := ent.Info()
		size := int64(0)
		mod := int64(0)
		isDir := ent.IsDir()
		if ierr == nil {
			if !isDir {
				size = info.Size()
			}
			mod = info.ModTime().UnixMilli()
		}
		out = append(out, protocol.FileEntryDto{
			Name:       ent.Name(),
			Size:       size,
			IsDir:      isDir,
			ModifiedAt: mod,
		})
	}
	sort.Slice(out, func(i, j int) bool {
		if out[i].IsDir != out[j].IsDir {
			return out[i].IsDir
		}
		return strings.ToLower(out[i].Name) < strings.ToLower(out[j].Name)
	})
	return out, nil
}

func (b *Bridge) Read(relativePath string) ([]byte, error) {
	if strings.TrimSpace(strings.TrimLeft(relativePath, "/\\")) == "" {
		return nil, errors.New("target file path cannot be empty")
	}
	target, err := b.resolveSafe(relativePath, true)
	if err != nil {
		return nil, err
	}
	info, err := os.Stat(target)
	if err != nil {
		return nil, err
	}
	if info.IsDir() {
		return nil, fmt.Errorf("path is a directory: %s", relativePath)
	}
	return os.ReadFile(target)
}

func (b *Bridge) Write(relativePath string, data []byte) (int64, error) {
	if strings.TrimSpace(strings.TrimLeft(relativePath, "/\\")) == "" {
		return 0, errors.New("target file path cannot be empty")
	}
	target, err := b.resolveSafe(relativePath, false)
	if err != nil {
		return 0, err
	}
	if err := os.MkdirAll(filepath.Dir(target), 0o755); err != nil {
		return 0, err
	}
	if err := os.WriteFile(target, data, 0o644); err != nil {
		return 0, err
	}
	return int64(len(data)), nil
}

func (b *Bridge) Mkdir(relativePath string) (bool, error) {
	if strings.TrimSpace(strings.TrimLeft(relativePath, "/\\")) == "" {
		return false, errors.New("target directory path cannot be empty")
	}
	target, err := b.resolveSafe(relativePath, false)
	if err != nil {
		return false, err
	}
	if err := os.MkdirAll(target, 0o755); err != nil {
		return false, err
	}
	return true, nil
}
