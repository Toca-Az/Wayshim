#define _GNU_SOURCE
#include <assert.h>
#include <pthread.h>
#include <stdatomic.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <unistd.h>

#include "input_pipeline.h"

struct test_cb_log {
    pthread_mutex_t mtx;
    int hud_count;
    uint8_t hud_actions[512];
    int32_t hud_pids[512];
    uint32_t hud_seqs[512];
    uint64_t hud_gens[512];
    float hud_xs[512];
    int cancel_all_count;
    uint64_t last_cancel_gen;
    int shortcut_count;
    uint16_t shortcuts[64];
    int state_count;
    ip_cb_input_state_t last_state;
};

static void reset_log(struct test_cb_log *log)
{
    pthread_mutex_lock(&log->mtx);
    log->hud_count = 0;
    log->cancel_all_count = 0;
    log->last_cancel_gen = 0;
    log->shortcut_count = 0;
    log->state_count = 0;
    pthread_mutex_unlock(&log->mtx);
}

static void on_hud(void *ud, const ip_hud_touch_event_t *ev, uint32_t seq, uint64_t gen)
{
    struct test_cb_log *log = (struct test_cb_log *)ud;
    pthread_mutex_lock(&log->mtx);
    if (log->hud_count < 512) {
        int i = log->hud_count++;
        log->hud_actions[i] = ev->action;
        log->hud_pids[i] = ev->pointer_id;
        log->hud_seqs[i] = seq;
        log->hud_gens[i] = gen;
        log->hud_xs[i] = ev->x;
    }
    pthread_mutex_unlock(&log->mtx);
}

static void on_cancel_all(void *ud, uint64_t gen)
{
    struct test_cb_log *log = (struct test_cb_log *)ud;
    pthread_mutex_lock(&log->mtx);
    log->cancel_all_count++;
    log->last_cancel_gen = gen;
    pthread_mutex_unlock(&log->mtx);
}

static void on_shortcut(void *ud, uint16_t keycode)
{
    struct test_cb_log *log = (struct test_cb_log *)ud;
    pthread_mutex_lock(&log->mtx);
    if (log->shortcut_count < 64)
        log->shortcuts[log->shortcut_count++] = keycode;
    pthread_mutex_unlock(&log->mtx);
}

static void on_state(void *ud, const ip_cb_input_state_t *st)
{
    struct test_cb_log *log = (struct test_cb_log *)ud;
    pthread_mutex_lock(&log->mtx);
    log->state_count++;
    log->last_state = *st;
    pthread_mutex_unlock(&log->mtx);
}

static void test_fifo_causality_and_move_coalescing_boundary(void)
{
    struct test_cb_log log = { .mtx = PTHREAD_MUTEX_INITIALIZER };
    ip_cb_sink_t sink = {
        .on_hud_touch = on_hud,
        .on_hud_cancel_all = on_cancel_all,
        .on_local_shortcut = on_shortcut,
        .on_input_state = on_state,
        .userdata = &log,
    };
    ip_cb_queue_t q;
    ip_cb_queue_init(&q, &sink);

    ip_hud_touch_event_t d = { .action = 0, .pointer_id = 100, .x = 10.f, .y = 10.f };
    ip_hud_touch_event_t m1 = { .action = 2, .pointer_id = 100, .x = 20.f, .y = 20.f };
    ip_hud_touch_event_t m2 = { .action = 2, .pointer_id = 100, .x = 30.f, .y = 30.f };
    ip_hud_touch_event_t u = { .action = 1, .pointer_id = 100, .x = 30.f, .y = 30.f };
    ip_hud_touch_event_t d2 = { .action = 0, .pointer_id = 100, .x = 40.f, .y = 40.f };
    ip_hud_touch_event_t m3 = { .action = 2, .pointer_id = 100, .x = 50.f, .y = 50.f };

    assert(ip_cb_queue_push_hud_touch(&q, &d) == true);
    assert(ip_cb_queue_push_hud_touch(&q, &m1) == true);
    assert(ip_cb_queue_push_hud_touch(&q, &m2) == true); /* Coalesces with m1 */
    assert(q.active_count == 2);
    assert(ip_cb_queue_push_shortcut(&q, KEY_F10) == true);
    assert(ip_cb_queue_push_hud_touch(&q, &u) == true);
    assert(ip_cb_queue_push_hud_touch(&q, &d2) == true);
    assert(ip_cb_queue_push_hud_touch(&q, &m3) == true); /* Must NOT coalesce across UP/DOWN */
    assert(q.active_count == 6);

    ip_cb_queue_drain_once(&q);
    assert(log.hud_count == 5);
    assert(log.hud_actions[0] == 0); /* DOWN */
    assert(log.hud_actions[1] == 2 && log.hud_xs[1] == 30.f); /* Coalesced m1+m2 */
    assert(log.hud_actions[2] == 1); /* UP */
    assert(log.hud_actions[3] == 0); /* DOWN 2 */
    assert(log.hud_actions[4] == 2 && log.hud_xs[4] == 50.f); /* m3 */
    assert(log.shortcut_count == 1 && log.shortcuts[0] == KEY_F10);

    ip_cb_queue_destroy(&q);
    printf("ok   test_fifo_causality_and_move_coalescing_boundary\n");
}

