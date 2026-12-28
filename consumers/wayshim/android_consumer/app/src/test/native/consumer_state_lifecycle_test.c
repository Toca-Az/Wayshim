#define _GNU_SOURCE
#include <assert.h>
#include <limits.h>
#include <pthread.h>
#include <stdatomic.h>
#include <stdbool.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <unistd.h>

#include "native_consumer_internal.h"

/* ---- Minimal stubs for standalone host testing of native_consumer.c + native_callbacks.c ---- */

struct wc_core {
    atomic_int client_pid;
    atomic_int post_count;
    atomic_int reset_count;
};

static atomic_int g_surface_ready_calls = 0;
static atomic_bool g_last_surface_ready = false;
static atomic_uint_fast64_t g_last_surface_target_id = 0;
static atomic_uint_fast64_t g_last_surface_epoch = 0;
static atomic_int g_invalidate_calls = 0;
static atomic_uint_fast64_t g_last_invalidate_target_id = 0;
static atomic_uint_fast64_t g_last_invalidate_epoch = 0;
static atomic_bool g_fail_next_wc_start = false;
static atomic_int g_wc_destroy_calls = 0;

static void test_on_surface_ready(struct consumer_state *s,
                                  uint64_t target_id,
                                  bool ready,
                                  uint64_t surface_epoch)
{
    (void)s;
    atomic_store(&g_last_surface_target_id, target_id);
    atomic_store(&g_last_surface_epoch, surface_epoch);
    atomic_store(&g_last_surface_ready, ready);
    atomic_fetch_add(&g_surface_ready_calls, 1);
}

static void test_on_invalidate_target(struct consumer_state *s,
                                      uint64_t target_id,
                                      uint64_t surface_epoch)
{
    (void)s;
    atomic_store(&g_last_invalidate_target_id, target_id);
    atomic_store(&g_last_invalidate_epoch, surface_epoch);
    atomic_fetch_add(&g_invalidate_calls, 1);
}

/* Stubs for wayland_core.h */
wc_core_t *wc_create(const wc_config_t *cfg)
{
    (void)cfg;
    wc_core_t *c = calloc(1, sizeof(*c));
    if (c)
        atomic_init(&c->client_pid, 4242);
    return c;
}
void wc_destroy(wc_core_t *core)
{
    if (core)
        atomic_fetch_add(&g_wc_destroy_calls, 1);
    free(core);
}
wc_status_t wc_start(wc_core_t *core)
{
    (void)core;
    if (atomic_exchange(&g_fail_next_wc_start, false))
        return WC_ERR_STATE;
    return WC_OK;
}
void wc_stop(wc_core_t *core) { (void)core; }
wc_status_t wc_set_surface_control(wc_core_t *c, ASurfaceControl *sc, ANativeWindow *w,
                                   uint32_t wp, uint32_t hp, uint32_t dw, uint32_t dh,
                                   uint32_t hz, bool hdr)
{
    (void)c; (void)sc; (void)w; (void)wp; (void)hp; (void)dw; (void)dh; (void)hz; (void)hdr;
    return WC_OK;
}
wc_status_t wc_resize_output(wc_core_t *c, uint32_t w, uint32_t h, uint32_t hz)
{
    (void)c; (void)w; (void)h; (void)hz;
    return WC_OK;
}
wc_status_t wc_set_output_viewport(wc_core_t *c, uint32_t dw, uint32_t dh)
{
    (void)c; (void)dw; (void)dh;
    return WC_OK;
}
wc_status_t wc_set_output_scale(wc_core_t *c, uint32_t s120) { (void)c; (void)s120; return WC_OK; }
wc_status_t wc_post_input(wc_core_t *c, const wc_input_event_t *ev)
{
    (void)ev;
    if (!c) return WC_ERR_STATE;
    atomic_fetch_add(&c->post_count, 1);
    return WC_OK;
}
wc_status_t wc_reset_input_state(wc_core_t *c)
{
    if (!c) return WC_ERR_STATE;
    atomic_fetch_add(&c->reset_count, 1);
    return WC_OK;
}
wc_status_t wc_disconnect_client(wc_core_t *c) { (void)c; return WC_OK; }
int32_t wc_get_client_pid(const wc_core_t *c)
{
    return c ? atomic_load(&c->client_pid) : -1;
}

