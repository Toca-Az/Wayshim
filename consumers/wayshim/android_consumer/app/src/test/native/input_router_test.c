#define _GNU_SOURCE
#include <assert.h>
#include <math.h>
#include <pthread.h>
#include <stdatomic.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <unistd.h>

#include "input_pipeline.h"
#include "native_consumer_internal.h"

/* ---- Deterministic mock adapter for InputRouter unit tests ---- */

/* Stubs for native_consumer.c symbols referenced by ip_adapter_default_ops() */
bool consumer_state_acquire(struct consumer_state *s) { (void)s; return false; }
void consumer_state_release(struct consumer_state *s) { (void)s; }
void consumer_state_snapshot_epoch_locked(struct consumer_state *s, bool *a, uint64_t *e)
{
    (void)s; if (a) *a = false; if (e) *e = 0;
}
bool consumer_state_post_input_if_epoch(struct consumer_state *s, uint64_t e, const wc_input_event_t *ev)
{
    (void)s; (void)e; (void)ev; return false;
}

struct mock_target {
    struct consumer_state cs;
    atomic_bool fail_acquire;
    atomic_bool fail_snapshot;
    atomic_bool fail_post;
    atomic_int post_count;
    atomic_int press_count;
    atomic_int release_count;
    atomic_int touch_frame_count;
    atomic_int last_touch_slot;
};

static bool mock_acquire(struct consumer_state *s)
{
    struct mock_target *m = (struct mock_target *)s;
    if (!m || atomic_load(&m->fail_acquire))
        return false;
    int cur = atomic_load(&s->refcnt);
    while (cur > 0) {
        if (atomic_compare_exchange_weak(&s->refcnt, &cur, cur + 1))
            return true;
    }
    return false;
}

static void mock_release(struct consumer_state *s)
{
    if (!s)
        return;
    int cur = atomic_load(&s->refcnt);
    while (cur > 0) {
        if (atomic_compare_exchange_weak(&s->refcnt, &cur, cur - 1))
            return;
    }
}

static bool mock_snapshot_epoch(struct consumer_state *s,
                                bool *out_attached,
                                uint64_t *out_epoch)
{
    struct mock_target *m = (struct mock_target *)s;
    if (!m || atomic_load(&m->fail_snapshot))
        return false;
    *out_attached = s->window_attached;
    *out_epoch = s->surface_epoch;
    return true;
}

static bool mock_post_if_epoch(struct consumer_state *s,
                               uint64_t expected_epoch,
                               const wc_input_event_t *ev)
{
    struct mock_target *m = (struct mock_target *)s;
    if (!m || atomic_load(&m->fail_post))
        return false;
    if (!s->window_attached || s->surface_epoch != expected_epoch)
        return false;
    atomic_fetch_add(&m->post_count, 1);
    if (ev->type == WC_INPUT_KEY) {
        if (ev->u.key.value == 1) atomic_fetch_add(&m->press_count, 1);
        else if (ev->u.key.value == 0) atomic_fetch_add(&m->release_count, 1);
    } else if (ev->type == WC_INPUT_TOUCH_FRAME) {
        atomic_fetch_add(&m->touch_frame_count, 1);
    } else if (ev->type == WC_INPUT_TOUCH_DOWN || ev->type == WC_INPUT_TOUCH_UP) {
        atomic_store(&m->last_touch_slot, ev->u.touch.slot);
    }
    return true;
}

static ip_adapter_ops_t make_mock_ops(void)
{
    ip_adapter_ops_t ops = {
        .acquire = mock_acquire,
        .release = mock_release,
        .snapshot_epoch = mock_snapshot_epoch,
        .post_input_if_epoch = mock_post_if_epoch,
    };
    return ops;
}

static void init_mock_target(struct mock_target *m, uint64_t id, bool attached, uint64_t epoch)
{
    memset(m, 0, sizeof(*m));
    atomic_init(&m->cs.refcnt, 1);
    m->cs.instance_id = id;
    m->cs.window_attached = attached;
    m->cs.surface_epoch = epoch;
}

static atomic_int g_hud_events = 0;
static atomic_int g_hud_last_action = -1;
static atomic_int g_shortcut_hits = 0;

