#define _GNU_SOURCE
#include <assert.h>
#include <errno.h>
#include <fcntl.h>
#include <pthread.h>
#include <stdatomic.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/socket.h>
#include <unistd.h>

#include "input_pipeline.h"
#include "native_consumer_internal.h"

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

/* ---- Mock adapter & sys ops for Device Manager lifecycle tests ---- */

struct dev_mock_target {
    struct consumer_state cs;
    atomic_int post_count;
    atomic_int last_key_code;
    atomic_int last_key_val;
};

static bool dm_acquire(struct consumer_state *s)
{
    int cur = atomic_load(&s->refcnt);
    while (cur > 0) {
        if (atomic_compare_exchange_weak(&s->refcnt, &cur, cur + 1))
            return true;
    }
    return false;
}
static void dm_release(struct consumer_state *s)
{
    int cur = atomic_load(&s->refcnt);
    while (cur > 0) {
        if (atomic_compare_exchange_weak(&s->refcnt, &cur, cur - 1))
            return;
    }
}
static bool dm_snapshot(struct consumer_state *s, bool *a, uint64_t *e)
{
    *a = s->window_attached;
    *e = s->surface_epoch;
    return true;
}
static bool dm_post(struct consumer_state *s, uint64_t ep, const wc_input_event_t *ev)
{
    struct dev_mock_target *t = (struct dev_mock_target *)s;
    if (!s->window_attached || s->surface_epoch != ep)
        return false;
    atomic_fetch_add(&t->post_count, 1);
    if (ev->type == WC_INPUT_KEY) {
        atomic_store(&t->last_key_code, ev->u.key.code);
        atomic_store(&t->last_key_val, ev->u.key.value);
    }
    return true;
}

static atomic_int g_grab_count = 0;
static atomic_int g_ungrab_count = 0;
static atomic_int g_close_count = 0;
static uint8_t g_mock_eviocgkey[IP_MAX_KEY_BITS / 8];
static bool g_mock_mtslots_ok = false;
static int32_t g_mock_mt_tids[IP_MAX_HW_SLOTS];
static int32_t g_mock_mt_xs[IP_MAX_HW_SLOTS];
static int32_t g_mock_mt_ys[IP_MAX_HW_SLOTS];
static void (*g_on_ungrab_hook)(void) = NULL;
static pthread_mutex_t g_test_sync_mtx = PTHREAD_MUTEX_INITIALIZER;
static pthread_cond_t g_test_sync_cv = PTHREAD_COND_INITIALIZER;
static int g_watch_read_fd = -1;
static atomic_bool g_in_read_hook = false;
static bool g_release_read_hook = false;
static atomic_int g_stale_read_calls = 0;
static int g_watch_poll_fd = -1;
static atomic_bool g_poll_paused = false;
static bool g_release_poll_hook = false;

static int mock_open(const char *path, int flags) { (void)path; (void)flags; return -1; }
static int mock_close(int fd)
{
    atomic_fetch_add(&g_close_count, 1);
    return close(fd);
}
static ssize_t mock_read(int fd, void *buf, size_t count)
{
    if (g_watch_read_fd >= 0 && fd == g_watch_read_fd) {
        pthread_mutex_lock(&g_test_sync_mtx);
        atomic_store(&g_in_read_hook, true);
        pthread_cond_broadcast(&g_test_sync_cv);
        while (!g_release_read_hook)
            pthread_cond_wait(&g_test_sync_cv, &g_test_sync_mtx);
        pthread_mutex_unlock(&g_test_sync_mtx);
        errno = EAGAIN;
        return -1;
    }
    if (g_watch_poll_fd >= 0 && fd == g_watch_poll_fd)
        atomic_fetch_add(&g_stale_read_calls, 1);
    return read(fd, buf, count);
}
static int mock_ioctl(int fd, unsigned long req, void *arg)
{
    (void)fd;
    if (req == EVIOCGRAB) {
        if ((uintptr_t)arg != 0) {
            atomic_fetch_add(&g_grab_count, 1);
        } else {
            atomic_fetch_add(&g_ungrab_count, 1);
            if (g_on_ungrab_hook)
                g_on_ungrab_hook();
        }
        return 0;
    }
    if (_IOC_NR(req) == _IOC_NR(EVIOCGKEY(0))) {
        memcpy(arg, g_mock_eviocgkey, sizeof(g_mock_eviocgkey));
        return 0;
    }
    if (_IOC_NR(req) == _IOC_NR(EVIOCGMTSLOTS(0))) {
        if (!g_mock_mtslots_ok) {
            errno = ENOTTY;
            return -1;
        }
        struct {
            uint32_t code;
            int32_t values[IP_MAX_HW_SLOTS];
        } *req_mt = arg;
        if (req_mt->code == ABS_MT_TRACKING_ID)
            memcpy(req_mt->values, g_mock_mt_tids, sizeof(g_mock_mt_tids));
        else if (req_mt->code == ABS_MT_POSITION_X)
            memcpy(req_mt->values, g_mock_mt_xs, sizeof(g_mock_mt_xs));
        else if (req_mt->code == ABS_MT_POSITION_Y)
            memcpy(req_mt->values, g_mock_mt_ys, sizeof(g_mock_mt_ys));
        return 0;
    }
    return -1;
}
static int mock_poll(struct pollfd *fds, nfds_t nfds, int timeout_ms)
{
    return poll(fds, nfds, timeout_ms);
}

