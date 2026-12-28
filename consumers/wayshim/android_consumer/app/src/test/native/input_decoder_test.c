#define _GNU_SOURCE
#include <assert.h>
#include <math.h>
#include <stdio.h>
#include <string.h>

#include "input_pipeline.h"

static void push_ev(evdev_decoder_t *d, uint16_t type, uint16_t code, int32_t value,
                    ip_decoded_batch_t *out)
{
    struct input_event ev;
    memset(&ev, 0, sizeof(ev));
    ev.type = type;
    ev.code = code;
    ev.value = value;
    ip_decoder_feed(d, &ev, out);
}

static void test_protocol_b_slot_mapping_and_overflow(void)
{
    ip_decoder_config_t cfg = {
        .kind = IP_KIND_TOUCHSCREEN,
        .protocol_b = true,
        .slot_min = 2,
        .slot_max = 19, /* N = 18 slots: raw 2..17 -> hw 0..15, raw 18..19 -> dropped */
        .abs_x_min = 0,
        .abs_x_max = 1000,
        .abs_y_min = 0,
        .abs_y_max = 2000,
    };
    evdev_decoder_t d;
    ip_decoder_init(&d, &cfg);

    ip_decoded_batch_t out;
    memset(&out, 0, sizeof(out));

    /* raw_slot = 2 -> hw_slot = 0 */
    push_ev(&d, EV_ABS, ABS_MT_SLOT, 2, &out);
    push_ev(&d, EV_ABS, ABS_MT_TRACKING_ID, 100, &out);
    push_ev(&d, EV_ABS, ABS_MT_POSITION_X, 500, &out);
    push_ev(&d, EV_ABS, ABS_MT_POSITION_Y, 1000, &out);
    /* raw_slot = 18 -> hw_slot = 16 (>= 16 -> dropped cleanly) */
    push_ev(&d, EV_ABS, ABS_MT_SLOT, 18, &out);
    push_ev(&d, EV_ABS, ABS_MT_TRACKING_ID, 101, &out);
    push_ev(&d, EV_ABS, ABS_MT_POSITION_X, 100, &out);
    push_ev(&d, EV_ABS, ABS_MT_POSITION_Y, 200, &out);
    push_ev(&d, EV_SYN, SYN_REPORT, 0, &out);

    assert(out.count == 2);
    assert(out.events[0].type == IP_DEV_TOUCH_SLOT);
    assert(out.events[0].u.touch_slot.hw_slot == 0);
    assert(out.events[0].u.touch_slot.action == IP_TOUCH_DOWN);
    assert(fabsf(out.events[0].u.touch_slot.norm_x - 0.5f) < 0.001f);
    assert(fabsf(out.events[0].u.touch_slot.norm_y - 0.5f) < 0.001f);
    assert(out.events[1].type == IP_DEV_TOUCH_FRAME);

    /* Release hw_slot 0 */
    memset(&out, 0, sizeof(out));
    push_ev(&d, EV_ABS, ABS_MT_SLOT, 2, &out);
    push_ev(&d, EV_ABS, ABS_MT_TRACKING_ID, -1, &out);
    push_ev(&d, EV_SYN, SYN_REPORT, 0, &out);
    assert(out.count == 2);
    assert(out.events[0].u.touch_slot.action == IP_TOUCH_UP);
    assert(out.events[1].type == IP_DEV_TOUCH_FRAME);
    printf("ok   test_protocol_b_slot_mapping_and_overflow\n");
}

