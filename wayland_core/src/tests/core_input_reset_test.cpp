#include "wayland_core.h"

#include "pointer-constraints-unstable-v1-client-protocol.h"
#include "tablet-unstable-v2-client-protocol.h"
#include "xdg-shell-client-protocol.h"

#include <wayland-client.h>

#include <atomic>
#include <chrono>
#include <condition_variable>
#include <cstdint>
#include <cstdio>
#include <cstring>
#include <mutex>
#include <poll.h>
#include <string>
#include <sys/socket.h>
#include <thread>
#include <unistd.h>
#include <vector>

namespace {

struct KeyEventRecord {
    uint32_t key{0};
    uint32_t state{0};
};

struct ClientState {
    wl_display* display{nullptr};
    wl_compositor* compositor{nullptr};
    xdg_wm_base* wm_base{nullptr};
    wl_seat* seat{nullptr};
    wl_keyboard* keyboard{nullptr};
    wl_pointer* pointer{nullptr};
    wl_touch* touch{nullptr};
    zwp_tablet_manager_v2* tablet_mgr{nullptr};
    zwp_tablet_seat_v2* tablet_seat{nullptr};
    zwp_tablet_v2* tablet{nullptr};
    zwp_tablet_tool_v2* pen_tool{nullptr};
    zwp_tablet_tool_v2* eraser_tool{nullptr};
    zwp_pointer_constraints_v1* constraints{nullptr};
    zwp_locked_pointer_v1* locked_pointer{nullptr};
    zwp_confined_pointer_v1* confined_pointer{nullptr};

    wl_surface* surface{nullptr};
    xdg_surface* xdg_surf{nullptr};
    xdg_toplevel* toplevel{nullptr};

    bool configured{false};
    uint32_t last_configure_serial{0};

    std::vector<KeyEventRecord> key_events{};
    uint32_t mods_depressed{0};
    uint32_t mods_locked{0};

    std::vector<std::pair<uint32_t, uint32_t>> button_events{};
    int pointer_motion_count{0};

    int touch_down_count{0};
    int touch_up_count{0};
    int touch_motion_count{0};
    int touch_cancel_count{0};