/* Stubs for audio / clipboard / topapp / Android NDK */
audio_bridge *audio_create(void) { return NULL; }
void audio_start(audio_bridge *b, wc_core_t *c) { (void)b; (void)c; }
void audio_stop(audio_bridge *b) { (void)b; }
void audio_destroy(audio_bridge *b) { (void)b; }
void audio_set_mic_enabled(audio_bridge *b, int e) { (void)b; (void)e; }
void audio_set_latency(audio_bridge *b, int s, int m) { (void)b; (void)s; (void)m; }
void audio_set_keepalive(audio_bridge *b, int e) { (void)b; (void)e; }
void audio_set_socket_path(audio_bridge *b, const char *p) { (void)b; (void)p; }
void clipboard_bridge_set_socket_path(clipboard_bridge *b, const char *p) { (void)b; (void)p; }
void camera_service_set_socket_path(const char *p) { (void)p; }

clipboard_bridge *clipboard_bridge_create(clipboard_text_cb t, clipboard_conn_cb c,
                                          clipboard_conn_cb e, void *u)
{
    (void)t; (void)c; (void)e; (void)u;
    return NULL;
}
void clipboard_bridge_start(clipboard_bridge *b, wc_core_t *c) { (void)b; (void)c; }
void clipboard_bridge_stop(clipboard_bridge *b) { (void)b; }
void clipboard_bridge_destroy(clipboard_bridge *b) { (void)b; }
bool clipboard_bridge_send_utf8(clipboard_bridge *b, const char *u, size_t l)
{
    (void)b; (void)u; (void)l;
    return true;
}
wc_status_t wc_post_clipboard_utf8(wc_core_t *c, const char *u, size_t l)
{
    (void)c; (void)u; (void)l;
    return WC_OK;
}
wc_status_t wc_post_text_utf8(wc_core_t *c, const char *u, size_t l)
{
    (void)c; (void)u; (void)l;
    return WC_OK;
}

bool safe_stops_spec(const char *s) { (void)s; return true; }
void topapp_restore_tree(struct consumer_state *s) { (void)s; }
void wc_topapp_worker_start(struct consumer_state *s) { (void)s; }
void wc_topapp_worker_stop(struct consumer_state *s) { (void)s; }
void wc_topapp_request_pid(struct consumer_state *s, pid_t pid) { (void)s; (void)pid; }

/* Dummy ANativeWindow / ASurfaceControl */
static int g_dummy_win = 1;
static int g_dummy_sc = 2;
ANativeWindow *ANativeWindow_fromSurface(JNIEnv *e, jobject s)
{
    (void)e;
    return s ? (ANativeWindow *)&g_dummy_win : NULL;
}
void ANativeWindow_release(ANativeWindow *w) { (void)w; }
int32_t ANativeWindow_getWidth(ANativeWindow *w) { (void)w; return 1920; }
int32_t ANativeWindow_getHeight(ANativeWindow *w) { (void)w; return 1080; }
int32_t ANativeWindow_setBuffersGeometry(ANativeWindow *w, int32_t wi, int32_t h, int32_t f)
{
    (void)w; (void)wi; (void)h; (void)f;
    return 0;
}
int32_t ANativeWindow_setBuffersDataSpace(ANativeWindow *w, int32_t ds)
{
    (void)w; (void)ds;
    return 0;
}
ASurfaceControl *ASurfaceControl_fromJava(JNIEnv *e, jobject s)
{
    (void)e;
    return s ? (ASurfaceControl *)&g_dummy_sc : NULL;
}
void ASurfaceControl_release(ASurfaceControl *sc) { (void)sc; }

