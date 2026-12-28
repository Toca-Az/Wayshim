#include "input_pipeline.h"
#include "native_consumer_internal.h"

#include <string.h>

static float clamp01(float v)
{
    if (v < 0.0f) return 0.0f;
    if (v > 1.0f) return 1.0f;
    return v;
}

static void reset_device_ledgers_locked(ip_router_t *r)
{
    for (int i = 0; i < IP_MAX_DEVICES; i++) {
        r->devs[i].slot_mask = 0;
        r->devs[i].core_touch_dirty = false;
        memset(r->devs[i].slot_owner, 0, sizeof(r->devs[i].slot_owner));
        memset(r->devs[i].core_key_delivered, 0, sizeof(r->devs[i].core_key_delivered));
        memset(r->devs[i].app_key_delivered, 0, sizeof(r->devs[i].app_key_delivered));
    }
}

static bool is_local_shortcut_locked(const ip_router_t *r, uint16_t keycode)
{
    for (size_t i = 0; i < r->shortcut_count; i++) {
        if (r->shortcuts[i].keycode == keycode)
            return true;
    }
    return false;
}

static bool point_in_hud_rects_locked(const ip_router_t *r, float disp_x, float disp_y)
{
    for (size_t i = 0; i < r->hud_rect_count; i++) {
        const ip_hud_rect_t *rc = &r->hud_rects[i];
        if (disp_x >= rc->left && disp_x <= rc->right &&
            disp_y >= rc->top && disp_y <= rc->bottom) {
            return true;
        }
    }
    return false;
}

int32_t ip_router_compute_wayland_slot(int dev_idx, int hw_slot)
{
    if (dev_idx < 0 || dev_idx >= IP_MAX_DEVICES ||
        hw_slot < 0 || hw_slot >= IP_MAX_HW_SLOTS) {
        return -1;
    }
    int32_t slot = IP_WAYLAND_SLOT_BASE + dev_idx * IP_MAX_HW_SLOTS + hw_slot;
    if (slot < IP_WAYLAND_SLOT_BASE || slot > IP_WAYLAND_SLOT_MAX)
        return -1;
    return slot;
}

void ip_router_map_coords(const ip_viewport_t *vp,
                          float norm_x,
                          float norm_y,
                          float *out_disp_x,
                          float *out_disp_y,
                          float *out_core_x,
                          float *out_core_y,
                          bool *out_in_core)
{
    float nx = clamp01(norm_x);
    float ny = clamp01(norm_y);
    float rx = nx;
    float ry = ny;

    int32_t rot = vp ? vp->rotation : 0;
    if (rot == 90) {
        rx = 1.0f - ny;
        ry = nx;
    } else if (rot == 180) {
        rx = 1.0f - nx;
        ry = 1.0f - ny;
    } else if (rot == 270) {
        rx = ny;
        ry = 1.0f - nx;
    }

    float pw = (vp && vp->phys_width > 0.0f) ? vp->phys_width : 1920.0f;
    float ph = (vp && vp->phys_height > 0.0f) ? vp->phys_height : 1080.0f;
    float disp_x = rx * pw;
    float disp_y = ry * ph;

    float vpx = (vp && vp->vp_w > 0.0f) ? vp->vp_x : 0.0f;
    float vpy = (vp && vp->vp_h > 0.0f) ? vp->vp_y : 0.0f;
    float vpw = (vp && vp->vp_w > 0.0f) ? vp->vp_w : pw;
    float vph = (vp && vp->vp_h > 0.0f) ? vp->vp_h : ph;
    float cw = (vp && vp->core_w > 0.0f) ? vp->core_w : vpw;
    float ch = (vp && vp->core_h > 0.0f) ? vp->core_h : vph;

    bool in_core = (disp_x >= vpx && disp_x <= vpx + vpw &&
                    disp_y >= vpy && disp_y <= vpy + vph);
    float local_x = disp_x - vpx;
    float local_y = disp_y - vpy;
    if (local_x < 0.0f) local_x = 0.0f;
    if (local_x > vpw) local_x = vpw;
    if (local_y < 0.0f) local_y = 0.0f;
    if (local_y > vph) local_y = vph;

    float core_x = (vpw > 0.0f) ? (local_x / vpw) * cw : 0.0f;
    float core_y = (vph > 0.0f) ? (local_y / vph) * ch : 0.0f;

    if (out_disp_x) *out_disp_x = disp_x;
    if (out_disp_y) *out_disp_y = disp_y;
    if (out_core_x) *out_core_x = core_x;
    if (out_core_y) *out_core_y = core_y;
    if (out_in_core) *out_in_core = in_core;
}

