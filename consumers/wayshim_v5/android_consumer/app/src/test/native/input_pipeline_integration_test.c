#define _GNU_SOURCE
#include <assert.h>
#include <pthread.h>
#include <stdatomic.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <unistd.h>

#include "input_pipeline.h"
#include "native_consumer_internal.h"

/* ---- Stubs for wayland_core + Android NDK (linking real native_consumer.c) ---- */

struct wc_core {
    atomic_int post_count;
    atomic_int reset_count;
};

wc_core_t *wc_create(const wc_config_t *cfg)
{
    (void)cfg;
    return calloc(1, sizeof(struct wc_core));
}
void wc_destroy(wc_core_t *core) { free(core); }
wc_status_t wc_start(wc_core_t *core) { (void)core; return WC_OK; }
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
    (void)c; (void)w; (void)h; (void)hz; return WC_OK;
}
wc_status_t wc_set_output_viewport(wc_core_t *c, uint32_t dw, uint32_t dh)
{
    (void)c; (void)dw; (void)dh; return WC_OK;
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
int32_t wc_get_client_pid(const wc_core_t *c) { (void)c; return 1234; }

ANativeWindow *ANativeWindow_fromSurface(JNIEnv *e, jobject s) { (void)e; return (ANativeWindow *)s; }
void ANativeWindow_release(ANativeWindow *w) { (void)w; }
int32_t ANativeWindow_getWidth(ANativeWindow *w) { (void)w; return 1920; }
int32_t ANativeWindow_getHeight(ANativeWindow *w) { (void)w; return 1080; }
int32_t ANativeWindow_setBuffersGeometry(ANativeWindow *w, int32_t wi, int32_t h, int32_t f)
{
    (void)w; (void)wi; (void)h; (void)f; return 0;
}
int32_t ANativeWindow_setBuffersDataSpace(ANativeWindow *w, int32_t ds) { (void)w; (void)ds; return 0; }
ASurfaceControl *ASurfaceControl_fromJava(JNIEnv *e, jobject sc) { (void)e; return (ASurfaceControl *)sc; }
void ASurfaceControl_release(ASurfaceControl *sc) { (void)sc; }

struct audio_bridge;
struct clipboard_bridge;
struct audio_bridge *audio_create(void) { return NULL; }
void audio_destroy(struct audio_bridge *b) { (void)b; }
void audio_set_socket_path(struct audio_bridge *b, const char *p) { (void)b; (void)p; }
void audio_start(struct audio_bridge *b, wc_core_t *c) { (void)b; (void)c; }
void audio_stop(struct audio_bridge *b) { (void)b; }
void audio_set_mic_enabled(audio_bridge *b, int enabled) { (void)b; (void)enabled; }
void audio_set_latency(audio_bridge *b, int speaker_ms, int mic_ms) { (void)b; (void)speaker_ms; (void)mic_ms; }
void audio_set_keepalive(audio_bridge *b, int enabled) { (void)b; (void)enabled; }
struct clipboard_bridge *clipboard_bridge_create(void (*cb)(void *, const char *, size_t),
                                                 void (*conn)(void *),
                                                 void (*disc)(void *), void *ud)
{
    (void)cb; (void)conn; (void)disc; (void)ud; return NULL;
}
void clipboard_bridge_destroy(struct clipboard_bridge *b) { (void)b; }
void clipboard_bridge_set_socket_path(struct clipboard_bridge *b, const char *p) { (void)b; (void)p; }
void clipboard_bridge_start(struct clipboard_bridge *b, wc_core_t *c) { (void)b; (void)c; }
void clipboard_bridge_stop(struct clipboard_bridge *b) { (void)b; }
bool clipboard_bridge_send_utf8(clipboard_bridge *b, const char *u, size_t l)
{
    (void)b; (void)u; (void)l; return true;
}
wc_status_t wc_post_clipboard_utf8(wc_core_t *c, const char *u, size_t l)
{
    (void)c; (void)u; (void)l; return WC_OK;
}
wc_status_t wc_post_text_utf8(wc_core_t *c, const char *u, size_t l)
{
    (void)c; (void)u; (void)l; return WC_OK;
}
void camera_service_set_socket_path(const char *p) { (void)p; }
void wc_topapp_worker_start(struct consumer_state *s) { (void)s; }
void wc_topapp_worker_stop(struct consumer_state *s) { (void)s; }
void wc_topapp_request_pid(struct consumer_state *s, pid_t p) { (void)s; (void)p; }
void topapp_restore_tree(struct consumer_state *s) { (void)s; }
bool safe_stops_spec(const char *s) { (void)s; return true; }

static const char *stub_get_str(JNIEnv *e, jstring s, jboolean *c) { (void)e; (void)s; if (c) *c = 0; return ""; }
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

/* ---- Test harness binding real InputRouter to real native_consumer.c via wc_set_input_target_hooks ---- */

static ip_router_t g_router;

static void harness_on_surface_ready(struct consumer_state *s,
                                     uint64_t target_id,
                                     bool ready,
                                     uint64_t surface_epoch)
{
    ip_router_on_surface_ready(&g_router, s, target_id, ready, surface_epoch);
}

static void harness_on_invalidate_target(struct consumer_state *s,
                                         uint64_t target_id,
                                         uint64_t surface_epoch)
{
    ip_router_on_invalidate_target(&g_router, s, target_id, surface_epoch);
}

static void test_full_native_lifecycle_and_syn_dropped_integration(void)
{
    ip_router_init(&g_router, NULL, NULL);
    ip_router_register_device(&g_router, 0, 1ULL);

    wc_input_target_hooks_t hooks = {
        .on_surface_ready = harness_on_surface_ready,
        .on_invalidate_target = harness_on_invalidate_target,
    };
    assert(wc_set_input_target_hooks(&hooks) == true);

    evdev_decoder_t dec;
    ip_decoder_config_t dcfg = { .kind = IP_KIND_KEYBOARD_MOUSE };
    ip_decoder_init(&dec, &dcfg);

    jlong h = Java_com_wayshim_consumer_Native_nativeCreate(test_env(), NULL);
    struct consumer_state *s = STATE(h);
    snprintf(s->cfg_socket_path, sizeof(s->cfg_socket_path), "%s", "/tmp/wayshim-test-wayland-0");
    jobject fake_surface = (jobject)(uintptr_t)0x1234;

    /* 1. Start + bind target -> READY */
    Java_com_wayshim_consumer_Native_nativeStart(test_env(), NULL, h, fake_surface, NULL, NULL, NULL);
    assert(ip_router_set_target(&g_router, s) == true);
    assert(g_router.state == IP_TARGET_READY);

    /* 2. Feed key press through EvdevDecoder -> InputRouter -> WaylandInputAdapter -> wc_core */
    ip_decoded_batch_t batch;
    memset(&batch, 0, sizeof(batch));
    struct input_event iev = { .type = EV_KEY, .code = KEY_A, .value = 1 };
    ip_decoder_feed(&dec, &iev, &batch);
    for (size_t i = 0; i < batch.count; i++)
        ip_router_process_decoded(&g_router, 0, 1ULL, &batch.events[i], 10);
    assert(atomic_load(&s->wc_core->post_count) == 1);
    assert(g_router.devs[0].core_key_delivered[KEY_A] == 1);

    /* 3. Detach -> Router transitions to TARGET_DRAINING via real Hook */
    Java_com_wayshim_consumer_Native_nativeDetachSurface(test_env(), NULL, h);
    assert(g_router.state == IP_TARGET_DRAINING);

    /* 4. Hot-reattach -> Router returns to TARGET_READY via real Hook */
    Java_com_wayshim_consumer_Native_nativeStart(test_env(), NULL, h, fake_surface, NULL, NULL, NULL);
    assert(g_router.state == IP_TARGET_READY);

    /* 5. Joint SYN_DROPPED recovery */
    memset(&batch, 0, sizeof(batch));
    uint8_t key_bits[IP_MAX_KEY_BITS / 8];
    memset(key_bits, 0, sizeof(key_bits));
    key_bits[KEY_C / 8] |= (uint8_t)(1U << (KEY_C % 8));
    ip_decoder_recover_syn_dropped(&dec, key_bits, sizeof(key_bits), &batch);
    for (size_t i = 0; i < batch.count; i++)
        ip_router_process_decoded(&g_router, 0, 1ULL, &batch.events[i], 20);
    assert(g_router.devs[0].core_key_delivered[KEY_C] == 1);
    assert(atomic_load(&s->wc_core->post_count) == 2);

    /* 6. Stop -> TARGET_NONE, then Start again -> explicit rebind required */
    Java_com_wayshim_consumer_Native_nativeStop(test_env(), NULL, h);
    assert(g_router.state == IP_TARGET_NONE);
    Java_com_wayshim_consumer_Native_nativeStart(test_env(), NULL, h, fake_surface, NULL, NULL, NULL);
    assert(g_router.state == IP_TARGET_NONE);
    assert(ip_router_set_target(&g_router, s) == true);
    assert(g_router.state == IP_TARGET_READY);

    /* 7. Destroy -> Hook invalidates and releases Router ref, then creator release frees s */
    Java_com_wayshim_consumer_Native_nativeDestroy(test_env(), NULL, h);
    assert(g_router.state == IP_TARGET_NONE);

    assert(wc_set_input_target_hooks(NULL) == true);
    ip_router_destroy(&g_router);
    printf("ok   test_full_native_lifecycle_and_syn_dropped_integration\n");
}

struct race_int_ctx {
    jlong h;
    struct consumer_state *s;
    atomic_bool stop;
};

static void *int_poll_worker(void *arg)
{
    struct race_int_ctx *ctx = (struct race_int_ctx *)arg;
    ip_decoded_event_t ev;
    memset(&ev, 0, sizeof(ev));
    ev.type = IP_DEV_KEY;
    ev.u.key.code = KEY_B;
    for (int i = 0; !atomic_load(&ctx->stop); i++) {
        ev.u.key.value = (i & 1) ? 0 : 1;
        ip_router_process_decoded(&g_router, 0, 1ULL, &ev, (uint32_t)i);
    }
    return NULL;
}

static void test_concurrent_set_target_detach_and_destroy(void)
{
    ip_router_init(&g_router, NULL, NULL);
    ip_router_register_device(&g_router, 0, 1ULL);
    wc_input_target_hooks_t hooks = {
        .on_surface_ready = harness_on_surface_ready,
        .on_invalidate_target = harness_on_invalidate_target,
    };
    assert(wc_set_input_target_hooks(&hooks) == true);

    for (int round = 0; round < 20; round++) {
        jlong h = Java_com_wayshim_consumer_Native_nativeCreate(test_env(), NULL);
        struct consumer_state *s = STATE(h);
        snprintf(s->cfg_socket_path, sizeof(s->cfg_socket_path), "%s", "/tmp/wayshim-test-wayland-0");
        jobject fake_surface = (jobject)(uintptr_t)0x1234;
        Java_com_wayshim_consumer_Native_nativeStart(test_env(), NULL, h, fake_surface, NULL, NULL, NULL);
        assert(ip_router_set_target(&g_router, s) == true);

        struct race_int_ctx ctx = { .h = h, .s = s, .stop = false };
        pthread_t tp;
        assert(pthread_create(&tp, NULL, int_poll_worker, &ctx) == 0);
        usleep(300);
        Java_com_wayshim_consumer_Native_nativeDetachSurface(test_env(), NULL, h);
        usleep(200);
        Java_com_wayshim_consumer_Native_nativeStart(test_env(), NULL, h, fake_surface, NULL, NULL, NULL);
        usleep(200);
        Java_com_wayshim_consumer_Native_nativeDestroy(test_env(), NULL, h);

        atomic_store(&ctx.stop, true);
        pthread_join(tp, NULL);
        assert(g_router.state == IP_TARGET_NONE);
    }

    assert(wc_set_input_target_hooks(NULL) == true);
    ip_router_destroy(&g_router);
    printf("ok   test_concurrent_set_target_detach_and_destroy\n");
}

int main(void)
{
    test_full_native_lifecycle_and_syn_dropped_integration();
    test_concurrent_set_target_detach_and_destroy();
    return 0;
}