/* JNIEnv minimal stub */
static const char *stub_get_str(JNIEnv *e, jstring s, jboolean *c) { (void)e; (void)s; (void)c; return ""; }
static void stub_rel_str(JNIEnv *e, jstring s, const char *p) { (void)e; (void)s; (void)p; }
static jint stub_get_vm(JNIEnv *e, JavaVM **vm) { (void)e; *vm = NULL; return -1; }
static struct JNINativeInterface g_jni_iface = {
    .GetJavaVM = stub_get_vm,
    .GetStringUTFChars = stub_get_str,
    .ReleaseStringUTFChars = stub_rel_str,
};
static const struct JNINativeInterface *g_jni_ptr = &g_jni_iface;
static JNIEnv *test_env(void) { return &g_jni_ptr; }

JNIEXPORT jlong JNICALL Java_com_wayshim_consumer_Native_nativeCreate(JNIEnv *env, jclass clazz);
JNIEXPORT void JNICALL Java_com_wayshim_consumer_Native_nativeDestroy(JNIEnv *env, jclass clazz, jlong handle);
JNIEXPORT void JNICALL Java_com_wayshim_consumer_Native_nativeStart(
    JNIEnv *env, jclass clazz, jlong handle, jobject surface, jobject surfaceControl,
    jobject clipboardTarget, jobject activityTarget);
JNIEXPORT void JNICALL Java_com_wayshim_consumer_Native_nativeStop(JNIEnv *env, jclass clazz, jlong handle);
JNIEXPORT void JNICALL Java_com_wayshim_consumer_Native_nativeDetachSurface(JNIEnv *env, jclass clazz, jlong handle);
JNIEXPORT void JNICALL Java_com_wayshim_consumer_Native_nativeSetFocused(JNIEnv *env, jclass clazz, jlong handle, jboolean focused);
JNIEXPORT void JNICALL Java_com_wayshim_consumer_Native_nativeResetInputState(JNIEnv *env, jclass clazz, jlong handle);
JNIEXPORT void JNICALL Java_com_wayshim_consumer_Native_nativeSendMouseMotion(
    JNIEnv *env, jclass clazz, jlong handle, jfloat x, jfloat y, jfloat dx, jfloat dy);

/* ---- Tests ---- */

static jlong test_create_configured_consumer(void)
{
    jlong h = Java_com_wayshim_consumer_Native_nativeCreate(test_env(), NULL);
    struct consumer_state *s = STATE(h);
    if (s) {
        snprintf(s->cfg_socket_path, sizeof(s->cfg_socket_path),
                 "%s", "/tmp/wayshim-test-wayland-0");
    }
    return h;
}

static void test_surface_epoch_and_hot_reattach(void)
{
    wc_input_target_hooks_t hooks = {
        .on_surface_ready = test_on_surface_ready,
        .on_invalidate_target = test_on_invalidate_target,
    };
    wc_set_input_target_hooks(&hooks);
    atomic_store(&g_surface_ready_calls, 0);
    atomic_store(&g_invalidate_calls, 0);

    jlong h = test_create_configured_consumer();
    struct consumer_state *s = STATE(h);
    assert(s != NULL);
    assert(atomic_load(&s->refcnt) == 1);

    /* Cold start with valid surface */
    jobject fake_surface = (jobject)(uintptr_t)0x1234;
    Java_com_wayshim_consumer_Native_nativeStart(test_env(), NULL, h, fake_surface, NULL, NULL, NULL);
    bool attached = false;
    uint64_t epoch1 = 0;
    consumer_state_snapshot_epoch_locked(s, &attached, &epoch1);
    assert(attached == true);
    assert(epoch1 == 1);
    assert(atomic_load(&g_last_surface_ready) == true);

    wc_input_event_t ev;
    memset(&ev, 0, sizeof(ev));
    ev.type = WC_INPUT_TOUCH_DOWN;
    assert(consumer_state_post_input_if_epoch(s, epoch1, &ev) == true);

    /* Detach surface: wc_core stays alive, window_attached=false, epoch increments */
    Java_com_wayshim_consumer_Native_nativeDetachSurface(test_env(), NULL, h);
    uint64_t epoch2 = 0;
    consumer_state_snapshot_epoch_locked(s, &attached, &epoch2);
    assert(attached == false);
    assert(epoch2 == 2);
    assert(s->wc_core != NULL);
    assert(atomic_load(&g_last_surface_ready) == false);
    assert(consumer_state_post_input_if_epoch(s, epoch1, &ev) == false);
    assert(consumer_state_post_input_if_epoch(s, epoch2, &ev) == false);

    /* Hot-reattach: same socket & HDR, wc_core reused, window_attached=true, epoch=3 */
    Java_com_wayshim_consumer_Native_nativeStart(test_env(), NULL, h, fake_surface, NULL, NULL, NULL);
    uint64_t epoch3 = 0;
    consumer_state_snapshot_epoch_locked(s, &attached, &epoch3);
    assert(attached == true);
    assert(epoch3 == 3);
    assert(atomic_load(&g_last_surface_ready) == true);
    assert(consumer_state_post_input_if_epoch(s, epoch1, &ev) == false);
    assert(consumer_state_post_input_if_epoch(s, epoch2, &ev) == false);
    assert(consumer_state_post_input_if_epoch(s, epoch3, &ev) == true);

    Java_com_wayshim_consumer_Native_nativeDestroy(test_env(), NULL, h);
    assert(atomic_load(&g_invalidate_calls) >= 1);
    printf("ok   test_surface_epoch_and_hot_reattach\n");
}