void ip_router_init(ip_router_t *r,
                    const ip_adapter_ops_t *ops,
                    const ip_hud_sink_t *hud_sink)
{
    if (!r)
        return;
    memset(r, 0, sizeof(*r));
    pthread_mutex_init(&r->router_lock, NULL);
    r->state = IP_TARGET_NONE;
    if (ops)
        r->adapter = *ops;
    else
        ip_adapter_default_ops(&r->adapter);
    if (hud_sink)
        r->hud_sink = *hud_sink;
    r->viewport.phys_width = 1920.0f;
    r->viewport.phys_height = 1080.0f;
    r->viewport.vp_w = 1920.0f;
    r->viewport.vp_h = 1080.0f;
    r->viewport.core_w = 1920.0f;
    r->viewport.core_h = 1080.0f;
}

void ip_router_destroy(ip_router_t *r)
{
    if (!r)
        return;
    pthread_mutex_lock(&r->router_lock);
    struct consumer_state *old_s = r->active_target;
    r->active_target = NULL;
    r->active_target_id = 0;
    r->active_epoch = 0;
    r->surface_ready = false;
    r->state = IP_TARGET_NONE;
    reset_device_ledgers_locked(r);
    pthread_mutex_unlock(&r->router_lock);

    if (old_s && r->adapter.release)
        r->adapter.release(old_s);
    pthread_mutex_destroy(&r->router_lock);
}

bool ip_router_set_target(ip_router_t *r, struct consumer_state *new_s)
{
    if (!r)
        return false;

    /* Prepare phase (outside router_lock) */
    if (new_s != NULL) {
        if (!r->adapter.acquire || !r->adapter.acquire(new_s))
            return false;
    }

    struct consumer_state *release_s = NULL;
    bool ok = false;

    /* Commit phase (inside router_lock) */
    pthread_mutex_lock(&r->router_lock);
    if (new_s != NULL &&
        new_s == r->active_target &&
        new_s->instance_id == r->active_target_id) {
        /* Same-target rebind: validate monotonic epoch, always release extra Prepare ref */
        release_s = new_s;
        bool attached = false;
        uint64_t epoch = 0;
        if (!r->adapter.snapshot_epoch ||
            !r->adapter.snapshot_epoch(new_s, &attached, &epoch) ||
            epoch < r->active_epoch) {
            ok = false;
        } else {
            if (epoch > r->active_epoch)
                r->active_epoch = epoch;
            r->surface_ready = attached;
            r->state = attached ? IP_TARGET_READY : IP_TARGET_DRAINING;
            ok = true;
        }
    } else if (new_s != NULL) {
        bool attached = false;
        uint64_t epoch = 0;
        if (!r->adapter.snapshot_epoch ||
            !r->adapter.snapshot_epoch(new_s, &attached, &epoch)) {
            /* Snapshot failed: abort commit, keep old active_target intact */
            release_s = new_s;
            ok = false;
        } else {
            release_s = r->active_target;
            r->active_target = new_s;
            r->active_target_id = new_s->instance_id;
            r->active_epoch = epoch;
            r->surface_ready = attached;
            r->state = attached ? IP_TARGET_READY : IP_TARGET_DRAINING;
            reset_device_ledgers_locked(r);
            ok = true;
        }
    } else {
        /* Explicit unbind (new_s == NULL) */
        release_s = r->active_target;
        r->active_target = NULL;
        r->active_target_id = 0;
        r->active_epoch = 0;
        r->surface_ready = false;
        r->state = IP_TARGET_NONE;
        reset_device_ledgers_locked(r);
        ok = true;
    }
    pthread_mutex_unlock(&r->router_lock);

    /* Cleanup phase (outside router_lock) */
    if (release_s && r->adapter.release)
        r->adapter.release(release_s);

    return ok;
}

void ip_router_on_surface_ready(ip_router_t *r,
                                struct consumer_state *s,
                                uint64_t target_id,
                                bool ready,
                                uint64_t surface_epoch)
{
    (void)s; /* Never dereference raw pointer s in Hook callbacks */
    if (!r)
        return;

    pthread_mutex_lock(&r->router_lock);
    if (r->active_target == NULL ||
        r->active_target_id != target_id ||
        surface_epoch <= r->active_epoch) {
        pthread_mutex_unlock(&r->router_lock);
        return;
    }
    r->active_epoch = surface_epoch;
    r->surface_ready = ready;
    r->state = ready ? IP_TARGET_READY : IP_TARGET_DRAINING;
    if (!ready)
        reset_device_ledgers_locked(r);
    pthread_mutex_unlock(&r->router_lock);
}