    std::vector<std::string> tablet_events{};
    int locked_count{0};
    int unlocked_count{0};
    int confined_count{0};
    int unconfined_count{0};
};

struct CoreHostState {
    std::mutex mtx{};
    std::condition_variable cv{};
    bool connected{false};
    bool disconnected{false};
    std::vector<bool> constraint_callbacks{};
};

void on_core_connected(void* userdata, uint64_t /*session_id*/) noexcept {
    auto* st = static_cast<CoreHostState*>(userdata);
    if (st == nullptr) {
        return;
    }
    std::lock_guard<std::mutex> lock(st->mtx);
    st->connected = true;
    st->cv.notify_all();
}

void on_core_disconnected(void* userdata, uint64_t /*session_id*/,
                          wc_disconnect_reason_t /*reason*/) noexcept {
    auto* st = static_cast<CoreHostState*>(userdata);
    if (st == nullptr) {
        return;
    }
    std::lock_guard<std::mutex> lock(st->mtx);
    st->disconnected = true;
    st->cv.notify_all();
}

void on_core_constraint(void* userdata, bool active) noexcept {
    auto* st = static_cast<CoreHostState*>(userdata);
    if (st == nullptr) {
        return;
    }
    std::lock_guard<std::mutex> lock(st->mtx);
    st->constraint_callbacks.push_back(active);
    st->cv.notify_all();
}

void pump_client(ClientState* cs, int timeout_ms = 50) noexcept {
    if (cs == nullptr || cs->display == nullptr) {
        return;
    }
    wl_display_flush(cs->display);
    while (wl_display_prepare_read(cs->display) != 0) {
        wl_display_dispatch_pending(cs->display);
    }
    struct pollfd pfd{};
    pfd.fd = wl_display_get_fd(cs->display);
    pfd.events = POLLIN;
    if (::poll(&pfd, 1, timeout_ms) > 0) {
        wl_display_read_events(cs->display);
    } else {
        wl_display_cancel_read(cs->display);
    }
    wl_display_dispatch_pending(cs->display);
}

template <typename Pred>
void pump_until(ClientState* cs, const Pred& pred, int max_iters = 40) noexcept {
    for (int i = 0; i < max_iters; ++i) {
        if (pred()) {
            return;
        }
        pump_client(cs, 25);
    }
}

/* ---- Wayland client listeners ---- */

void kbd_keymap(void*, wl_keyboard*, uint32_t, int32_t fd, uint32_t) noexcept {
    if (fd >= 0) {
        ::close(fd);
    }
}
void kbd_enter(void*, wl_keyboard*, uint32_t, wl_surface*, wl_array*) noexcept {}
void kbd_leave(void*, wl_keyboard*, uint32_t, wl_surface*) noexcept {}
void kbd_key(void* data, wl_keyboard*, uint32_t, uint32_t, uint32_t key, uint32_t state) noexcept {
    auto* cs = static_cast<ClientState*>(data);
    cs->key_events.push_back({key, state});
}
void kbd_modifiers(void* data, wl_keyboard*, uint32_t, uint32_t depressed,
                   uint32_t, uint32_t locked, uint32_t) noexcept {
    auto* cs = static_cast<ClientState*>(data);
    cs->mods_depressed = depressed;
    cs->mods_locked = locked;
}
void kbd_repeat_info(void*, wl_keyboard*, int32_t, int32_t) noexcept {}

const wl_keyboard_listener kKbdListener = {
    kbd_keymap, kbd_enter, kbd_leave, kbd_key, kbd_modifiers, kbd_repeat_info
};

void ptr_enter(void*, wl_pointer*, uint32_t, wl_surface*, wl_fixed_t, wl_fixed_t) noexcept {}
void ptr_leave(void*, wl_pointer*, uint32_t, wl_surface*) noexcept {}
void ptr_motion(void* data, wl_pointer*, uint32_t, wl_fixed_t, wl_fixed_t) noexcept {
    static_cast<ClientState*>(data)->pointer_motion_count++;
}
void ptr_button(void* data, wl_pointer*, uint32_t, uint32_t, uint32_t btn, uint32_t state) noexcept {
    static_cast<ClientState*>(data)->button_events.emplace_back(btn, state);
}
void ptr_axis(void*, wl_pointer*, uint32_t, uint32_t, wl_fixed_t) noexcept {}
void ptr_frame(void*, wl_pointer*) noexcept {}
void ptr_axis_source(void*, wl_pointer*, uint32_t) noexcept {}
void ptr_axis_stop(void*, wl_pointer*, uint32_t, uint32_t) noexcept {}
void ptr_axis_discrete(void*, wl_pointer*, uint32_t, int32_t) noexcept {}

const wl_pointer_listener kPtrListener = {
    ptr_enter, ptr_leave, ptr_motion, ptr_button, ptr_axis,
    ptr_frame, ptr_axis_source, ptr_axis_stop, ptr_axis_discrete,
    nullptr, nullptr
};

void touch_down(void* data, wl_touch*, uint32_t, uint32_t, wl_surface*,
                int32_t, wl_fixed_t, wl_fixed_t) noexcept {
    static_cast<ClientState*>(data)->touch_down_count++;
}
void touch_up(void* data, wl_touch*, uint32_t, uint32_t, int32_t) noexcept {
    static_cast<ClientState*>(data)->touch_up_count++;
}
void touch_motion(void* data, wl_touch*, uint32_t, int32_t, wl_fixed_t, wl_fixed_t) noexcept {
    static_cast<ClientState*>(data)->touch_motion_count++;
}
void touch_frame(void*, wl_touch*) noexcept {}
void touch_cancel(void* data, wl_touch*) noexcept {
    static_cast<ClientState*>(data)->touch_cancel_count++;
}
void touch_shape(void*, wl_touch*, int32_t, wl_fixed_t, wl_fixed_t) noexcept {}
void touch_orientation(void*, wl_touch*, int32_t, wl_fixed_t) noexcept {}

const wl_touch_listener kTouchListener = {
    touch_down, touch_up, touch_motion, touch_frame, touch_cancel,
    touch_shape, touch_orientation
};

void seat_capabilities(void* data, wl_seat* seat, uint32_t caps) noexcept {
    auto* cs = static_cast<ClientState*>(data);
    if ((caps & WL_SEAT_CAPABILITY_KEYBOARD) != 0U && cs->keyboard == nullptr) {
        cs->keyboard = wl_seat_get_keyboard(seat);
        wl_keyboard_add_listener(cs->keyboard, &kKbdListener, cs);
    }
    if ((caps & WL_SEAT_CAPABILITY_POINTER) != 0U && cs->pointer == nullptr) {
        cs->pointer = wl_seat_get_pointer(seat);
        wl_pointer_add_listener(cs->pointer, &kPtrListener, cs);
    }
    if ((caps & WL_SEAT_CAPABILITY_TOUCH) != 0U && cs->touch == nullptr) {
        cs->touch = wl_seat_get_touch(seat);
        wl_touch_add_listener(cs->touch, &kTouchListener, cs);
    }
}
void seat_name(void*, wl_seat*, const char*) noexcept {}

const wl_seat_listener kSeatListener = {seat_capabilities, seat_name};

void tool_type(void*, zwp_tablet_tool_v2*, uint32_t) noexcept {}
void tool_hw_serial(void*, zwp_tablet_tool_v2*, uint32_t, uint32_t) noexcept {}
void tool_hw_id_wacom(void*, zwp_tablet_tool_v2*, uint32_t, uint32_t) noexcept {}
void tool_cap(void*, zwp_tablet_tool_v2*, uint32_t) noexcept {}
void tool_done(void*, zwp_tablet_tool_v2*) noexcept {}
void tool_removed(void*, zwp_tablet_tool_v2*) noexcept {}
void tool_prox_in(void* data, zwp_tablet_tool_v2*, uint32_t, zwp_tablet_v2*, wl_surface*) noexcept {
    static_cast<ClientState*>(data)->tablet_events.emplace_back("prox_in");
}
void tool_prox_out(void* data, zwp_tablet_tool_v2*) noexcept {
    static_cast<ClientState*>(data)->tablet_events.emplace_back("prox_out");
}
void tool_down(void* data, zwp_tablet_tool_v2*, uint32_t) noexcept {
    static_cast<ClientState*>(data)->tablet_events.emplace_back("down");
}
void tool_up(void* data, zwp_tablet_tool_v2*) noexcept {
    static_cast<ClientState*>(data)->tablet_events.emplace_back("up");
}
void tool_motion(void*, zwp_tablet_tool_v2*, wl_fixed_t, wl_fixed_t) noexcept {}
void tool_pressure(void*, zwp_tablet_tool_v2*, uint32_t) noexcept {}
void tool_distance(void*, zwp_tablet_tool_v2*, uint32_t) noexcept {}
void tool_tilt(void*, zwp_tablet_tool_v2*, wl_fixed_t, wl_fixed_t) noexcept {}
void tool_rot(void*, zwp_tablet_tool_v2*, wl_fixed_t) noexcept {}
void tool_slider(void*, zwp_tablet_tool_v2*, int32_t) noexcept {}
void tool_wheel(void*, zwp_tablet_tool_v2*, wl_fixed_t, int32_t) noexcept {}
void tool_button(void* data, zwp_tablet_tool_v2*, uint32_t, uint32_t, uint32_t state) noexcept {
    auto* cs = static_cast<ClientState*>(data);
    cs->tablet_events.emplace_back(
        state == ZWP_TABLET_TOOL_V2_BUTTON_STATE_PRESSED ? "btn_down" : "btn_up");
}
void tool_frame(void* data, zwp_tablet_tool_v2*, uint32_t) noexcept {
    static_cast<ClientState*>(data)->tablet_events.emplace_back("frame");
}

const zwp_tablet_tool_v2_listener kToolListener = {
    tool_type, tool_hw_serial, tool_hw_id_wacom, tool_cap, tool_done, tool_removed,
    tool_prox_in, tool_prox_out, tool_down, tool_up, tool_motion, tool_pressure,
    tool_distance, tool_tilt, tool_rot, tool_slider, tool_wheel, tool_button, tool_frame
};

void tablet_seat_added(void* data, zwp_tablet_seat_v2*, zwp_tablet_v2* tab) noexcept {
    auto* cs = static_cast<ClientState*>(data);
    if (cs->tablet == nullptr) {
        cs->tablet = tab;
    } else if (tab != nullptr) {
        zwp_tablet_v2_destroy(tab);
    }
}
void tablet_seat_tool_added(void* data, zwp_tablet_seat_v2*, zwp_tablet_tool_v2* tool) noexcept {
    auto* cs = static_cast<ClientState*>(data);
    if (cs->pen_tool == nullptr) {
        cs->pen_tool = tool;
        zwp_tablet_tool_v2_add_listener(tool, &kToolListener, cs);
    } else if (cs->eraser_tool == nullptr) {
        cs->eraser_tool = tool;
    } else if (tool != nullptr) {
        zwp_tablet_tool_v2_destroy(tool);
    }
}
void tablet_seat_pad_added(void*, zwp_tablet_seat_v2*, zwp_tablet_pad_v2*) noexcept {}

const zwp_tablet_seat_v2_listener kTabletSeatListener = {
    tablet_seat_added, tablet_seat_tool_added, tablet_seat_pad_added
};

void locked_ptr_locked(void* data, zwp_locked_pointer_v1*) noexcept {
    static_cast<ClientState*>(data)->locked_count++;
}
void locked_ptr_unlocked(void* data, zwp_locked_pointer_v1*) noexcept {
    static_cast<ClientState*>(data)->unlocked_count++;
}
const zwp_locked_pointer_v1_listener kLockedPtrListener = {
    locked_ptr_locked, locked_ptr_unlocked
};

void confined_ptr_confined(void* data, zwp_confined_pointer_v1*) noexcept {
    static_cast<ClientState*>(data)->confined_count++;
}
void confined_ptr_unconfined(void* data, zwp_confined_pointer_v1*) noexcept {
    static_cast<ClientState*>(data)->unconfined_count++;
}
const zwp_confined_pointer_v1_listener kConfinedPtrListener = {
    confined_ptr_confined, confined_ptr_unconfined
};

void xdg_wm_ping(void*, xdg_wm_base* wm, uint32_t serial) noexcept {
    xdg_wm_base_pong(wm, serial);
}
const xdg_wm_base_listener kWmBaseListener = {xdg_wm_ping};

void xdg_surf_configure(void* data, xdg_surface* xs, uint32_t serial) noexcept {
    auto* cs = static_cast<ClientState*>(data);
    cs->last_configure_serial = serial;
    cs->configured = true;
    xdg_surface_ack_configure(xs, serial);
    wl_surface_commit(cs->surface);
}
const xdg_surface_listener kXdgSurfListener = {xdg_surf_configure};

void toplevel_configure(void*, xdg_toplevel*, int32_t, int32_t, wl_array*) noexcept {}
void toplevel_close(void*, xdg_toplevel*) noexcept {}
void toplevel_configure_bounds(void*, xdg_toplevel*, int32_t, int32_t) noexcept {}
void toplevel_wm_caps(void*, xdg_toplevel*, wl_array*) noexcept {}
const xdg_toplevel_listener kToplevelListener = {
    toplevel_configure, toplevel_close, toplevel_configure_bounds, toplevel_wm_caps
};

void registry_global(void* data, wl_registry* reg, uint32_t name,
                     const char* iface, uint32_t ver) noexcept {
    auto* cs = static_cast<ClientState*>(data);
    if (std::strcmp(iface, wl_compositor_interface.name) == 0) {
        cs->compositor = static_cast<wl_compositor*>(
            wl_registry_bind(reg, name, &wl_compositor_interface, ver < 4U ? ver : 4U));
    } else if (std::strcmp(iface, xdg_wm_base_interface.name) == 0) {
        cs->wm_base = static_cast<xdg_wm_base*>(
            wl_registry_bind(reg, name, &xdg_wm_base_interface, ver < 2U ? ver : 2U));
        xdg_wm_base_add_listener(cs->wm_base, &kWmBaseListener, cs);
    } else if (std::strcmp(iface, wl_seat_interface.name) == 0) {
        cs->seat = static_cast<wl_seat*>(
            wl_registry_bind(reg, name, &wl_seat_interface, ver < 5U ? ver : 5U));
        wl_seat_add_listener(cs->seat, &kSeatListener, cs);
    } else if (std::strcmp(iface, zwp_tablet_manager_v2_interface.name) == 0) {
        cs->tablet_mgr = static_cast<zwp_tablet_manager_v2*>(
            wl_registry_bind(reg, name, &zwp_tablet_manager_v2_interface, 1U));
    } else if (std::strcmp(iface, zwp_pointer_constraints_v1_interface.name) == 0) {
        cs->constraints = static_cast<zwp_pointer_constraints_v1*>(
            wl_registry_bind(reg, name, &zwp_pointer_constraints_v1_interface, 1U));
    }
}
void registry_global_remove(void*, wl_registry*, uint32_t) noexcept {}
const wl_registry_listener kRegistryListener = {registry_global, registry_global_remove};

struct TestHarness {
    CoreHostState host{};
    wc_core_t* core{nullptr};
    ClientState client{};
    wl_registry* registry{nullptr};