static void test_normal_limit_down_rejection_and_reserved_up(void)
{
    struct test_cb_log log = { .mtx = PTHREAD_MUTEX_INITIALIZER };
    ip_cb_sink_t sink = {
        .on_hud_touch = on_hud,
        .on_hud_cancel_all = on_cancel_all,
        .on_local_shortcut = on_shortcut,
        .on_input_state = on_state,
        .userdata = &log,
    };
    ip_cb_queue_t q;
    ip_cb_queue_init(&q, &sink);

    /* Fill normal area (192 items) with distinct pointer IDs */
    for (int i = 0; i < IP_CB_NORMAL_LIMIT; i++) {
        ip_hud_touch_event_t ev = { .action = 0, .pointer_id = 100 + i, .x = (float)i, .y = 0.f };
        assert(ip_cb_queue_push_hud_touch(&q, &ev) == true);
    }
    assert(q.active_count == IP_CB_NORMAL_LIMIT);

    /* New DOWN at >= 192 must be rejected */
    ip_hud_touch_event_t extra_down = { .action = 0, .pointer_id = 400, .x = 1.f, .y = 1.f };
    assert(ip_cb_queue_push_hud_touch(&q, &extra_down) == false);
    assert(q.active_count == IP_CB_NORMAL_LIMIT);

    /* Reserved area (192..255) still accepts UP & LOCAL_SHORTCUT */
    ip_hud_touch_event_t up0 = { .action = 1, .pointer_id = 100, .x = 0.f, .y = 0.f };
    assert(ip_cb_queue_push_hud_touch(&q, &up0) == true);
    assert(ip_cb_queue_push_shortcut(&q, KEY_F11) == true);
    assert(q.active_count == IP_CB_NORMAL_LIMIT + 2);

    ip_cb_queue_drain_once(&q);
    assert(log.hud_count == IP_CB_NORMAL_LIMIT + 1);
    assert(log.shortcut_count == 1 && log.shortcuts[0] == KEY_F11);

    ip_cb_queue_destroy(&q);
    printf("ok   test_normal_limit_down_rejection_and_reserved_up\n");
}