void ip_router_on_invalidate_target(ip_router_t *r,
                                    struct consumer_state *s,
                                    uint64_t target_id,
                                    uint64_t surface_epoch)
{
    (void)s; /* Never dereference raw pointer s in Hook callbacks */
    if (!r)
        return;

    pthread_mutex_lock(&r->router_lock);
    if (r->active_target == NULL ||
        r->active_target_id != target_id ||
        surface_epoch < r->active_epoch) {
        pthread_mutex_unlock(&r->router_lock);
        return;
    }
    struct consumer_state *old_s = r->active_target;
    r->active_target = NULL;
    r->active_target_id = 0;
    r->active_epoch = 0;
    r->surface_ready = false;
    r->state = IP_TARGET_NONE;
    reset_device_ledgers_locked(r);
    pthread_mutex_unlock(&r->router_lock);

    if (old_s && r->adapter.release)
        r->adapter.release(old_s);
}

void ip_router_update_viewport(ip_router_t *r,
                               const ip_viewport_t *vp,
                               const ip_hud_rect_t *rects,
                               size_t rect_count)
{
    if (!r)
        return;
    pthread_mutex_lock(&r->router_lock);
    if (vp)
        r->viewport = *vp;
    size_t n = (rects && rect_count > 0) ? rect_count : 0;
    if (n > IP_MAX_HUD_RECTS)
        n = IP_MAX_HUD_RECTS;
    if (n > 0)
        memcpy(r->hud_rects, rects, n * sizeof(ip_hud_rect_t));
    r->hud_rect_count = n;
    pthread_mutex_unlock(&r->router_lock);
}

void ip_router_set_shortcuts(ip_router_t *r,
                             const ip_shortcut_rule_t *rules,
                             size_t count)
{
    if (!r)
        return;
    pthread_mutex_lock(&r->router_lock);
    size_t n = (rules && count > 0) ? count : 0;
    if (n > IP_MAX_SHORTCUTS)
        n = IP_MAX_SHORTCUTS;
    if (n > 0)
        memcpy(r->shortcuts, rules, n * sizeof(ip_shortcut_rule_t));
    r->shortcut_count = n;
    pthread_mutex_unlock(&r->router_lock);
}

void ip_router_register_device(ip_router_t *r, int dev_idx, uint64_t device_generation)
{
    if (!r || dev_idx < 0 || dev_idx >= IP_MAX_DEVICES)
        return;
    pthread_mutex_lock(&r->router_lock);
    ip_device_route_state_t *dev = &r->devs[dev_idx];
    memset(dev, 0, sizeof(*dev));
    dev->registered = true;
    dev->generation = device_generation;
    pthread_mutex_unlock(&r->router_lock);
}

void ip_router_unregister_device(ip_router_t *r, int dev_idx, uint64_t device_generation)
{
    if (!r || dev_idx < 0 || dev_idx >= IP_MAX_DEVICES)
        return;
    pthread_mutex_lock(&r->router_lock);
    ip_device_route_state_t *dev = &r->devs[dev_idx];
    if (dev->registered && dev->generation == device_generation) {
        if (r->state == IP_TARGET_READY && r->active_target != NULL) {
            bool had_touch = false;
            for (int slot = 0; slot < IP_MAX_HW_SLOTS; slot++) {
                if ((dev->slot_mask & (uint16_t)(1U << slot)) &&
                    dev->slot_owner[slot] == IP_OWN_CORE) {
                    wc_input_event_t wev;
                    memset(&wev, 0, sizeof(wev));
                    wev.type = WC_INPUT_TOUCH_UP;
                    wev.u.touch.slot = ip_router_compute_wayland_slot(dev_idx, slot);
                    if (ip_adapter_post_locked(&r->adapter, r->active_target, r->active_epoch, &wev))
                        had_touch = true;
                }
            }
            if (had_touch) {
                wc_input_event_t fev;
                memset(&fev, 0, sizeof(fev));
                fev.type = WC_INPUT_TOUCH_FRAME;
                (void)ip_adapter_post_locked(&r->adapter, r->active_target, r->active_epoch, &fev);
            }
            for (int k = 0; k < IP_MAX_KEY_BITS; k++) {
                if (dev->core_key_delivered[k]) {
                    wc_input_event_t kev;
                    memset(&kev, 0, sizeof(kev));
                    kev.type = WC_INPUT_KEY;
                    kev.u.key.code = k;
                    kev.u.key.value = 0;
                    (void)ip_adapter_post_locked(&r->adapter, r->active_target, r->active_epoch, &kev);
                }
            }
        }
        memset(dev, 0, sizeof(*dev));
    }
    pthread_mutex_unlock(&r->router_lock);
}

