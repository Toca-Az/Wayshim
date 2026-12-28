#define _GNU_SOURCE
#include "native_consumer_internal.h"

#include <android/data_space.h>
#include <android/native_window_jni.h>
#include <android/surface_control_jni.h>
#include <limits.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/stat.h>
#include <time.h>

#include "tracy_zones.h"

static ASurfaceControl *wc_acquire_surface_control(JNIEnv *env, jobject jsc)
{
    if (!env || !jsc)
        return NULL;
    if (__builtin_available(android 34, *)) {
        return ASurfaceControl_fromJava(env, jsc);
    }
    return NULL;
}

static void wc_release_surface_control(struct consumer_state *s)
{
    if (s && s->surface_control) {
        ASurfaceControl_release(s->surface_control);
        s->surface_control = NULL;
    }
}

uint32_t wc_now_msec(void)
{
    struct timespec ts;
    if (clock_gettime(CLOCK_MONOTONIC, &ts) != 0)
        return 0;
    return (uint32_t)((uint64_t)ts.tv_sec * 1000ULL + (uint64_t)ts.tv_nsec / 1000000ULL);
}

static void wc_ensure_parent_dir(const char *path)
{
    if (!path || path[0] == '\0')
        return;
    char tmp[256];
    snprintf(tmp, sizeof(tmp), "%s", path);
    char *last_slash = strrchr(tmp, '/');
    if (!last_slash || last_slash == tmp)
        return;
    *last_slash = '\0';

    for (char *p = tmp + 1; *p; p++) {
        if (*p == '/') {
            *p = '\0';
            (void)mkdir(tmp, 0777);
            *p = '/';
        }
    }
    (void)mkdir(tmp, 0777);
    (void)chmod(tmp, 0777);
}

static bool wc_resolve_socket_path(struct consumer_state *s, char *out, size_t out_size);

static bool wc_compute_aux_sockets(struct consumer_state *s,
                                   char *audio_sock, size_t audio_sz,
                                   char *cam_sock, size_t cam_sz,
                                   char *clip_sock, size_t clip_sz,
                                   bool *out_has_suffix)
{
    char wl_sock[256];
    if (!wc_resolve_socket_path(s, wl_sock, sizeof(wl_sock))) {
        if (audio_sock && audio_sz > 0) audio_sock[0] = '\0';
        if (cam_sock && cam_sz > 0) cam_sock[0] = '\0';
        if (clip_sock && clip_sz > 0) clip_sock[0] = '\0';
        if (out_has_suffix) *out_has_suffix = false;
        return false;
    }
    const char *slash = strrchr(wl_sock, '/');
    const char *base = slash ? (slash + 1) : wl_sock;
    const char *suffix = NULL;
    if (strncmp(base, "wayland-", 8) == 0 && strcmp(base, "wayland-0") != 0 &&
        base[8] != '\0') {
        suffix = base + 8;
    }
    if (out_has_suffix)
        *out_has_suffix = (suffix != NULL);

    if (slash && slash > wl_sock) {
        int dir_len = (int)(slash - wl_sock);
        if (suffix) {
            snprintf(audio_sock, audio_sz, "%.*s/wayshim-audio-%s.sock",
                     dir_len, wl_sock, suffix);
            snprintf(cam_sock, cam_sz, "%.*s/wayshim-camera-%s.sock",
                     dir_len, wl_sock, suffix);
            snprintf(clip_sock, clip_sz, "%.*s/wayshim-clipboard-%s.sock",
                     dir_len, wl_sock, suffix);
        } else {
            snprintf(audio_sock, audio_sz, "%.*s/wayshim-audio.sock",
                     dir_len, wl_sock);
            snprintf(cam_sock, cam_sz, "%.*s/wayshim-camera.sock",
                     dir_len, wl_sock);
            snprintf(clip_sock, clip_sz, "%.*s/wayshim-clipboard.sock",
                     dir_len, wl_sock);
        }
        return true;
    }
    return false;
}

static bool wc_resolve_socket_path(struct consumer_state *s, char *out, size_t out_size)
{
    if (!s || !out || out_size == 0)
        return false;
    pthread_mutex_lock(&s->cfg_lock);
    bool ok = is_valid_unix_socket_path(s->cfg_socket_path, out_size);
    if (ok) {
        snprintf(out, out_size, "%s", s->cfg_socket_path);
    } else {
        out[0] = '\0';
    }
    pthread_mutex_unlock(&s->cfg_lock);
    return ok;
}

void wc_post_input_locked(struct consumer_state *s, const wc_input_event_t *ev)
{
    pthread_mutex_lock(&s->input_lock);
    if (s->wc_core && s->window_attached)
        (void)wc_post_input(s->wc_core, ev);
    pthread_mutex_unlock(&s->input_lock);
}

JNIEXPORT void JNICALL
Java_com_wayshim_consumer_Native_nativeResetInputState(
    JNIEnv *env, jclass clazz, jlong handle)
{
    (void)env; (void)clazz;
    struct consumer_state *s = STATE(handle);
    if (!s)
        return;
    pthread_mutex_lock(&s->input_lock);
    if (s->wc_core)
        (void)wc_reset_input_state(s->wc_core);
    pthread_mutex_unlock(&s->input_lock);
}

