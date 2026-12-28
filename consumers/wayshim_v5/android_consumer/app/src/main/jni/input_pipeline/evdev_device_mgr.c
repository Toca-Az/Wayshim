#define _POSIX_C_SOURCE 200809L
#include "input_pipeline.h"

#include <errno.h>
#include <fcntl.h>
#include <stdio.h>
#include <string.h>
#include <sys/ioctl.h>
#include <time.h>
#include <unistd.h>

static int default_open(const char *path, int flags) { return open(path, flags); }
static int default_close(int fd) { return close(fd); }
static ssize_t default_read(int fd, void *buf, size_t count) { return read(fd, buf, count); }
static int default_ioctl(int fd, unsigned long req, void *arg) { return ioctl(fd, req, arg); }
static int default_poll(struct pollfd *fds, nfds_t nfds, int timeout_ms) { return poll(fds, nfds, timeout_ms); }

static uint32_t monotonic_msec(void)
{
    struct timespec ts;
    clock_gettime(CLOCK_MONOTONIC, &ts);
    return (uint32_t)((uint64_t)ts.tv_sec * 1000ULL + (uint64_t)(ts.tv_nsec / 1000000L));
}

void ip_dev_sys_default_ops(ip_dev_sys_ops_t *out)
{
    if (!out)
        return;
    out->open_fn = default_open;
    out->close_fn = default_close;
    out->read_fn = default_read;
    out->ioctl_fn = default_ioctl;
    out->poll_fn = default_poll;
}

static bool is_router_slot_busy(ip_dev_mgr_t *m, int dev_idx)
{
    if (!m->router || dev_idx < 0 || dev_idx >= IP_MAX_DEVICES)
        return false;
    pthread_mutex_lock(&m->router->router_lock);
    bool busy = (m->router->devs[dev_idx].slot_mask != 0);
    pthread_mutex_unlock(&m->router->router_lock);
    return busy;
}

static void wakeup_poll_thread(ip_dev_mgr_t *m)
{
    if (m->wake_pipe[1] >= 0) {
        uint8_t b = 1;
        ssize_t n = write(m->wake_pipe[1], &b, 1);
        (void)n;
    }
}

static void drain_wake_pipe(ip_dev_mgr_t *m)
{
    if (m->wake_pipe[0] < 0)
        return;
    uint8_t buf[64];
    while (read(m->wake_pipe[0], buf, sizeof(buf)) > 0) {
    }
}

struct ip_mtslots_req {
    uint32_t code;
    int32_t values[IP_MAX_HW_SLOTS];
};

