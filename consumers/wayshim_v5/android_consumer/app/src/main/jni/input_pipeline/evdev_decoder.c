#include "input_pipeline.h"

#include <limits.h>
#include <string.h>

static void batch_push(ip_decoded_batch_t *out, const ip_decoded_event_t *ev)
{
    if (!out || !ev)
        return;
    if (out->count >= IP_MAX_BATCH_EVENTS) {
        out->overflowed = true;
        return;
    }
    out->events[out->count++] = *ev;
}

static float normalize_axis(int32_t val, int32_t min_v, int32_t max_v)
{
    if (max_v <= min_v)
        return 0.0f;
    float n = (float)(val - min_v) / (float)(max_v - min_v);
    if (n < 0.0f) n = 0.0f;
    if (n > 1.0f) n = 1.0f;
    return n;
}

static float normalize_signed(int32_t val, int32_t min_v, int32_t max_v)
{
    if (max_v <= min_v)
        return 0.0f;
    float mid = 0.5f * (float)(min_v + max_v);
    float half = 0.5f * (float)(max_v - min_v);
    if (half <= 0.0f)
        return 0.0f;
    float n = ((float)val - mid) / half;
    if (n < -1.0f) n = -1.0f;
    if (n > 1.0f) n = 1.0f;
    return n;
}

static bool is_mouse_button(uint16_t code)
{
    return code >= BTN_MOUSE && code <= BTN_TASK;
}

static bool is_tablet_button(uint16_t code)
{
    return code == BTN_TOOL_PEN || code == BTN_TOOL_RUBBER ||
           code == BTN_TOOL_FINGER || code == BTN_TOUCH ||
           code == BTN_STYLUS || code == BTN_STYLUS2;
}

void ip_decoder_init(evdev_decoder_t *d, const ip_decoder_config_t *cfg)
{
    if (!d)
        return;
    memset(d, 0, sizeof(*d));
    if (cfg)
        d->cfg = *cfg;
    if (d->cfg.ema_alpha <= 0.0f || d->cfg.ema_alpha > 1.0f)
        d->cfg.ema_alpha = 0.5f;
    for (int i = 0; i < IP_MAX_HW_SLOTS; i++)
        d->slots[i].tracking_id = -1;
}

static void emit_touch_slot(evdev_decoder_t *d,
                            int hw_slot,
                            ip_touch_action_t action,
                            int32_t raw_x,
                            int32_t raw_y,
                            ip_decoded_batch_t *out)
{
    ip_decoded_event_t ev;
    memset(&ev, 0, sizeof(ev));
    ev.type = IP_DEV_TOUCH_SLOT;
    ev.u.touch_slot.hw_slot = hw_slot;
    ev.u.touch_slot.action = action;
    ev.u.touch_slot.norm_x = normalize_axis(raw_x, d->cfg.abs_x_min, d->cfg.abs_x_max);
    ev.u.touch_slot.norm_y = normalize_axis(raw_y, d->cfg.abs_y_min, d->cfg.abs_y_max);
    batch_push(out, &ev);
}