static void test_protocol_a_matching_no_preemption_and_limit(void)
{
    ip_decoder_config_t cfg = {
        .kind = IP_KIND_TOUCHSCREEN,
        .protocol_b = false,
        .abs_x_min = 0,
        .abs_x_max = 1000,
        .abs_y_min = 0,
        .abs_y_max = 1000,
    };
    evdev_decoder_t d;
    ip_decoder_init(&d, &cfg);

    ip_decoded_batch_t out;
    memset(&out, 0, sizeof(out));

    /* Frame 1: 2 contacts without tracking IDs */
    push_ev(&d, EV_ABS, ABS_MT_POSITION_X, 100, &out);
    push_ev(&d, EV_ABS, ABS_MT_POSITION_Y, 100, &out);
    push_ev(&d, EV_SYN, SYN_MT_REPORT, 0, &out);
    push_ev(&d, EV_ABS, ABS_MT_POSITION_X, 900, &out);
    push_ev(&d, EV_ABS, ABS_MT_POSITION_Y, 900, &out);
    push_ev(&d, EV_SYN, SYN_MT_REPORT, 0, &out);
    push_ev(&d, EV_SYN, SYN_REPORT, 0, &out);
    assert(out.count == 3);
    assert(out.events[0].u.touch_slot.hw_slot == 0);
    assert(out.events[0].u.touch_slot.action == IP_TOUCH_DOWN);
    assert(out.events[1].u.touch_slot.hw_slot == 1);
    assert(out.events[1].u.touch_slot.action == IP_TOUCH_DOWN);

    /* Frame 2: first contact lifts, second moves slightly -> slot 1 preserved, slot 0 UP */
    memset(&out, 0, sizeof(out));
    push_ev(&d, EV_ABS, ABS_MT_POSITION_X, 910, &out);
    push_ev(&d, EV_ABS, ABS_MT_POSITION_Y, 905, &out);
    push_ev(&d, EV_SYN, SYN_MT_REPORT, 0, &out);
    push_ev(&d, EV_SYN, SYN_REPORT, 0, &out);
    assert(out.count == 3);
    assert(out.events[0].u.touch_slot.hw_slot == 1);
    assert(out.events[0].u.touch_slot.action == IP_TOUCH_MOVE);
    assert(out.events[1].u.touch_slot.hw_slot == 0);
    assert(out.events[1].u.touch_slot.action == IP_TOUCH_UP);

    /* Frame 3: 17 contacts -> max 16 slots allocated, 17th dropped */
    memset(&out, 0, sizeof(out));
    for (int i = 0; i < 17; i++) {
        push_ev(&d, EV_ABS, ABS_MT_POSITION_X, i * 50, &out);
        push_ev(&d, EV_ABS, ABS_MT_POSITION_Y, i * 50, &out);
        push_ev(&d, EV_SYN, SYN_MT_REPORT, 0, &out);
    }
    push_ev(&d, EV_SYN, SYN_REPORT, 0, &out);
    int active_cnt = 0;
    for (int i = 0; i < IP_MAX_HW_SLOTS; i++) {
        if (d.slots[i].active) active_cnt++;
    }
    assert(active_cnt == 16);
    printf("ok   test_protocol_a_matching_no_preemption_and_limit\n");
}