static void mock_on_hud_touch(void *ud, const ip_hud_touch_event_t *ev)
{
    (void)ud;
    atomic_store(&g_hud_last_action, ev->action);
    atomic_fetch_add(&g_hud_events, 1);
}

static void mock_on_shortcut(void *ud, uint16_t keycode)
{
    (void)ud; (void)keycode;
    atomic_fetch_add(&g_shortcut_hits, 1);
}

static void test_duplicate_bind_and_stale_epoch_rejection(void)
{
    ip_adapter_ops_t ops = make_mock_ops();
    ip_router_t r;
    ip_router_init(&r, &ops, NULL);

    struct mock_target t1;
    init_mock_target(&t1, 101, true, 10);

    assert(ip_router_set_target(&r, &t1.cs) == true);
    assert(atomic_load(&t1.cs.refcnt) == 2);
    assert(r.active_epoch == 10);
    assert(r.state == IP_TARGET_READY);

    /* Same target rebind at same epoch (10): refcnt stays 2, returns true */
    assert(ip_router_set_target(&r, &t1.cs) == true);
    assert(atomic_load(&t1.cs.refcnt) == 2);
    assert(r.active_epoch == 10);

    /* Same target rebind with stale snapshot epoch (9 < 10): must reject and keep state intact */
    t1.cs.surface_epoch = 9;
    t1.cs.window_attached = false;
    assert(ip_router_set_target(&r, &t1.cs) == false);
    assert(atomic_load(&t1.cs.refcnt) == 2);
    assert(r.active_epoch == 10);
    assert(r.surface_ready == true);
    assert(r.state == IP_TARGET_READY);

    /* Snapshot failure on same target rebind: keeps state and balances refcnt */
    atomic_store(&t1.fail_snapshot, true);
    assert(ip_router_set_target(&r, &t1.cs) == false);
    assert(atomic_load(&t1.cs.refcnt) == 2);
    assert(r.state == IP_TARGET_READY);

    ip_router_destroy(&r);
    assert(atomic_load(&t1.cs.refcnt) == 1);
    printf("ok   test_duplicate_bind_and_stale_epoch_rejection\n");
}

static void test_acquire_and_snapshot_failure_preserve_old_target(void)
{
    ip_adapter_ops_t ops = make_mock_ops();
    ip_router_t r;
    ip_router_init(&r, &ops, NULL);

    struct mock_target t1, t2;
    init_mock_target(&t1, 1, true, 1);
    init_mock_target(&t2, 2, true, 1);

    assert(ip_router_set_target(&r, &t1.cs) == true);
    assert(atomic_load(&t1.cs.refcnt) == 2);

    /* acquire(t2) fails -> t1 preserved */
    atomic_store(&t2.fail_acquire, true);
    assert(ip_router_set_target(&r, &t2.cs) == false);
    assert(r.active_target == &t1.cs);
    assert(r.active_target_id == 1);
    assert(atomic_load(&t1.cs.refcnt) == 2);
    assert(atomic_load(&t2.cs.refcnt) == 1);

    /* snapshot(t2) fails -> t1 preserved and t2 ref released */
    atomic_store(&t2.fail_acquire, false);
    atomic_store(&t2.fail_snapshot, true);
    assert(ip_router_set_target(&r, &t2.cs) == false);
    assert(r.active_target == &t1.cs);
    assert(atomic_load(&t1.cs.refcnt) == 2);
    assert(atomic_load(&t2.cs.refcnt) == 1);

    ip_router_destroy(&r);
    assert(atomic_load(&t1.cs.refcnt) == 1);
    printf("ok   test_acquire_and_snapshot_failure_preserve_old_target\n");
}