static pthread_mutex_t g_hooks_lock = PTHREAD_MUTEX_INITIALIZER;
static pthread_cond_t g_hooks_cv = PTHREAD_COND_INITIALIZER;
static wc_input_target_hooks_t g_target_hooks = {0};
static int g_hooks_in_flight = 0;
static _Thread_local int tls_hook_depth = 0;
static atomic_uint_fast64_t g_next_instance_id = 0;

bool wc_set_input_target_hooks(const wc_input_target_hooks_t *hooks)
{
    if (tls_hook_depth > 0) {
        LOGE("wc_set_input_target_hooks rejected: re-entrant call from active hook callback (depth=%d)",
             tls_hook_depth);
        return false;
    }
    pthread_mutex_lock(&g_hooks_lock);
    while (g_hooks_in_flight > 0) {
        pthread_cond_wait(&g_hooks_cv, &g_hooks_lock);
    }
    if (hooks)
        g_target_hooks = *hooks;
    else
        memset(&g_target_hooks, 0, sizeof(g_target_hooks));
    pthread_mutex_unlock(&g_hooks_lock);
    return true;
}

static void wc_notify_surface_ready(struct consumer_state *s,
                                    uint64_t target_id,
                                    bool ready,
                                    uint64_t surface_epoch)
{
    pthread_mutex_lock(&g_hooks_lock);
    void (*fn)(struct consumer_state *, uint64_t, bool, uint64_t) =
        g_target_hooks.on_surface_ready;
    if (fn)
        g_hooks_in_flight++;
    pthread_mutex_unlock(&g_hooks_lock);

    if (!fn)
        return;

    int prev_depth = tls_hook_depth;
    tls_hook_depth = prev_depth + 1;
    fn(s, target_id, ready, surface_epoch);
    tls_hook_depth = prev_depth;

    pthread_mutex_lock(&g_hooks_lock);
    g_hooks_in_flight--;
    if (g_hooks_in_flight == 0)
        pthread_cond_broadcast(&g_hooks_cv);
    pthread_mutex_unlock(&g_hooks_lock);
}

static void wc_notify_invalidate_target(struct consumer_state *s,
                                        uint64_t target_id,
                                        uint64_t surface_epoch)
{
    pthread_mutex_lock(&g_hooks_lock);
    void (*fn)(struct consumer_state *, uint64_t, uint64_t) =
        g_target_hooks.on_invalidate_target;
    if (fn)
        g_hooks_in_flight++;
    pthread_mutex_unlock(&g_hooks_lock);

    if (!fn)
        return;

    int prev_depth = tls_hook_depth;
    tls_hook_depth = prev_depth + 1;
    fn(s, target_id, surface_epoch);
    tls_hook_depth = prev_depth;

    pthread_mutex_lock(&g_hooks_lock);
    g_hooks_in_flight--;
    if (g_hooks_in_flight == 0)
        pthread_cond_broadcast(&g_hooks_cv);
    pthread_mutex_unlock(&g_hooks_lock);
}

bool consumer_state_acquire(struct consumer_state *s)
{
    if (!s)
        return false;
    int cur = atomic_load_explicit(&s->refcnt, memory_order_acquire);
    while (cur > 0) {
        if (cur == INT_MAX)
            return false;
        if (atomic_compare_exchange_weak_explicit(
                &s->refcnt, &cur, cur + 1,
                memory_order_acq_rel, memory_order_acquire)) {
            return true;
        }
    }
    return false;
}

void consumer_state_release(struct consumer_state *s)
{
    if (!s)
        return;
    int cur = atomic_load_explicit(&s->refcnt, memory_order_acquire);
    while (cur > 0) {
        if (atomic_compare_exchange_weak_explicit(
                &s->refcnt, &cur, cur - 1,
                memory_order_acq_rel, memory_order_acquire)) {
            if (cur != 1)
                return;
            pthread_cond_destroy(&s->topapp_cv);
            pthread_mutex_destroy(&s->cb_lock);
            pthread_mutex_destroy(&s->topapp_lock);
            pthread_mutex_destroy(&s->cfg_lock);
            pthread_mutex_destroy(&s->input_lock);
            pthread_mutex_destroy(&s->lock);
            LOGI("instance %p destroyed", (void *)s);
            free(s);
            return;
        }
    }
    LOGE("consumer_state_release underflow on %p (cur=%d)", (void *)s, cur);
}

void consumer_state_snapshot_epoch_locked(struct consumer_state *s,
                                          bool *out_attached,
                                          uint64_t *out_epoch)
{
    if (!s) {
        if (out_attached) *out_attached = false;
        if (out_epoch) *out_epoch = 0;
        return;
    }
    pthread_mutex_lock(&s->input_lock);
    if (out_attached) *out_attached = s->window_attached;
    if (out_epoch) *out_epoch = s->surface_epoch;
    pthread_mutex_unlock(&s->input_lock);
}