static void handle_key_common_locked(ip_router_t *r,
                                     ip_device_route_state_t *dev,
                                     uint16_t code,
                                     int32_t value,
                                     uint32_t time_msec,
                                     bool is_sync,
                                     bool was_phys_down,
                                     bool *out_shortcut_hit)
{
    if (code >= IP_MAX_KEY_BITS)
        return;

    /* R5.1 Path A: app_key_delivered is unused (shortcuts are one-shot); clear if ever abnormal */
    if (value == 0 && dev->app_key_delivered[code])
        dev->app_key_delivered[code] = 0;

    if (value == 1 && is_local_shortcut_locked(r, code)) {
        if (!is_sync && out_shortcut_hit)
            *out_shortcut_hit = true;
        return;
    }

    if (is_sync && value == 1 && was_phys_down && !dev->core_key_delivered[code]) {
        /* Previously pressed and suppressed (shortcut or DRAINING): never re-emit PRESS */
        return;
    }

    if (r->state != IP_TARGET_READY || r->active_target == NULL) {
        if (value == 0)
            dev->core_key_delivered[code] = 0;
        return;
    }

    if (value == 1) {
        if (dev->core_key_delivered[code])
            return; /* Already held by Core: do not re-emit PRESS */
        wc_input_event_t wev;
        memset(&wev, 0, sizeof(wev));
        wev.type = WC_INPUT_KEY;
        wev.time_msec = time_msec;
        wev.u.key.code = (int32_t)code;
        wev.u.key.value = 1;
        if (ip_adapter_post_locked(&r->adapter, r->active_target, r->active_epoch, &wev))
            dev->core_key_delivered[code] = 1;
    } else if (value == 0) {
        if (!dev->core_key_delivered[code])
            return; /* Core never held this key: do not emit duplicate RELEASE */
        wc_input_event_t wev;
        memset(&wev, 0, sizeof(wev));
        wev.type = WC_INPUT_KEY;
        wev.time_msec = time_msec;
        wev.u.key.code = (int32_t)code;
        wev.u.key.value = 0;
        if (ip_adapter_post_locked(&r->adapter, r->active_target, r->active_epoch, &wev))
            dev->core_key_delivered[code] = 0;
    } else {
        /* Key repeat (value == 2): only forward if Core holds the key */
        if (!dev->core_key_delivered[code])
            return;
        wc_input_event_t wev;
        memset(&wev, 0, sizeof(wev));
        wev.type = WC_INPUT_KEY;
        wev.time_msec = time_msec;
        wev.u.key.code = (int32_t)code;
        wev.u.key.value = value;
        (void)ip_adapter_post_locked(&r->adapter, r->active_target, r->active_epoch, &wev);
    }
}

