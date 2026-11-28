//go:build darwin && cgo

#include "darwin_bridge.h"

#include <ApplicationServices/ApplicationServices.h>
#include <AudioToolbox/AudioToolbox.h>
#include <CoreFoundation/CoreFoundation.h>
#include <CoreGraphics/CoreGraphics.h>
#include <ctype.h>
#include <pthread.h>
#include <stdlib.h>
#include <string.h>
#include <unistd.h>

extern void omniDarwinOnHotkey(int id);

static char *cfstr_to_cstr(CFTypeRef ref) {
    if (!ref || CFGetTypeID(ref) != CFStringGetTypeID()) {
        return NULL;
    }
    CFStringRef s = (CFStringRef)ref;
    CFIndex len = CFStringGetLength(s);
    CFIndex maxSize = CFStringGetMaximumSizeForEncoding(len, kCFStringEncodingUTF8) + 1;
    char *buf = (char *)malloc((size_t)maxSize);
    if (!buf) {
        return NULL;
    }
    if (!CFStringGetCString(s, buf, maxSize, kCFStringEncodingUTF8)) {
        free(buf);
        return NULL;
    }
    return buf;
}

static char *dup_empty(const char *s) {
    if (!s) {
        char *out = (char *)malloc(1);
        if (out) out[0] = '\0';
        return out;
    }
    return strdup(s);
}

static int ci_contains(const char *hay, const char *needle) {
    if (!needle || !needle[0]) return 1;
    if (!hay) return 0;
    size_t nlen = strlen(needle);
    for (const char *p = hay; *p; p++) {
        size_t i = 0;
        while (i < nlen && p[i] && tolower((unsigned char)p[i]) == tolower((unsigned char)needle[i])) {
            i++;
        }
        if (i == nlen) return 1;
    }
    return 0;
}

int omni_darwin_get_screen_info(int *width, int *height, int *dpi) {
    CGDirectDisplayID mainID = CGMainDisplayID();
    CGRect bounds = CGDisplayBounds(mainID);
    int w = (int)bounds.size.width;
    int h = (int)bounds.size.height;
    if (w <= 0 || h <= 0) {
        return 0;
    }
    int outDpi = 96;
    CGDisplayModeRef mode = CGDisplayCopyDisplayMode(mainID);
    if (mode) {
        size_t pixW = CGDisplayModeGetPixelWidth(mode);
        CGDisplayModeRelease(mode);
        if (pixW > 0 && bounds.size.width > 0.0) {
            double scale = (double)pixW / bounds.size.width;
            if (scale >= 1.0) {
                outDpi = (int)(96.0 * scale + 0.5);
            }
        }
    }
    *width = w;
    *height = h;
    *dpi = outDpi;
    return 1;
}

int omni_darwin_get_cursor_pos(double *x, double *y) {
    CGEventRef ev = CGEventCreate(NULL);
    if (!ev) {
        return 0;
    }
    CGPoint pt = CGEventGetLocation(ev);
    CFRelease(ev);
    *x = pt.x;
    *y = pt.y;
    return 1;
}

int omni_darwin_move_mouse(double x, double y, int dragged_btn) {
    CGEventType type = kCGEventMouseMoved;
    CGMouseButton btn = kCGMouseButtonLeft;
    if (dragged_btn == 1) {
        type = kCGEventLeftMouseDragged;
        btn = kCGMouseButtonLeft;
    } else if (dragged_btn == 2) {
        type = kCGEventRightMouseDragged;
        btn = kCGMouseButtonRight;
    } else if (dragged_btn == 3) {
        type = kCGEventOtherMouseDragged;
        btn = kCGMouseButtonCenter;
    }
    CGEventRef ev = CGEventCreateMouseEvent(NULL, type, CGPointMake(x, y), btn);
    if (!ev) {
        return 0;
    }
    if (dragged_btn == 3) {
        CGEventSetIntegerValueField(ev, kCGMouseEventButtonNumber, 2);
    }
    CGEventPost(kCGHIDEventTap, ev);
    CFRelease(ev);
    return 1;
}