bool consumer_state_post_input_if_epoch(struct consumer_state *s,
                                        uint64_t expected_epoch,
                                        const wc_input_event_t *ev)
{
    if (!s || !ev)
        return false;
    bool posted = false;
    pthread_mutex_lock(&s->input_lock);
    if (s->wc_core && s->window_attached && s->surface_epoch == expected_epoch) {
        posted = (wc_post_input(s->wc_core, ev) == WC_OK);
    }
    pthread_mutex_unlock(&s->input_lock);
    return posted;
}

/* Detach s->wc_core atomically with respect to input_lock before stopping/destroying it.
 * Caller must hold s->lock. */
static wc_core_t *wc_detach_core_locked(struct consumer_state *s, uint64_t *out_epoch)
{
    pthread_mutex_lock(&s->input_lock);
    wc_core_t *old = s->wc_core;
    s->wc_core = NULL;
    s->window_attached = false;
    s->surface_epoch++;
    uint64_t epoch = s->surface_epoch;
    s->motion_has_last = false;
    pthread_mutex_unlock(&s->input_lock);
    s->active_wc_socket[0] = '\0';
    if (out_epoch)
        *out_epoch = epoch;
    return old;
}

static void copy_jstring(JNIEnv *env, jstring js, char *dst, size_t dstsz)
{
    if (!js) {
        dst[0] = '\0';
        return;
    }
    const char *s = (*env)->GetStringUTFChars(env, js, NULL);
    if (s) {
        snprintf(dst, dstsz, "%s", s);
        (*env)->ReleaseStringUTFChars(env, js, s);
    } else {
        dst[0] = '\0';
    }
}

JNIEXPORT jlong JNICALL
Java_com_wayshim_consumer_Native_nativeCreate(JNIEnv *env, jclass clazz)
{
    (void)env; (void)clazz;
    struct consumer_state *s = calloc(1, sizeof(*s));
    if (!s)
        return 0;
    atomic_init(&s->refcnt, 1);
    s->instance_id = atomic_fetch_add_explicit(&g_next_instance_id, 1, memory_order_relaxed) + 1;
    s->window_attached = false;
    s->surface_epoch = 0;
    pthread_mutex_init(&s->lock, NULL);
    pthread_mutex_init(&s->input_lock, NULL);
    pthread_mutex_init(&s->cfg_lock, NULL);
    pthread_mutex_init(&s->topapp_lock, NULL);
    pthread_mutex_init(&s->cb_lock, NULL);
    pthread_cond_init(&s->topapp_cv, NULL);
    s->cfg_socket_path[0] = '\0';
    s->audio = audio_create();
    s->clipboard = clipboard_bridge_create(wc_cb_clipboard_text,
                                           wc_cb_clip_connected,
                                           NULL,
                                           s);
    LOGI("instance %p created", (void *)s);
    return (jlong)(uintptr_t)s;
}

JNIEXPORT void JNICALL
Java_com_wayshim_consumer_Native_nativeDestroy(JNIEnv *env, jclass clazz, jlong handle)
{
    (void)env; (void)clazz;
    struct consumer_state *s = STATE(handle);
    if (!s)
        return;

    uint64_t target_id = s->instance_id;
    uint64_t inv_epoch = 0;

    pthread_mutex_lock(&s->lock);
    audio_stop(s->audio);
    clipboard_bridge_stop(s->clipboard);
    wc_topapp_worker_stop(s);
    topapp_restore_tree(s);
    wc_core_t *old_core = wc_detach_core_locked(s, &inv_epoch);
    if (old_core) {
        wc_set_surface_control(old_core, NULL, NULL, 0, 0, 0, 0, 0, false);
        wc_stop(old_core);
        wc_destroy(old_core);
    }
    wc_release_surface_control(s);
    if (s->window) {
        ANativeWindow_release(s->window);
        s->window = NULL;
    }
    pthread_mutex_unlock(&s->lock);

    wc_notify_invalidate_target(s, target_id, inv_epoch);

    audio_destroy(s->audio);
    s->audio = NULL;
    clipboard_bridge_destroy(s->clipboard);
    s->clipboard = NULL;

    pthread_mutex_lock(&s->cb_lock);
    jobject clip_ref = s->clipboard_obj;
    jobject act_ref = s->activity_obj;
    jobject state_ref = s->state_obj;
    s->clipboard_obj = NULL;
    s->activity_obj = NULL;
    s->state_obj = NULL;
    pthread_mutex_unlock(&s->cb_lock);

    if (clip_ref || act_ref || state_ref) {
        JNIEnv *e = NULL;
        bool attached = false;
        if (wc_jni_attach(&e, &attached)) {
            if (clip_ref)
                (*e)->DeleteGlobalRef(e, clip_ref);
            if (act_ref)
                (*e)->DeleteGlobalRef(e, act_ref);
            if (state_ref)
                (*e)->DeleteGlobalRef(e, state_ref);
            wc_jni_detach(attached);
        }
    }
    consumer_state_release(s);
}