static void test_fix01_wc_start_failure_and_fix03_path_b_gating(void)
{
    jlong h = test_create_configured_consumer();
    struct consumer_state *s = STATE(h);
    jobject fake_surface = (jobject)(uintptr_t)0x1234;

    /* Cold-start failure must clean up new_core and leave s->wc_core == NULL */
    int prev_destroys = atomic_load(&g_wc_destroy_calls);
    atomic_store(&g_fail_next_wc_start, true);
    Java_com_wayshim_consumer_Native_nativeStart(test_env(), NULL, h, fake_surface, NULL, NULL, NULL);
    assert(s->wc_core == NULL);
    assert(s->window == NULL);
    assert(s->window_attached == false);
    assert(atomic_load(&g_wc_destroy_calls) == prev_destroys + 1);

    /* Normal start */
    Java_com_wayshim_consumer_Native_nativeStart(test_env(), NULL, h, fake_surface, NULL, NULL, NULL);
    assert(s->wc_core != NULL);
    assert(s->window_attached == true);

    wc_input_event_t ev;
    memset(&ev, 0, sizeof(ev));
    ev.type = WC_INPUT_KEY;
    wc_post_input_locked(s, &ev);
    assert(atomic_load(&s->wc_core->post_count) == 1);
    Java_com_wayshim_consumer_Native_nativeSendMouseMotion(test_env(), NULL, h, 10.f, 20.f, 1.f, 1.f);
    assert(atomic_load(&s->wc_core->post_count) == 2);

    /* After Surface detach: normal Path B input is blocked, while Focus & Reset still work */
    Java_com_wayshim_consumer_Native_nativeDetachSurface(test_env(), NULL, h);
    wc_post_input_locked(s, &ev);
    Java_com_wayshim_consumer_Native_nativeSendMouseMotion(test_env(), NULL, h, 15.f, 25.f, 1.f, 1.f);
    assert(atomic_load(&s->wc_core->post_count) == 2);

    Java_com_wayshim_consumer_Native_nativeSetFocused(test_env(), NULL, h, JNI_FALSE);
    assert(atomic_load(&s->wc_core->post_count) == 3);
    Java_com_wayshim_consumer_Native_nativeResetInputState(test_env(), NULL, h);
    assert(atomic_load(&s->wc_core->reset_count) == 1);

    /* INT_MAX overflow guard */
    atomic_store(&s->refcnt, INT_MAX);
    assert(consumer_state_acquire(s) == false);
    atomic_store(&s->refcnt, 1);

    Java_com_wayshim_consumer_Native_nativeDestroy(test_env(), NULL, h);
    printf("ok   test_fix01_wc_start_failure_and_fix03_path_b_gating\n");
}

static atomic_bool g_hook_entered = false;
static atomic_bool g_hook_allow_exit = false;
static atomic_bool g_unregister_done = false;