static void test_syn_dropped_physical_key_recovery(void)
{
    ip_decoder_config_t cfg = { .kind = IP_KIND_KEYBOARD_MOUSE };
    evdev_decoder_t d;
    ip_decoder_init(&d, &cfg);

    ip_decoded_batch_t out;
    memset(&out, 0, sizeof(out));

    /* Press KEY_A (30), then SYN_DROPPED discards partial KEY_B until SYN_REPORT */
    push_ev(&d, EV_KEY, KEY_A, 1, &out);
    assert(d.phys_key_down[KEY_A] == 1);
    push_ev(&d, EV_SYN, SYN_DROPPED, 0, &out);
    push_ev(&d, EV_KEY, KEY_B, 1, &out);
    assert(d.phys_key_down[KEY_B] == 0); /* Discarded while dropping_frame */
    push_ev(&d, EV_SYN, SYN_REPORT, 0, &out);
    assert(d.dropping_frame == false);

    /* EVIOCGKEY shows KEY_A released (0) and KEY_C pressed (1) */
    uint8_t key_bits[IP_MAX_KEY_BITS / 8];
    memset(key_bits, 0, sizeof(key_bits));
    key_bits[KEY_C / 8] |= (uint8_t)(1U << (KEY_C % 8));

    memset(&out, 0, sizeof(out));
    ip_decoder_recover_syn_dropped(&d, key_bits, sizeof(key_bits), &out);
    assert(out.count == 2);
    assert(out.events[0].type == IP_DEV_KEY_SYNC);
    assert(out.events[0].u.key_sync.code == KEY_A);
    assert(out.events[0].u.key_sync.was_phys_down == true);
    assert(out.events[0].u.key_sync.kernel_down == false);

    assert(out.events[1].type == IP_DEV_KEY_SYNC);
    assert(out.events[1].u.key_sync.code == KEY_C);
    assert(out.events[1].u.key_sync.was_phys_down == false);
    assert(out.events[1].u.key_sync.kernel_down == true);

    assert(d.phys_key_down[KEY_A] == 0);
    assert(d.phys_key_down[KEY_C] == 1);
    printf("ok   test_syn_dropped_physical_key_recovery\n");
}

static void test_tablet_touchpad_and_mouse_ema(void)
{
    /* Tablet */
    ip_decoder_config_t tcfg = {
        .kind = IP_KIND_TABLET,
        .abs_x_min = 0, .abs_x_max = 1000,
        .abs_y_min = 0, .abs_y_max = 1000,
        .pressure_min = 0, .pressure_max = 4096,
    };
    evdev_decoder_t td;
    ip_decoder_init(&td, &tcfg);
    ip_decoded_batch_t out;
    memset(&out, 0, sizeof(out));
    push_ev(&td, EV_KEY, BTN_TOOL_PEN, 1, &out);
    push_ev(&td, EV_KEY, BTN_TOUCH, 1, &out);
    push_ev(&td, EV_ABS, ABS_X, 250, &out);
    push_ev(&td, EV_ABS, ABS_Y, 500, &out);
    push_ev(&td, EV_ABS, ABS_PRESSURE, 2048, &out);
    push_ev(&td, EV_SYN, SYN_REPORT, 0, &out);
    assert(out.count == 1);
    assert(out.events[0].type == IP_DEV_TABLET_FRAME);
    assert(out.events[0].u.tablet.flags == 3U);
    assert(fabsf(out.events[0].u.tablet.pressure - 0.5f) < 0.001f);

    /* Touchpad clickpad + 2-finger scroll */
    ip_decoder_config_t pcfg = { .kind = IP_KIND_TOUCHPAD, .protocol_b = true, .clickpad = true };
    evdev_decoder_t pd;
    ip_decoder_init(&pd, &pcfg);
    memset(&out, 0, sizeof(out));
    push_ev(&pd, EV_KEY, BTN_LEFT, 1, &out);
    push_ev(&pd, EV_KEY, BTN_TOOL_DOUBLETAP, 1, &out);
    push_ev(&pd, EV_ABS, ABS_MT_TRACKING_ID, 1, &out);
    push_ev(&pd, EV_ABS, ABS_MT_POSITION_X, 100, &out);
    push_ev(&pd, EV_ABS, ABS_MT_POSITION_Y, 100, &out);
    push_ev(&pd, EV_SYN, SYN_REPORT, 0, &out);
    push_ev(&pd, EV_ABS, ABS_MT_POSITION_Y, 120, &out);
    push_ev(&pd, EV_SYN, SYN_REPORT, 0, &out);
    assert(out.count == 2);
    assert(out.events[0].type == IP_DEV_MOUSE_BTN);
    assert(out.events[1].type == IP_DEV_MOUSE_WHEEL);

    /* Mouse EMA */
    ip_decoder_config_t mcfg = { .kind = IP_KIND_KEYBOARD_MOUSE, .ema_enabled = true, .ema_alpha = 0.5f };
    evdev_decoder_t md;
    ip_decoder_init(&md, &mcfg);
    memset(&out, 0, sizeof(out));
    push_ev(&md, EV_REL, REL_X, 10, &out);
    push_ev(&md, EV_SYN, SYN_REPORT, 0, &out);
    push_ev(&md, EV_REL, REL_X, 20, &out);
    push_ev(&md, EV_SYN, SYN_REPORT, 0, &out);
    assert(out.count == 2);
    assert(fabsf(out.events[0].u.mouse_rel.dx - 10.0f) < 0.001f);
    assert(fabsf(out.events[1].u.mouse_rel.dx - 15.0f) < 0.001f);
    printf("ok   test_tablet_touchpad_and_mouse_ema\n");
}