    bool setup() noexcept {
        wc_config_t cfg{};
        cfg.initial_listen_fd = -1;
        cfg.width_px = 1280U;
        cfg.height_px = 720U;
        cfg.refresh_mhz = 60000U;
        cfg.physical_width_mm = 200;
        cfg.physical_height_mm = 120;
        cfg.callbacks.on_client_connected = on_core_connected;
        cfg.callbacks.on_client_disconnected = on_core_disconnected;
        cfg.callbacks.on_pointer_constraint = on_core_constraint;
        cfg.userdata = &host;

        core = wc_create(&cfg);
        if (core == nullptr || wc_start(core) != WC_OK) {
            return false;
        }
        int sv[2]{-1, -1};
        if (::socketpair(AF_UNIX, SOCK_STREAM | SOCK_CLOEXEC, 0, sv) != 0) {
            return false;
        }
        if (wc_adopt_client_fd(core, sv[0]) != WC_OK) {
            ::close(sv[0]);
            ::close(sv[1]);
            return false;
        }
        client.display = wl_display_connect_to_fd(sv[1]);
        if (client.display == nullptr) {
            ::close(sv[1]);
            return false;
        }
        registry = wl_display_get_registry(client.display);
        wl_registry_add_listener(registry, &kRegistryListener, &client);
        pump_until(&client, [&]() {
            return client.compositor != nullptr && client.wm_base != nullptr &&
                   client.seat != nullptr && client.keyboard != nullptr &&
                   client.pointer != nullptr && client.touch != nullptr &&
                   client.tablet_mgr != nullptr && client.constraints != nullptr;
        });
        if (client.compositor == nullptr || client.wm_base == nullptr ||
            client.seat == nullptr || client.tablet_mgr == nullptr ||
            client.constraints == nullptr) {
            return false;
        }
        client.tablet_seat = zwp_tablet_manager_v2_get_tablet_seat(
            client.tablet_mgr, client.seat);
        zwp_tablet_seat_v2_add_listener(
            client.tablet_seat, &kTabletSeatListener, &client);

        client.surface = wl_compositor_create_surface(client.compositor);
        client.xdg_surf = xdg_wm_base_get_xdg_surface(client.wm_base, client.surface);
        xdg_surface_add_listener(client.xdg_surf, &kXdgSurfListener, &client);
        client.toplevel = xdg_surface_get_toplevel(client.xdg_surf);
        xdg_toplevel_add_listener(client.toplevel, &kToplevelListener, &client);
        wl_surface_commit(client.surface);

        pump_until(&client, [&]() {
            return client.configured && client.pen_tool != nullptr;
        });
        return client.configured && client.pen_tool != nullptr;
    }