static void blocking_on_surface_ready(struct consumer_state *s,
                                      uint64_t target_id,
                                      bool ready,
                                      uint64_t surface_epoch)
{
    (void)s; (void)target_id; (void)ready; (void)surface_epoch;
    atomic_store(&g_hook_entered, true);
    while (!atomic_load(&g_hook_allow_exit)) {
        usleep(100);
    }
}

static void *unregister_hooks_worker(void *arg)
{
    (void)arg;
    wc_set_input_target_hooks(NULL);
    atomic_store(&g_unregister_done, true);
    return NULL;
}

static void *start_surface_worker(void *arg)
{
    jlong h = (jlong)(uintptr_t)arg;
    jobject fake_surface = (jobject)(uintptr_t)0x1234;
    Java_com_wayshim_consumer_Native_nativeStart(test_env(), NULL, h, fake_surface, NULL, NULL, NULL);
    return NULL;
}

static void test_fix02_hooks_unregister_waits_for_inflight(void)
{
    atomic_store(&g_hook_entered, false);
    atomic_store(&g_hook_allow_exit, false);
    atomic_store(&g_unregister_done, false);

    wc_input_target_hooks_t hooks = {
        .on_surface_ready = blocking_on_surface_ready,
        .on_invalidate_target = NULL,
    };
    wc_set_input_target_hooks(&hooks);

    jlong h = test_create_configured_consumer();
    pthread_t t_start, t_unreg;
    assert(pthread_create(&t_start, NULL, start_surface_worker, (void *)(uintptr_t)h) == 0);
    while (!atomic_load(&g_hook_entered)) {
        usleep(100);
    }
    assert(pthread_create(&t_unreg, NULL, unregister_hooks_worker, NULL) == 0);
    usleep(5000);
    assert(atomic_load(&g_unregister_done) == false);

    atomic_store(&g_hook_allow_exit, true);
    pthread_join(t_unreg, NULL);
    pthread_join(t_start, NULL);
    assert(atomic_load(&g_unregister_done) == true);

    Java_com_wayshim_consumer_Native_nativeDestroy(test_env(), NULL, h);
    printf("ok   test_fix02_hooks_unregister_waits_for_inflight\n");
}

static void test_refcount_release_order_router_poll_creator(void)
{
    jlong h = test_create_configured_consumer();
    struct consumer_state *s = STATE(h);
    jobject fake_surface = (jobject)(uintptr_t)0x1234;
    Java_com_wayshim_consumer_Native_nativeStart(test_env(), NULL, h, fake_surface, NULL, NULL, NULL);

    /* Router holds ref (refcnt=2), Poll thread acquires ref (refcnt=3) */
    assert(consumer_state_acquire(s) == true);
    assert(consumer_state_acquire(s) == true);
    assert(atomic_load(&s->refcnt) == 3);

    bool attached = false;
    uint64_t epoch = 0;
    consumer_state_snapshot_epoch_locked(s, &attached, &epoch);

    /* Router invalidates & releases (refcnt=2) */
    consumer_state_release(s);
    assert(atomic_load(&s->refcnt) == 2);

    /* Creator calls nativeDestroy (detaches wc_core, drops creator ref -> refcnt=1, NOT freed yet!) */
    Java_com_wayshim_consumer_Native_nativeDestroy(test_env(), NULL, h);
    assert(atomic_load(&s->refcnt) == 1);

    /* Poll thread still holds ref, safely checks input_lock & sees wc_core == NULL */
    wc_input_event_t ev;
    memset(&ev, 0, sizeof(ev));
    ev.type = WC_INPUT_KEY;
    assert(consumer_state_post_input_if_epoch(s, epoch, &ev) == false);

    /* Poll thread releases last ref -> frees s cleanly under ASan */
    consumer_state_release(s);
    assert(consumer_state_acquire(NULL) == false);
    printf("ok   test_refcount_release_order_router_poll_creator\n");
}

struct race_ctx {
    struct consumer_state *s;
    atomic_bool stop;
    atomic_int posts_attempted;
};