static void flush_protocol_a_frame(evdev_decoder_t *d, ip_decoded_batch_t *out)
{
    bool slot_matched[IP_MAX_HW_SLOTS];
    bool contact_matched[IP_MAX_HW_SLOTS];
    memset(slot_matched, 0, sizeof(slot_matched));
    memset(contact_matched, 0, sizeof(contact_matched));

    int32_t n = d->proto_a_count;
    bool emitted = false;

    /* Pass 1: match by tracking_id if provided */
    for (int c = 0; c < n; c++) {
        if (!d->proto_a_frame[c].has_tid || d->proto_a_frame[c].tracking_id < 0)
            continue;
        for (int s = 0; s < IP_MAX_HW_SLOTS; s++) {
            if (d->slots[s].active && !slot_matched[s] &&
                d->slots[s].tracking_id == d->proto_a_frame[c].tracking_id) {
                slot_matched[s] = true;
                contact_matched[c] = true;
                if (d->proto_a_frame[c].has_pos &&
                    (d->slots[s].raw_x != d->proto_a_frame[c].x ||
                     d->slots[s].raw_y != d->proto_a_frame[c].y)) {
                    d->slots[s].raw_x = d->proto_a_frame[c].x;
                    d->slots[s].raw_y = d->proto_a_frame[c].y;
                    emit_touch_slot(d, s, IP_TOUCH_MOVE, d->slots[s].raw_x, d->slots[s].raw_y, out);
                    emitted = true;
                }
                break;
            }
        }
    }

    /* Pass 2: nearest-neighbor match for remaining contacts (no preemption) */
    for (int c = 0; c < n; c++) {
        if (contact_matched[c] || !d->proto_a_frame[c].has_pos)
            continue;
        int best_s = -1;
        int64_t best_dist2 = INT64_MAX;
        for (int s = 0; s < IP_MAX_HW_SLOTS; s++) {
            if (!d->slots[s].active || slot_matched[s])
                continue;
            int64_t dx = (int64_t)d->slots[s].raw_x - (int64_t)d->proto_a_frame[c].x;
            int64_t dy = (int64_t)d->slots[s].raw_y - (int64_t)d->proto_a_frame[c].y;
            int64_t dist2 = dx * dx + dy * dy;
            if (dist2 < best_dist2) {
                best_dist2 = dist2;
                best_s = s;
            }
        }
        if (best_s >= 0) {
            slot_matched[best_s] = true;
            contact_matched[c] = true;
            if (d->slots[best_s].raw_x != d->proto_a_frame[c].x ||
                d->slots[best_s].raw_y != d->proto_a_frame[c].y) {
                d->slots[best_s].raw_x = d->proto_a_frame[c].x;
                d->slots[best_s].raw_y = d->proto_a_frame[c].y;
                emit_touch_slot(d, best_s, IP_TOUCH_MOVE,
                                d->slots[best_s].raw_x, d->slots[best_s].raw_y, out);
                emitted = true;
            }
        }
    }

    /* Pass 3: release unmatched active slots */
    for (int s = 0; s < IP_MAX_HW_SLOTS; s++) {
        if (d->slots[s].active && !slot_matched[s]) {
            emit_touch_slot(d, s, IP_TOUCH_UP, d->slots[s].raw_x, d->slots[s].raw_y, out);
            d->slots[s].active = false;
            d->slots[s].tracking_id = -1;
            emitted = true;
        }
    }

    /* Pass 4: allocate free slots for remaining new contacts (>16 dropped) */
    for (int c = 0; c < n; c++) {
        if (contact_matched[c] || !d->proto_a_frame[c].has_pos)
            continue;
        int free_s = -1;
        for (int s = 0; s < IP_MAX_HW_SLOTS; s++) {
            if (!d->slots[s].active) {
                free_s = s;
                break;
            }
        }
        if (free_s < 0)
            continue; /* Exceeded 16 hardware slots: drop cleanly */
        d->slots[free_s].active = true;
        d->slots[free_s].tracking_id = d->proto_a_frame[c].has_tid ? d->proto_a_frame[c].tracking_id : -1;
        d->slots[free_s].raw_x = d->proto_a_frame[c].x;
        d->slots[free_s].raw_y = d->proto_a_frame[c].y;
        emit_touch_slot(d, free_s, IP_TOUCH_DOWN, d->slots[free_s].raw_x, d->slots[free_s].raw_y, out);
        emitted = true;
    }

    d->proto_a_count = 0;
    memset(d->proto_a_frame, 0, sizeof(d->proto_a_frame));

    if (emitted) {
        ip_decoded_event_t fev;
        memset(&fev, 0, sizeof(fev));
        fev.type = IP_DEV_TOUCH_FRAME;
        batch_push(out, &fev);
    }
}

static void flush_protocol_b_frame(evdev_decoder_t *d, ip_decoded_batch_t *out)
{
    bool emitted = false;
    for (int s = 0; s < IP_MAX_HW_SLOTS; s++) {
        ip_decoder_slot_t *sl = &d->slots[s];
        if (!sl->dirty)
            continue;
        sl->dirty = false;
        if (sl->pending_down) {
            sl->pending_down = false;
            emit_touch_slot(d, s, IP_TOUCH_DOWN, sl->raw_x, sl->raw_y, out);
            emitted = true;
        } else if (sl->active) {
            emit_touch_slot(d, s, IP_TOUCH_MOVE, sl->raw_x, sl->raw_y, out);
            emitted = true;
        } else {
            emit_touch_slot(d, s, IP_TOUCH_UP, sl->raw_x, sl->raw_y, out);
            emitted = true;
        }
    }
    if (emitted) {
        ip_decoded_event_t fev;
        memset(&fev, 0, sizeof(fev));
        fev.type = IP_DEV_TOUCH_FRAME;
        batch_push(out, &fev);
    }
}