static void test_cancel_all_generation_barrier_preserves_shortcuts(void)
{
    struct test_cb_log log = { .mtx = PTHREAD_MUTEX_INITIALIZER };
    ip_cb_sink_t sink = {
        .on_hud_touch = on_hud,
        .on_hud_cancel_all = on_cancel_all,
        .on_local_shortcut = on_shortcut,
        .on_input_state = on_state,
        .userdata = &log,
    };
    ip_cb_queue_t q;
    ip_cb_queue_init(&q, &sink);

    ip_hud_touch_event_t d1 = { .action = 0, .pointer_id = 100, .x = 1.f, .y = 1.f };
    ip_hud_touch_event_t m1 = { .action = 2, .pointer_id = 100, .x = 2.f, .y = 2.f };
    assert(ip_cb_queue_push_hud_touch(&q, &d1) == true);
    assert(ip_cb_queue_push_shortcut(&q, KEY_F1) == true);
    assert(ip_cb_queue_push_hud_touch(&q, &m1) == true);

    /* Trigger CANCEL_ALL: old HUD events evicted, LOCAL_SHORTCUT preserved, gen bumped */
    ip_cb_queue_trigger_cancel_all(&q);
    assert(q.hud_count == 0);
    assert(q.active_count == 1); /* Only KEY_F1 remains */
    assert(q.hud_stream_generation == 2);

    /* New DOWN after CANCEL_ALL carries new generation == 2 */
    ip_hud_touch_event_t d2 = { .action = 0, .pointer_id = 101, .x = 5.f, .y = 5.f };
    assert(ip_cb_queue_push_hud_touch(&q, &d2) == true);

    ip_cb_queue_drain_once(&q);
    assert(log.cancel_all_count == 1 && log.last_cancel_gen == 2);
    assert(log.shortcut_count == 1 && log.shortcuts[0] == KEY_F1);
    assert(log.hud_count == 1 && log.hud_pids[0] == 101 && log.hud_gens[0] == 2);

    ip_cb_queue_destroy(&q);
    printf("ok   test_cancel_all_generation_barrier_preserves_shortcuts\n");
}

static atomic_bool g_prod_stop = false;
static void *prod_worker(void *arg)
{
    ip_cb_queue_t *q = (ip_cb_queue_t *)arg;
    for (int i = 0; !atomic_load(&g_prod_stop) && i < 1000; i++) {
        ip_hud_touch_event_t d = { .action = 0, .pointer_id = 100 + (i % 8), .x = (float)i, .y = 1.f };
        ip_hud_touch_event_t m = { .action = 2, .pointer_id = 100 + (i % 8), .x = (float)(i + 1), .y = 2.f };
        ip_hud_touch_event_t u = { .action = 1, .pointer_id = 100 + (i % 8), .x = (float)(i + 1), .y = 2.f };
        (void)ip_cb_queue_push_hud_touch(q, &d);
        (void)ip_cb_queue_push_hud_touch(q, &m);
        (void)ip_cb_queue_push_hud_touch(q, &u);
        if ((i % 25) == 0)
            (void)ip_cb_queue_push_shortcut(q, KEY_F5);
    }
    return NULL;
}

static void test_multithreaded_saturation_and_clean_stop(void)
{
    struct test_cb_log log = { .mtx = PTHREAD_MUTEX_INITIALIZER };
    ip_cb_sink_t sink = {
        .on_hud_touch = on_hud,
        .on_hud_cancel_all = on_cancel_all,
        .on_local_shortcut = on_shortcut,
        .on_input_state = on_state,
        .userdata = &log,
    };
    ip_cb_queue_t q;
    ip_cb_queue_init(&q, &sink);
    assert(ip_cb_queue_start(&q) == true);

    atomic_store(&g_prod_stop, false);
    pthread_t p1, p2;
    assert(pthread_create(&p1, NULL, prod_worker, &q) == 0);
    assert(pthread_create(&p2, NULL, prod_worker, &q) == 0);
    pthread_join(p1, NULL);
    pthread_join(p2, NULL);

    ip_cb_queue_stop(&q);
    ip_cb_queue_destroy(&q);
    reset_log(&log);
    printf("ok   test_multithreaded_saturation_and_clean_stop\n");
}

int main(void)
{
    test_fifo_causality_and_move_coalescing_boundary();
    test_normal_limit_down_rejection_and_reserved_up();
    test_cancel_all_generation_barrier_preserves_shortcuts();
    test_multithreaded_saturation_and_clean_stop();
    return 0;
}