static void *poll_acquire_worker(void *arg)
{
    struct race_ctx *ctx = (struct race_ctx *)arg;
    wc_input_event_t ev;
    memset(&ev, 0, sizeof(ev));
    ev.type = WC_INPUT_KEY;
    while (!atomic_load_explicit(&ctx->stop, memory_order_acquire)) {
        if (consumer_state_acquire(ctx->s)) {
            (void)consumer_state_post_input_if_epoch(ctx->s, 1, &ev);
            atomic_fetch_add(&ctx->posts_attempted, 1);
            consumer_state_release(ctx->s);
        }
    }
    return NULL;
}

static void *cb_client_connected_worker(void *arg)
{
    struct race_ctx *ctx = (struct race_ctx *)arg;
    while (!atomic_load_explicit(&ctx->stop, memory_order_acquire)) {
        wc_cb_client_connected(ctx->s, 1ULL);
    }
    return NULL;
}

static void test_concurrent_acquire_release_and_f04(void)
{
    /* Run deterministic multi-round race between wc_cb_client_connected,
     * poll_acquire_worker, nativeDetachSurface, nativeStart, and nativeDestroy. */
    for (int round = 0; round < 30; round++) {
        jlong h = test_create_configured_consumer();
        struct consumer_state *s = STATE(h);
        jobject fake_surface = (jobject)(uintptr_t)0x1234;
        Java_com_wayshim_consumer_Native_nativeStart(test_env(), NULL, h, fake_surface, NULL, NULL, NULL);

        /* Hold an extra external ref only during the race so poll/cb threads can
         * race with nativeStop/nativeDetachSurface; then drop creator ref at end. */
        struct race_ctx ctx = { .s = s, .stop = false, .posts_attempted = 0 };
        pthread_t t_poll, t_cb;
        assert(pthread_create(&t_poll, NULL, poll_acquire_worker, &ctx) == 0);
        assert(pthread_create(&t_cb, NULL, cb_client_connected_worker, &ctx) == 0);

        usleep(500);
        Java_com_wayshim_consumer_Native_nativeDetachSurface(test_env(), NULL, h);
        usleep(200);
        Java_com_wayshim_consumer_Native_nativeStart(test_env(), NULL, h, fake_surface, NULL, NULL, NULL);
        usleep(200);
        Java_com_wayshim_consumer_Native_nativeStop(test_env(), NULL, h);

        atomic_store(&ctx.stop, true);
        pthread_join(t_cb, NULL);
        pthread_join(t_poll, NULL);
        Java_com_wayshim_consumer_Native_nativeDestroy(test_env(), NULL, h);
    }
    printf("ok   test_concurrent_acquire_release_and_f04\n");
}

/* ---- FIX-08 Tests ---- */

struct mock_router_target {
    uint64_t target_id;
    uint64_t last_epoch;
    bool ready;
    bool valid;
};

static bool mock_router_on_surface_ready(struct mock_router_target *r,
                                         uint64_t target_id,
                                         bool ready,
                                         uint64_t epoch)
{
    if (!r->valid || r->target_id != target_id) {
        r->target_id = target_id;
        r->last_epoch = epoch;
        r->ready = ready;
        r->valid = true;
        return true;
    }
    if (epoch < r->last_epoch)
        return false; /* Reject stale out-of-order notification */
    if (epoch == r->last_epoch)
        return false; /* Same-epoch duplicate is idempotent no-op */
    r->last_epoch = epoch;
    r->ready = ready;
    return true;
}

static bool mock_router_on_invalidate(struct mock_router_target *r,
                                      uint64_t target_id,
                                      uint64_t epoch)
{
    if (!r->valid || r->target_id != target_id)
        return false;
    if (epoch < r->last_epoch)
        return false; /* Reject stale invalidation from superseded lifecycle */
    r->last_epoch = epoch;
    r->ready = false;
    r->valid = false;
    return true;
}