static void flush_touchpad_frame(evdev_decoder_t *d, ip_decoded_batch_t *out)
{
    if (d->tp_fingers <= 0 || !d->slots[0].active) {
        d->tp_has_prev = false;
        return;
    }
    int32_t cx = d->slots[0].raw_x;
    int32_t cy = d->slots[0].raw_y;
    if (!d->tp_has_prev) {
        d->tp_has_prev = true;
        d->tp_prev_x = cx;
        d->tp_prev_y = cy;
        return;
    }
    float dx = (float)(cx - d->tp_prev_x);
    float dy = (float)(cy - d->tp_prev_y);
    d->tp_prev_x = cx;
    d->tp_prev_y = cy;
    if (dx == 0.0f && dy == 0.0f)
        return;

    if (d->tp_fingers >= 2) {
        ip_decoded_event_t wev;
        memset(&wev, 0, sizeof(wev));
        wev.type = IP_DEV_MOUSE_WHEEL;
        wev.u.mouse_wheel.axis = 0; /* Vertical scroll */
        wev.u.mouse_wheel.value = -dy * 0.25f;
        wev.u.mouse_wheel.discrete = (dy > 0.0f) ? -1 : (dy < 0.0f ? 1 : 0);
        batch_push(out, &wev);
    } else {
        ip_decoded_event_t mev;
        memset(&mev, 0, sizeof(mev));
        mev.type = IP_DEV_MOUSE_REL;
        mev.u.mouse_rel.dx = dx * 0.5f;
        mev.u.mouse_rel.dy = dy * 0.5f;
        batch_push(out, &mev);
    }
}

static void flush_tablet_frame(evdev_decoder_t *d, ip_decoded_batch_t *out)
{
    if (!d->tab_dirty)
        return;
    d->tab_dirty = false;

    ip_decoded_event_t ev;
    memset(&ev, 0, sizeof(ev));
    ev.type = IP_DEV_TABLET_FRAME;
    ev.u.tablet.norm_x = normalize_axis(d->tab_x, d->cfg.abs_x_min, d->cfg.abs_x_max);
    ev.u.tablet.norm_y = normalize_axis(d->tab_y, d->cfg.abs_y_min, d->cfg.abs_y_max);
    ev.u.tablet.tool_type = d->tab_tool_type;
    ev.u.tablet.capabilities = 0x0f;
    ev.u.tablet.flags = (d->tab_in_proximity ? 1U : 0U) | (d->tab_tip_down ? 2U : 0U);
    ev.u.tablet.buttons = d->tab_buttons;
    ev.u.tablet.pressure = normalize_axis(d->tab_pressure, d->cfg.pressure_min, d->cfg.pressure_max);
    ev.u.tablet.tilt_x = normalize_signed(d->tab_tilt_x, d->cfg.tilt_x_min, d->cfg.tilt_x_max);
    ev.u.tablet.tilt_y = normalize_signed(d->tab_tilt_y, d->cfg.tilt_y_min, d->cfg.tilt_y_max);
    ev.u.tablet.distance = normalize_axis(d->tab_dist, d->cfg.dist_min, d->cfg.dist_max);
    batch_push(out, &ev);
}