JNIEXPORT void JNICALL
Java_com_wayshim_consumer_Native_nativeSetFocused(
    JNIEnv *env, jclass clazz, jlong handle, jboolean focused)
{
    (void)env; (void)clazz;
    struct consumer_state *s = STATE(handle);
    if (!s)
        return;
    bool is_foc = (focused == JNI_TRUE);
    pthread_mutex_lock(&s->lock);
    s->is_focused = is_foc;
    if (is_foc) {
        char audio_sock[256], cam_sock[256], clip_sock[256];
        bool has_suffix = false;
        wc_compute_aux_sockets(s, audio_sock, sizeof(audio_sock),
                               cam_sock, sizeof(cam_sock),
                               clip_sock, sizeof(clip_sock), &has_suffix);
        if (!has_suffix) {
            camera_service_set_socket_path(cam_sock);
        }
    }
    pthread_mutex_lock(&s->input_lock);
    if (s->wc_core) {
        wc_input_event_t ev;
        memset(&ev, 0, sizeof(ev));
        ev.type = WC_INPUT_FOCUS;
        ev.time_msec = wc_now_msec();
        ev.u.focus.focused = is_foc ? 1 : 0;
        (void)wc_post_input(s->wc_core, &ev);
        int32_t cpid = wc_get_client_pid(s->wc_core);
        if (is_foc && cpid > 0)
            wc_topapp_request_pid(s, (pid_t)cpid);
        else if (!is_foc)
            wc_topapp_request_pid(s, 0);
    }
    pthread_mutex_unlock(&s->input_lock);
    pthread_mutex_unlock(&s->lock);
}

JNIEXPORT void JNICALL
Java_com_wayshim_consumer_Native_nativeConfigure(
    JNIEnv *env, jclass clazz, jlong handle, jstring socketPath,
    jboolean topappEnable, jstring topappPath, jstring topappStops,
    jboolean hdrEnabled)
{
    (void)clazz;
    struct consumer_state *s = STATE(handle);
    if (!s)
        return;
    pthread_mutex_lock(&s->cfg_lock);
    s->cfg_socket_path[0] = '\0';
    if (socketPath) {
        const char *utf = (*env)->GetStringUTFChars(env, socketPath, NULL);
        if (utf) {
            size_t utf_len = strlen(utf);
            if (utf_len > 0 && utf_len < sizeof(s->cfg_socket_path) &&
                is_valid_unix_socket_path(utf, sizeof(s->cfg_socket_path))) {
                memcpy(s->cfg_socket_path, utf, utf_len + 1);
            } else {
                LOGE("rejected invalid socket_path (len=%zu)", utf_len);
            }
            (*env)->ReleaseStringUTFChars(env, socketPath, utf);
        }
    } else {
        LOGE("rejected NULL socket_path");
    }
    s->cfg_hdr_enabled = (hdrEnabled == JNI_TRUE);
    s->cfg_topapp_enable = (topappEnable == JNI_TRUE);
    copy_jstring(env, topappPath, s->cfg_topapp_path, sizeof(s->cfg_topapp_path));
    copy_jstring(env, topappStops, s->cfg_topapp_stops, sizeof(s->cfg_topapp_stops));
    if (!safe_stops_spec(s->cfg_topapp_stops)) {
        LOGE("rejected unsafe topapp_stops spec");
        s->cfg_topapp_stops[0] = '\0';
    }
    LOGI("configured: socket=%s topapp=%d stops=%s",
         s->cfg_socket_path,
         s->cfg_topapp_enable, s->cfg_topapp_stops);
    pthread_mutex_unlock(&s->cfg_lock);
}

JNIEXPORT void JNICALL
Java_com_wayshim_consumer_Native_nativeSetCustomResolution(
    JNIEnv *env, jclass clazz, jlong handle, jint width, jint height)
{
    (void)env; (void)clazz;
    struct consumer_state *s = STATE(handle);
    if (!s)
        return;
    pthread_mutex_lock(&s->cfg_lock);
    s->cfg_custom_width = width;
    s->cfg_custom_height = height;
    int sw = s->cfg_screen_width;
    int sh = s->cfg_screen_height;
    pthread_mutex_unlock(&s->cfg_lock);
    pthread_mutex_lock(&s->lock);
    if (s->wc_core) {
        int out_w = (width > 0 && height > 0) ? width : sw;
        int out_h = (width > 0 && height > 0) ? height : sh;
        if (out_w > 0 && out_h > 0) {
            uint32_t hz = s->refresh_mhz ? s->refresh_mhz : 60000;
            (void)wc_resize_output(s->wc_core, (uint32_t)out_w, (uint32_t)out_h, hz);
        }
    }
    pthread_mutex_unlock(&s->lock);
    LOGI("custom resolution: %dx%d", width, height);
}

JNIEXPORT void JNICALL
Java_com_wayshim_consumer_Native_nativeSetDisplayScale(
    JNIEnv *env, jclass clazz, jlong handle, jint scale120)
{
    (void)env; (void)clazz;
    struct consumer_state *s = STATE(handle);
    if (!s)
        return;
    int clamped = scale120 > 0 ? scale120 : 120;
    if (clamped < 60) clamped = 60;
    if (clamped > 480) clamped = 480;
    pthread_mutex_lock(&s->cfg_lock);
    s->cfg_scale_120 = clamped;
    pthread_mutex_unlock(&s->cfg_lock);
    pthread_mutex_lock(&s->lock);
    if (s->wc_core) {
        (void)wc_set_output_scale(s->wc_core, (uint32_t)clamped);
    }
    pthread_mutex_unlock(&s->lock);
    LOGI("display scale_120: %d", clamped);
}