int omni_darwin_mouse_button(double x, double y, int btn, int down, int click_state) {
    CGEventType type;
    CGMouseButton cgBtn;
    if (btn == 2) {
        type = down ? kCGEventRightMouseDown : kCGEventRightMouseUp;
        cgBtn = kCGMouseButtonRight;
    } else if (btn == 3) {
        type = down ? kCGEventOtherMouseDown : kCGEventOtherMouseUp;
        cgBtn = kCGMouseButtonCenter;
    } else {
        type = down ? kCGEventLeftMouseDown : kCGEventLeftMouseUp;
        cgBtn = kCGMouseButtonLeft;
    }
    CGEventRef ev = CGEventCreateMouseEvent(NULL, type, CGPointMake(x, y), cgBtn);
    if (!ev) {
        return 0;
    }
    if (btn == 3) {
        CGEventSetIntegerValueField(ev, kCGMouseEventButtonNumber, 2);
    }
    if (click_state > 0) {
        CGEventSetIntegerValueField(ev, kCGMouseEventClickState, (int64_t)click_state);
    }
    CGEventPost(kCGHIDEventTap, ev);
    CFRelease(ev);
    return 1;
}

int omni_darwin_scroll(int wheel_y, int wheel_x) {
    CGEventRef ev = CGEventCreateScrollWheelEvent(NULL, kCGScrollEventUnitLine, 2, (int32_t)wheel_y, (int32_t)wheel_x);
    if (!ev) {
        return 0;
    }
    CGEventPost(kCGHIDEventTap, ev);
    CFRelease(ev);
    return 1;
}

int omni_darwin_key_event(uint16_t keycode, uint64_t flags, int down) {
    CGEventRef ev = CGEventCreateKeyboardEvent(NULL, (CGKeyCode)keycode, down ? true : false);
    if (!ev) {
        return 0;
    }
    CGEventSetFlags(ev, (CGEventFlags)flags);
    CGEventPost(kCGHIDEventTap, ev);
    CFRelease(ev);
    return 1;
}

int omni_darwin_type_utf16(const uint16_t *units, int len) {
    if (!units || len <= 0) {
        return 1;
    }
    int offset = 0;
    while (offset < len) {
        int chunk = len - offset;
        if (chunk > 16) chunk = 16;

        CGEventRef downEv = CGEventCreateKeyboardEvent(NULL, 0, true);
        if (!downEv) return 0;
        CGEventSetFlags(downEv, 0);
        CGEventKeyboardSetUnicodeString(downEv, (UniCharCount)chunk, (const UniChar *)(units + offset));
        CGEventPost(kCGHIDEventTap, downEv);
        CFRelease(downEv);

        CGEventRef upEv = CGEventCreateKeyboardEvent(NULL, 0, false);
        if (!upEv) return 0;
        CGEventSetFlags(upEv, 0);
        CGEventKeyboardSetUnicodeString(upEv, (UniCharCount)chunk, (const UniChar *)(units + offset));
        CGEventPost(kCGHIDEventTap, upEv);
        CFRelease(upEv);

        offset += chunk;
    }
    return 1;
}

int omni_darwin_is_ax_trusted(void) {
    return AXIsProcessTrusted() ? 1 : 0;
}