static void test_m01_protocol_b_syn_dropped_clears_partial_dirty_and_pending_down(void)
{
    ip_decoder_config_t cfg = {
        .kind = IP_KIND_TOUCHSCREEN,
        .protocol_b = true,
        .slot_min = 0,
        .slot_max = 15,
        .abs_x_min = 0, .abs_x_max = 1000,
        .abs_y_min = 0, .abs_y_max = 1000,
    };
    evdev_decoder_t d;
    ip_decoder_init(&d, &cfg);

    ip_decoded_batch_t out;
    memset(&out, 0, sizeof(out));

    /* Committed Frame 1: slot 0 DOWN, slot 1 DOWN */
    push_ev(&d, EV_ABS, ABS_MT_SLOT, 0, &out);
    push_ev(&d, EV_ABS, ABS_MT_TRACKING_ID, 10, &out);
    push_ev(&d, EV_ABS, ABS_MT_POSITION_X, 100, &out);
    push_ev(&d, EV_ABS, ABS_MT_POSITION_Y, 100, &out);
    push_ev(&d, EV_ABS, ABS_MT_SLOT, 1, &out);
    push_ev(&d, EV_ABS, ABS_MT_TRACKING_ID, 11, &out);
    push_ev(&d, EV_ABS, ABS_MT_POSITION_X, 500, &out);
    push_ev(&d, EV_ABS, ABS_MT_POSITION_Y, 500, &out);
    push_ev(&d, EV_SYN, SYN_REPORT, 0, &out);
    assert(out.count == 3); /* slot 0 DOWN, slot 1 DOWN, TOUCH_FRAME */

    /* Partial Frame 2 interrupted by SYN_DROPPED:
     * - slot 0 gets dirty MOVE
     * - slot 2 gets uncommitted pending_down
     * - then SYN_DROPPED arrives before SYN_REPORT! */
    memset(&out, 0, sizeof(out));
    push_ev(&d, EV_ABS, ABS_MT_SLOT, 0, &out);
    push_ev(&d, EV_ABS, ABS_MT_POSITION_X, 200, &out);
    push_ev(&d, EV_ABS, ABS_MT_SLOT, 2, &out);
    push_ev(&d, EV_ABS, ABS_MT_TRACKING_ID, 12, &out);
    push_ev(&d, EV_ABS, ABS_MT_POSITION_X, 800, &out);
    push_ev(&d, EV_SYN, SYN_DROPPED, 0, &out);

    /* Partial state must be cleared immediately */
    assert(d.slots[0].dirty == false);
    assert(d.slots[2].dirty == false);
    assert(d.slots[2].pending_down == false);
    assert(d.slots[2].active == false);

    /* End of drop window SYN_REPORT must NOT flush old dirty or pending_down */
    push_ev(&d, EV_SYN, SYN_REPORT, 0, &out);
    assert(out.count == 0);
    assert(d.dropping_frame == false);

    /* Empty post-recovery SYN_REPORT must still emit nothing */
    push_ev(&d, EV_SYN, SYN_REPORT, 0, &out);
    assert(out.count == 0);

    /* Normal post-recovery Protocol B multi-touch MOVE & UP still work */
    push_ev(&d, EV_ABS, ABS_MT_SLOT, 1, &out);
    push_ev(&d, EV_ABS, ABS_MT_POSITION_X, 600, &out);
    push_ev(&d, EV_ABS, ABS_MT_SLOT, 0, &out);
    push_ev(&d, EV_ABS, ABS_MT_TRACKING_ID, -1, &out);
    push_ev(&d, EV_SYN, SYN_REPORT, 0, &out);
    assert(out.count == 3); /* slot 0 UP, slot 1 MOVE, TOUCH_FRAME */
    assert(out.events[0].u.touch_slot.hw_slot == 0);
    assert(out.events[0].u.touch_slot.action == IP_TOUCH_UP);
    assert(out.events[1].u.touch_slot.hw_slot == 1);
    assert(out.events[1].u.touch_slot.action == IP_TOUCH_MOVE);
    assert(out.events[2].type == IP_DEV_TOUCH_FRAME);
    printf("ok   test_m01_protocol_b_syn_dropped_clears_partial_dirty_and_pending_down\n");
}