static void perform_syn_dropped_recovery(ip_dev_mgr_t *m, int dev_idx, uint64_t gen)
{
    int fd = -1;
    bool is_proto_b_touch = false;
    size_t slot_count = 0;

    pthread_mutex_lock(&m->mgr_lock);
    if (dev_idx >= 0 && dev_idx < IP_MAX_DEVICES &&
        m->slots[dev_idx].active &&
        m->slots[dev_idx].generation == gen &&
        m->slots[dev_idx].fd >= 0) {
        fd = m->slots[dev_idx].fd;
        m->slots[dev_idx].fd_readers++;
        const ip_decoder_config_t *cfg = &m->slots[dev_idx].decoder.cfg;
        if (cfg->kind == IP_KIND_TOUCHSCREEN && cfg->protocol_b) {
            is_proto_b_touch = true;
            int32_t n = (cfg->slot_max >= cfg->slot_min) ? (cfg->slot_max - cfg->slot_min + 1) : IP_MAX_HW_SLOTS;
            if (n < 1) n = IP_MAX_HW_SLOTS;
            if (n > IP_MAX_HW_SLOTS) n = IP_MAX_HW_SLOTS;
            slot_count = (size_t)n;
        }
    }
    pthread_mutex_unlock(&m->mgr_lock);
    if (fd < 0)
        return;

    uint8_t key_bits[IP_MAX_KEY_BITS / 8];
    memset(key_bits, 0, sizeof(key_bits));
    bool have_keys = (m->sys.ioctl_fn(fd, EVIOCGKEY(sizeof(key_bits)), key_bits) >= 0);

    bool have_mt = false;
    struct ip_mtslots_req mt_tid, mt_x, mt_y;
    bool have_xy = false;
    if (is_proto_b_touch) {
        memset(&mt_tid, 0, sizeof(mt_tid));
        memset(&mt_x, 0, sizeof(mt_x));
        memset(&mt_y, 0, sizeof(mt_y));
        mt_tid.code = ABS_MT_TRACKING_ID;
        mt_x.code = ABS_MT_POSITION_X;
        mt_y.code = ABS_MT_POSITION_Y;
        size_t req_len = sizeof(uint32_t) + slot_count * sizeof(int32_t);
        if (m->sys.ioctl_fn(fd, EVIOCGMTSLOTS(req_len), &mt_tid) >= 0) {
            have_mt = true;
            if (m->sys.ioctl_fn(fd, EVIOCGMTSLOTS(req_len), &mt_x) >= 0 &&
                m->sys.ioctl_fn(fd, EVIOCGMTSLOTS(req_len), &mt_y) >= 0) {
                have_xy = true;
            }
        }
    }

    ip_decoded_batch_t batch;
    memset(&batch, 0, sizeof(batch));

    pthread_mutex_lock(&m->mgr_lock);
    if (m->slots[dev_idx].fd_readers > 0) {
        m->slots[dev_idx].fd_readers--;
        if (m->slots[dev_idx].fd_readers == 0)
            pthread_cond_broadcast(&m->fd_idle_cond);
    }
    if (m->slots[dev_idx].active && m->slots[dev_idx].generation == gen) {
        if (have_keys) {
            ip_decoder_recover_syn_dropped(&m->slots[dev_idx].decoder,
                                           key_bits, sizeof(key_bits), &batch);
        }
        if (is_proto_b_touch) {
            (void)ip_decoder_recover_mt_slots(
                &m->slots[dev_idx].decoder,
                have_mt ? mt_tid.values : NULL,
                (have_mt && have_xy) ? mt_x.values : NULL,
                (have_mt && have_xy) ? mt_y.values : NULL,
                slot_count,
                &batch);
        }
        if (batch.overflowed) {
            ip_decoder_config_t saved_cfg = m->slots[dev_idx].decoder.cfg;
            ip_decoder_init(&m->slots[dev_idx].decoder, &saved_cfg);
        }
    }
    pthread_mutex_unlock(&m->mgr_lock);

    if (batch.overflowed) {
        if (m->router) {
            ip_router_unregister_device(m->router, dev_idx, gen);
            ip_router_register_device(m->router, dev_idx, gen);
        }
        return;
    }

    uint32_t now = monotonic_msec();
    for (size_t i = 0; i < batch.count; i++) {
        if (m->router)
            ip_router_process_decoded(m->router, dev_idx, gen, &batch.events[i], now);
    }
}

static void process_device_read(ip_dev_mgr_t *m, int dev_idx, uint64_t gen, int snap_fd)
{
    if (dev_idx < 0 || dev_idx >= IP_MAX_DEVICES || snap_fd < 0)
        return;

    pthread_mutex_lock(&m->mgr_lock);
    ip_dev_slot_t *sl = &m->slots[dev_idx];
    if (!sl->active || sl->generation != gen || sl->fd < 0 || sl->fd != snap_fd) {
        pthread_mutex_unlock(&m->mgr_lock);
        return;
    }
    sl->fd_readers++;
    pthread_mutex_unlock(&m->mgr_lock);

    struct input_event evs[64];
    ssize_t n = m->sys.read_fn(snap_fd, evs, sizeof(evs));

    pthread_mutex_lock(&m->mgr_lock);
    if (sl->fd_readers > 0) {
        sl->fd_readers--;
        if (sl->fd_readers == 0)
            pthread_cond_broadcast(&m->fd_idle_cond);
    }
    pthread_mutex_unlock(&m->mgr_lock);

    if (n == 0) {
        /* EOF / device disconnected */
        (void)ip_dev_mgr_remove_device(m, dev_idx, gen);
        return;
    }
    if (n < 0) {
        if (errno == EAGAIN || errno == EINTR)
            return;
        /* Fatal I/O error or ENODEV */
        (void)ip_dev_mgr_remove_device(m, dev_idx, gen);
        return;
    }

    size_t count = (size_t)n / sizeof(struct input_event);
    for (size_t i = 0; i < count; i++) {
        bool need_sync = false;
        ip_decoded_batch_t batch;
        memset(&batch, 0, sizeof(batch));

        pthread_mutex_lock(&m->mgr_lock);
        if (!m->slots[dev_idx].active || m->slots[dev_idx].generation != gen) {
            pthread_mutex_unlock(&m->mgr_lock);
            return;
        }
        bool was_dropping = m->slots[dev_idx].decoder.dropping_frame;
        ip_decoder_feed(&m->slots[dev_idx].decoder, &evs[i], &batch);
        if (was_dropping && !m->slots[dev_idx].decoder.dropping_frame)
            need_sync = true;
        pthread_mutex_unlock(&m->mgr_lock);

        uint32_t now = monotonic_msec();
        for (size_t j = 0; j < batch.count; j++) {
            if (m->router)
                ip_router_process_decoded(m->router, dev_idx, gen, &batch.events[j], now);
        }
        if (need_sync)
            perform_syn_dropped_recovery(m, dev_idx, gen);
    }
}