int omni_darwin_list_windows(OmniDarwinWindow **out_wins, int *out_count) {
    *out_wins = NULL;
    *out_count = 0;

    CFArrayRef arr = CGWindowListCopyWindowInfo(
        kCGWindowListOptionOnScreenOnly | kCGWindowListExcludeDesktopElements,
        kCGNullWindowID
    );
    if (!arr) {
        return 0;
    }
    CFIndex n = CFArrayGetCount(arr);
    if (n <= 0) {
        CFRelease(arr);
        return 1;
    }

    OmniDarwinWindow *list = (OmniDarwinWindow *)calloc((size_t)n, sizeof(OmniDarwinWindow));
    if (!list) {
        CFRelease(arr);
        return 0;
    }

    int count = 0;
    int markedFocused = 0;
    for (CFIndex i = 0; i < n; i++) {
        CFDictionaryRef dict = (CFDictionaryRef)CFArrayGetValueAtIndex(arr, i);
        if (!dict || CFGetTypeID(dict) != CFDictionaryGetTypeID()) continue;

        int32_t layer = 0;
        CFNumberRef layerNum = (CFNumberRef)CFDictionaryGetValue(dict, kCGWindowLayer);
        if (layerNum && CFGetTypeID(layerNum) == CFNumberGetTypeID()) {
            CFNumberGetValue(layerNum, kCFNumberSInt32Type, &layer);
        }
        if (layer != 0) continue;

        CFDictionaryRef boundsDict = (CFDictionaryRef)CFDictionaryGetValue(dict, kCGWindowBounds);
        CGRect rect = CGRectZero;
        if (boundsDict && CFGetTypeID(boundsDict) == CFDictionaryGetTypeID()) {
            CGRectMakeWithDictionaryRepresentation(boundsDict, &rect);
        }
        if (rect.size.width <= 1 || rect.size.height <= 1) continue;

        int64_t wid = 0;
        CFNumberRef idNum = (CFNumberRef)CFDictionaryGetValue(dict, kCGWindowNumber);
        if (idNum && CFGetTypeID(idNum) == CFNumberGetTypeID()) {
            CFNumberGetValue(idNum, kCFNumberSInt64Type, &wid);
        }

        int32_t pid = 0;
        CFNumberRef pidNum = (CFNumberRef)CFDictionaryGetValue(dict, kCGWindowOwnerPID);
        if (pidNum && CFGetTypeID(pidNum) == CFNumberGetTypeID()) {
            CFNumberGetValue(pidNum, kCFNumberSInt32Type, &pid);
        }

        char *owner = cfstr_to_cstr(CFDictionaryGetValue(dict, kCGWindowOwnerName));
        char *title = cfstr_to_cstr(CFDictionaryGetValue(dict, kCGWindowName));
        if ((!title || !title[0]) && (!owner || !owner[0])) {
            free(owner);
            free(title);
            continue;
        }
        if (!title || !title[0]) {
            free(title);
            title = dup_empty(owner);
        }
        if (!owner) {
            owner = dup_empty("");
        }

        OmniDarwinWindow *w = &list[count];
        w->id = wid;
        w->pid = pid;
        w->x = (int32_t)rect.origin.x;
        w->y = (int32_t)rect.origin.y;
        w->w = (int32_t)rect.size.width;
        w->h = (int32_t)rect.size.height;
        w->layer = layer;
        w->focused = !markedFocused ? 1 : 0;
        markedFocused = 1;
        w->title = title;
        w->owner = owner;
        count++;
    }

    CFRelease(arr);
    *out_wins = list;
    *out_count = count;
    return 1;
}

void omni_darwin_free_windows(OmniDarwinWindow *wins, int count) {
    if (!wins) return;
    for (int i = 0; i < count; i++) {
        free(wins[i].title);
        free(wins[i].owner);
    }
    free(wins);
}

int omni_darwin_focus_window_ax(int pid, const char *title_substr) {
    if (pid <= 0 || !AXIsProcessTrusted()) {
        return 0;
    }
    AXUIElementRef app = AXUIElementCreateApplication((pid_t)pid);
    if (!app) {
        return 0;
    }
    int has_title_filter = (title_substr && title_substr[0]);
    int found_matching_win = 0;
    AXError err = kAXErrorFailure;

    CFArrayRef windows = NULL;
    if (AXUIElementCopyAttributeValue(app, kAXWindowsAttribute, (CFTypeRef *)&windows) == kAXErrorSuccess && windows) {
        if (CFGetTypeID(windows) == CFArrayGetTypeID()) {
            CFIndex n = CFArrayGetCount(windows);
            for (CFIndex i = 0; i < n; i++) {
                AXUIElementRef win = (AXUIElementRef)CFArrayGetValueAtIndex(windows, i);
                if (!win) continue;
                int match = 1;
                if (has_title_filter) {
                    CFTypeRef titleRef = NULL;
                    char *t = NULL;
                    if (AXUIElementCopyAttributeValue(win, kAXTitleAttribute, &titleRef) == kAXErrorSuccess && titleRef) {
                        t = cfstr_to_cstr(titleRef);
                        CFRelease(titleRef);
                    }
                    match = ci_contains(t, title_substr);
                    free(t);
                }
                if (match) {
                    AXUIElementSetAttributeValue(win, kAXMinimizedAttribute, kCFBooleanFalse);
                    AXUIElementSetAttributeValue(win, kAXMainAttribute, kCFBooleanTrue);
                    AXUIElementPerformAction(win, kAXRaiseAction);
                    found_matching_win = 1;
                    break;
                }
            }
        }
        CFRelease(windows);
    }

    if (!has_title_filter || found_matching_win) {
        AXError frontErr = AXUIElementSetAttributeValue(app, kAXFrontmostAttribute, kCFBooleanTrue);
        if (found_matching_win || frontErr == kAXErrorSuccess) {
            err = kAXErrorSuccess;
        }
    }

    CFRelease(app);
    return err == kAXErrorSuccess ? 1 : 0;
}