static void test_hook_ordering_bg_window_and_rebind_after_stop(void)
{
    ip_adapter_ops_t ops = make_mock_ops();
    ip_router_t r;
    ip_router_init(&r, &ops, NULL);

    struct mock_target fg, bg;
    init_mock_target(&fg, 10, true, 5);
    init_mock_target(&bg, 20, true, 1);

    assert(ip_router_set_target(&r, &fg.cs) == true);

    /* Background window surface rebuild must NOT steal focus or change fg state */
    ip_router_on_surface_ready(&r, &bg.cs, 20, true, 2);
    assert(r.active_target_id == 10);
    assert(r.active_epoch == 5);

    /* Stale invalidate from epoch 4 (< 5) must NOT clobber epoch 5 */
    ip_router_on_invalidate_target(&r, &fg.cs, 10, 4);
    assert(r.state == IP_TARGET_READY);
    assert(r.active_target_id == 10);

    /* Valid invalidate at epoch 5 -> TARGET_NONE and release ref */
    ip_router_on_invalidate_target(&r, &fg.cs, 10, 5);
    assert(r.state == IP_TARGET_NONE);
    assert(r.active_target == NULL);
    assert(atomic_load(&fg.cs.refcnt) == 1);

    /* Subsequent on_surface_ready(true, 6) after Stop must NOT auto-rebind */
    fg.cs.surface_epoch = 6;
    ip_router_on_surface_ready(&r, &fg.cs, 10, true, 6);
    assert(r.state == IP_TARGET_NONE);
    assert(r.active_target == NULL);

    /* Explicit rebind required */
    assert(ip_router_set_target(&r, &fg.cs) == true);
    assert(r.state == IP_TARGET_READY);
    assert(r.active_epoch == 6);

    ip_router_destroy(&r);
    printf("ok   test_hook_ordering_bg_window_and_rebind_after_stop\n");
}

static void test_syn_dropped_8_combinations_and_ledger_consistency(void)
{
    ip_adapter_ops_t ops = make_mock_ops();
    ip_hud_sink_t sink = { .on_hud_touch = mock_on_hud_touch, .on_local_shortcut = mock_on_shortcut };
    ip_router_t r;
    ip_router_init(&r, &ops, &sink);

    ip_shortcut_rule_t sc = { .keycode = KEY_F12 };
    ip_router_set_shortcuts(&r, &sc, 1);

    struct mock_target t;
    init_mock_target(&t, 50, true, 1);
    assert(ip_router_set_target(&r, &t.cs) == true);
    ip_router_register_device(&r, 0, 1ULL);

    ip_decoded_event_t ev;
    memset(&ev, 0, sizeof(ev));
    ev.type = IP_DEV_KEY_SYNC;

    /* 1. (phys=0, core=0, app=0) + kernel=1 (non-shortcut, READY) -> PRESS(1) */
    ev.u.key_sync.code = KEY_A;
    ev.u.key_sync.was_phys_down = false;
    ev.u.key_sync.kernel_down = true;
    ip_router_process_decoded(&r, 0, 1ULL, &ev, 10);
    assert(r.devs[0].core_key_delivered[KEY_A] == 1);
    assert(atomic_load(&t.press_count) == 1);

    /* 2. (phys=1, core=1, app=0) + kernel=0 -> RELEASE(0) once */
    ev.u.key_sync.was_phys_down = true;
    ev.u.key_sync.kernel_down = false;
    ip_router_process_decoded(&r, 0, 1ULL, &ev, 20);
    assert(r.devs[0].core_key_delivered[KEY_A] == 0);
    assert(atomic_load(&t.release_count) == 1);

    /* 3. (phys=1, core=0, app=0) + kernel=1 (suppressed before) -> NO PRESS */
    ev.u.key_sync.code = KEY_B;
    ev.u.key_sync.was_phys_down = true;
    ev.u.key_sync.kernel_down = true;
    ip_router_process_decoded(&r, 0, 1ULL, &ev, 30);
    assert(r.devs[0].core_key_delivered[KEY_B] == 0);
    assert(atomic_load(&t.press_count) == 1);

    /* 4. Abnormal (phys=0, core=1, app=0) + kernel=1 -> keep core=1, NO duplicate PRESS */
    r.devs[0].core_key_delivered[KEY_C] = 1;
    ev.u.key_sync.code = KEY_C;
    ev.u.key_sync.was_phys_down = false;
    ev.u.key_sync.kernel_down = true;
    ip_router_process_decoded(&r, 0, 1ULL, &ev, 40);
    assert(r.devs[0].core_key_delivered[KEY_C] == 1);
    assert(atomic_load(&t.press_count) == 1);

    /* 5-8. Abnormal app_key_delivered=1 combinations cleared on release without duplicate RELEASE */
    r.devs[0].app_key_delivered[KEY_D] = 1;
    r.devs[0].core_key_delivered[KEY_D] = 0;
    ev.u.key_sync.code = KEY_D;
    ev.u.key_sync.was_phys_down = false;
    ev.u.key_sync.kernel_down = false;
    ip_router_process_decoded(&r, 0, 1ULL, &ev, 50);
    assert(r.devs[0].app_key_delivered[KEY_D] == 0);
    assert(r.devs[0].core_key_delivered[KEY_D] == 0);
    assert(atomic_load(&t.release_count) == 1);

    /* Shortcut key never gets PRESS emitted during recovery */
    ev.u.key_sync.code = KEY_F12;
    ev.u.key_sync.was_phys_down = false;
    ev.u.key_sync.kernel_down = true;
    ip_router_process_decoded(&r, 0, 1ULL, &ev, 60);
    assert(r.devs[0].core_key_delivered[KEY_F12] == 0);
    assert(atomic_load(&t.press_count) == 1);

    /* post_input_if_epoch returns false -> core_key_delivered MUST stay 0 */
    atomic_store(&t.fail_post, true);
    ev.u.key_sync.code = KEY_E;
    ev.u.key_sync.was_phys_down = false;
    ev.u.key_sync.kernel_down = true;
    ip_router_process_decoded(&r, 0, 1ULL, &ev, 70);
    assert(r.devs[0].core_key_delivered[KEY_E] == 0);
    atomic_store(&t.fail_post, false);

    /* DRAINING state -> never emits PRESS */
    t.cs.window_attached = false;
    t.cs.surface_epoch = 2;
    ip_router_on_surface_ready(&r, &t.cs, 50, false, 2);
    assert(r.state == IP_TARGET_DRAINING);
    ip_router_process_decoded(&r, 0, 1ULL, &ev, 80);
    assert(r.devs[0].core_key_delivered[KEY_E] == 0);

    ip_router_destroy(&r);
    printf("ok   test_syn_dropped_8_combinations_and_ledger_consistency\n");
}