static ip_dev_sys_ops_t make_sys_ops(void)
{
    ip_dev_sys_ops_t ops = {
        .open_fn = mock_open,
        .close_fn = mock_close,
        .read_fn = mock_read,
        .ioctl_fn = mock_ioctl,
        .poll_fn = mock_poll,
    };
    return ops;
}

static void test_32_device_limit_and_slot_mask_reuse_guard(void)
{
    atomic_store(&g_grab_count, 0);
    atomic_store(&g_ungrab_count, 0);
    atomic_store(&g_close_count, 0);

    ip_adapter_ops_t aops = {
        .acquire = dm_acquire, .release = dm_release,
        .snapshot_epoch = dm_snapshot, .post_input_if_epoch = dm_post,
    };
    ip_router_t r;
    ip_router_init(&r, &aops, NULL);
    ip_dev_sys_ops_t sops = make_sys_ops();
    ip_dev_mgr_t mgr;
    ip_dev_mgr_init(&mgr, &r, &sops);

    ip_decoder_config_t cfg = { .kind = IP_KIND_KEYBOARD_MOUSE };
    int sv[IP_MAX_DEVICES][2];
    int idxs[IP_MAX_DEVICES];
    uint64_t gens[IP_MAX_DEVICES];

    for (int i = 0; i < IP_MAX_DEVICES; i++) {
        assert(socketpair(AF_UNIX, SOCK_STREAM | SOCK_NONBLOCK, 0, sv[i]) == 0);
        assert(ip_dev_mgr_add_fd(&mgr, sv[i][0], "/dev/input/eventX", &cfg, true, &idxs[i], &gens[i]) == true);
        assert(idxs[i] == i);
    }
    assert(atomic_load(&g_grab_count) == IP_MAX_DEVICES);

    /* 33rd device must be rejected */
    int sv_extra[2];
    assert(socketpair(AF_UNIX, SOCK_STREAM | SOCK_NONBLOCK, 0, sv_extra) == 0);
    assert(ip_dev_mgr_add_fd(&mgr, sv_extra[0], "/dev/input/event32", &cfg, true, NULL, NULL) == false);
    close(sv_extra[0]);
    close(sv_extra[1]);

    /* Simulate slot 0 still having active Router slot_mask != 0 after remove */
    pthread_mutex_lock(&r.router_lock);
    r.devs[0].slot_mask = 0x1;
    pthread_mutex_unlock(&r.router_lock);
    assert(ip_dev_mgr_remove_device(&mgr, 0, gens[0]) == true);
    /* Re-clear slot_mask only after checking reuse is blocked? Wait: remove_device unregisters!
     * Re-set slot_mask = 0x1 on slot 0 to verify add_fd skips slot 0 and picks slot 1 when slot 1 is free */
    assert(ip_dev_mgr_remove_device(&mgr, 1, gens[1]) == true);
    pthread_mutex_lock(&r.router_lock);
    r.devs[0].slot_mask = 0x1;
    pthread_mutex_unlock(&r.router_lock);

    int sv_new[2];
    int new_idx = -1;
    uint64_t new_gen = 0;
    assert(socketpair(AF_UNIX, SOCK_STREAM | SOCK_NONBLOCK, 0, sv_new) == 0);
    assert(ip_dev_mgr_add_fd(&mgr, sv_new[0], "/dev/input/event_new", &cfg, true, &new_idx, &new_gen) == true);
    assert(new_idx == 1); /* Skipped busy slot 0, reused slot 1 with higher generation */
    assert(new_gen > gens[31]);

    /* Stale generation remove must fail */
    assert(ip_dev_mgr_remove_device(&mgr, 1, gens[1]) == false);

    pthread_mutex_lock(&r.router_lock);
    r.devs[0].slot_mask = 0;
    pthread_mutex_unlock(&r.router_lock);

    ip_dev_mgr_destroy(&mgr);
    for (int i = 0; i < IP_MAX_DEVICES; i++)
        close(sv[i][1]);
    close(sv_new[1]);
    assert(atomic_load(&g_ungrab_count) == IP_MAX_DEVICES + 1);
    ip_router_destroy(&r);
    printf("ok   test_32_device_limit_and_slot_mask_reuse_guard\n");
}