JNIEXPORT void JNICALL
Java_com_wayshim_consumer_Native_nativeSetScreenSize(
    JNIEnv *env, jclass clazz, jlong handle, jint width, jint height)
{
    (void)env; (void)clazz;
    struct consumer_state *s = STATE(handle);
    if (!s)
        return;
    pthread_mutex_lock(&s->cfg_lock);
    s->cfg_screen_width = width;
    s->cfg_screen_height = height;
    int cw = s->cfg_custom_width;
    pthread_mutex_unlock(&s->cfg_lock);
    pthread_mutex_lock(&s->lock);
    if (s->wc_core && width > 0 && height > 0) {
        (void)wc_set_output_viewport(s->wc_core, (uint32_t)width, (uint32_t)height);
        if (cw <= 0) {
            uint32_t hz = s->refresh_mhz ? s->refresh_mhz : 60000;
            (void)wc_resize_output(s->wc_core, (uint32_t)width, (uint32_t)height, hz);
        }
    }
    pthread_mutex_unlock(&s->lock);
}

static void wc_resolve_output_size(int custom_w, int custom_h,
                                   int screen_w, int screen_h,
                                   ANativeWindow *win,
                                   uint32_t *out_w, uint32_t *out_h,
                                   uint32_t *out_dst_w, uint32_t *out_dst_h)
{
    uint32_t w = (custom_w > 0 && custom_h > 0) ? (uint32_t)custom_w
               : (screen_w > 0 && screen_h > 0) ? (uint32_t)screen_w
               : (win ? (uint32_t)ANativeWindow_getWidth(win) : 1920U);
    uint32_t h = (custom_w > 0 && custom_h > 0) ? (uint32_t)custom_h
               : (screen_w > 0 && screen_h > 0) ? (uint32_t)screen_h
               : (win ? (uint32_t)ANativeWindow_getHeight(win) : 1080U);
    if (w == 0) w = 1920U;
    if (h == 0) h = 1080U;
    *out_w = w;
    *out_h = h;
    if (out_dst_w)
        *out_dst_w = (screen_w > 0 && screen_h > 0) ? (uint32_t)screen_w : w;
    if (out_dst_h)
        *out_dst_h = (screen_w > 0 && screen_h > 0) ? (uint32_t)screen_h : h;
}

static bool wc_configure_window_buffers(ANativeWindow *win,
                                        uint32_t w, uint32_t h,
                                        bool hdr_enabled)
{
    if (!win)
        return true;
    uint32_t win_fmt = hdr_enabled ? AHARDWAREBUFFER_FORMAT_R10G10B10A2_UNORM
                                   : AHARDWAREBUFFER_FORMAT_R8G8B8A8_UNORM;
    int geom_rc = ANativeWindow_setBuffersGeometry(
        win, (int32_t)w, (int32_t)h, (int32_t)win_fmt);
    int ds_rc = ANativeWindow_setBuffersDataSpace(
        win, hdr_enabled ? ADATASPACE_BT2020_PQ : ADATASPACE_SRGB);
    if (hdr_enabled && (geom_rc != 0 || ds_rc != 0)) {
        LOGE("wayland_core HDR surface configuration failed: geom=%d ds=%d", geom_rc, ds_rc);
        return false;
    }
    return true;
}

static void wc_update_callback_targets(struct consumer_state *s, JNIEnv *env,
                                       jobject clipboardTarget, jobject activityTarget,
                                       bool preserveClipboardIfNull)
{
    wc_jni_init_vm(env);
    pthread_mutex_lock(&s->cb_lock);
    if (clipboardTarget || !preserveClipboardIfNull) {
        if (s->clipboard_obj)
            (*env)->DeleteGlobalRef(env, s->clipboard_obj);
        s->clipboard_obj = clipboardTarget ? (*env)->NewGlobalRef(env, clipboardTarget) : NULL;
    }
    if (s->activity_obj)
        (*env)->DeleteGlobalRef(env, s->activity_obj);
    s->activity_obj = activityTarget ? (*env)->NewGlobalRef(env, activityTarget) : NULL;
    pthread_mutex_unlock(&s->cb_lock);
}