static void test_hud_split_coords_and_multidev_slots(void)
{
    ip_adapter_ops_t ops = make_mock_ops();
    ip_hud_sink_t sink = { .on_hud_touch = mock_on_hud_touch, .on_local_shortcut = mock_on_shortcut };
    ip_router_t r;
    ip_router_init(&r, &ops, &sink);

    ip_viewport_t vp = {
        .rotation = 0,
        .phys_width = 1920.0f, .phys_height = 1080.0f,
        .vp_x = 160.0f, .vp_y = 0.0f, .vp_w = 1600.0f, .vp_h = 1080.0f,
        .core_w = 1280.0f, .core_h = 720.0f,
        .layout_version = 42,
    };
    ip_hud_rect_t hud = { .left = 0.0f, .top = 0.0f, .right = 200.0f, .bottom = 200.0f };
    ip_router_update_viewport(&r, &vp, &hud, 1);

    struct mock_target t;
    init_mock_target(&t, 77, true, 1);
    assert(ip_router_set_target(&r, &t.cs) == true);
    ip_router_register_device(&r, 0, 1ULL);
    ip_router_register_device(&r, 1, 2ULL);

    atomic_store(&g_hud_events, 0);

    /* Device 0 slot 0 hits HUD -> OWN_APP, TOUCH_FRAME must NOT be sent to Core */
    ip_decoded_event_t tev;
    memset(&tev, 0, sizeof(tev));
    tev.type = IP_DEV_TOUCH_SLOT;
    tev.u.touch_slot.hw_slot = 0;
    tev.u.touch_slot.action = IP_TOUCH_DOWN;
    tev.u.touch_slot.norm_x = 0.05f;
    tev.u.touch_slot.norm_y = 0.05f;
    ip_router_process_decoded(&r, 0, 1ULL, &tev, 100);

    ip_decoded_event_t fev = { .type = IP_DEV_TOUCH_FRAME };
    ip_router_process_decoded(&r, 0, 1ULL, &fev, 100);
    assert(atomic_load(&g_hud_events) == 1);
    assert(atomic_load(&t.touch_frame_count) == 0);

    /* Device 1 slot 0 hits Core -> wayland_slot = 100 + 1*16 + 0 = 116 */
    tev.u.touch_slot.norm_x = 0.5f;
    tev.u.touch_slot.norm_y = 0.5f;
    ip_router_process_decoded(&r, 1, 2ULL, &tev, 105);
    ip_router_process_decoded(&r, 1, 2ULL, &fev, 105);
    assert(atomic_load(&t.last_touch_slot) == 116);
    assert(atomic_load(&t.touch_frame_count) == 1);

    ip_router_destroy(&r);
    printf("ok   test_hud_split_coords_and_multidev_slots\n");
}