static void test_poll_hotunplug_syn_dropped_and_clean_join(void)
{
    atomic_store(&g_grab_count, 0);
    atomic_store(&g_ungrab_count, 0);
    memset(g_mock_eviocgkey, 0, sizeof(g_mock_eviocgkey));

    ip_adapter_ops_t aops = {
        .acquire = dm_acquire, .release = dm_release,
        .snapshot_epoch = dm_snapshot, .post_input_if_epoch = dm_post,
    };
    ip_router_t r;
    ip_router_init(&r, &aops, NULL);
    struct dev_mock_target target;
    memset(&target, 0, sizeof(target));
    atomic_init(&target.cs.refcnt, 1);
    target.cs.instance_id = 1;
    target.cs.window_attached = true;
    target.cs.surface_epoch = 1;
    assert(ip_router_set_target(&r, &target.cs) == true);

    ip_dev_sys_ops_t sops = make_sys_ops();
    ip_dev_mgr_t mgr;
    ip_dev_mgr_init(&mgr, &r, &sops);
    assert(ip_dev_mgr_start(&mgr) == true);

    int sv[2];
    assert(socketpair(AF_UNIX, SOCK_STREAM | SOCK_NONBLOCK, 0, sv) == 0);
    ip_decoder_config_t cfg = { .kind = IP_KIND_KEYBOARD_MOUSE };
    int idx = -1;
    uint64_t gen = 0;
    assert(ip_dev_mgr_add_fd(&mgr, sv[0], "/dev/input/event0", &cfg, true, &idx, &gen) == true);

    /* Send KEY_A press + SYN_DROPPED + SYN_REPORT with EVIOCGKEY showing KEY_C pressed */
    g_mock_eviocgkey[KEY_C / 8] |= (uint8_t)(1U << (KEY_C % 8));
    struct input_event evs[3];
    memset(evs, 0, sizeof(evs));
    evs[0].type = EV_KEY; evs[0].code = KEY_A; evs[0].value = 1;
    evs[1].type = EV_SYN; evs[1].code = SYN_DROPPED;
    evs[2].type = EV_SYN; evs[2].code = SYN_REPORT;
    assert(write(sv[1], evs, sizeof(evs)) == (ssize_t)sizeof(evs));

    for (int w = 0; w < 100 && atomic_load(&target.post_count) < 2; w++)
        usleep(5000);
    assert(atomic_load(&target.post_count) >= 2);
    assert(r.devs[idx].core_key_delivered[KEY_C] == 1);

    /* Simulate hot-unplug (close peer EOF) -> poll thread removes device & releases EVIOCGRAB */
    close(sv[1]);
    for (int w = 0; w < 100 && atomic_load(&g_ungrab_count) == 0; w++)
        usleep(5000);
    assert(atomic_load(&g_ungrab_count) == 1);

    ip_dev_mgr_stop(&mgr);
    ip_dev_mgr_destroy(&mgr);
    ip_router_destroy(&r);
    assert(atomic_load(&target.cs.refcnt) == 1);
    printf("ok   test_poll_hotunplug_syn_dropped_and_clean_join\n");
}