JNIEXPORT void JNICALL
Java_com_wayshim_consumer_Native_nativeStart(
    JNIEnv *env, jclass clazz, jlong handle, jobject surface, jobject surfaceControl,
    jobject clipboardTarget, jobject activityTarget)
{
    (void)clazz;
    struct consumer_state *s = STATE(handle);
    if (!s)
        return;

    pthread_mutex_lock(&s->cfg_lock);
    bool hdr_enabled = s->cfg_hdr_enabled;
    int custom_w = s->cfg_custom_width;
    int custom_h = s->cfg_custom_height;
    int scale_120 = s->cfg_scale_120 > 0 ? s->cfg_scale_120 : 120;
    int screen_w = s->cfg_screen_width;
    int screen_h = s->cfg_screen_height;
    s->topapp_run_enable = s->cfg_topapp_enable;
    memcpy(s->topapp_run_path, s->cfg_topapp_path, sizeof(s->topapp_run_path));
    memcpy(s->topapp_run_stops, s->cfg_topapp_stops, sizeof(s->topapp_run_stops));
    pthread_mutex_unlock(&s->cfg_lock);

    char target_sock[256];
    if (!wc_resolve_socket_path(s, target_sock, sizeof(target_sock))) {
        LOGE("nativeStart: invalid or unconfigured socket path");
        call_display_error(env, activityTarget, 2);
        return;
    }

    pthread_mutex_lock(&s->lock);
    s->motion_has_last = false;

    /* In-place surface / split-screen / freeform resize for active wayland_core:
     * keep the Wayland display socket and connected compositor/apps alive instead
     * of tearing down wayland-0 / wayland-wayshim-1. */
    if (s->wc_core != NULL &&
        strcmp(s->active_wc_socket, target_sock) == 0 &&
        s->active_hdr_enabled == hdr_enabled) {
        wc_update_callback_targets(s, env, clipboardTarget, activityTarget, true);

        if (!surface) {
            pthread_mutex_unlock(&s->lock);
            return;
        }

        ANativeWindow *new_win = ANativeWindow_fromSurface(env, surface);
        if (!new_win) {
            LOGE("ANativeWindow_fromSurface failed on live resize");
            pthread_mutex_unlock(&s->lock);
            return;
        }
        ASurfaceControl *new_sc = wc_acquire_surface_control(env, surfaceControl);
        wc_set_surface_control(s->wc_core, NULL, NULL, 0, 0, 0, 0, 0, hdr_enabled);
        wc_release_surface_control(s);
        if (s->window) {
            ANativeWindow_release(s->window);
        }
        s->window = new_win;
        s->surface_control = new_sc;

        uint32_t w = 0, h = 0, dst_w = 0, dst_h = 0;
        wc_resolve_output_size(custom_w, custom_h, screen_w, screen_h,
                               s->window, &w, &h, &dst_w, &dst_h);
        uint32_t hz = s->refresh_mhz ? s->refresh_mhz : 60000;
        (void)wc_configure_window_buffers(s->window, w, h, hdr_enabled);

        wc_set_surface_control(
            s->wc_core, s->surface_control, s->window, w, h, dst_w, dst_h, hz, hdr_enabled);
        wc_set_output_scale(s->wc_core, (uint32_t)scale_120);
        wc_resize_output(s->wc_core, w, h, hz);
        pthread_mutex_lock(&s->input_lock);
        s->window_attached = true;
        s->surface_epoch++;
        uint64_t ready_epoch = s->surface_epoch;
        pthread_mutex_unlock(&s->input_lock);
        uint64_t target_id = s->instance_id;
        int32_t cpid = wc_get_client_pid(s->wc_core);
        if (cpid > 0) {
            wc_topapp_request_pid(s, (pid_t)cpid);
        }
        pthread_mutex_unlock(&s->lock);
        wc_notify_surface_ready(s, target_id, true, ready_epoch);
        return;
    }

    if (s->wc_core) {
        audio_stop(s->audio);
        clipboard_bridge_stop(s->clipboard);
        wc_topapp_worker_stop(s);
        wc_core_t *old_core = wc_detach_core_locked(s, NULL);
        if (old_core) {
            wc_set_surface_control(old_core, NULL, NULL, 0, 0, 0, 0, 0, false);
            wc_stop(old_core);
            wc_destroy(old_core);
        }
    }
    wc_release_surface_control(s);
    if (s->window) {
        ANativeWindow_release(s->window);
        s->window = NULL;
    }

    if (surface) {
        s->window = ANativeWindow_fromSurface(env, surface);
        if (!s->window) {
            LOGE("ANativeWindow_fromSurface failed");
            if (hdr_enabled)
                call_display_error(env, activityTarget, 2);
            pthread_mutex_unlock(&s->lock);
            return;
        }
        s->surface_control = wc_acquire_surface_control(env, surfaceControl);
    } else {
        s->window = NULL;
        s->surface_control = NULL;
    }

    /* Save JVM (process-global) and callback targets BEFORE starting wayland_core
     * so early callbacks (client connect, first frame, pointer constraint) never
     * race with NULL refs. */
    wc_update_callback_targets(s, env, clipboardTarget, activityTarget, false);

    uint64_t ready_epoch = 0;
    {
        uint32_t w = 0, h = 0, dst_w = 0, dst_h = 0;
        wc_resolve_output_size(custom_w, custom_h, screen_w, screen_h,
                               s->window, &w, &h, &dst_w, &dst_h);
        uint32_t hz = s->refresh_mhz ? s->refresh_mhz : 60000;
        wc_ensure_parent_dir(target_sock);
        wc_config_t cfg;
        memset(&cfg, 0, sizeof(cfg));
        cfg.initial_listen_fd = -1;
        cfg.socket_path = target_sock;
        cfg.width_px = w;
        cfg.height_px = h;
        cfg.refresh_mhz = hz;
        cfg.hdr_enabled = hdr_enabled;
        cfg.callbacks.on_client_connected = wc_cb_client_connected;
        cfg.callbacks.on_client_disconnected = wc_cb_client_disconnected;
        cfg.callbacks.on_first_frame = wc_cb_first_frame;
        cfg.callbacks.on_pointer_constraint = wc_cb_pointer_constraint;
        cfg.callbacks.on_text_input_state = wc_cb_text_input_state;
        cfg.callbacks.on_clipboard_text = wc_cb_clipboard_text;
        cfg.callbacks.on_fatal_error = wc_cb_fatal_error;
        cfg.userdata = s;

        if (!wc_configure_window_buffers(s->window, cfg.width_px, cfg.height_px, hdr_enabled)) {
            call_display_error(env, activityTarget, 2);
            wc_release_surface_control(s);
            ANativeWindow_release(s->window);
            s->window = NULL;
            pthread_mutex_unlock(&s->lock);
            return;
        }
        s->active_hdr_enabled = hdr_enabled;

        LOGI("wayland_core: starting on %s (%ux%u -> %ux%u @ %u mHz, HDR=%d, sc=%p, headless=%d)",
             target_sock, cfg.width_px, cfg.height_px, dst_w, dst_h, hz,
             hdr_enabled ? 1 : 0, (void *)s->surface_control, s->window ? 0 : 1);
        wc_topapp_worker_start(s);
        wc_core_t *new_core = wc_create(&cfg);
        if (!new_core) {
            wc_topapp_worker_stop(s);
            LOGE("wc_create failed for socket %s", target_sock);
            if (hdr_enabled)
                call_display_error(env, activityTarget, 2);
            wc_release_surface_control(s);
            if (s->window) {
                ANativeWindow_release(s->window);
                s->window = NULL;
            }
            pthread_mutex_unlock(&s->lock);
            return;
        }
        wc_set_surface_control(new_core, s->surface_control, s->window,
                               cfg.width_px, cfg.height_px, dst_w, dst_h, hz, hdr_enabled);
        wc_set_output_scale(new_core, (uint32_t)scale_120);
        if (wc_start(new_core) != WC_OK) {
            wc_set_surface_control(new_core, NULL, NULL, 0, 0, 0, 0, 0, false);
            wc_destroy(new_core);
            wc_topapp_worker_stop(s);
            LOGE("wc_start failed for socket %s", target_sock);
            if (hdr_enabled)
                call_display_error(env, activityTarget, 2);
            wc_release_surface_control(s);
            if (s->window) {
                ANativeWindow_release(s->window);
                s->window = NULL;
            }
            pthread_mutex_unlock(&s->lock);
            return;
        }
        pthread_mutex_lock(&s->input_lock);
        s->wc_core = new_core;
        s->window_attached = (s->window != NULL);
        s->surface_epoch++;
        ready_epoch = s->surface_epoch;
        pthread_mutex_unlock(&s->input_lock);
        snprintf(s->active_wc_socket, sizeof(s->active_wc_socket), "%s", target_sock);
    }

    /* Configure independent zero-polling audio, camera & clipboard sockets alongside wayland-*.
     * Default wayland-0 -> wayshim-{audio,camera,clipboard}.sock;
     * Secondary wayland-<id> -> wayshim-{audio,camera,clipboard}-<id>.sock. */
    {
        char audio_sock[256];
        char cam_sock[256];
        char clip_sock[256];
        bool has_suffix = false;
        if (!wc_compute_aux_sockets(s, audio_sock, sizeof(audio_sock),
                                    cam_sock, sizeof(cam_sock),
                                    clip_sock, sizeof(clip_sock), &has_suffix)) {
            LOGE("nativeStart: failed to derive auxiliary socket paths for %s", target_sock);
            call_display_error(env, activityTarget, 2);
            wc_core_t *bad_core = wc_detach_core_locked(s, NULL);
            if (bad_core) {
                wc_set_surface_control(bad_core, NULL, NULL, 0, 0, 0, 0, 0, false);
                wc_stop(bad_core);
                wc_destroy(bad_core);
            }
            wc_release_surface_control(s);
            if (s->window) {
                ANativeWindow_release(s->window);
                s->window = NULL;
            }
            pthread_mutex_unlock(&s->lock);
            return;
        }
        audio_set_socket_path(s->audio, audio_sock);
        clipboard_bridge_set_socket_path(s->clipboard, clip_sock);
        if (!has_suffix && (s->window != NULL || s->is_focused)) {
            camera_service_set_socket_path(cam_sock);
        }
    }
    audio_start(s->audio, s->wc_core);
    clipboard_bridge_start(s->clipboard, s->wc_core);
    bool ready = (s->window != NULL);
    uint64_t target_id = s->instance_id;

    pthread_mutex_unlock(&s->lock);
    wc_notify_surface_ready(s, target_id, ready, ready_epoch);
}