static void *dev_poll_worker(void *arg)
{
    ip_dev_mgr_t *m = (ip_dev_mgr_t *)arg;
    for (;;) {
        struct pollfd pfds[1 + IP_MAX_DEVICES];
        int pfd_dev_idx[IP_MAX_DEVICES];
        uint64_t pfd_gen[IP_MAX_DEVICES];
        nfds_t nfds = 0;

        pthread_mutex_lock(&m->mgr_lock);
        if (m->stop_requested) {
            pthread_mutex_unlock(&m->mgr_lock);
            break;
        }
        pfds[nfds].fd = m->wake_pipe[0];
        pfds[nfds].events = POLLIN;
        pfds[nfds].revents = 0;
        nfds++;

        for (int i = 0; i < IP_MAX_DEVICES; i++) {
            if (m->slots[i].active && m->slots[i].fd >= 0) {
                pfds[nfds].fd = m->slots[i].fd;
                pfds[nfds].events = POLLIN;
                pfds[nfds].revents = 0;
                pfd_dev_idx[nfds - 1] = i;
                pfd_gen[nfds - 1] = m->slots[i].generation;
                nfds++;
            }
        }
        pthread_mutex_unlock(&m->mgr_lock);

        int rc = m->sys.poll_fn(pfds, nfds, 250);
        if (rc <= 0)
            continue;

        if (pfds[0].revents & POLLIN)
            drain_wake_pipe(m);

        for (nfds_t k = 1; k < nfds; k++) {
            if (pfds[k].revents & (POLLERR | POLLHUP | POLLNVAL)) {
                if (pfds[k].revents & POLLIN) {
                    process_device_read(m, pfd_dev_idx[k - 1], pfd_gen[k - 1], pfds[k].fd);
                } else {
                    (void)ip_dev_mgr_remove_device(m, pfd_dev_idx[k - 1], pfd_gen[k - 1]);
                }
            } else if (pfds[k].revents & POLLIN) {
                process_device_read(m, pfd_dev_idx[k - 1], pfd_gen[k - 1], pfds[k].fd);
            }
        }
    }
    return NULL;
}

void ip_dev_mgr_init(ip_dev_mgr_t *m, ip_router_t *router, const ip_dev_sys_ops_t *sys_ops)
{
    if (!m)
        return;
    memset(m, 0, sizeof(*m));
    pthread_mutex_init(&m->mgr_lock, NULL);
    pthread_cond_init(&m->fd_idle_cond, NULL);
    m->wake_pipe[0] = -1;
    m->wake_pipe[1] = -1;
    for (int i = 0; i < IP_MAX_DEVICES; i++)
        m->slots[i].fd = -1;
    m->router = router;
    if (sys_ops)
        m->sys = *sys_ops;
    else
        ip_dev_sys_default_ops(&m->sys);

    if (pipe(m->wake_pipe) == 0) {
        fcntl(m->wake_pipe[0], F_SETFL, O_NONBLOCK);
        fcntl(m->wake_pipe[1], F_SETFL, O_NONBLOCK);
    }
}

void ip_dev_mgr_destroy(ip_dev_mgr_t *m)
{
    if (!m)
        return;
    ip_dev_mgr_stop(m);
    if (m->wake_pipe[0] >= 0) close(m->wake_pipe[0]);
    if (m->wake_pipe[1] >= 0) close(m->wake_pipe[1]);
    m->wake_pipe[0] = -1;
    m->wake_pipe[1] = -1;
    pthread_cond_destroy(&m->fd_idle_cond);
    pthread_mutex_destroy(&m->mgr_lock);
}

bool ip_dev_mgr_start(ip_dev_mgr_t *m)
{
    if (!m)
        return false;
    pthread_mutex_lock(&m->mgr_lock);
    if (m->thread_running) {
        pthread_mutex_unlock(&m->mgr_lock);
        return true;
    }
    m->stop_requested = false;
    if (pthread_create(&m->poll_thread, NULL, dev_poll_worker, m) != 0) {
        pthread_mutex_unlock(&m->mgr_lock);
        return false;
    }
    m->thread_running = true;
    pthread_mutex_unlock(&m->mgr_lock);
    return true;
}