typedef struct {
    OmniDarwinUiNode *items;
    int count;
    int cap;
    int include_all;
} AxWalkState;

static char *ax_copy_str(AXUIElementRef elem, CFStringRef attr) {
    CFTypeRef val = NULL;
    if (AXUIElementCopyAttributeValue(elem, attr, &val) != kAXErrorSuccess || !val) {
        return NULL;
    }
    char *s = cfstr_to_cstr(val);
    CFRelease(val);
    return s;
}

static int ax_copy_bool(AXUIElementRef elem, CFStringRef attr, int defVal) {
    CFTypeRef val = NULL;
    if (AXUIElementCopyAttributeValue(elem, attr, &val) != kAXErrorSuccess || !val) {
        return defVal;
    }
    int res = defVal;
    if (CFGetTypeID(val) == CFBooleanGetTypeID()) {
        res = CFBooleanGetValue((CFBooleanRef)val) ? 1 : 0;
    }
    CFRelease(val);
    return res;
}

static int ax_copy_bounds(AXUIElementRef elem, int32_t *l, int32_t *t, int32_t *r, int32_t *b) {
    CFTypeRef posVal = NULL;
    CFTypeRef sizeVal = NULL;
    if (AXUIElementCopyAttributeValue(elem, kAXPositionAttribute, &posVal) != kAXErrorSuccess || !posVal) {
        return 0;
    }
    if (AXUIElementCopyAttributeValue(elem, kAXSizeAttribute, &sizeVal) != kAXErrorSuccess || !sizeVal) {
        CFRelease(posVal);
        return 0;
    }
    CGPoint pt = CGPointZero;
    CGSize sz = CGSizeZero;
    Boolean ok1 = (CFGetTypeID(posVal) == AXValueGetTypeID()) && AXValueGetValue((AXValueRef)posVal, kAXValueTypeCGPoint, &pt);
    Boolean ok2 = (CFGetTypeID(sizeVal) == AXValueGetTypeID()) && AXValueGetValue((AXValueRef)sizeVal, kAXValueTypeCGSize, &sz);
    CFRelease(posVal);
    CFRelease(sizeVal);
    if (!ok1 || !ok2 || sz.width <= 0 || sz.height <= 0) {
        return 0;
    }
    *l = (int32_t)pt.x;
    *t = (int32_t)pt.y;
    *r = (int32_t)(pt.x + sz.width);
    *b = (int32_t)(pt.y + sz.height);
    return 1;
}