JNIEXPORT void JNICALL
Java_com_wayshim_consumer_Native_nativeStop(
    JNIEnv *env, jclass clazz, jlong handle)
{
    (void)env; (void)clazz;
    struct consumer_state *s = STATE(handle);
    if (!s)
        return;

    uint64_t target_id = s->instance_id;
    uint64_t inv_epoch = 0;

    pthread_mutex_lock(&s->lock);

    audio_stop(s->audio);
    clipboard_bridge_stop(s->clipboard);
    wc_topapp_worker_stop(s);
    topapp_restore_tree(s);

    wc_cb_set_clip_listening(s, JNI_FALSE);

    wc_core_t *old_core = wc_detach_core_locked(s, &inv_epoch);
    if (old_core) {
        wc_set_surface_control(old_core, NULL, NULL, 0, 0, 0, 0, 0, false);
        wc_stop(old_core);
        wc_destroy(old_core);
    }
    wc_release_surface_control(s);
    if (s->window) {
        ANativeWindow_release(s->window);
        s->window = NULL;
    }

    pthread_mutex_unlock(&s->lock);

    wc_notify_invalidate_target(s, target_id, inv_epoch);
}

JNIEXPORT void JNICALL
Java_com_wayshim_consumer_Native_nativeDetachSurface(
    JNIEnv *env, jclass clazz, jlong handle)
{
    (void)env; (void)clazz;
    struct consumer_state *s = STATE(handle);
    if (!s)
        return;

    pthread_mutex_lock(&s->lock);
    pthread_mutex_lock(&s->input_lock);
    s->window_attached = false;
    s->surface_epoch++;
    uint64_t detach_epoch = s->surface_epoch;
    pthread_mutex_unlock(&s->input_lock);
    uint64_t target_id = s->instance_id;
    if (s->wc_core) {
        wc_set_surface_control(s->wc_core, NULL, NULL, 0, 0, 0, 0, 0,
                               s->active_hdr_enabled);
    }
    wc_topapp_request_pid(s, 0);
    wc_release_surface_control(s);
    if (s->window) {
        ANativeWindow_release(s->window);
        s->window = NULL;
    }
    pthread_mutex_unlock(&s->lock);
    wc_notify_surface_ready(s, target_id, false, detach_epoch);
}

