#include "input_pipeline.h"

#include <string.h>

static int pointer_slot_index(int32_t pointer_id)
{
    int32_t idx = pointer_id - IP_WAYLAND_SLOT_BASE;
    if (idx < 0 || idx >= IP_MAX_DEVICES * IP_MAX_HW_SLOTS)
        return -1;
    return (int)idx;
}

static size_t ring_phys_count_locked(const ip_cb_queue_t *q)
{
    if (q->active_count == 0 && q->head == q->tail)
        return 0;
    if (q->tail > q->head)
        return q->tail - q->head;
    return IP_CB_RING_CAP - q->head + q->tail;
}

static void skip_leading_tombstones_locked(ip_cb_queue_t *q)
{
    while (q->head != q->tail && q->ring[q->head].type == IP_CB_EV_TOMBSTONE) {
        q->head = (q->head + 1) % IP_CB_RING_CAP;
    }
    if (q->head == q->tail && q->active_count == 0) {
        q->head = 0;
        q->tail = 0;
    }
}

static void compact_tombstones_locked(ip_cb_queue_t *q)
{
    ip_cb_event_t tmp[IP_CB_RING_CAP];
    size_t n = 0;
    size_t span = ring_phys_count_locked(q);
    for (size_t i = 0; i < span; i++) {
        size_t idx = (q->head + i) % IP_CB_RING_CAP;
        if (q->ring[idx].type != IP_CB_EV_TOMBSTONE) {
            tmp[n++] = q->ring[idx];
        }
    }
    memset(q->ring, 0, sizeof(q->ring));
    if (n > 0)
        memcpy(q->ring, tmp, n * sizeof(ip_cb_event_t));
    q->head = 0;
    q->tail = n % IP_CB_RING_CAP;
    q->active_count = n;
}

static bool evict_oldest_move_locked(ip_cb_queue_t *q)
{
    size_t span = ring_phys_count_locked(q);
    for (size_t i = 0; i < span; i++) {
        size_t idx = (q->head + i) % IP_CB_RING_CAP;
        ip_cb_event_t *e = &q->ring[idx];
        if (e->type == IP_CB_EV_HUD_TOUCH && e->u.hud.ev.action == 2 /* MOVE */) {
            e->type = IP_CB_EV_TOMBSTONE;
            q->active_count--;
            if (q->hud_count > 0)
                q->hud_count--;
            skip_leading_tombstones_locked(q);
            return true;
        }
    }
    return false;
}

static bool ensure_ring_space_locked(ip_cb_queue_t *q)
{
    if (q->active_count >= IP_CB_RING_CAP) {
        if (!evict_oldest_move_locked(q))
            return false;
    }
    if (ring_phys_count_locked(q) >= IP_CB_RING_CAP - 1 && q->active_count < IP_CB_RING_CAP) {
        compact_tombstones_locked(q);
    }
    return q->active_count < IP_CB_RING_CAP;
}

static void trigger_cancel_all_locked(ip_cb_queue_t *q)
{
    q->hud_stream_generation++;
    size_t span = ring_phys_count_locked(q);
    for (size_t i = 0; i < span; i++) {
        size_t idx = (q->head + i) % IP_CB_RING_CAP;
        if (q->ring[idx].type == IP_CB_EV_HUD_TOUCH) {
            q->ring[idx].type = IP_CB_EV_TOMBSTONE;
            if (q->active_count > 0)
                q->active_count--;
        }
    }
    q->hud_count = 0;
    memset(q->next_pointer_seq, 0, sizeof(q->next_pointer_seq));
    q->pending_hud_cancel_all = true;
    q->cancel_generation = q->hud_stream_generation;
    skip_leading_tombstones_locked(q);
    pthread_cond_signal(&q->cond);
}

static void *cb_worker(void *arg)
{
    ip_cb_queue_t *q = (ip_cb_queue_t *)arg;
    for (;;) {
        pthread_mutex_lock(&q->lock);
        while (!q->stop_requested &&
               !q->pending_hud_cancel_all &&
               !q->has_state_snapshot &&
               q->active_count == 0) {
            pthread_cond_wait(&q->cond, &q->lock);
        }
        if (q->stop_requested &&
            !q->pending_hud_cancel_all &&
            !q->has_state_snapshot &&
            q->active_count == 0) {
            pthread_mutex_unlock(&q->lock);
            break;
        }
        pthread_mutex_unlock(&q->lock);
        (void)ip_cb_queue_drain_once(q);
    }
    return NULL;
}

void ip_cb_queue_init(ip_cb_queue_t *q, const ip_cb_sink_t *sink)
{
    if (!q)
        return;
    memset(q, 0, sizeof(*q));
    pthread_mutex_init(&q->lock, NULL);
    pthread_cond_init(&q->cond, NULL);
    q->hud_stream_generation = 1;
    if (sink)
        q->sink = *sink;
}