struct switch_ctx {
    ip_router_t *r;
    struct mock_target *t1;
    struct mock_target *t2;
    atomic_bool stop;
};

static void *switch_worker(void *arg)
{
    struct switch_ctx *ctx = (struct switch_ctx *)arg;
    for (int i = 0; !atomic_load(&ctx->stop) && i < 200; i++) {
        (void)ip_router_set_target(ctx->r, (i & 1) ? &ctx->t1->cs : &ctx->t2->cs);
        usleep(50);
    }
    return NULL;
}

static void *poll_worker(void *arg)
{
    struct switch_ctx *ctx = (struct switch_ctx *)arg;
    ip_decoded_event_t ev;
    memset(&ev, 0, sizeof(ev));
    ev.type = IP_DEV_KEY;
    ev.u.key.code = KEY_A;
    for (int i = 0; !atomic_load(&ctx->stop); i++) {
        ev.u.key.value = (i & 1) ? 0 : 1;
        ip_router_process_decoded(ctx->r, 0, 1ULL, &ev, (uint32_t)i);
    }
    return NULL;
}

static void test_concurrent_two_target_switch_and_draining_race(void)
{
    ip_adapter_ops_t ops = make_mock_ops();
    ip_router_t r;
    ip_router_init(&r, &ops, NULL);
    ip_router_register_device(&r, 0, 1ULL);

    struct mock_target t1, t2;
    init_mock_target(&t1, 1001, true, 1);
    init_mock_target(&t2, 1002, true, 1);
    assert(ip_router_set_target(&r, &t1.cs) == true);

    struct switch_ctx ctx = { .r = &r, .t1 = &t1, .t2 = &t2, .stop = false };
    pthread_t ts, tp;
    assert(pthread_create(&ts, NULL, switch_worker, &ctx) == 0);
    assert(pthread_create(&tp, NULL, poll_worker, &ctx) == 0);

    pthread_join(ts, NULL);
    atomic_store(&ctx.stop, true);
    pthread_join(tp, NULL);

    /* Ensure DRAINING clears core_key_delivered cleanly and never leaves stale ledger */
    t1.cs.window_attached = false;
    t1.cs.surface_epoch++;
    ip_router_on_surface_ready(&r, &t1.cs, t1.cs.instance_id, false, t1.cs.surface_epoch);
    t2.cs.window_attached = false;
    t2.cs.surface_epoch++;
    ip_router_on_surface_ready(&r, &t2.cs, t2.cs.instance_id, false, t2.cs.surface_epoch);
    assert(r.devs[0].core_key_delivered[KEY_A] == 0);

    ip_router_destroy(&r);
    assert(atomic_load(&t1.cs.refcnt) == 1);
    assert(atomic_load(&t2.cs.refcnt) == 1);
    printf("ok   test_concurrent_two_target_switch_and_draining_race\n");
}

int main(void)
{
    test_duplicate_bind_and_stale_epoch_rejection();
    test_acquire_and_snapshot_failure_preserve_old_target();
    test_hook_ordering_bg_window_and_rebind_after_stop();
    test_syn_dropped_8_combinations_and_ledger_consistency();
    test_hud_split_coords_and_multidev_slots();
    test_concurrent_two_target_switch_and_draining_race();
    return 0;
}