static ip_dev_mgr_t *g_hook_mgr = NULL;
static int g_hook_sv[2] = { -1, -1 };
static int g_hook_add_idx = -1;
static uint64_t g_hook_add_gen = 0;

static void on_ungrab_attempt_add(void)
{
    ip_decoder_config_t cfg = { .kind = IP_KIND_KEYBOARD_MOUSE };
    assert(socketpair(AF_UNIX, SOCK_STREAM | SOCK_NONBLOCK, 0, g_hook_sv) == 0);
    /* While slot 0 is still being removed (before ip_router_unregister_device completes),
     * add_fd MUST NOT reuse dev_idx 0 and must pick dev_idx 1 instead! */
    assert(ip_dev_mgr_add_fd(g_hook_mgr, g_hook_sv[0], "/dev/input/event_race",
                             &cfg, true, &g_hook_add_idx, &g_hook_add_gen) == true);
}

static void test_m02_remove_blocks_reuse_until_unregister_completes(void)
{
    atomic_store(&g_grab_count, 0);
    atomic_store(&g_ungrab_count, 0);

    ip_adapter_ops_t aops = {
        .acquire = dm_acquire, .release = dm_release,
        .snapshot_epoch = dm_snapshot, .post_input_if_epoch = dm_post,
    };
    ip_router_t r;
    ip_router_init(&r, &aops, NULL);
    struct dev_mock_target target;
    memset(&target, 0, sizeof(target));
    atomic_init(&target.cs.refcnt, 1);
    target.cs.instance_id = 1;
    target.cs.window_attached = true;
    target.cs.surface_epoch = 1;
    assert(ip_router_set_target(&r, &target.cs) == true);

    ip_dev_sys_ops_t sops = make_sys_ops();
    ip_dev_mgr_t mgr;
    ip_dev_mgr_init(&mgr, &r, &sops);

    int sv0[2];
    assert(socketpair(AF_UNIX, SOCK_STREAM | SOCK_NONBLOCK, 0, sv0) == 0);
    ip_decoder_config_t cfg = { .kind = IP_KIND_KEYBOARD_MOUSE };
    int idx0 = -1;
    uint64_t gen0 = 0;
    assert(ip_dev_mgr_add_fd(&mgr, sv0[0], "/dev/input/event0", &cfg, true, &idx0, &gen0) == true);
    assert(idx0 == 0);

    /* Press KEY_A on device 0 so Router holds core_key_delivered[KEY_A] == 1 (slot_mask == 0) */
    ip_decoded_event_t kev;
    memset(&kev, 0, sizeof(kev));
    kev.type = IP_DEV_KEY;
    kev.u.key.code = KEY_A;
    kev.u.key.value = 1;
    ip_router_process_decoded(&r, 0, gen0, &kev, 10);
    assert(r.devs[0].core_key_delivered[KEY_A] == 1);

    /* During remove_device(0, gen0), EVIOCGRAB(0) hook triggers concurrent add_fd() */
    g_hook_mgr = &mgr;
    g_hook_add_idx = -1;
    g_on_ungrab_hook = on_ungrab_attempt_add;
    assert(ip_dev_mgr_remove_device(&mgr, 0, gen0) == true);
    g_on_ungrab_hook = NULL;

    /* Must have picked idx 1 (NOT prematurely reused idx 0), AND idx 0 key was released cleanly! */
    assert(g_hook_add_idx == 1);
    assert(r.devs[0].registered == false);
    assert(r.devs[0].core_key_delivered[KEY_A] == 0);
    assert(atomic_load(&target.last_key_code) == KEY_A && atomic_load(&target.last_key_val) == 0);

    /* Now that remove_device(0, gen0) finished, slot 0 CAN be reused with new generation */
    int sv2[2];
    int idx2 = -1;
    uint64_t gen2 = 0;
    assert(socketpair(AF_UNIX, SOCK_STREAM | SOCK_NONBLOCK, 0, sv2) == 0);
    assert(ip_dev_mgr_add_fd(&mgr, sv2[0], "/dev/input/event2", &cfg, true, &idx2, &gen2) == true);
    assert(idx2 == 0);
    assert(gen2 > gen0);

    /* Stale generation remove/event must NOT affect new device 0 */
    assert(ip_dev_mgr_remove_device(&mgr, 0, gen0) == false);
    ip_router_process_decoded(&r, 0, gen0, &kev, 20);
    assert(r.devs[0].core_key_delivered[KEY_A] == 0);

    ip_dev_mgr_destroy(&mgr);
    close(sv0[1]);
    close(g_hook_sv[1]);
    close(sv2[1]);
    ip_router_destroy(&r);
    printf("ok   test_m02_remove_blocks_reuse_until_unregister_completes\n");
}