    void teardown() noexcept {
        if (client.locked_pointer != nullptr) {
            zwp_locked_pointer_v1_destroy(client.locked_pointer);
        }
        if (client.confined_pointer != nullptr) {
            zwp_confined_pointer_v1_destroy(client.confined_pointer);
        }
        if (client.pen_tool != nullptr) {
            zwp_tablet_tool_v2_destroy(client.pen_tool);
        }
        if (client.eraser_tool != nullptr) {
            zwp_tablet_tool_v2_destroy(client.eraser_tool);
        }
        if (client.tablet != nullptr) {
            zwp_tablet_v2_destroy(client.tablet);
        }
        if (client.tablet_seat != nullptr) {
            zwp_tablet_seat_v2_destroy(client.tablet_seat);
        }
        if (client.tablet_mgr != nullptr) {
            zwp_tablet_manager_v2_destroy(client.tablet_mgr);
        }
        if (client.constraints != nullptr) {
            zwp_pointer_constraints_v1_destroy(client.constraints);
        }
        if (client.toplevel != nullptr) {
            xdg_toplevel_destroy(client.toplevel);
        }
        if (client.xdg_surf != nullptr) {
            xdg_surface_destroy(client.xdg_surf);
        }
        if (client.surface != nullptr) {
            wl_surface_destroy(client.surface);
        }
        if (client.keyboard != nullptr) {
            wl_keyboard_destroy(client.keyboard);
        }
        if (client.pointer != nullptr) {
            wl_pointer_destroy(client.pointer);
        }
        if (client.touch != nullptr) {
            wl_touch_destroy(client.touch);
        }
        if (client.seat != nullptr) {
            wl_seat_release(client.seat);
        }
        if (client.wm_base != nullptr) {
            xdg_wm_base_destroy(client.wm_base);
        }
        if (client.compositor != nullptr) {
            wl_compositor_destroy(client.compositor);
        }
        if (registry != nullptr) {
            wl_registry_destroy(registry);
        }
        if (client.display != nullptr) {
            wl_display_disconnect(client.display);
        }
        if (core != nullptr) {
            wc_destroy(core);
        }
    }
};

bool test_ordered_reset_and_idempotency() noexcept {
    TestHarness h{};
    if (!h.setup()) {
        std::fprintf(stderr, "test_ordered_reset_and_idempotency: setup failed\n");
        h.teardown();
        return false;
    }

    wc_input_event_t ev{};
    ev.type = WC_INPUT_KEY;
    ev.time_msec = 1U;
    ev.u.key.code = 58; /* CapsLock */
    ev.u.key.value = 1;
    (void)wc_post_input(h.core, &ev);
    ev.u.key.value = 0;
    (void)wc_post_input(h.core, &ev);

    ev.u.key.code = 42; /* LeftShift */
    ev.u.key.value = 1;
    (void)wc_post_input(h.core, &ev);

    ev.u.key.code = 30; /* KEY_A */
    ev.u.key.value = 1;
    (void)wc_post_input(h.core, &ev);

    /* Reset must execute strictly after KEY_A down and before KEY_B down */
    (void)wc_reset_input_state(h.core);

    ev.u.key.code = 48; /* KEY_B */
    ev.u.key.value = 1;
    (void)wc_post_input(h.core, &ev);

    pump_until(&h.client, [&]() {
        for (const auto& r : h.client.key_events) {
            if (r.key == 48U && r.state == WL_KEYBOARD_KEY_STATE_PRESSED) {
                return true;
            }
        }
        return false;
    });

    /* Verify exact order: KEY_A pressed, KEY_A released, KEY_B pressed */
    int a_down_idx = -1;
    int a_up_idx = -1;
    int b_down_idx = -1;
    for (int i = 0; i < static_cast<int>(h.client.key_events.size()); ++i) {
        const auto& r = h.client.key_events[i];
        if (r.key == 30U && r.state == WL_KEYBOARD_KEY_STATE_PRESSED && a_down_idx < 0) {
            a_down_idx = i;
        }
        if (r.key == 30U && r.state == WL_KEYBOARD_KEY_STATE_RELEASED && a_up_idx < 0) {
            a_up_idx = i;
        }
        if (r.key == 48U && r.state == WL_KEYBOARD_KEY_STATE_PRESSED && b_down_idx < 0) {
            b_down_idx = i;
        }
    }
    if (a_down_idx < 0 || a_up_idx <= a_down_idx || b_down_idx <= a_up_idx) {
        std::fprintf(stderr, "ordered reset failed: a_down=%d a_up=%d b_down=%d\n",
                     a_down_idx, a_up_idx, b_down_idx);
        h.teardown();
        return false;
    }
    /* mods_depressed must be 0, CapsLock (bit 1) must be preserved */
    if (h.client.mods_depressed != 0U || (h.client.mods_locked & 2U) == 0U) {
        std::fprintf(stderr, "modifier reset failed: dep=%u locked=%u\n",
                     h.client.mods_depressed, h.client.mods_locked);
        h.teardown();
        return false;
    }

    /* Repeated reset must be safe and not emit duplicate releases */
    const size_t before_count = h.client.key_events.size();
    (void)wc_reset_input_state(h.core);
    (void)wc_reset_input_state(h.core);
    pump_client(&h.client, 50);
    /* KEY_B was still down before the second reset, so only KEY_B release is expected */
    if (h.client.key_events.size() != before_count + 1U) {
        std::fprintf(stderr, "repeated reset emitted unexpected events: %zu vs %zu\n",
                     h.client.key_events.size(), before_count + 1U);
        h.teardown();
        return false;
    }

    h.teardown();
    return true;
}

bool test_touch_slot_robustness() noexcept {
    TestHarness h{};
    if (!h.setup()) {
        std::fprintf(stderr, "test_touch_slot_robustness: setup failed\n");
        h.teardown();
        return false;
    }

    wc_input_event_t ev{};
    ev.type = WC_INPUT_TOUCH_DOWN;
    ev.time_msec = 10U;
    ev.u.touch.slot = 0;
    ev.u.touch.x = 100.0f;
    ev.u.touch.y = 100.0f;
    (void)wc_post_input(h.core, &ev);

    /* Duplicate DOWN on same slot without UP must synthesize UP before DOWN */
    ev.time_msec = 20U;
    ev.u.touch.x = 150.0f;
    (void)wc_post_input(h.core, &ev);

    pump_until(&h.client, [&]() { return h.client.touch_down_count >= 2; });
    if (h.client.touch_down_count != 2 || h.client.touch_up_count != 1) {
        std::fprintf(stderr, "duplicate touch down failed: down=%d up=%d\n",
                     h.client.touch_down_count, h.client.touch_up_count);
        h.teardown();
        return false;
    }

    /* Reset cancels active touch; subsequent stale MOTION/UP must be dropped */
    (void)wc_reset_input_state(h.core);
    ev.type = WC_INPUT_TOUCH_MOTION;
    (void)wc_post_input(h.core, &ev);
    ev.type = WC_INPUT_TOUCH_UP;
    (void)wc_post_input(h.core, &ev);

    pump_until(&h.client, [&]() { return h.client.touch_cancel_count >= 1; });
    if (h.client.touch_cancel_count != 1 || h.client.touch_motion_count != 0 ||
        h.client.touch_up_count != 1) {
        std::fprintf(stderr, "stale touch after reset failed: cancel=%d motion=%d up=%d\n",
                     h.client.touch_cancel_count, h.client.touch_motion_count,
                     h.client.touch_up_count);
        h.teardown();
        return false;
    }

    h.teardown();
    return true;
}

bool test_tablet_focus_loss_sequence() noexcept {
    TestHarness h{};
    if (!h.setup()) {
        std::fprintf(stderr, "test_tablet_focus_loss_sequence: setup failed\n");
        h.teardown();
        return false;
    }

    wc_input_event_t ev{};
    ev.type = WC_INPUT_TABLET_FRAME;
    ev.time_msec = 30U;
    ev.u.tablet.x = 200.0f;
    ev.u.tablet.y = 300.0f;
    ev.u.tablet.tool_type = 1U;
    ev.u.tablet.capabilities = 1U;
    ev.u.tablet.flags = 1U | 2U; /* proximity | tip_down */
    ev.u.tablet.buttons = 1U;
    ev.u.tablet.pressure = 0.5f;
    (void)wc_post_input(h.core, &ev);

    pump_until(&h.client, [&]() { return !h.client.tablet_events.empty(); });
    h.client.tablet_events.clear();

    /* Focus loss must emit btn_up -> up -> prox_out -> frame */
    wc_input_event_t foc{};
    foc.type = WC_INPUT_FOCUS;
    foc.time_msec = 40U;
    foc.u.focus.focused = 0;
    (void)wc_post_input(h.core, &foc);

    pump_until(&h.client, [&]() { return h.client.tablet_events.size() >= 4U; });
    const std::vector<std::string> expected{"btn_up", "up", "prox_out", "frame"};
    if (h.client.tablet_events != expected) {
        std::fprintf(stderr, "tablet focus-loss sequence mismatch (size=%zu)\n",
                     h.client.tablet_events.size());
        h.teardown();
        return false;
    }

    /* Repeated reset must be safe */
    (void)wc_reset_input_state(h.core);
    pump_client(&h.client, 30);
    if (h.client.tablet_events.size() != 4U) {
        std::fprintf(stderr, "repeated tablet reset emitted extra events\n");
        h.teardown();
        return false;
    }

    h.teardown();
    return true;
}

bool test_pointer_constraints_focus_lifecycle() noexcept {
    TestHarness h{};
    if (!h.setup()) {
        std::fprintf(stderr, "test_pointer_constraints_focus_lifecycle: setup failed\n");
        h.teardown();
        return false;
    }

    /* Persistent lock_pointer must unlock on focus loss and relock on focus regain */
    h.client.locked_pointer = zwp_pointer_constraints_v1_lock_pointer(
        h.client.constraints, h.client.surface, h.client.pointer, nullptr,
        ZWP_POINTER_CONSTRAINTS_V1_LIFETIME_PERSISTENT);
    zwp_locked_pointer_v1_add_listener(
        h.client.locked_pointer, &kLockedPtrListener, &h.client);

    pump_until(&h.client, [&]() { return h.client.locked_count == 1; });
    if (h.client.locked_count != 1) {
        std::fprintf(stderr, "initial lock failed\n");
        h.teardown();
        return false;
    }

    wc_input_event_t foc{};
    foc.type = WC_INPUT_FOCUS;
    foc.u.focus.focused = 0;
    (void)wc_post_input(h.core, &foc);
    pump_until(&h.client, [&]() { return h.client.unlocked_count == 1; });

    foc.u.focus.focused = 1;
    (void)wc_post_input(h.core, &foc);
    pump_until(&h.client, [&]() { return h.client.locked_count == 2; });

    if (h.client.unlocked_count != 1 || h.client.locked_count != 2) {
        std::fprintf(stderr, "persistent lock regain failed: locked=%d unlocked=%d\n",
                     h.client.locked_count, h.client.unlocked_count);
        h.teardown();
        return false;
    }

    zwp_locked_pointer_v1_destroy(h.client.locked_pointer);
    h.client.locked_pointer = nullptr;
    pump_client(&h.client, 30);

    /* Oneshot confine_pointer must NOT reconfine after focus loss */
    h.client.confined_pointer = zwp_pointer_constraints_v1_confine_pointer(
        h.client.constraints, h.client.surface, h.client.pointer, nullptr,
        ZWP_POINTER_CONSTRAINTS_V1_LIFETIME_ONESHOT);
    zwp_confined_pointer_v1_add_listener(
        h.client.confined_pointer, &kConfinedPtrListener, &h.client);

    pump_until(&h.client, [&]() { return h.client.confined_count == 1; });
    foc.u.focus.focused = 0;
    (void)wc_post_input(h.core, &foc);
    pump_until(&h.client, [&]() { return h.client.unconfined_count == 1; });

    foc.u.focus.focused = 1;
    (void)wc_post_input(h.core, &foc);
    pump_client(&h.client, 40);
    if (h.client.confined_count != 1 || h.client.unconfined_count != 1) {
        std::fprintf(stderr, "oneshot confine reactivated unexpectedly: confined=%d unconfined=%d\n",
                     h.client.confined_count, h.client.unconfined_count);
        h.teardown();
        return false;
    }

    h.teardown();
    return true;
}

bool test_multiproducer_reset_ordering() noexcept {
    TestHarness h{};
    if (!h.setup()) {
        std::fprintf(stderr, "test_multiproducer_reset_ordering: setup failed\n");
        h.teardown();
        return false;
    }

    std::atomic<bool> stop{false};
    std::vector<std::thread> producers{};
    for (int t = 0; t < 4; ++t) {
        producers.emplace_back([&h, &stop, t]() noexcept {
            const int32_t keycode = 30 + t;
            wc_input_event_t ev{};
            ev.type = WC_INPUT_KEY;
            ev.u.key.code = keycode;
            for (int i = 0; i < 60 && !stop.load(std::memory_order_relaxed); ++i) {
                ev.time_msec = static_cast<uint32_t>(i);
                ev.u.key.value = (i % 2 == 0) ? 1 : 0;
                (void)wc_post_input(h.core, &ev);
                if (i % 15 == 0) {
                    (void)wc_reset_input_state(h.core);
                }
            }
        });
    }

    for (int i = 0; i < 20; ++i) {
        pump_client(&h.client, 5);
    }
    for (auto& th : producers) {
        th.join();
    }

    /* Final reset must leave zero keys down */
    if (wc_reset_input_state(h.core) != WC_OK) {
        std::fprintf(stderr, "final wc_reset_input_state failed\n");
        h.teardown();
        return false;
    }
    pump_client(&h.client, 50);

    std::array<bool, 256> down{};
    for (const auto& r : h.client.key_events) {
        if (r.key < 256U) {
            down[r.key] = (r.state == WL_KEYBOARD_KEY_STATE_PRESSED);
        }
    }
    for (uint32_t k = 0; k < 256U; ++k) {
        if (down[k]) {
            std::fprintf(stderr, "key %u remained pressed after final reset\n", k);
            h.teardown();
            return false;
        }
    }

    h.teardown();
    return true;
}

bool test_queue_full_reset_behavior() noexcept {
    TestHarness h{};
    if (!h.setup()) {
        std::fprintf(stderr, "test_queue_full_reset_behavior: setup failed\n");
        h.teardown();
        return false;
    }

    wc_input_event_t ev{};
    ev.type = WC_INPUT_KEY;
    ev.u.key.code = 30;
    ev.u.key.value = 1;
    bool hit_full = false;
    for (int i = 0; i < 4096; ++i) {
        wc_status_t st = wc_post_input(h.core, &ev);
        if (st == WC_ERR_QUEUE_FULL) {
            hit_full = true;
            wc_status_t rst = wc_reset_input_state(h.core);
            if (rst != WC_OK && rst != WC_ERR_QUEUE_FULL) {
                std::fprintf(stderr, "unexpected reset status when queue full: %d\n", rst);
                h.teardown();
                return false;
            }
            break;
        }
    }
    (void)hit_full;

    /* Drain and verify reset succeeds cleanly afterward */
    pump_client(&h.client, 50);
    if (wc_reset_input_state(h.core) != WC_OK) {
        std::fprintf(stderr, "reset after queue drain failed\n");
        h.teardown();
        return false;
    }
    pump_client(&h.client, 50);

    h.teardown();
    return true;
}

bool test_focus_lost_interleaved_with_reset() noexcept {
    TestHarness h{};
    if (!h.setup()) {
        std::fprintf(stderr, "test_focus_lost_interleaved_with_reset: setup failed\n");
        h.teardown();
        return false;
    }

    wc_input_event_t key{};
    key.type = WC_INPUT_KEY;
    key.u.key.code = 30;
    key.u.key.value = 1;
    (void)wc_post_input(h.core, &key);

    wc_input_event_t touch{};
    touch.type = WC_INPUT_TOUCH_DOWN;
    touch.u.touch.slot = 0;
    touch.u.touch.x = 50.0f;
    touch.u.touch.y = 50.0f;
    (void)wc_post_input(h.core, &touch);

    wc_input_event_t foc{};
    foc.type = WC_INPUT_FOCUS;
    for (int i = 0; i < 10; ++i) {
        foc.u.focus.focused = (i % 2 == 0) ? 0 : 1;
        (void)wc_post_input(h.core, &foc);
        (void)wc_reset_input_state(h.core);
    }
    foc.u.focus.focused = 0;
    (void)wc_post_input(h.core, &foc);

    pump_client(&h.client, 60);
    if (wl_display_get_error(h.client.display) != 0) {
        std::fprintf(stderr, "wayland client protocol error during interleaved focus/reset\n");
        h.teardown();
        return false;
    }

    h.teardown();
    return true;
}

bool test_tablet_destroy_and_repeated_disconnect() noexcept {
    TestHarness h{};
    if (!h.setup()) {
        std::fprintf(stderr, "test_tablet_destroy_and_repeated_disconnect: setup failed\n");
        h.teardown();
        return false;
    }

    wc_input_event_t ev{};
    ev.type = WC_INPUT_TABLET_FRAME;
    ev.time_msec = 10U;
    ev.u.tablet.x = 120.0f;
    ev.u.tablet.y = 140.0f;
    ev.u.tablet.tool_type = 1U;
    ev.u.tablet.capabilities = 1U;
    ev.u.tablet.flags = 1U | 2U;
    ev.u.tablet.buttons = 1U;
    ev.u.tablet.pressure = 0.7f;
    (void)wc_post_input(h.core, &ev);
    pump_client(&h.client, 30);

    /* Destroy tablet resources on client before disconnect */
    zwp_tablet_tool_v2_destroy(h.client.pen_tool);
    h.client.pen_tool = nullptr;
    zwp_tablet_seat_v2_destroy(h.client.tablet_seat);
    h.client.tablet_seat = nullptr;
    zwp_tablet_manager_v2_destroy(h.client.tablet_mgr);
    h.client.tablet_mgr = nullptr;
    pump_client(&h.client, 30);

    (void)wc_reset_input_state(h.core);
    pump_client(&h.client, 30);

    /* Disconnect client and verify repeated reset / disconnect does not crash */
    (void)wc_disconnect_client(h.core);
    (void)wc_disconnect_client(h.core);
    (void)wc_reset_input_state(h.core);
    std::this_thread::sleep_for(std::chrono::milliseconds(30));

    h.teardown();
    return true;
}

bool test_pointer_constraints_destroy_and_refocus() noexcept {
    TestHarness h{};
    if (!h.setup()) {
        std::fprintf(stderr, "test_pointer_constraints_destroy_and_refocus: setup failed\n");
        h.teardown();
        return false;
    }

    h.client.locked_pointer = zwp_pointer_constraints_v1_lock_pointer(
        h.client.constraints, h.client.surface, h.client.pointer, nullptr,
        ZWP_POINTER_CONSTRAINTS_V1_LIFETIME_PERSISTENT);
    zwp_locked_pointer_v1_add_listener(
        h.client.locked_pointer, &kLockedPtrListener, &h.client);
    pump_until(&h.client, [&]() { return h.client.locked_count == 1; });

    /* Lose focus -> unlocked -> destroy resource while unfocused -> refocus */
    wc_input_event_t foc{};
    foc.type = WC_INPUT_FOCUS;
    foc.u.focus.focused = 0;
    (void)wc_post_input(h.core, &foc);
    pump_until(&h.client, [&]() { return h.client.unlocked_count == 1; });

    zwp_locked_pointer_v1_destroy(h.client.locked_pointer);
    h.client.locked_pointer = nullptr;
    pump_client(&h.client, 30);

    foc.u.focus.focused = 1;
    (void)wc_post_input(h.core, &foc);
    pump_client(&h.client, 40);

    if (h.client.locked_count != 1) {
        std::fprintf(stderr, "destroyed constraint reactivated on refocus: locked=%d\n",
                     h.client.locked_count);
        h.teardown();
        return false;
    }

    /* Verify callback count: true (initial lock), false (focus loss), no extra false on destroy */
    std::vector<bool> expected_cbs{true, false};
    {
        std::lock_guard<std::mutex> lock(h.host.mtx);
        if (h.host.constraint_callbacks != expected_cbs) {
            std::fprintf(stderr, "constraint callback sequence mismatch (size=%zu)\n",
                         h.host.constraint_callbacks.size());
            h.teardown();
            return false;
        }
    }

    h.teardown();
    return true;
}

bool test_detach_reset_concurrency() noexcept {
    wc_config_t cfg{};
    cfg.initial_listen_fd = -1;
    cfg.width_px = 1280U;
    cfg.height_px = 720U;
    cfg.refresh_mhz = 60000U;
    cfg.physical_width_mm = 200;
    cfg.physical_height_mm = 120;

    for (int iter = 0; iter < 5; ++iter) {
        wc_core_t* core = wc_create(&cfg);
        if (core == nullptr || wc_start(core) != WC_OK) {
            std::fprintf(stderr, "test_detach_reset_concurrency: start failed\n");
            if (core != nullptr) {
                wc_destroy(core);
            }
            return false;
        }
        std::mutex input_mtx{};
        wc_core_t* active_core = core;
        std::atomic<bool> stop{false};
        std::thread resetter([&]() noexcept {
            while (!stop.load(std::memory_order_relaxed)) {
                std::lock_guard<std::mutex> lock(input_mtx);
                if (active_core != nullptr) {
                    (void)wc_reset_input_state(active_core);
                }
            }
        });
        std::this_thread::sleep_for(std::chrono::milliseconds(5));
        {
            std::lock_guard<std::mutex> lock(input_mtx);
            active_core = nullptr;
        }
        stop.store(true, std::memory_order_relaxed);
        resetter.join();
        wc_stop(core);
        wc_destroy(core);
    }
    return true;
}

}  // namespace

int main() {
    if (!test_ordered_reset_and_idempotency()) {
        return 1;
    }
    if (!test_touch_slot_robustness()) {
        return 1;
    }
    if (!test_tablet_focus_loss_sequence()) {
        return 1;
    }
    if (!test_pointer_constraints_focus_lifecycle()) {
        return 1;
    }
    if (!test_multiproducer_reset_ordering()) {
        return 1;
    }
    if (!test_queue_full_reset_behavior()) {
        return 1;
    }
    if (!test_focus_lost_interleaved_with_reset()) {
        return 1;
    }
    if (!test_tablet_destroy_and_repeated_disconnect()) {
        return 1;
    }
    if (!test_pointer_constraints_destroy_and_refocus()) {
        return 1;
    }
    if (!test_detach_reset_concurrency()) {
        return 1;
    }
    std::printf("wc_input_reset_test: all 10 tests passed\n");
    return 0;
}