void ip_router_process_decoded(ip_router_t *r,
                               int dev_idx,
                               uint64_t device_generation,
                               const ip_decoded_event_t *ev,
                               uint32_t time_msec)
{
    if (!r || !ev || dev_idx < 0 || dev_idx >= IP_MAX_DEVICES)
        return;

    bool emit_shortcut = false;
    uint16_t shortcut_code = 0;
    bool emit_hud = false;
    ip_hud_touch_event_t hud_ev;
    memset(&hud_ev, 0, sizeof(hud_ev));

    pthread_mutex_lock(&r->router_lock);
    ip_device_route_state_t *dev = &r->devs[dev_idx];
    if (!dev->registered || dev->generation != device_generation) {
        pthread_mutex_unlock(&r->router_lock);
        return;
    }

    switch (ev->type) {
        case IP_DEV_KEY:
            handle_key_common_locked(r, dev, ev->u.key.code, ev->u.key.value,
                                     time_msec, false, false, &emit_shortcut);
            if (emit_shortcut)
                shortcut_code = ev->u.key.code;
            break;

        case IP_DEV_KEY_SYNC:
            handle_key_common_locked(r, dev, ev->u.key_sync.code,
                                     ev->u.key_sync.kernel_down ? 1 : 0,
                                     time_msec, true, ev->u.key_sync.was_phys_down, NULL);
            break;

        case IP_DEV_MOUSE_REL:
            if (r->state == IP_TARGET_READY && r->active_target != NULL) {
                wc_input_event_t wev;
                memset(&wev, 0, sizeof(wev));
                wev.type = WC_INPUT_POINTER_MOTION;
                wev.time_msec = time_msec;
                wev.u.motion.x = ev->u.mouse_rel.dx;
                wev.u.motion.y = ev->u.mouse_rel.dy;
                wev.u.motion.dx_unaccel = ev->u.mouse_rel.dx;
                wev.u.motion.dy_unaccel = ev->u.mouse_rel.dy;
                (void)ip_adapter_post_locked(&r->adapter, r->active_target, r->active_epoch, &wev);
            }
            break;

        case IP_DEV_MOUSE_BTN:
            if (r->state == IP_TARGET_READY && r->active_target != NULL) {
                wc_input_event_t wev;
                memset(&wev, 0, sizeof(wev));
                wev.type = WC_INPUT_POINTER_BUTTON;
                wev.time_msec = time_msec;
                wev.u.button.code = ev->u.mouse_btn.code;
                wev.u.button.value = ev->u.mouse_btn.value;
                (void)ip_adapter_post_locked(&r->adapter, r->active_target, r->active_epoch, &wev);
            }
            break;

        case IP_DEV_MOUSE_WHEEL:
            if (r->state == IP_TARGET_READY && r->active_target != NULL) {
                wc_input_event_t wev;
                memset(&wev, 0, sizeof(wev));
                wev.type = WC_INPUT_POINTER_AXIS;
                wev.time_msec = time_msec;
                wev.u.axis.axis = ev->u.mouse_wheel.axis;
                wev.u.axis.discrete = ev->u.mouse_wheel.discrete;
                wev.u.axis.value = ev->u.mouse_wheel.value;
                (void)ip_adapter_post_locked(&r->adapter, r->active_target, r->active_epoch, &wev);
            }
            break;

        case IP_DEV_TOUCH_SLOT: {
            int hw_slot = ev->u.touch_slot.hw_slot;
            if (hw_slot < 0 || hw_slot >= IP_MAX_HW_SLOTS)
                break;

            float disp_x = 0.0f, disp_y = 0.0f, core_x = 0.0f, core_y = 0.0f;
            bool in_core = false;
            ip_router_map_coords(&r->viewport,
                                 ev->u.touch_slot.norm_x, ev->u.touch_slot.norm_y,
                                 &disp_x, &disp_y, &core_x, &core_y, &in_core);

            int32_t wl_slot = ip_router_compute_wayland_slot(dev_idx, hw_slot);
            if (wl_slot < 0)
                break;

            if (ev->u.touch_slot.action == IP_TOUCH_DOWN) {
                if (point_in_hud_rects_locked(r, disp_x, disp_y)) {
                    dev->slot_owner[hw_slot] = IP_OWN_APP;
                    dev->slot_mask |= (uint16_t)(1U << hw_slot);
                    emit_hud = true;
                    hud_ev.action = 0;
                    hud_ev.pointer_id = wl_slot;
                    hud_ev.x = disp_x;
                    hud_ev.y = disp_y;
                    hud_ev.time_msec = time_msec;
                    hud_ev.layout_version = r->viewport.layout_version;
                } else if (r->state == IP_TARGET_READY && r->active_target != NULL && in_core) {
                    wc_input_event_t wev;
                    memset(&wev, 0, sizeof(wev));
                    wev.type = WC_INPUT_TOUCH_DOWN;
                    wev.time_msec = time_msec;
                    wev.u.touch.slot = wl_slot;
                    wev.u.touch.x = core_x;
                    wev.u.touch.y = core_y;
                    if (ip_adapter_post_locked(&r->adapter, r->active_target, r->active_epoch, &wev)) {
                        dev->slot_owner[hw_slot] = IP_OWN_CORE;
                        dev->slot_mask |= (uint16_t)(1U << hw_slot);
                        dev->core_touch_dirty = true;
                    }
                }
            } else if (ev->u.touch_slot.action == IP_TOUCH_MOVE) {
                ip_touch_owner_t owner = dev->slot_owner[hw_slot];
                if (owner == IP_OWN_APP) {
                    emit_hud = true;
                    hud_ev.action = 2;
                    hud_ev.pointer_id = wl_slot;
                    hud_ev.x = disp_x;
                    hud_ev.y = disp_y;
                    hud_ev.time_msec = time_msec;
                    hud_ev.layout_version = r->viewport.layout_version;
                } else if (owner == IP_OWN_CORE &&
                           r->state == IP_TARGET_READY &&
                           r->active_target != NULL) {
                    wc_input_event_t wev;
                    memset(&wev, 0, sizeof(wev));
                    wev.type = WC_INPUT_TOUCH_MOTION;
                    wev.time_msec = time_msec;
                    wev.u.touch.slot = wl_slot;
                    wev.u.touch.x = core_x;
                    wev.u.touch.y = core_y;
                    if (ip_adapter_post_locked(&r->adapter, r->active_target, r->active_epoch, &wev))
                        dev->core_touch_dirty = true;
                }
            } else if (ev->u.touch_slot.action == IP_TOUCH_UP) {
                ip_touch_owner_t owner = dev->slot_owner[hw_slot];
                dev->slot_owner[hw_slot] = IP_OWN_NONE;
                dev->slot_mask &= (uint16_t)~(1U << hw_slot);
                if (owner == IP_OWN_APP) {
                    emit_hud = true;
                    hud_ev.action = 1;
                    hud_ev.pointer_id = wl_slot;
                    hud_ev.x = disp_x;
                    hud_ev.y = disp_y;
                    hud_ev.time_msec = time_msec;
                    hud_ev.layout_version = r->viewport.layout_version;
                } else if (owner == IP_OWN_CORE &&
                           r->state == IP_TARGET_READY &&
                           r->active_target != NULL) {
                    wc_input_event_t wev;
                    memset(&wev, 0, sizeof(wev));
                    wev.type = WC_INPUT_TOUCH_UP;
                    wev.time_msec = time_msec;
                    wev.u.touch.slot = wl_slot;
                    if (ip_adapter_post_locked(&r->adapter, r->active_target, r->active_epoch, &wev))
                        dev->core_touch_dirty = true;
                }
            }
            break;
        }

        case IP_DEV_TOUCH_FRAME: {
            bool dirty = dev->core_touch_dirty;
            dev->core_touch_dirty = false;
            if (dirty && r->state == IP_TARGET_READY && r->active_target != NULL) {
                wc_input_event_t wev;
                memset(&wev, 0, sizeof(wev));
                wev.type = WC_INPUT_TOUCH_FRAME;
                wev.time_msec = time_msec;
                (void)ip_adapter_post_locked(&r->adapter, r->active_target, r->active_epoch, &wev);
            }
            break;
        }

        case IP_DEV_TABLET_FRAME:
            if (r->state == IP_TARGET_READY && r->active_target != NULL) {
                float core_x = 0.0f, core_y = 0.0f;
                bool in_core = false;
                ip_router_map_coords(&r->viewport,
                                     ev->u.tablet.norm_x, ev->u.tablet.norm_y,
                                     NULL, NULL, &core_x, &core_y, &in_core);
                wc_input_event_t wev;
                memset(&wev, 0, sizeof(wev));
                wev.type = WC_INPUT_TABLET_FRAME;
                wev.time_msec = time_msec;
                wev.u.tablet.x = core_x;
                wev.u.tablet.y = core_y;
                wev.u.tablet.tool_id = 1;
                wev.u.tablet.tool_type = ev->u.tablet.tool_type;
                wev.u.tablet.capabilities = ev->u.tablet.capabilities;
                wev.u.tablet.flags = ev->u.tablet.flags;
                wev.u.tablet.buttons = ev->u.tablet.buttons;
                wev.u.tablet.pressure = ev->u.tablet.pressure;
                wev.u.tablet.tilt_x = ev->u.tablet.tilt_x;
                wev.u.tablet.tilt_y = ev->u.tablet.tilt_y;
                wev.u.tablet.distance = ev->u.tablet.distance;
                (void)ip_adapter_post_locked(&r->adapter, r->active_target, r->active_epoch, &wev);
            }
            break;

        default:
            break;
    }

    ip_hud_sink_t sink = r->hud_sink;
    pthread_mutex_unlock(&r->router_lock);

    if (emit_shortcut && sink.on_local_shortcut)
        sink.on_local_shortcut(sink.userdata, shortcut_code);
    if (emit_hud && sink.on_hud_touch)
        sink.on_hud_touch(sink.userdata, &hud_ev);
}