void ip_decoder_feed(evdev_decoder_t *d,
                     const struct input_event *ev,
                     ip_decoded_batch_t *out)
{
    if (!d || !ev || !out)
        return;

    if (ev->type == EV_SYN) {
        if (ev->code == SYN_DROPPED) {
            d->dropping_frame = true;
            d->proto_a_count = 0;
            memset(d->proto_a_frame, 0, sizeof(d->proto_a_frame));
            if (d->cfg.protocol_b) {
                for (int s = 0; s < IP_MAX_HW_SLOTS; s++) {
                    if (d->slots[s].pending_down) {
                        d->slots[s].active = false;
                        d->slots[s].tracking_id = -1;
                    }
                    d->slots[s].dirty = false;
                    d->slots[s].pending_down = false;
                }
            }
            return;
        }
        if (ev->code == SYN_MT_REPORT) {
            if (d->dropping_frame || d->cfg.protocol_b)
                return;
            if (d->proto_a_count < IP_MAX_HW_SLOTS &&
                (d->proto_a_frame[d->proto_a_count].has_pos ||
                 d->proto_a_frame[d->proto_a_count].has_tid)) {
                d->proto_a_count++;
            }
            return;
        }
        if (ev->code == SYN_REPORT) {
            if (d->dropping_frame) {
                d->dropping_frame = false;
                return;
            }
            if (d->rel_accum_x != 0.0f || d->rel_accum_y != 0.0f) {
                float dx = d->rel_accum_x;
                float dy = d->rel_accum_y;
                d->rel_accum_x = 0.0f;
                d->rel_accum_y = 0.0f;
                if (d->cfg.ema_enabled) {
                    if (!d->ema_primed) {
                        d->ema_dx = dx;
                        d->ema_dy = dy;
                        d->ema_primed = true;
                    } else {
                        float a = d->cfg.ema_alpha;
                        d->ema_dx = a * dx + (1.0f - a) * d->ema_dx;
                        d->ema_dy = a * dy + (1.0f - a) * d->ema_dy;
                    }
                    dx = d->ema_dx;
                    dy = d->ema_dy;
                }
                ip_decoded_event_t mev;
                memset(&mev, 0, sizeof(mev));
                mev.type = IP_DEV_MOUSE_REL;
                mev.u.mouse_rel.dx = dx;
                mev.u.mouse_rel.dy = dy;
                batch_push(out, &mev);
            }
            if (d->cfg.kind == IP_KIND_TOUCHSCREEN) {
                if (d->cfg.protocol_b)
                    flush_protocol_b_frame(d, out);
                else
                    flush_protocol_a_frame(d, out);
            } else if (d->cfg.kind == IP_KIND_TOUCHPAD) {
                flush_touchpad_frame(d, out);
            } else if (d->cfg.kind == IP_KIND_TABLET) {
                flush_tablet_frame(d, out);
            }
        }
        return;
    }

    if (d->dropping_frame)
        return;

    if (ev->type == EV_KEY) {
        uint16_t code = ev->code;
        if (d->cfg.kind == IP_KIND_TABLET && is_tablet_button(code)) {
            bool pressed = (ev->value != 0);
            if (code == BTN_TOOL_PEN || code == BTN_TOOL_RUBBER) {
                d->tab_in_proximity = pressed;
                d->tab_tool_type = (code == BTN_TOOL_RUBBER) ? 1U : 0U;
            } else if (code == BTN_TOUCH) {
                d->tab_tip_down = pressed;
            } else if (code == BTN_STYLUS) {
                if (pressed) d->tab_buttons |= 1U; else d->tab_buttons &= ~1U;
            } else if (code == BTN_STYLUS2) {
                if (pressed) d->tab_buttons |= 2U; else d->tab_buttons &= ~2U;
            }
            d->tab_dirty = true;
            return;
        }
        if (d->cfg.kind == IP_KIND_TOUCHPAD && code == BTN_TOOL_FINGER) {
            d->tp_fingers = (ev->value != 0) ? 1 : 0;
            return;
        }
        if (d->cfg.kind == IP_KIND_TOUCHPAD && code == BTN_TOOL_DOUBLETAP) {
            d->tp_fingers = (ev->value != 0) ? 2 : (d->slots[0].active ? 1 : 0);
            return;
        }
        if (d->cfg.kind == IP_KIND_TOUCHPAD && d->cfg.clickpad && code == BTN_LEFT) {
            ip_decoded_event_t bev;
            memset(&bev, 0, sizeof(bev));
            bev.type = IP_DEV_MOUSE_BTN;
            bev.u.mouse_btn.code = BTN_LEFT;
            bev.u.mouse_btn.value = (ev->value != 0) ? 1 : 0;
            batch_push(out, &bev);
            return;
        }
        if (is_mouse_button(code)) {
            ip_decoded_event_t bev;
            memset(&bev, 0, sizeof(bev));
            bev.type = IP_DEV_MOUSE_BTN;
            bev.u.mouse_btn.code = (int32_t)code;
            bev.u.mouse_btn.value = (ev->value != 0) ? 1 : 0;
            batch_push(out, &bev);
            return;
        }
        if (code < IP_MAX_KEY_BITS) {
            if (ev->value == 1)
                d->phys_key_down[code] = 1;
            else if (ev->value == 0)
                d->phys_key_down[code] = 0;
            ip_decoded_event_t kev;
            memset(&kev, 0, sizeof(kev));
            kev.type = IP_DEV_KEY;
            kev.u.key.code = code;
            kev.u.key.value = ev->value;
            batch_push(out, &kev);
        }
        return;
    }

    if (ev->type == EV_REL) {
        if (ev->code == REL_X) {
            d->rel_accum_x += (float)ev->value;
        } else if (ev->code == REL_Y) {
            d->rel_accum_y += (float)ev->value;
        } else if (ev->code == REL_WHEEL || ev->code == REL_HWHEEL) {
            ip_decoded_event_t wev;
            memset(&wev, 0, sizeof(wev));
            wev.type = IP_DEV_MOUSE_WHEEL;
            wev.u.mouse_wheel.axis = (ev->code == REL_HWHEEL) ? 1 : 0;
            wev.u.mouse_wheel.discrete = ev->value;
            wev.u.mouse_wheel.value = (float)(-ev->value) * 15.0f;
            batch_push(out, &wev);
        }
        return;
    }

    if (ev->type == EV_ABS) {
        if (d->cfg.kind == IP_KIND_TABLET) {
            if (ev->code == ABS_X) d->tab_x = ev->value;
            else if (ev->code == ABS_Y) d->tab_y = ev->value;
            else if (ev->code == ABS_PRESSURE) d->tab_pressure = ev->value;
            else if (ev->code == ABS_TILT_X) d->tab_tilt_x = ev->value;
            else if (ev->code == ABS_TILT_Y) d->tab_tilt_y = ev->value;
            else if (ev->code == ABS_DISTANCE) d->tab_dist = ev->value;
            d->tab_dirty = true;
            return;
        }

        if (d->cfg.protocol_b) {
            if (ev->code == ABS_MT_SLOT) {
                d->cur_hw_slot = ev->value - d->cfg.slot_min;
                return;
            }
            if (d->cur_hw_slot < 0 || d->cur_hw_slot >= IP_MAX_HW_SLOTS)
                return; /* Out-of-range hardware slot discarded cleanly */

            ip_decoder_slot_t *sl = &d->slots[d->cur_hw_slot];
            if (ev->code == ABS_MT_TRACKING_ID) {
                if (ev->value >= 0) {
                    if (!sl->active) {
                        sl->active = true;
                        sl->tracking_id = ev->value;
                        sl->pending_down = true;
                        sl->dirty = true;
                    }
                } else {
                    if (sl->active) {
                        sl->active = false;
                        sl->tracking_id = -1;
                        sl->pending_down = false;
                        sl->dirty = true;
                    }
                }
            } else if (ev->code == ABS_MT_POSITION_X) {
                sl->raw_x = ev->value;
                if (sl->active)
                    sl->dirty = true;
            } else if (ev->code == ABS_MT_POSITION_Y) {
                sl->raw_y = ev->value;
                if (sl->active)
                    sl->dirty = true;
            }
        } else {
            /* Protocol A */
            if (d->proto_a_count >= IP_MAX_HW_SLOTS)
                return;
            if (ev->code == ABS_MT_POSITION_X || ev->code == ABS_X) {
                d->proto_a_frame[d->proto_a_count].x = ev->value;
                d->proto_a_frame[d->proto_a_count].has_pos = true;
            } else if (ev->code == ABS_MT_POSITION_Y || ev->code == ABS_Y) {
                d->proto_a_frame[d->proto_a_count].y = ev->value;
                d->proto_a_frame[d->proto_a_count].has_pos = true;
            } else if (ev->code == ABS_MT_TRACKING_ID) {
                d->proto_a_frame[d->proto_a_count].tracking_id = ev->value;
                d->proto_a_frame[d->proto_a_count].has_tid = true;
            }
        }
    }
}