static void ax_walk_elem(AXUIElementRef elem, int depth, AxWalkState *st) {
    if (!elem || depth > 18 || st->count >= 400) {
        return;
    }
    int32_t l = 0, t = 0, r = 0, b = 0;
    if (ax_copy_bounds(elem, &l, &t, &r, &b)) {
        char *role = ax_copy_str(elem, kAXRoleAttribute);
        char *title = ax_copy_str(elem, kAXTitleAttribute);
        char *desc = ax_copy_str(elem, kAXDescriptionAttribute);
        char *resid = ax_copy_str(elem, kAXIdentifierAttribute);
        if (!title || !title[0]) {
            free(title);
            title = ax_copy_str(elem, kAXValueAttribute);
        }

        const char *rstr = role ? role : "";
        int clickable = (strcmp(rstr, "AXButton") == 0 || strcmp(rstr, "AXLink") == 0 ||
                         strcmp(rstr, "AXMenuItem") == 0 || strcmp(rstr, "AXMenuButton") == 0 ||
                         strcmp(rstr, "AXCheckBox") == 0 || strcmp(rstr, "AXRadioButton") == 0 ||
                         strcmp(rstr, "AXTab") == 0 || strcmp(rstr, "AXPopUpButton") == 0 ||
                         strcmp(rstr, "AXComboBox") == 0 || strcmp(rstr, "AXCell") == 0 ||
                         strcmp(rstr, "AXRow") == 0);
        int editable = (strcmp(rstr, "AXTextField") == 0 || strcmp(rstr, "AXTextArea") == 0 ||
                        strcmp(rstr, "AXSearchField") == 0 || strcmp(rstr, "AXComboBox") == 0);
        int scrollable = (strcmp(rstr, "AXScrollArea") == 0 || strcmp(rstr, "AXScrollBar") == 0);
        int checkable = (strcmp(rstr, "AXCheckBox") == 0 || strcmp(rstr, "AXRadioButton") == 0);
        int enabled = ax_copy_bool(elem, kAXEnabledAttribute, 1);
        int focused = ax_copy_bool(elem, kAXFocusedAttribute, 0);
        int hasText = (title && title[0]) || (desc && desc[0]);

        if (st->include_all || hasText || clickable || editable || scrollable || focused) {
            if (st->count >= st->cap) {
                int newCap = st->cap == 0 ? 64 : st->cap * 2;
                OmniDarwinUiNode *grown = (OmniDarwinUiNode *)realloc(st->items, (size_t)newCap * sizeof(OmniDarwinUiNode));
                if (grown) {
                    st->items = grown;
                    st->cap = newCap;
                }
            }
            if (st->count < st->cap) {
                OmniDarwinUiNode *node = &st->items[st->count++];
                node->text = dup_empty(title);
                node->desc = dup_empty(desc);
                node->resid = dup_empty(resid);
                node->cls = dup_empty(role);
                node->left = l;
                node->top = t;
                node->right = r;
                node->bottom = b;
                node->clickable = clickable;
                node->editable = editable;
                node->scrollable = scrollable;
                node->checkable = checkable;
                node->checked = 0;
                node->focused = focused;
                node->enabled = enabled;
            }
        }
        free(role);
        free(title);
        free(desc);
        free(resid);
    }

    if (depth >= 18 || st->count >= 400) {
        return;
    }

    CFTypeRef childrenRef = NULL;
    if (AXUIElementCopyAttributeValue(elem, kAXChildrenAttribute, &childrenRef) == kAXErrorSuccess && childrenRef) {
        if (CFGetTypeID(childrenRef) == CFArrayGetTypeID()) {
            CFArrayRef children = (CFArrayRef)childrenRef;
            CFIndex n = CFArrayGetCount(children);
            for (CFIndex i = 0; i < n && st->count < 400; i++) {
                AXUIElementRef ch = (AXUIElementRef)CFArrayGetValueAtIndex(children, i);
                if (ch) {
                    ax_walk_elem(ch, depth + 1, st);
                }
            }
        }
        CFRelease(childrenRef);
    }
}

int omni_darwin_dump_ax_tree(int pid, int include_all, OmniDarwinUiNode **out_nodes, int *out_count) {
    *out_nodes = NULL;
    *out_count = 0;
    if (pid <= 0 || !AXIsProcessTrusted()) {
        return 0;
    }
    AXUIElementRef app = AXUIElementCreateApplication((pid_t)pid);
    if (!app) {
        return 0;
    }

    AXUIElementRef rootWin = NULL;
    CFTypeRef focusedWin = NULL;
    if (AXUIElementCopyAttributeValue(app, kAXFocusedWindowAttribute, &focusedWin) == kAXErrorSuccess && focusedWin) {
        rootWin = (AXUIElementRef)focusedWin;
    } else {
        CFTypeRef mainWin = NULL;
        if (AXUIElementCopyAttributeValue(app, kAXMainWindowAttribute, &mainWin) == kAXErrorSuccess && mainWin) {
            rootWin = (AXUIElementRef)mainWin;
        }
    }

    AxWalkState st = {0};
    st.include_all = include_all;

    if (rootWin) {
        ax_walk_elem(rootWin, 0, &st);
        CFRelease(rootWin);
    } else {
        ax_walk_elem(app, 0, &st);
    }

    CFRelease(app);
    *out_nodes = st.items;
    *out_count = st.count;
    return st.count > 0 ? 1 : 0;
}