void ip_dev_mgr_stop(ip_dev_mgr_t *m)
{
    if (!m)
        return;
    pthread_mutex_lock(&m->mgr_lock);
    bool running = m->thread_running;
    m->stop_requested = true;
    wakeup_poll_thread(m);
    pthread_mutex_unlock(&m->mgr_lock);

    if (running) {
        pthread_join(m->poll_thread, NULL);
        pthread_mutex_lock(&m->mgr_lock);
        m->thread_running = false;
        pthread_mutex_unlock(&m->mgr_lock);
    }

    for (int i = 0; i < IP_MAX_DEVICES; i++) {
        uint64_t gen = 0;
        bool active = false;
        pthread_mutex_lock(&m->mgr_lock);
        if (m->slots[i].active) {
            active = true;
            gen = m->slots[i].generation;
        }
        pthread_mutex_unlock(&m->mgr_lock);
        if (active)
            (void)ip_dev_mgr_remove_device(m, i, gen);
    }
}

bool ip_dev_mgr_add_fd(ip_dev_mgr_t *m,
                       int fd,
                       const char *path,
                       const ip_decoder_config_t *cfg,
                       bool grab,
                       int *out_dev_idx,
                       uint64_t *out_generation)
{
    if (!m || fd < 0 || !cfg)
        return false;

    pthread_mutex_lock(&m->mgr_lock);
    int chosen = -1;
    for (int i = 0; i < IP_MAX_DEVICES; i++) {
        if (!m->slots[i].active && !is_router_slot_busy(m, i)) {
            chosen = i;
            break;
        }
    }
    if (chosen < 0) {
        pthread_mutex_unlock(&m->mgr_lock);
        return false;
    }

    bool grabbed = false;
    if (grab) {
        if (m->sys.ioctl_fn(fd, EVIOCGRAB, (void *)(uintptr_t)1) < 0) {
            pthread_mutex_unlock(&m->mgr_lock);
            return false;
        }
        grabbed = true;
    }

    uint64_t gen = ++m->next_generation;
    ip_dev_slot_t *sl = &m->slots[chosen];
    sl->active = true;
    sl->grabbed = grabbed;
    sl->fd = fd;
    sl->fd_readers = 0;
    sl->generation = gen;
    if (path)
        snprintf(sl->path, sizeof(sl->path), "%s", path);
    else
        sl->path[0] = '\0';
    ip_decoder_init(&sl->decoder, cfg);

    if (m->router)
        ip_router_register_device(m->router, chosen, gen);

    wakeup_poll_thread(m);
    pthread_mutex_unlock(&m->mgr_lock);

    if (out_dev_idx) *out_dev_idx = chosen;
    if (out_generation) *out_generation = gen;
    return true;
}

bool ip_dev_mgr_add_path(ip_dev_mgr_t *m,
                         const char *path,
                         const ip_decoder_config_t *cfg,
                         bool grab,
                         int *out_dev_idx,
                         uint64_t *out_generation)
{
    if (!m || !path || !cfg)
        return false;
    int fd = m->sys.open_fn(path, O_RDONLY | O_NONBLOCK | O_CLOEXEC);
    if (fd < 0)
        return false;
    if (!ip_dev_mgr_add_fd(m, fd, path, cfg, grab, out_dev_idx, out_generation)) {
        m->sys.close_fn(fd);
        return false;
    }
    return true;
}

bool ip_dev_mgr_remove_device(ip_dev_mgr_t *m, int dev_idx, uint64_t generation)
{
    if (!m || dev_idx < 0 || dev_idx >= IP_MAX_DEVICES)
        return false;

    int fd = -1;
    bool grabbed = false;
    pthread_mutex_lock(&m->mgr_lock);
    ip_dev_slot_t *sl = &m->slots[dev_idx];
    if (!sl->active || sl->generation != generation || sl->fd < 0) {
        pthread_mutex_unlock(&m->mgr_lock);
        return false;
    }
    /* Keep sl->active = true until Router cleanup completes to block premature dev_idx reuse */
    fd = sl->fd;
    grabbed = sl->grabbed;
    sl->fd = -1;
    sl->grabbed = false;
    while (sl->fd_readers > 0)
        pthread_cond_wait(&m->fd_idle_cond, &m->mgr_lock);
    pthread_mutex_unlock(&m->mgr_lock);

    if (grabbed && fd >= 0)
        (void)m->sys.ioctl_fn(fd, EVIOCGRAB, (void *)(uintptr_t)0);
    if (fd >= 0)
        (void)m->sys.close_fn(fd);

    if (m->router)
        ip_router_unregister_device(m->router, dev_idx, generation);

    pthread_mutex_lock(&m->mgr_lock);
    if (sl->generation == generation) {
        sl->active = false;
        sl->path[0] = '\0';
    }
    wakeup_poll_thread(m);
    pthread_mutex_unlock(&m->mgr_lock);
    return true;
}

void ip_dev_mgr_notify_syn_dropped(ip_dev_mgr_t *m, int dev_idx, uint64_t generation)
{
    if (!m)
        return;
    perform_syn_dropped_recovery(m, dev_idx, generation);
}