static void test_l01_touchpad_doubletap_release_falls_back(void)
{
    ip_decoder_config_t pcfg = { .kind = IP_KIND_TOUCHPAD, .protocol_b = true, .clickpad = true };
    evdev_decoder_t pd;
    ip_decoder_init(&pd, &pcfg);
    ip_decoded_batch_t out;
    memset(&out, 0, sizeof(out));

    /* 2-finger scroll active */
    push_ev(&pd, EV_KEY, BTN_TOOL_DOUBLETAP, 1, &out);
    push_ev(&pd, EV_ABS, ABS_MT_TRACKING_ID, 1, &out);
    push_ev(&pd, EV_ABS, ABS_MT_POSITION_X, 100, &out);
    push_ev(&pd, EV_ABS, ABS_MT_POSITION_Y, 100, &out);
    push_ev(&pd, EV_SYN, SYN_REPORT, 0, &out);
    assert(pd.tp_fingers == 2);

    /* Lift 2nd finger while 1st finger remains active on slot 0 -> tp_fingers falls back to 1 */
    push_ev(&pd, EV_KEY, BTN_TOOL_DOUBLETAP, 0, &out);
    assert(pd.tp_fingers == 1);

    /* Subsequent motion emits MOUSE_REL (1-finger), NOT MOUSE_WHEEL (2-finger) */
    memset(&out, 0, sizeof(out));
    push_ev(&pd, EV_ABS, ABS_MT_POSITION_X, 120, &out);
    push_ev(&pd, EV_ABS, ABS_MT_POSITION_Y, 120, &out);
    push_ev(&pd, EV_SYN, SYN_REPORT, 0, &out);
    assert(out.count == 1);
    assert(out.events[0].type == IP_DEV_MOUSE_REL);

    /* Lift last finger and release DOUBLETAP again -> tp_fingers == 0 */
    push_ev(&pd, EV_ABS, ABS_MT_TRACKING_ID, -1, &out);
    push_ev(&pd, EV_KEY, BTN_TOOL_DOUBLETAP, 0, &out);
    assert(pd.tp_fingers == 0);
    printf("ok   test_l01_touchpad_doubletap_release_falls_back\n");
}