void ip_decoder_recover_syn_dropped(evdev_decoder_t *d,
                                    const uint8_t *key_bits,
                                    size_t key_bits_len,
                                    ip_decoded_batch_t *out)
{
    if (!d || !key_bits || !out)
        return;

    size_t max_bits = key_bits_len * 8;
    if (max_bits > IP_MAX_KEY_BITS)
        max_bits = IP_MAX_KEY_BITS;

    for (size_t k = 0; k < max_bits; k++) {
        if (is_mouse_button((uint16_t)k) ||
            (d->cfg.kind == IP_KIND_TABLET && is_tablet_button((uint16_t)k))) {
            continue;
        }
        bool kernel_down = ((key_bits[k / 8] >> (k % 8)) & 1U) != 0;
        bool was_phys_down = (d->phys_key_down[k] != 0);
        if (kernel_down != was_phys_down) {
            d->phys_key_down[k] = kernel_down ? 1 : 0;
            ip_decoded_event_t sev;
            memset(&sev, 0, sizeof(sev));
            sev.type = IP_DEV_KEY_SYNC;
            sev.u.key_sync.code = (uint16_t)k;
            sev.u.key_sync.kernel_down = kernel_down;
            sev.u.key_sync.was_phys_down = was_phys_down;
            batch_push(out, &sev);
        }
    }
}