static void test_m01_eviocgmtslots_recovery_in_device_mgr(void)
{
    memset(g_mock_eviocgkey, 0, sizeof(g_mock_eviocgkey));
    for (int i = 0; i < IP_MAX_HW_SLOTS; i++)
        g_mock_mt_tids[i] = -1;

    ip_adapter_ops_t aops = {
        .acquire = dm_acquire, .release = dm_release,
        .snapshot_epoch = dm_snapshot, .post_input_if_epoch = dm_post,
    };
    ip_router_t r;
    ip_router_init(&r, &aops, NULL);
    struct dev_mock_target target;
    memset(&target, 0, sizeof(target));
    atomic_init(&target.cs.refcnt, 1);
    target.cs.instance_id = 1;
    target.cs.window_attached = true;
    target.cs.surface_epoch = 1;
    assert(ip_router_set_target(&r, &target.cs) == true);

    ip_dev_sys_ops_t sops = make_sys_ops();
    ip_dev_mgr_t mgr;
    ip_dev_mgr_init(&mgr, &r, &sops);

    int sv[2];
    assert(socketpair(AF_UNIX, SOCK_STREAM | SOCK_NONBLOCK, 0, sv) == 0);
    ip_decoder_config_t cfg = {
        .kind = IP_KIND_TOUCHSCREEN,
        .protocol_b = true,
        .slot_min = 0, .slot_max = 3,
        .abs_x_min = 0, .abs_x_max = 1000,
        .abs_y_min = 0, .abs_y_max = 1000,
    };
    int idx = -1;
    uint64_t gen = 0;
    assert(ip_dev_mgr_add_fd(&mgr, sv[0], "/dev/input/event_ts", &cfg, true, &idx, &gen) == true);

    /* Establish slot 0 (tid=10) via SYN_REPORT */
    struct input_event init_evs[5];
    memset(init_evs, 0, sizeof(init_evs));
    init_evs[0].type = EV_ABS; init_evs[0].code = ABS_MT_SLOT; init_evs[0].value = 0;
    init_evs[1].type = EV_ABS; init_evs[1].code = ABS_MT_TRACKING_ID; init_evs[1].value = 10;
    init_evs[2].type = EV_ABS; init_evs[2].code = ABS_MT_POSITION_X; init_evs[2].value = 100;
    init_evs[3].type = EV_ABS; init_evs[3].code = ABS_MT_POSITION_Y; init_evs[3].value = 100;
    init_evs[4].type = EV_SYN; init_evs[4].code = SYN_REPORT;
    for (int i = 0; i < 5; i++) {
        ip_decoded_batch_t b = {0};
        ip_decoder_feed(&mgr.slots[idx].decoder, &init_evs[i], &b);
        for (size_t j = 0; j < b.count; j++)
            ip_router_process_decoded(&r, idx, gen, &b.events[j], 10);
    }
    assert(r.devs[idx].slot_mask == 0x1);

    /* SYN_DROPPED recovery: slot 0 lifted (-1), slot 1 new touch (tid=20) */
    g_mock_mtslots_ok = true;
    g_mock_mt_tids[0] = -1;
    g_mock_mt_tids[1] = 20;
    g_mock_mt_xs[1] = 500;
    g_mock_mt_ys[1] = 500;
    ip_dev_mgr_notify_syn_dropped(&mgr, idx, gen);
    assert(r.devs[idx].slot_mask == 0x2); /* slot 0 cleared, slot 1 active */

    /* EVIOCGMTSLOTS fails -> fail-closed releases slot 1 */
    g_mock_mtslots_ok = false;
    ip_dev_mgr_notify_syn_dropped(&mgr, idx, gen);
    assert(r.devs[idx].slot_mask == 0x0);

    ip_dev_mgr_destroy(&mgr);
    close(sv[1]);
    ip_router_destroy(&r);
    printf("ok   test_m01_eviocgmtslots_recovery_in_device_mgr\n");
}