static void test_hook_epoch_ordering_and_target_identity(void)
{
    struct mock_router_target router = {0};

    jlong h1 = test_create_configured_consumer();
    struct consumer_state *s1 = STATE(h1);
    uint64_t id1 = s1->instance_id;
    assert(id1 >= 1);

    /* Stale detach (epoch=2) arriving after newer attach (epoch=3) must be rejected */
    assert(mock_router_on_surface_ready(&router, id1, true, 1) == true);
    assert(mock_router_on_surface_ready(&router, id1, true, 3) == true);
    assert(mock_router_on_surface_ready(&router, id1, false, 2) == false);
    assert(router.ready == true);
    assert(router.last_epoch == 3);

    /* Duplicate same-epoch notification is idempotent */
    assert(mock_router_on_surface_ready(&router, id1, false, 3) == false);
    assert(router.ready == true);

    Java_com_wayshim_consumer_Native_nativeDestroy(test_env(), NULL, h1);

    /* New session (even if epoch restarts at 1 or pointer is reused) has distinct instance_id */
    jlong h2 = test_create_configured_consumer();
    struct consumer_state *s2 = STATE(h2);
    uint64_t id2 = s2->instance_id;
    assert(id2 > id1);

    assert(mock_router_on_surface_ready(&router, id2, true, 1) == true);
    assert(router.valid == true);
    assert(router.target_id == id2);
    assert(router.ready == true);
    assert(router.last_epoch == 1);

    /* Late invalidation for old id1 must not touch id2 */
    assert(mock_router_on_invalidate(&router, id1, 4) == false);
    assert(router.valid == true);
    assert(router.target_id == id2);

    Java_com_wayshim_consumer_Native_nativeDestroy(test_env(), NULL, h2);
    printf("ok   test_hook_epoch_ordering_and_target_identity\n");
}

static void test_release_underflow_cas_guard(void)
{
    struct consumer_state *dummy = calloc(1, sizeof(*dummy));
    assert(dummy != NULL);

    /* refcnt == 0: release must NOT decrement to -1 or free */
    atomic_init(&dummy->refcnt, 0);
    consumer_state_release(dummy);
    assert(atomic_load(&dummy->refcnt) == 0);

    /* refcnt == -1: release must NOT decrement to -2 or free */
    atomic_init(&dummy->refcnt, -1);
    consumer_state_release(dummy);
    assert(atomic_load(&dummy->refcnt) == -1);

    free(dummy);
    printf("ok   test_release_underflow_cas_guard\n");
}

static atomic_bool g_reentrant_unreg_rejected = false;
static atomic_bool g_nested_reentrant_unreg_rejected = false;
static atomic_int g_nested_hook_calls = 0;

static void reentrant_on_invalidate_target(struct consumer_state *s,
                                           uint64_t target_id,
                                           uint64_t surface_epoch)
{
    (void)s; (void)target_id; (void)surface_epoch;
    atomic_fetch_add(&g_nested_hook_calls, 1);
    /* Must be rejected without self-deadlock even inside nested callback */
    bool ok = wc_set_input_target_hooks(NULL);
    if (!ok)
        atomic_store(&g_nested_reentrant_unreg_rejected, true);
}

static void reentrant_on_surface_ready(struct consumer_state *s,
                                       uint64_t target_id,
                                       bool ready,
                                       uint64_t surface_epoch)
{
    (void)target_id; (void)ready; (void)surface_epoch;
    /* Trigger a nested hook callback via nativeStop on a separate consumer_state */
    jlong h_inner = test_create_configured_consumer();
    Java_com_wayshim_consumer_Native_nativeStop(test_env(), NULL, h_inner);
    Java_com_wayshim_consumer_Native_nativeDestroy(test_env(), NULL, h_inner);

    /* Outer TLS depth must have been restored to 1, so unregister is STILL rejected */
    bool ok = wc_set_input_target_hooks(NULL);
    if (!ok)
        atomic_store(&g_reentrant_unreg_rejected, true);
    (void)s;
}