bool ip_decoder_recover_mt_slots(evdev_decoder_t *d,
                                 const int32_t *tracking_ids,
                                 const int32_t *xs,
                                 const int32_t *ys,
                                 size_t slot_count,
                                 ip_decoded_batch_t *out)
{
    if (!d || !out || !d->cfg.protocol_b)
        return false;

    bool emitted = false;

    /* Fail-closed fallback when EVIOCGMTSLOTS is unsupported or ioctl failed:
     * release any active touches cleanly without forging a successful resync. */
    if (!tracking_ids) {
        for (int s = 0; s < IP_MAX_HW_SLOTS; s++) {
            ip_decoder_slot_t *sl = &d->slots[s];
            sl->dirty = false;
            sl->pending_down = false;
            if (sl->active) {
                emit_touch_slot(d, s, IP_TOUCH_UP, sl->raw_x, sl->raw_y, out);
                sl->active = false;
                sl->tracking_id = -1;
                emitted = true;
            }
        }
        if (emitted) {
            ip_decoded_event_t fev;
            memset(&fev, 0, sizeof(fev));
            fev.type = IP_DEV_TOUCH_FRAME;
            batch_push(out, &fev);
        }
        return false;
    }

    size_t n = (slot_count > IP_MAX_HW_SLOTS) ? IP_MAX_HW_SLOTS : slot_count;
    for (size_t s = 0; s < n; s++) {
        ip_decoder_slot_t *sl = &d->slots[s];
        sl->dirty = false;
        sl->pending_down = false;

        int32_t k_tid = tracking_ids[s];
        int32_t k_x = xs ? xs[s] : sl->raw_x;
        int32_t k_y = ys ? ys[s] : sl->raw_y;

        if (sl->active && k_tid < 0) {
            /* Committed touch lifted during drop */
            emit_touch_slot(d, (int)s, IP_TOUCH_UP, sl->raw_x, sl->raw_y, out);
            sl->active = false;
            sl->tracking_id = -1;
            emitted = true;
        } else if (sl->active && k_tid >= 0 && k_tid != sl->tracking_id) {
            /* Same slot switched tracking_id T1 -> T2: emit UP(T1) then DOWN(T2) */
            emit_touch_slot(d, (int)s, IP_TOUCH_UP, sl->raw_x, sl->raw_y, out);
            sl->tracking_id = k_tid;
            sl->raw_x = k_x;
            sl->raw_y = k_y;
            emit_touch_slot(d, (int)s, IP_TOUCH_DOWN, sl->raw_x, sl->raw_y, out);
            emitted = true;
        } else if (sl->active && k_tid >= 0 && k_tid == sl->tracking_id) {
            /* Same touch stayed active: emit MOVE only if coordinates changed */
            if (k_x != sl->raw_x || k_y != sl->raw_y) {
                sl->raw_x = k_x;
                sl->raw_y = k_y;
                emit_touch_slot(d, (int)s, IP_TOUCH_MOVE, sl->raw_x, sl->raw_y, out);
                emitted = true;
            }
        } else if (!sl->active && k_tid >= 0) {
            /* New touch appeared during drop */
            sl->active = true;
            sl->tracking_id = k_tid;
            sl->raw_x = k_x;
            sl->raw_y = k_y;
            emit_touch_slot(d, (int)s, IP_TOUCH_DOWN, sl->raw_x, sl->raw_y, out);
            emitted = true;
        }
    }

    if (emitted) {
        ip_decoded_event_t fev;
        memset(&fev, 0, sizeof(fev));
        fev.type = IP_DEV_TOUCH_FRAME;
        batch_push(out, &fev);
    }
    return !out->overflowed;
}