void ip_cb_queue_destroy(ip_cb_queue_t *q)
{
    if (!q)
        return;
    ip_cb_queue_stop(q);
    pthread_cond_destroy(&q->cond);
    pthread_mutex_destroy(&q->lock);
}

bool ip_cb_queue_start(ip_cb_queue_t *q)
{
    if (!q)
        return false;
    pthread_mutex_lock(&q->lock);
    if (q->thread_running) {
        pthread_mutex_unlock(&q->lock);
        return true;
    }
    q->stop_requested = false;
    if (pthread_create(&q->thread, NULL, cb_worker, q) != 0) {
        pthread_mutex_unlock(&q->lock);
        return false;
    }
    q->thread_running = true;
    pthread_mutex_unlock(&q->lock);
    return true;
}

void ip_cb_queue_stop(ip_cb_queue_t *q)
{
    if (!q)
        return;
    pthread_mutex_lock(&q->lock);
    if (!q->thread_running) {
        pthread_mutex_unlock(&q->lock);
        return;
    }
    q->stop_requested = true;
    pthread_cond_broadcast(&q->cond);
    pthread_mutex_unlock(&q->lock);

    pthread_join(q->thread, NULL);

    pthread_mutex_lock(&q->lock);
    q->thread_running = false;
    pthread_mutex_unlock(&q->lock);
}

bool ip_cb_queue_push_hud_touch(ip_cb_queue_t *q, const ip_hud_touch_event_t *ev)
{
    if (!q || !ev)
        return false;

    pthread_mutex_lock(&q->lock);
    int pslot = pointer_slot_index(ev->pointer_id);

    /* Reject new DOWN when normal area (>= 192) is full */
    if (ev->action == 0 /* DOWN */) {
        if (q->active_count >= IP_CB_NORMAL_LIMIT) {
            pthread_mutex_unlock(&q->lock);
            return false;
        }
        if (!ensure_ring_space_locked(q)) {
            pthread_mutex_unlock(&q->lock);
            return false;
        }
        uint32_t seq = (pslot >= 0) ? ++q->next_pointer_seq[pslot] : 1;
        ip_cb_event_t item;
        memset(&item, 0, sizeof(item));
        item.type = IP_CB_EV_HUD_TOUCH;
        item.u.hud.ev = *ev;
        item.u.hud.pointer_seq = seq;
        item.u.hud.stream_generation = q->hud_stream_generation;

        q->ring[q->tail] = item;
        q->tail = (q->tail + 1) % IP_CB_RING_CAP;
        q->active_count++;
        q->hud_count++;
        pthread_cond_signal(&q->cond);
        pthread_mutex_unlock(&q->lock);
        return true;
    }

    /* MOVE: coalesce with latest same-pointer MOVE if not separated by DOWN/UP/CANCEL */
    if (ev->action == 2 /* MOVE */) {
        size_t span = ring_phys_count_locked(q);
        for (size_t i = span; i > 0; i--) {
            size_t idx = (q->head + i - 1) % IP_CB_RING_CAP;
            ip_cb_event_t *e = &q->ring[idx];
            if (e->type != IP_CB_EV_HUD_TOUCH)
                continue;
            if (e->u.hud.ev.pointer_id == ev->pointer_id &&
                e->u.hud.stream_generation == q->hud_stream_generation) {
                if (e->u.hud.ev.action == 2 /* MOVE */) {
                    e->u.hud.ev.x = ev->x;
                    e->u.hud.ev.y = ev->y;
                    e->u.hud.ev.time_msec = ev->time_msec;
                    e->u.hud.ev.layout_version = ev->layout_version;
                    pthread_cond_signal(&q->cond);
                    pthread_mutex_unlock(&q->lock);
                    return true;
                }
                /* Stopped at DOWN/UP/CANCEL for this pointer: cannot coalesce across boundary */
                break;
            }
        }
        if (q->active_count >= IP_CB_NORMAL_LIMIT) {
            /* Normal zone full: drop non-coalesceable MOVE cleanly */
            pthread_mutex_unlock(&q->lock);
            return false;
        }
    }

    /* UP / CANCEL / non-coalesced MOVE */
    if (!ensure_ring_space_locked(q)) {
        if (ev->action == 1 /* UP */ || ev->action == 3 /* CANCEL */) {
            /* Extreme saturation: evict all HUD events and emit CANCEL_ALL barrier */
            trigger_cancel_all_locked(q);
        }
        pthread_mutex_unlock(&q->lock);
        return false;
    }

    uint32_t seq = (pslot >= 0) ? ++q->next_pointer_seq[pslot] : 1;
    ip_cb_event_t item;
    memset(&item, 0, sizeof(item));
    item.type = IP_CB_EV_HUD_TOUCH;
    item.u.hud.ev = *ev;
    item.u.hud.pointer_seq = seq;
    item.u.hud.stream_generation = q->hud_stream_generation;

    q->ring[q->tail] = item;
    q->tail = (q->tail + 1) % IP_CB_RING_CAP;
    q->active_count++;
    q->hud_count++;
    if (ev->action == 1 && pslot >= 0)
        q->next_pointer_seq[pslot] = 0;

    pthread_cond_signal(&q->cond);
    pthread_mutex_unlock(&q->lock);
    return true;
}

