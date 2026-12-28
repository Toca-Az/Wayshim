#ifndef NATIVE_CONSUMER_INTERNAL_H
#define NATIVE_CONSUMER_INTERNAL_H

#include <android/log.h>
#include <android/native_window.h>
#include <android/surface_control.h>
#include <jni.h>
#include <pthread.h>
#include <stdatomic.h>
#include <stdbool.h>
#include <stddef.h>
#include <stdint.h>
#include <sys/types.h>

#include "camera_service.h"
#include "clipboard_bridge.h"
#include "native_audio.h"
#include "wayland_core.h"

#define TAG "Wayshim"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, TAG, __VA_ARGS__)

#define CONSUMER_VAR_CAPTURE_MOUSE 1

#define INPUT_ACTION_DOWN 0
#define INPUT_ACTION_UP   1
#define INPUT_ACTION_MOVE 2

#define TABLET_FLAG_PROXIMITY 1u
#define TABLET_FLAG_TIP_DOWN  2u
#define TABLET_FLAG_CANCELED  4u

#define DEFAULT_WAYLAND_SOCKET "/data/local/tmp/wayland-0"

#define STATE(h) ((struct consumer_state *)(uintptr_t)(h))

struct consumer_state {
    /* Reference count for consumer_state lifetime (1 = creator/session host).
     * Destroyed and freed only when refcnt drops 1 -> 0. */
    atomic_int refcnt;

    pthread_mutex_t lock;
    /* Serialises wayland_core input submission and surface_epoch barrier. */
    pthread_mutex_t input_lock;

    ANativeWindow *window;
    ASurfaceControl *surface_control;
    wc_core_t *wc_core;
    bool window_attached;
    uint64_t surface_epoch;
    char active_wc_socket[256];
    bool active_hdr_enabled;
    bool is_focused;

    volatile uint32_t refresh_mhz;

    /* Connection config, set from Java via nativeConfigure(). Guarded by cfg_lock. */
    pthread_mutex_t cfg_lock;
    char cfg_socket_path[256];
    bool cfg_hdr_enabled;
    bool cfg_hdr10_supported;
    char cfg_bridge_path[512];
    int cfg_custom_width;
    int cfg_custom_height;
    int cfg_scale_120;
    /* SurfaceHolder dimensions avoid stale ANativeWindow geometry after rotation. */
    int cfg_screen_width;
    int cfg_screen_height;
    bool cfg_topapp_enable;
    char cfg_topapp_path[512];
    char cfg_topapp_stops[192];

    /* Snapshot used by the topapp helper lifecycle after cfg_lock is released. */
    bool topapp_run_enable;
    char topapp_run_path[512];
    char topapp_run_stops[192];

    /* Foreground-scheduling state, serialized by topapp_lock. */
    pthread_mutex_t topapp_lock;
    pthread_cond_t topapp_cv;
    pthread_t topapp_thread;
    bool topapp_thread_running;
    bool topapp_thread_stop;
    bool topapp_cmd_pending;
    pid_t topapp_desired_pid;
    pid_t topapp_root_pid;

    /* Pointer-motion delta tracking (per-instance). */
    bool motion_has_last;
    float motion_last_x, motion_last_y;

    /* Java callback targets (per-instance global refs, guarded by cb_lock). */
    pthread_mutex_t cb_lock;
    jobject clipboard_obj;
    jobject activity_obj;
    jobject state_obj;

    /* Monotonic process-unique identity for hook target validation (FIX-05). */
    uint64_t instance_id;

    /* Per-instance standalone audio bridge (own AAudio streams & socket). */
    audio_bridge *audio;
    /* Per-instance standalone clipboard bridge (wayshim-clipboard.sock). */
    clipboard_bridge *clipboard;
};

/* Optional Stage 2B-1 surface-readiness/invalidation hooks (no-op until pipeline binds). */
typedef struct wc_input_target_hooks {
    void (*on_surface_ready)(struct consumer_state *s,
                             uint64_t target_id,
                             bool ready,
                             uint64_t surface_epoch);
    void (*on_invalidate_target)(struct consumer_state *s,
                                 uint64_t target_id,
                                 uint64_t surface_epoch);
} wc_input_target_hooks_t;

/* native_consumer.c */
uint32_t wc_now_msec(void);
void wc_post_input_locked(struct consumer_state *s, const wc_input_event_t *ev);
bool wc_set_input_target_hooks(const wc_input_target_hooks_t *hooks);
bool consumer_state_acquire(struct consumer_state *s);
void consumer_state_release(struct consumer_state *s);
void consumer_state_snapshot_epoch_locked(struct consumer_state *s,
                                          bool *out_attached,
                                          uint64_t *out_epoch);
bool consumer_state_post_input_if_epoch(struct consumer_state *s,
                                        uint64_t expected_epoch,
                                        const wc_input_event_t *ev);

/* native_callbacks.c */
void wc_jni_init_vm(JNIEnv *env);
bool wc_jni_attach(JNIEnv **out_env, bool *did_attach);
void wc_jni_detach(bool did_attach);
void call_display_error(JNIEnv *env, jobject activity, int error);
void wc_cb_set_clip_listening(struct consumer_state *s, jboolean listening);
void wc_cb_client_connected(void *userdata, uint64_t session_id);
void wc_cb_client_disconnected(void *userdata, uint64_t session_id,
                               wc_disconnect_reason_t reason);
void wc_cb_first_frame(void *userdata, uint32_t width, uint32_t height);
void wc_cb_pointer_constraint(void *userdata, bool active);
void wc_cb_text_input_state(void *userdata, bool active);
void wc_cb_clipboard_text(void *userdata, const char *utf8, size_t len);
void wc_cb_clip_connected(void *userdata);
void wc_cb_fatal_error(void *userdata, wc_status_t err, const char *msg);

/* native_topapp.c */
bool safe_stops_spec(const char *spec);
void topapp_restore_tree(struct consumer_state *s);
void wc_topapp_request_pid(struct consumer_state *s, pid_t client_pid);
void wc_topapp_worker_start(struct consumer_state *s);
void wc_topapp_worker_stop(struct consumer_state *s);

#endif /* NATIVE_CONSUMER_INTERNAL_H */