static void test_m01_mt_slots_resync_up_down_switch_unchanged_and_failure(void)
{
    ip_decoder_config_t cfg = {
        .kind = IP_KIND_TOUCHSCREEN,
        .protocol_b = true,
        .slot_min = 0,
        .slot_max = 15,
        .abs_x_min = 0, .abs_x_max = 1000,
        .abs_y_min = 0, .abs_y_max = 1000,
    };
    evdev_decoder_t d;
    ip_decoder_init(&d, &cfg);
    ip_decoded_batch_t out;
    memset(&out, 0, sizeof(out));

    /* Committed Frame 1: slot 0 (tid=10), slot 1 (tid=11), slot 2 (tid=12) */
    push_ev(&d, EV_ABS, ABS_MT_SLOT, 0, &out);
    push_ev(&d, EV_ABS, ABS_MT_TRACKING_ID, 10, &out);
    push_ev(&d, EV_ABS, ABS_MT_POSITION_X, 100, &out);
    push_ev(&d, EV_ABS, ABS_MT_POSITION_Y, 100, &out);
    push_ev(&d, EV_ABS, ABS_MT_SLOT, 1, &out);
    push_ev(&d, EV_ABS, ABS_MT_TRACKING_ID, 11, &out);
    push_ev(&d, EV_ABS, ABS_MT_POSITION_X, 200, &out);
    push_ev(&d, EV_ABS, ABS_MT_POSITION_Y, 200, &out);
    push_ev(&d, EV_ABS, ABS_MT_SLOT, 2, &out);
    push_ev(&d, EV_ABS, ABS_MT_TRACKING_ID, 12, &out);
    push_ev(&d, EV_ABS, ABS_MT_POSITION_X, 300, &out);
    push_ev(&d, EV_ABS, ABS_MT_POSITION_Y, 300, &out);
    push_ev(&d, EV_SYN, SYN_REPORT, 0, &out);
    assert(out.count == 4);

    /* Kernel EVIOCGMTSLOTS snapshot after SYN_DROPPED:
     * - slot 0: unchanged (tid=10, x=100, y=100)
     * - slot 1: lifted (tid=-1)
     * - slot 2: switched T1=12 -> T2=22 (x=350, y=350)
     * - slot 3: new touch (tid=13, x=400, y=400) */
    int32_t tids[4] = { 10, -1, 22, 13 };
    int32_t xs[4]   = { 100, 0, 350, 400 };
    int32_t ys[4]   = { 100, 0, 350, 400 };
    memset(&out, 0, sizeof(out));
    assert(ip_decoder_recover_mt_slots(&d, tids, xs, ys, 4, &out) == true);

    /* Expected: slot 1 UP, slot 2 UP (T1) -> slot 2 DOWN (T2), slot 3 DOWN, TOUCH_FRAME */
    assert(out.count == 5);
    assert(out.events[0].u.touch_slot.hw_slot == 1 && out.events[0].u.touch_slot.action == IP_TOUCH_UP);
    assert(out.events[1].u.touch_slot.hw_slot == 2 && out.events[1].u.touch_slot.action == IP_TOUCH_UP);
    assert(out.events[2].u.touch_slot.hw_slot == 2 && out.events[2].u.touch_slot.action == IP_TOUCH_DOWN);
    assert(out.events[3].u.touch_slot.hw_slot == 3 && out.events[3].u.touch_slot.action == IP_TOUCH_DOWN);
    assert(out.events[4].type == IP_DEV_TOUCH_FRAME);
    assert(d.slots[0].active && d.slots[0].tracking_id == 10);
    assert(!d.slots[1].active);
    assert(d.slots[2].active && d.slots[2].tracking_id == 22);
    assert(d.slots[3].active && d.slots[3].tracking_id == 13);

    /* EVIOCGMTSLOTS unsupported / failed (tracking_ids == NULL): returns false & fail-closed UPs */
    memset(&out, 0, sizeof(out));
    assert(ip_decoder_recover_mt_slots(&d, NULL, NULL, NULL, 4, &out) == false);
    assert(out.count == 4); /* slot 0 UP, slot 2 UP, slot 3 UP, TOUCH_FRAME */
    assert(out.events[0].u.touch_slot.action == IP_TOUCH_UP);
    assert(out.events[1].u.touch_slot.action == IP_TOUCH_UP);
    assert(out.events[2].u.touch_slot.action == IP_TOUCH_UP);
    assert(out.events[3].type == IP_DEV_TOUCH_FRAME);
    assert(!d.slots[0].active && !d.slots[2].active && !d.slots[3].active);
    printf("ok   test_m01_mt_slots_resync_up_down_switch_unchanged_and_failure\n");
}