void omni_darwin_free_ax_tree(OmniDarwinUiNode *nodes, int count) {
    if (!nodes) return;
    for (int i = 0; i < count; i++) {
        free(nodes[i].text);
        free(nodes[i].desc);
        free(nodes[i].resid);
        free(nodes[i].cls);
    }
    free(nodes);
}

typedef struct {
    unsigned char *data;
    size_t len;
    size_t cap;
    size_t max_bytes;
    pthread_mutex_t mu;
} AudioRecState;

static void omni_audio_cb(
    void *inUserData,
    AudioQueueRef inAQ,
    AudioQueueBufferRef inBuffer,
    const AudioTimeStamp *inStartTime,
    UInt32 inNumberPacketDescriptions,
    const AudioStreamPacketDescription *inPacketDescs
) {
    (void)inStartTime;
    (void)inNumberPacketDescriptions;
    (void)inPacketDescs;
    AudioRecState *st = (AudioRecState *)inUserData;
    if (!st || !inBuffer) return;

    if (inBuffer->mAudioDataByteSize > 0 && inBuffer->mAudioData) {
        pthread_mutex_lock(&st->mu);
        size_t avail = st->max_bytes > st->len ? st->max_bytes - st->len : 0;
        size_t toCopy = (size_t)inBuffer->mAudioDataByteSize;
        if (toCopy > avail) toCopy = avail;
        if (toCopy > 0) {
            if (st->len + toCopy > st->cap) {
                size_t newCap = st->cap == 0 ? 65536 : st->cap * 2;
                while (newCap < st->len + toCopy) newCap *= 2;
                unsigned char *grown = (unsigned char *)realloc(st->data, newCap);
                if (grown) {
                    st->data = grown;
                    st->cap = newCap;
                }
            }
            if (st->len + toCopy <= st->cap) {
                memcpy(st->data + st->len, inBuffer->mAudioData, toCopy);
                st->len += toCopy;
            }
        }
        pthread_mutex_unlock(&st->mu);
    }
    AudioQueueEnqueueBuffer(inAQ, inBuffer, 0, NULL);
}

int omni_darwin_record_mic_pcm16(int duration_sec, unsigned char **out_pcm, int *out_len) {
    *out_pcm = NULL;
    *out_len = 0;
    if (duration_sec < 1) duration_sec = 1;
    if (duration_sec > 60) duration_sec = 60;

    AudioStreamBasicDescription fmt;
    memset(&fmt, 0, sizeof(fmt));
    fmt.mSampleRate = 44100.0;
    fmt.mFormatID = kAudioFormatLinearPCM;
    fmt.mFormatFlags = kLinearPCMFormatFlagIsSignedInteger | kLinearPCMFormatFlagIsPacked;
    fmt.mBytesPerPacket = 2;
    fmt.mFramesPerPacket = 1;
    fmt.mBytesPerFrame = 2;
    fmt.mChannelsPerFrame = 1;
    fmt.mBitsPerChannel = 16;

    AudioRecState st;
    memset(&st, 0, sizeof(st));
    st.max_bytes = (size_t)44100 * 2 * (size_t)duration_sec;
    pthread_mutex_init(&st.mu, NULL);

    AudioQueueRef queue = NULL;
    OSStatus status = AudioQueueNewInput(&fmt, omni_audio_cb, &st, NULL, kCFRunLoopCommonModes, 0, &queue);
    if (status != noErr || !queue) {
        pthread_mutex_destroy(&st.mu);
        return 0;
    }

    AudioQueueBufferRef bufs[3] = {NULL, NULL, NULL};
    for (int i = 0; i < 3; i++) {
        if (AudioQueueAllocateBuffer(queue, 4096, &bufs[i]) == noErr && bufs[i]) {
            AudioQueueEnqueueBuffer(queue, bufs[i], 0, NULL);
        }
    }

    status = AudioQueueStart(queue, NULL);
    if (status != noErr) {
        AudioQueueDispose(queue, true);
        free(st.data);
        pthread_mutex_destroy(&st.mu);
        return 0;
    }

    int totalWaitMs = duration_sec * 1000 + 300;
    int waited = 0;
    while (waited < totalWaitMs) {
        pthread_mutex_lock(&st.mu);
        size_t cur = st.len;
        pthread_mutex_unlock(&st.mu);
        if (cur >= st.max_bytes) break;
        usleep(25000);
        waited += 25;
    }

    AudioQueueStop(queue, true);
    AudioQueueDispose(queue, true);
    pthread_mutex_destroy(&st.mu);

    if (st.len == 0 || !st.data) {
        free(st.data);
        return 0;
    }
    *out_pcm = st.data;
    *out_len = (int)st.len;
    return 1;
}