static void test_hooks_reentrant_unregister_and_nested_tls(void)
{
    atomic_store(&g_reentrant_unreg_rejected, false);
    atomic_store(&g_nested_reentrant_unreg_rejected, false);
    atomic_store(&g_nested_hook_calls, 0);

    wc_input_target_hooks_t hooks = {
        .on_surface_ready = reentrant_on_surface_ready,
        .on_invalidate_target = reentrant_on_invalidate_target,
    };
    assert(wc_set_input_target_hooks(&hooks) == true);

    jlong h = test_create_configured_consumer();
    jobject fake_surface = (jobject)(uintptr_t)0x1234;
    Java_com_wayshim_consumer_Native_nativeStart(test_env(), NULL, h, fake_surface, NULL, NULL, NULL);

    assert(atomic_load(&g_nested_hook_calls) >= 1);
    assert(atomic_load(&g_nested_reentrant_unreg_rejected) == true);
    assert(atomic_load(&g_reentrant_unreg_rejected) == true);

    /* Outside callback, unregister must succeed normally */
    assert(wc_set_input_target_hooks(NULL) == true);
    Java_com_wayshim_consumer_Native_nativeDestroy(test_env(), NULL, h);
    printf("ok   test_hooks_reentrant_unregister_and_nested_tls\n");
}

static void test_stop_start_interleave_invalidate_does_not_clobber_new_target(void)
{
    wc_input_target_hooks_t hooks = {
        .on_surface_ready = test_on_surface_ready,
        .on_invalidate_target = test_on_invalidate_target,
    };
    assert(wc_set_input_target_hooks(&hooks) == true);

    jlong h = test_create_configured_consumer();
    struct consumer_state *s = STATE(h);
    jobject fake_surface = (jobject)(uintptr_t)0x1234;

    /* 1. Start -> epoch 1 */
    Java_com_wayshim_consumer_Native_nativeStart(test_env(), NULL, h, fake_surface, NULL, NULL, NULL);
    uint64_t start1_epoch = atomic_load(&g_last_surface_epoch);
    assert(start1_epoch == 1);

    /* 2. Stop -> detaches core & bumps epoch under s->lock before notify -> inv_epoch = 2 */
    Java_com_wayshim_consumer_Native_nativeStop(test_env(), NULL, h);
    uint64_t inv_epoch = atomic_load(&g_last_invalidate_epoch);
    assert(inv_epoch == 2);

    /* 3. Start again -> new core, ready_epoch = 3 */
    Java_com_wayshim_consumer_Native_nativeStart(test_env(), NULL, h, fake_surface, NULL, NULL, NULL);
    uint64_t start2_epoch = atomic_load(&g_last_surface_epoch);
    assert(start2_epoch == 3);

    /* Simulate delayed delivery of Stop's invalidate(epoch=2) arriving at Router after Start(epoch=3) */
    struct mock_router_target router = {0};
    assert(mock_router_on_surface_ready(&router, s->instance_id, true, start2_epoch) == true);
    assert(mock_router_on_invalidate(&router, s->instance_id, inv_epoch) == false);
    assert(router.valid == true);
    assert(router.ready == true);
    assert(router.last_epoch == start2_epoch);

    assert(wc_set_input_target_hooks(NULL) == true);
    Java_com_wayshim_consumer_Native_nativeDestroy(test_env(), NULL, h);
    printf("ok   test_stop_start_interleave_invalidate_does_not_clobber_new_target\n");
}

static void test_unconfigured_socket_aborts_start(void)
{
    jlong h = Java_com_wayshim_consumer_Native_nativeCreate(test_env(), NULL);
    struct consumer_state *s = STATE(h);
    assert(s != NULL);
    assert(s->cfg_socket_path[0] == '\0');
    jobject fake_surface = (jobject)(uintptr_t)0x1234;
    Java_com_wayshim_consumer_Native_nativeStart(test_env(), NULL, h, fake_surface, NULL, NULL, NULL);
    assert(s->wc_core == NULL);
    assert(s->window_attached == false);
    Java_com_wayshim_consumer_Native_nativeDestroy(test_env(), NULL, h);
}

int main(void)
{
    test_unconfigured_socket_aborts_start();
    test_surface_epoch_and_hot_reattach();
    test_fix01_wc_start_failure_and_fix03_path_b_gating();
    test_fix02_hooks_unregister_waits_for_inflight();
    test_refcount_release_order_router_poll_creator();
    test_concurrent_acquire_release_and_f04();
    test_hook_epoch_ordering_and_target_identity();
    test_release_underflow_cas_guard();
    test_hooks_reentrant_unregister_and_nested_tls();
    test_stop_start_interleave_invalidate_does_not_clobber_new_target();
    return 0;
}
