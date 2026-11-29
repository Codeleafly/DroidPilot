//go:build darwin && cgo

#ifndef OMNIPILOT_DARWIN_BRIDGE_H
#define OMNIPILOT_DARWIN_BRIDGE_H

#include <stdint.h>

typedef struct {
    int64_t id;
    int32_t pid;
    int32_t x;
    int32_t y;
    int32_t w;
    int32_t h;
    int32_t layer;
    int32_t focused;
    char *title;
    char *owner;
} OmniDarwinWindow;

typedef struct {
    char *text;
    char *desc;
    char *resid;
    char *cls;
    int32_t left;
    int32_t top;
    int32_t right;
    int32_t bottom;
    int32_t clickable;
    int32_t editable;
    int32_t scrollable;
    int32_t checkable;
    int32_t checked;
    int32_t focused;
    int32_t enabled;
} OmniDarwinUiNode;

int omni_darwin_get_screen_info(int *width, int *height, int *dpi);
int omni_darwin_get_cursor_pos(double *x, double *y);
int omni_darwin_move_mouse(double x, double y, int dragged_btn);
int omni_darwin_mouse_button(double x, double y, int btn, int down, int click_state);
int omni_darwin_scroll(int wheel_y, int wheel_x);
int omni_darwin_key_event(uint16_t keycode, uint64_t flags, int down);
int omni_darwin_type_utf16(const uint16_t *units, int len);

int omni_darwin_is_ax_trusted(void);
int omni_darwin_list_windows(OmniDarwinWindow **out_wins, int *out_count);
void omni_darwin_free_windows(OmniDarwinWindow *wins, int count);
int omni_darwin_focus_window_ax(int pid, const char *title_substr);
int omni_darwin_dump_ax_tree(int pid, int include_all, OmniDarwinUiNode **out_nodes, int *out_count);
void omni_darwin_free_ax_tree(OmniDarwinUiNode *nodes, int count);

int omni_darwin_record_mic_pcm16(int duration_sec, unsigned char **out_pcm, int *out_len);
void omni_darwin_free_bytes(unsigned char *ptr);

int omni_darwin_run_hotkey_monitor(void);
void omni_darwin_stop_hotkey_monitor(void);

#endif