void omni_darwin_free_bytes(unsigned char *ptr) {
    free(ptr);
}

static pthread_mutex_t g_hotkey_mu = PTHREAD_MUTEX_INITIALIZER;
static CFRunLoopRef g_hotkey_loop = NULL;
static int g_hotkey_stop_requested = 0;

static CGEventRef omni_hotkey_tap_cb(CGEventTapProxy proxy, CGEventType type, CGEventRef event, void *refcon) {
    (void)proxy;
    (void)refcon;
    if (type == kCGEventKeyDown && event) {
        CGEventFlags flags = CGEventGetFlags(event);
        if ((flags & kCGEventFlagMaskControl) && (flags & kCGEventFlagMaskAlternate)) {
            int64_t kc = CGEventGetIntegerValueField(event, kCGKeyboardEventKeycode);
            if (kc == 0x23) { // 'P'
                omniDarwinOnHotkey(1);
            } else if (kc == 0x0C) { // 'Q'
                omniDarwinOnHotkey(2);
            }
        }
    }
    return event;
}

int omni_darwin_run_hotkey_monitor(void) {
    CFMachPortRef tap = CGEventTapCreate(
        kCGSessionEventTap,
        kCGHeadInsertEventTap,
        kCGEventTapOptionListenOnly,
        CGEventMaskBit(kCGEventKeyDown),
        omni_hotkey_tap_cb,
        NULL
    );
    if (!tap) {
        return 0;
    }
    CFRunLoopSourceRef src = CFMachPortCreateRunLoopSource(kCFAllocatorDefault, tap, 0);
    if (!src) {
        CFRelease(tap);
        return 0;
    }

    CFRunLoopRef loop = CFRunLoopGetCurrent();
    pthread_mutex_lock(&g_hotkey_mu);
    if (g_hotkey_stop_requested) {
        g_hotkey_stop_requested = 0;
        pthread_mutex_unlock(&g_hotkey_mu);
        CFRelease(src);
        CFRelease(tap);
        return 1;
    }
    g_hotkey_loop = loop;
    CFRetain(g_hotkey_loop);
    pthread_mutex_unlock(&g_hotkey_mu);

    CFRunLoopAddSource(loop, src, kCFRunLoopCommonModes);
    CGEventTapEnable(tap, true);
    CFRunLoopRun();

    pthread_mutex_lock(&g_hotkey_mu);
    if (g_hotkey_loop) {
        CFRelease(g_hotkey_loop);
        g_hotkey_loop = NULL;
    }
    g_hotkey_stop_requested = 0;
    pthread_mutex_unlock(&g_hotkey_mu);

    CFRunLoopRemoveSource(loop, src, kCFRunLoopCommonModes);
    CFRelease(src);
    CFRelease(tap);
    return 1;
}

void omni_darwin_stop_hotkey_monitor(void) {
    pthread_mutex_lock(&g_hotkey_mu);
    CFRunLoopRef loop = g_hotkey_loop;
    if (loop) {
        CFRunLoopStop(loop);
    } else {
        g_hotkey_stop_requested = 1;
    }
    pthread_mutex_unlock(&g_hotkey_mu);
}