bool ip_cb_queue_push_shortcut(ip_cb_queue_t *q, uint16_t keycode)
{
    if (!q)
        return false;
    pthread_mutex_lock(&q->lock);
    if (!ensure_ring_space_locked(q)) {
        pthread_mutex_unlock(&q->lock);
        return false;
    }
    ip_cb_event_t item;
    memset(&item, 0, sizeof(item));
    item.type = IP_CB_EV_LOCAL_SHORTCUT;
    item.u.shortcut.keycode = keycode;
    q->ring[q->tail] = item;
    q->tail = (q->tail + 1) % IP_CB_RING_CAP;
    q->active_count++;
    pthread_cond_signal(&q->cond);
    pthread_mutex_unlock(&q->lock);
    return true;
}

void ip_cb_queue_push_input_state(ip_cb_queue_t *q, const ip_cb_input_state_t *state)
{
    if (!q || !state)
        return;
    pthread_mutex_lock(&q->lock);
    q->latest_state_snapshot = *state;
    q->has_state_snapshot = true;
    pthread_cond_signal(&q->cond);
    pthread_mutex_unlock(&q->lock);
}

void ip_cb_queue_trigger_cancel_all(ip_cb_queue_t *q)
{
    if (!q)
        return;
    pthread_mutex_lock(&q->lock);
    trigger_cancel_all_locked(q);
    pthread_mutex_unlock(&q->lock);
}

void ip_cb_queue_on_binder_death(ip_cb_queue_t *q)
{
    if (!q)
        return;
    pthread_mutex_lock(&q->lock);
    trigger_cancel_all_locked(q);
    q->pending_hud_cancel_all = false; /* Peer is dead; do not transact CANCEL_ALL */
    pthread_mutex_unlock(&q->lock);
}

size_t ip_cb_queue_drain_once(ip_cb_queue_t *q)
{
    if (!q)
        return 0;

    size_t dispatched = 0;
    for (;;) {
        bool do_cancel = false;
        uint64_t cancel_gen = 0;
        bool do_state = false;
        ip_cb_input_state_t st;
        bool do_item = false;
        ip_cb_event_t item;
        ip_cb_sink_t sink;

        pthread_mutex_lock(&q->lock);
        sink = q->sink;
        if (q->pending_hud_cancel_all) {
            do_cancel = true;
            cancel_gen = q->cancel_generation;
            q->pending_hud_cancel_all = false;
        } else if (q->has_state_snapshot) {
            do_state = true;
            st = q->latest_state_snapshot;
            q->has_state_snapshot = false;
        } else if (q->active_count > 0) {
            skip_leading_tombstones_locked(q);
            if (q->head != q->tail && q->ring[q->head].type != IP_CB_EV_TOMBSTONE) {
                item = q->ring[q->head];
                q->ring[q->head].type = IP_CB_EV_TOMBSTONE;
                q->head = (q->head + 1) % IP_CB_RING_CAP;
                q->active_count--;
                if (item.type == IP_CB_EV_HUD_TOUCH && q->hud_count > 0)
                    q->hud_count--;
                skip_leading_tombstones_locked(q);
                do_item = true;
            }
        }
        pthread_mutex_unlock(&q->lock);

        if (!do_cancel && !do_state && !do_item)
            break;

        if (do_cancel && sink.on_hud_cancel_all) {
            sink.on_hud_cancel_all(sink.userdata, cancel_gen);
        } else if (do_state && sink.on_input_state) {
            sink.on_input_state(sink.userdata, &st);
        } else if (do_item) {
            if (item.type == IP_CB_EV_HUD_TOUCH && sink.on_hud_touch) {
                sink.on_hud_touch(sink.userdata,
                                  &item.u.hud.ev,
                                  item.u.hud.pointer_seq,
                                  item.u.hud.stream_generation);
            } else if (item.type == IP_CB_EV_LOCAL_SHORTCUT && sink.on_local_shortcut) {
                sink.on_local_shortcut(sink.userdata, item.u.shortcut.keycode);
            }
        }
        dispatched++;
    }
    return dispatched;
}