struct remove_thread_arg {
    ip_dev_mgr_t *mgr;
    int dev_idx;
    uint64_t gen;
    atomic_bool done;
};

static void *remove_worker(void *arg)
{
    struct remove_thread_arg *a = (struct remove_thread_arg *)arg;
    assert(ip_dev_mgr_remove_device(a->mgr, a->dev_idx, a->gen) == true);
    atomic_store(&a->done, true);
    return NULL;
}

static int mock_poll_pause_on_fd(struct pollfd *fds, nfds_t nfds, int timeout_ms)
{
    int rc = poll(fds, nfds, timeout_ms);
    if (rc > 0 && g_watch_poll_fd >= 0) {
        for (nfds_t i = 0; i < nfds; i++) {
            if (fds[i].fd == g_watch_poll_fd && (fds[i].revents & POLLIN)) {
                pthread_mutex_lock(&g_test_sync_mtx);
                atomic_store(&g_poll_paused, true);
                pthread_cond_broadcast(&g_test_sync_cv);
                while (!g_release_poll_hook)
                    pthread_cond_wait(&g_test_sync_cv, &g_test_sync_mtx);
                pthread_mutex_unlock(&g_test_sync_mtx);
                break;
            }
        }
    }
    return rc;
}

static void test_m02_1_fd_close_blocks_on_inflight_read_and_stale_poll_skipped(void)
{
    /* Part A: In-flight read_fn blocks remove_device close(fd) until read returns */
    atomic_store(&g_close_count, 0);
    atomic_store(&g_in_read_hook, false);
    g_release_read_hook = false;

    ip_adapter_ops_t aops = {
        .acquire = dm_acquire, .release = dm_release,
        .snapshot_epoch = dm_snapshot, .post_input_if_epoch = dm_post,
    };
    ip_router_t r;
    ip_router_init(&r, &aops, NULL);
    struct dev_mock_target target;
    memset(&target, 0, sizeof(target));
    atomic_init(&target.cs.refcnt, 1);
    target.cs.instance_id = 1;
    target.cs.window_attached = true;
    target.cs.surface_epoch = 1;
    assert(ip_router_set_target(&r, &target.cs) == true);

    ip_dev_sys_ops_t sops = make_sys_ops();
    ip_dev_mgr_t mgr;
    ip_dev_mgr_init(&mgr, &r, &sops);

    int sv0[2];
    assert(socketpair(AF_UNIX, SOCK_STREAM | SOCK_NONBLOCK, 0, sv0) == 0);
    ip_decoder_config_t cfg = { .kind = IP_KIND_KEYBOARD_MOUSE };
    int idx0 = -1;
    uint64_t gen0 = 0;
    assert(ip_dev_mgr_add_fd(&mgr, sv0[0], "/dev/input/event0", &cfg, true, &idx0, &gen0) == true);
    g_watch_read_fd = sv0[0];
    assert(ip_dev_mgr_start(&mgr) == true);

    /* Trigger POLLIN so poll worker enters mock_read(sv0[0]) */
    struct input_event ev = { .type = EV_KEY, .code = KEY_A, .value = 1 };
    assert(write(sv0[1], &ev, sizeof(ev)) == (ssize_t)sizeof(ev));

    pthread_mutex_lock(&g_test_sync_mtx);
    while (!atomic_load(&g_in_read_hook))
        pthread_cond_wait(&g_test_sync_cv, &g_test_sync_mtx);
    pthread_mutex_unlock(&g_test_sync_mtx);

    /* Start concurrent remove_device: MUST block before close(fd) while read is in flight */
    struct remove_thread_arg rarg = { .mgr = &mgr, .dev_idx = idx0, .gen = gen0 };
    atomic_init(&rarg.done, false);
    pthread_t rth;
    assert(pthread_create(&rth, NULL, remove_worker, &rarg) == 0);
    usleep(30000);
    assert(atomic_load(&g_close_count) == 0);
    assert(atomic_load(&rarg.done) == false);

    /* Release in-flight read -> remove_device now unblocks and closes fd */
    pthread_mutex_lock(&g_test_sync_mtx);
    g_release_read_hook = true;
    pthread_cond_broadcast(&g_test_sync_cv);
    pthread_mutex_unlock(&g_test_sync_mtx);
    pthread_join(rth, NULL);
    assert(atomic_load(&g_close_count) == 1);
    g_watch_read_fd = -1;
    ip_dev_mgr_stop(&mgr);
    ip_dev_mgr_destroy(&mgr);
    close(sv0[1]);

    /* Part B: Stale poll snapshot after remove + add_fd MUST NOT read reused fd/slot */
    atomic_store(&g_stale_read_calls, 0);
    atomic_store(&g_poll_paused, false);
    g_release_poll_hook = false;
    sops.poll_fn = mock_poll_pause_on_fd;
    ip_dev_mgr_init(&mgr, &r, &sops);

    int sv1[2], sv2[2];
    assert(socketpair(AF_UNIX, SOCK_STREAM | SOCK_NONBLOCK, 0, sv1) == 0);
    assert(socketpair(AF_UNIX, SOCK_STREAM | SOCK_NONBLOCK, 0, sv2) == 0);
    int idx1 = -1;
    uint64_t gen1 = 0;
    assert(ip_dev_mgr_add_fd(&mgr, sv1[0], "/dev/input/event1", &cfg, true, &idx1, &gen1) == true);
    g_watch_poll_fd = sv1[0];
    assert(ip_dev_mgr_start(&mgr) == true);

    assert(write(sv1[1], &ev, sizeof(ev)) == (ssize_t)sizeof(ev));
    pthread_mutex_lock(&g_test_sync_mtx);
    while (!atomic_load(&g_poll_paused))
        pthread_cond_wait(&g_test_sync_cv, &g_test_sync_mtx);
    pthread_mutex_unlock(&g_test_sync_mtx);

    /* Remove dev 1 and add dev 2 into slot 0 while poll worker holds stale snapshot of sv1[0] */
    assert(ip_dev_mgr_remove_device(&mgr, idx1, gen1) == true);
    int idx2 = -1;
    uint64_t gen2 = 0;
    assert(ip_dev_mgr_add_fd(&mgr, sv2[0], "/dev/input/event2", &cfg, true, &idx2, &gen2) == true);
    assert(idx2 == idx1 && gen2 > gen1);

    pthread_mutex_lock(&g_test_sync_mtx);
    g_release_poll_hook = true;
    pthread_cond_broadcast(&g_test_sync_cv);
    pthread_mutex_unlock(&g_test_sync_mtx);

    usleep(30000);
    assert(atomic_load(&g_stale_read_calls) == 0);
    assert(r.devs[idx2].core_key_delivered[KEY_A] == 0);

    g_watch_poll_fd = -1;
    ip_dev_mgr_stop(&mgr);
    ip_dev_mgr_destroy(&mgr);
    close(sv1[1]);
    close(sv2[1]);
    ip_router_destroy(&r);
    printf("ok   test_m02_1_fd_close_blocks_on_inflight_read_and_stale_poll_skipped\n");
}