JNIEXPORT void JNICALL
Java_com_wayshim_consumer_Native_nativeSetActivityTarget(
    JNIEnv *env, jclass clazz, jlong handle, jobject activityTarget)
{
    (void)clazz;
    struct consumer_state *s = STATE(handle);
    if (!s)
        return;
    pthread_mutex_lock(&s->cb_lock);
    if (s->activity_obj) {
        (*env)->DeleteGlobalRef(env, s->activity_obj);
        s->activity_obj = NULL;
    }
    if (activityTarget) {
        s->activity_obj = (*env)->NewGlobalRef(env, activityTarget);
    }
    pthread_mutex_unlock(&s->cb_lock);
}

JNIEXPORT void JNICALL
Java_com_wayshim_consumer_Native_nativeSetStateTarget(
    JNIEnv *env, jclass clazz, jlong handle, jobject stateTarget)
{
    (void)clazz;
    struct consumer_state *s = STATE(handle);
    if (!s)
        return;
    wc_jni_init_vm(env);
    pthread_mutex_lock(&s->cb_lock);
    if (s->state_obj) {
        (*env)->DeleteGlobalRef(env, s->state_obj);
        s->state_obj = NULL;
    }
    if (stateTarget) {
        s->state_obj = (*env)->NewGlobalRef(env, stateTarget);
    }
    pthread_mutex_unlock(&s->cb_lock);
}

JNIEXPORT void JNICALL
Java_com_wayshim_consumer_Native_nativeDisconnectClient(
    JNIEnv *env, jclass clazz, jlong handle)
{
    (void)env; (void)clazz;
    struct consumer_state *s = STATE(handle);
    if (!s)
        return;
    pthread_mutex_lock(&s->lock);
    if (s->wc_core) {
        (void)wc_disconnect_client(s->wc_core);
    }
    pthread_mutex_unlock(&s->lock);
}

JNIEXPORT jint JNICALL
Java_com_wayshim_consumer_Native_nativeGetClientPid(
    JNIEnv *env, jclass clazz, jlong handle)
{
    (void)env; (void)clazz;
    struct consumer_state *s = STATE(handle);
    if (!s)
        return 0;
    int32_t pid = 0;
    pthread_mutex_lock(&s->lock);
    if (s->wc_core) {
        pid = wc_get_client_pid(s->wc_core);
    }
    pthread_mutex_unlock(&s->lock);
    return (jint)pid;
}

JNIEXPORT void JNICALL
Java_com_wayshim_consumer_Native_nativeSetRefreshRate(
    JNIEnv *env, jclass clazz, jlong handle, jfloat hz)
{
    (void)env; (void)clazz;
    struct consumer_state *s = STATE(handle);
    if (!s || hz <= 0.0f)
        return;
    s->refresh_mhz = (uint32_t)(hz * 1000.0f + 0.5f);
    pthread_mutex_lock(&s->cfg_lock);
    int cw = s->cfg_custom_width;
    int ch = s->cfg_custom_height;
    int sw = s->cfg_screen_width;
    int sh = s->cfg_screen_height;
    pthread_mutex_unlock(&s->cfg_lock);
    pthread_mutex_lock(&s->lock);
    if (s->wc_core && s->window) {
        uint32_t w = 0, h = 0;
        wc_resolve_output_size(cw, ch, sw, sh, s->window, &w, &h, NULL, NULL);
        if (w > 0 && h > 0)
            (void)wc_resize_output(s->wc_core, w, h, s->refresh_mhz);
    }
    pthread_mutex_unlock(&s->lock);
}