static void test_m01_6_full_key_and_16_mt_slot_recovery_no_overflow(void)
{
    ip_decoder_config_t cfg = {
        .kind = IP_KIND_TOUCHSCREEN,
        .protocol_b = true,
        .slot_min = 0,
        .slot_max = IP_MAX_HW_SLOTS - 1,
        .abs_x_min = 0, .abs_x_max = 1000,
        .abs_y_min = 0, .abs_y_max = 1000,
    };
    evdev_decoder_t d;
    ip_decoder_init(&d, &cfg);

    ip_decoded_batch_t out;
    memset(&out, 0, sizeof(out));

    /* Establish all 16 slots active with tracking_id = 1..16 */
    for (int s = 0; s < IP_MAX_HW_SLOTS; s++) {
        push_ev(&d, EV_ABS, ABS_MT_SLOT, s, &out);
        push_ev(&d, EV_ABS, ABS_MT_TRACKING_ID, s + 1, &out);
        push_ev(&d, EV_ABS, ABS_MT_POSITION_X, 100 + s, &out);
        push_ev(&d, EV_ABS, ABS_MT_POSITION_Y, 200 + s, &out);
    }
    push_ev(&d, EV_SYN, SYN_REPORT, 0, &out);
    assert(out.count == IP_MAX_HW_SLOTS + 1);

    /* Worst-case combined SYN_DROPPED: all 768 key bits set + all 16 slots switch T1 -> T2 */
    uint8_t key_bits[IP_MAX_KEY_BITS / 8];
    memset(key_bits, 0xFF, sizeof(key_bits));
    int32_t tids[IP_MAX_HW_SLOTS];
    int32_t xs[IP_MAX_HW_SLOTS];
    int32_t ys[IP_MAX_HW_SLOTS];
    for (int s = 0; s < IP_MAX_HW_SLOTS; s++) {
        tids[s] = 100 + s;
        xs[s] = 500 + s;
        ys[s] = 600 + s;
    }

    memset(&out, 0, sizeof(out));
    ip_decoder_recover_syn_dropped(&d, key_bits, sizeof(key_bits), &out);
    assert(ip_decoder_recover_mt_slots(&d, tids, xs, ys, IP_MAX_HW_SLOTS, &out) == true);
    assert(out.overflowed == false);
    /* 768 - 8 mouse buttons = 760 key syncs + 32 UP/DOWN + 1 TOUCH_FRAME = 793 */
    assert(out.count == 793);
    assert(out.events[out.count - 1].type == IP_DEV_TOUCH_FRAME);

    /* Pre-filled batch overflow: must set overflowed=true and return false (never claim success) */
    memset(&out, 0, sizeof(out));
    out.count = IP_MAX_BATCH_EVENTS - 2;
    for (int s = 0; s < IP_MAX_HW_SLOTS; s++)
        tids[s] = -1;
    assert(ip_decoder_recover_mt_slots(&d, tids, xs, ys, IP_MAX_HW_SLOTS, &out) == false);
    assert(out.overflowed == true);
    printf("ok   test_m01_6_full_key_and_16_mt_slot_recovery_no_overflow\n");
}

int main(void)
{
    test_protocol_b_slot_mapping_and_overflow();
    test_protocol_a_matching_no_preemption_and_limit();
    test_syn_dropped_physical_key_recovery();
    test_tablet_touchpad_and_mouse_ema();
    test_m01_protocol_b_syn_dropped_clears_partial_dirty_and_pending_down();
    test_l01_touchpad_doubletap_release_falls_back();
    test_m01_mt_slots_resync_up_down_switch_unchanged_and_failure();
    test_m01_6_full_key_and_16_mt_slot_recovery_no_overflow();
    return 0;
}