static void test_m01_6_device_mgr_full_key_and_16_slot_recovery_consistent(void)
{
    memset(g_mock_eviocgkey, 0, sizeof(g_mock_eviocgkey));
    for (int i = 0; i < IP_MAX_HW_SLOTS; i++)
        g_mock_mt_tids[i] = -1;

    ip_adapter_ops_t aops = {
        .acquire = dm_acquire, .release = dm_release,
        .snapshot_epoch = dm_snapshot, .post_input_if_epoch = dm_post,
    };
    ip_router_t r;
    ip_router_init(&r, &aops, NULL);
    struct dev_mock_target target;
    memset(&target, 0, sizeof(target));
    atomic_init(&target.cs.refcnt, 1);
    target.cs.instance_id = 1;
    target.cs.window_attached = true;
    target.cs.surface_epoch = 1;
    assert(ip_router_set_target(&r, &target.cs) == true);

    ip_dev_sys_ops_t sops = make_sys_ops();
    ip_dev_mgr_t mgr;
    ip_dev_mgr_init(&mgr, &r, &sops);

    int sv[2];
    assert(socketpair(AF_UNIX, SOCK_STREAM | SOCK_NONBLOCK, 0, sv) == 0);
    ip_decoder_config_t cfg = {
        .kind = IP_KIND_TOUCHSCREEN,
        .protocol_b = true,
        .slot_min = 0, .slot_max = IP_MAX_HW_SLOTS - 1,
        .abs_x_min = 0, .abs_x_max = 1000,
        .abs_y_min = 0, .abs_y_max = 1000,
    };
    int idx = -1;
    uint64_t gen = 0;
    assert(ip_dev_mgr_add_fd(&mgr, sv[0], "/dev/input/event_full", &cfg, true, &idx, &gen) == true);

    /* Establish all 16 slots active */
    for (int s = 0; s < IP_MAX_HW_SLOTS; s++) {
        struct input_event evs[4] = {
            { .type = EV_ABS, .code = ABS_MT_SLOT, .value = s },
            { .type = EV_ABS, .code = ABS_MT_TRACKING_ID, .value = s + 1 },
            { .type = EV_ABS, .code = ABS_MT_POSITION_X, .value = 100 },
            { .type = EV_ABS, .code = ABS_MT_POSITION_Y, .value = 100 },
        };
        for (int j = 0; j < 4; j++) {
            ip_decoded_batch_t b = {0};
            ip_decoder_feed(&mgr.slots[idx].decoder, &evs[j], &b);
        }
    }
    {
        struct input_event syn = { .type = EV_SYN, .code = SYN_REPORT, .value = 0 };
        ip_decoded_batch_t b = {0};
        ip_decoder_feed(&mgr.slots[idx].decoder, &syn, &b);
        for (size_t j = 0; j < b.count; j++)
            ip_router_process_decoded(&r, idx, gen, &b.events[j], 10);
    }
    assert(r.devs[idx].slot_mask == 0xFFFFU);

    /* Recover 200 keys + all 16 slots switching T1 -> T2 (233 events > old 128 cap) */
    for (int k = 1; k <= 200; k++)
        g_mock_eviocgkey[k / 8] |= (uint8_t)(1U << (k % 8));
    g_mock_mtslots_ok = true;
    for (int s = 0; s < IP_MAX_HW_SLOTS; s++) {
        g_mock_mt_tids[s] = 100 + s;
        g_mock_mt_xs[s] = 300;
        g_mock_mt_ys[s] = 300;
    }

    ip_dev_mgr_notify_syn_dropped(&mgr, idx, gen);
    assert(r.devs[idx].slot_mask == 0xFFFFU);
    for (int k = 1; k <= 200; k++) {
        assert(mgr.slots[idx].decoder.phys_key_down[k] == 1);
        assert(r.devs[idx].core_key_delivered[k] == 1);
    }

    ip_dev_mgr_destroy(&mgr);
    close(sv[1]);
    ip_router_destroy(&r);
    printf("ok   test_m01_6_device_mgr_full_key_and_16_slot_recovery_consistent\n");
}

int main(void)
{
    test_32_device_limit_and_slot_mask_reuse_guard();
    test_poll_hotunplug_syn_dropped_and_clean_join();
    test_m02_remove_blocks_reuse_until_unregister_completes();
    test_m01_eviocgmtslots_recovery_in_device_mgr();
    test_m02_1_fd_close_blocks_on_inflight_read_and_stale_poll_skipped();
    test_m01_6_device_mgr_full_key_and_16_slot_recovery_consistent();
    return 0;
}
