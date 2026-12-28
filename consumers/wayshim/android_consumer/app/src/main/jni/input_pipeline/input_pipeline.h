/*
 * Stage 2B-2: Native Input Pipeline (zero Android UI / zero JNI dependency).
 * Implements R5.1 EvdevDecoder, InputRouter, and WaylandInputAdapter contracts.
 */
#ifndef WAYSHIM_INPUT_PIPELINE_H
#define WAYSHIM_INPUT_PIPELINE_H

#include <linux/input.h>
#include <poll.h>
#include <pthread.h>
#include <stdbool.h>
#include <stddef.h>
#include <stdint.h>

#include "wayland_core.h"

#ifdef __cplusplus
extern "C" {
#endif

struct consumer_state;

#define IP_MAX_DEVICES       32
#define IP_MAX_HW_SLOTS      16
#define IP_WAYLAND_SLOT_BASE 100
#define IP_WAYLAND_SLOT_MAX  611
#define IP_MAX_KEY_BITS      768
#define IP_MAX_HUD_RECTS     64
#define IP_MAX_SHORTCUTS     32
#define IP_MAX_BATCH_EVENTS  1024

#ifdef __cplusplus
static_assert(IP_MAX_BATCH_EVENTS >= (IP_MAX_KEY_BITS + (2 * IP_MAX_HW_SLOTS) + 1),
              "IP_MAX_BATCH_EVENTS must cover full key and MT slot recovery");
#else
_Static_assert(IP_MAX_BATCH_EVENTS >= (IP_MAX_KEY_BITS + (2 * IP_MAX_HW_SLOTS) + 1),
               "IP_MAX_BATCH_EVENTS must cover full key and MT slot recovery");
#endif

typedef enum ip_target_state {
    IP_TARGET_NONE = 0,
    IP_TARGET_READY = 1,
    IP_TARGET_DRAINING = 2
} ip_target_state_t;

typedef enum ip_touch_owner {
    IP_OWN_NONE = 0,
    IP_OWN_CORE = 1,
    IP_OWN_APP = 2
} ip_touch_owner_t;

typedef enum ip_decoded_type {
    IP_DEV_NONE = 0,
    IP_DEV_KEY = 1,
    IP_DEV_KEY_SYNC = 2,
    IP_DEV_MOUSE_REL = 3,
    IP_DEV_MOUSE_BTN = 4,
    IP_DEV_MOUSE_WHEEL = 5,
    IP_DEV_TOUCH_SLOT = 6,
    IP_DEV_TOUCH_FRAME = 7,
    IP_DEV_TABLET_FRAME = 8
} ip_decoded_type_t;

typedef enum ip_touch_action {
    IP_TOUCH_DOWN = 0,
    IP_TOUCH_MOVE = 1,
    IP_TOUCH_UP = 2
} ip_touch_action_t;

typedef struct ip_adapter_ops {
    bool (*acquire)(struct consumer_state *s);
    void (*release)(struct consumer_state *s);
    bool (*snapshot_epoch)(struct consumer_state *s,
                           bool *out_attached,
                           uint64_t *out_epoch);
    bool (*post_input_if_epoch)(struct consumer_state *s,
                                uint64_t expected_epoch,
                                const wc_input_event_t *ev);
} ip_adapter_ops_t;

typedef struct ip_viewport {
    int32_t rotation;      /* 0, 90, 180, 270 */
    float phys_width;      /* Display pixel width */
    float phys_height;     /* Display pixel height */
    float vp_x;            /* Viewport / letterbox X offset in display pixels */
    float vp_y;            /* Viewport / letterbox Y offset in display pixels */
    float vp_w;            /* Viewport / letterbox width in display pixels */
    float vp_h;            /* Viewport / letterbox height in display pixels */
    float core_w;          /* Wayland Core output width */
    float core_h;          /* Wayland Core output height */
    bool auto_stretch;
    uint64_t layout_version;
} ip_viewport_t;

typedef struct ip_hud_rect {
    float left;
    float top;
    float right;
    float bottom;
} ip_hud_rect_t;

typedef struct ip_shortcut_rule {
    uint16_t keycode;
} ip_shortcut_rule_t;

typedef struct ip_hud_touch_event {
    uint8_t action; /* 0=DOWN, 1=UP, 2=MOVE, 3=CANCEL */
    int32_t pointer_id;
    float x;
    float y;
    uint32_t time_msec;
    uint64_t layout_version;
} ip_hud_touch_event_t;

typedef struct ip_hud_sink {
    void (*on_hud_touch)(void *userdata, const ip_hud_touch_event_t *ev);
    void (*on_local_shortcut)(void *userdata, uint16_t keycode);
    void *userdata;
} ip_hud_sink_t;

/* ---- EvdevDecoder ---- */

typedef enum ip_device_kind {
    IP_KIND_KEYBOARD_MOUSE = 0,
    IP_KIND_TOUCHSCREEN = 1,
    IP_KIND_TOUCHPAD = 2,
    IP_KIND_TABLET = 3
} ip_device_kind_t;

typedef struct ip_decoder_config {
    ip_device_kind_t kind;
    bool protocol_b;       /* true if device advertises ABS_MT_SLOT */
    int32_t slot_min;
    int32_t slot_max;
    int32_t abs_x_min, abs_x_max;
    int32_t abs_y_min, abs_y_max;
    int32_t pressure_min, pressure_max;
    int32_t tilt_x_min, tilt_x_max;
    int32_t tilt_y_min, tilt_y_max;
    int32_t dist_min, dist_max;
    bool clickpad;
    bool ema_enabled;
    float ema_alpha;
} ip_decoder_config_t;

typedef struct ip_decoder_slot {
    bool active;
    bool seen_in_frame;
    bool dirty;
    int32_t tracking_id;
    int32_t raw_x;
    int32_t raw_y;
    bool pending_down;
} ip_decoder_slot_t;

typedef struct evdev_decoder {
    ip_decoder_config_t cfg;
    uint8_t phys_key_down[IP_MAX_KEY_BITS];
    bool dropping_frame;

    /* Touch state (Protocol B or Protocol A) */
    int32_t cur_hw_slot;
    ip_decoder_slot_t slots[IP_MAX_HW_SLOTS];
    int32_t proto_a_count;
    struct {
        bool has_pos;
        bool has_tid;
        int32_t x;
        int32_t y;
        int32_t tracking_id;
    } proto_a_frame[IP_MAX_HW_SLOTS];

    /* Relative mouse EMA state */
    float rel_accum_x;
    float rel_accum_y;
    float ema_dx;
    float ema_dy;
    bool ema_primed;

    /* Touchpad gesture state */
    int32_t tp_fingers;
    bool tp_has_prev;
    int32_t tp_prev_x;
    int32_t tp_prev_y;
    bool tp_click_btn_down;

    /* Tablet state */
    int32_t tab_x, tab_y, tab_pressure, tab_tilt_x, tab_tilt_y, tab_dist;
    bool tab_in_proximity;
    bool tab_tip_down;
    uint32_t tab_tool_type;
    uint32_t tab_buttons;
    bool tab_dirty;
} evdev_decoder_t;

typedef struct ip_decoded_event {
    ip_decoded_type_t type;
    union {
        struct {
            uint16_t code;
            int32_t value;
        } key;
        struct {
            uint16_t code;
            bool kernel_down;
            bool was_phys_down;
        } key_sync;
        struct {
            float dx;
            float dy;
        } mouse_rel;
        struct {
            int32_t code;
            int32_t value;
        } mouse_btn;
        struct {
            int32_t axis;
            int32_t discrete;
            float value;
        } mouse_wheel;
        struct {
            int32_t hw_slot;
            ip_touch_action_t action;
            float norm_x;
            float norm_y;
        } touch_slot;
        struct {
            float norm_x;
            float norm_y;
            uint32_t tool_type;
            uint32_t capabilities;
            uint32_t flags;
            uint32_t buttons;
            float pressure;
            float tilt_x;
            float tilt_y;
            float distance;
        } tablet;
    } u;
} ip_decoded_event_t;

typedef struct ip_decoded_batch {
    ip_decoded_event_t events[IP_MAX_BATCH_EVENTS];
    size_t count;
    bool overflowed;
} ip_decoded_batch_t;

/* ---- InputRouter ---- */

typedef struct ip_device_route_state {
    bool registered;
    uint64_t generation;
    uint16_t slot_mask;
    bool core_touch_dirty;
    ip_touch_owner_t slot_owner[IP_MAX_HW_SLOTS];
    uint8_t core_key_delivered[IP_MAX_KEY_BITS];
    uint8_t app_key_delivered[IP_MAX_KEY_BITS];
} ip_device_route_state_t;

typedef struct ip_router {
    pthread_mutex_t router_lock;
    ip_target_state_t state;
    struct consumer_state *active_target;
    uint64_t active_target_id;
    uint64_t active_epoch;
    bool surface_ready;

    ip_adapter_ops_t adapter;
    ip_viewport_t viewport;
    ip_hud_rect_t hud_rects[IP_MAX_HUD_RECTS];
    size_t hud_rect_count;
    ip_shortcut_rule_t shortcuts[IP_MAX_SHORTCUTS];
    size_t shortcut_count;
    ip_hud_sink_t hud_sink;

    ip_device_route_state_t devs[IP_MAX_DEVICES];
} ip_router_t;

/* WaylandInputAdapter */
void ip_adapter_default_ops(ip_adapter_ops_t *out);
bool ip_adapter_post_locked(const ip_adapter_ops_t *ops,
                            struct consumer_state *s,
                            uint64_t expected_epoch,
                            const wc_input_event_t *ev);

/* EvdevDecoder */
void ip_decoder_init(evdev_decoder_t *d, const ip_decoder_config_t *cfg);
void ip_decoder_feed(evdev_decoder_t *d,
                     const struct input_event *ev,
                     ip_decoded_batch_t *out);
void ip_decoder_recover_syn_dropped(evdev_decoder_t *d,
                                    const uint8_t *key_bits,
                                    size_t key_bits_len,
                                    ip_decoded_batch_t *out);
bool ip_decoder_recover_mt_slots(evdev_decoder_t *d,
                                 const int32_t *tracking_ids,
                                 const int32_t *xs,
                                 const int32_t *ys,
                                 size_t slot_count,
                                 ip_decoded_batch_t *out);

/* InputRouter */
void ip_router_init(ip_router_t *r,
                    const ip_adapter_ops_t *ops,
                    const ip_hud_sink_t *hud_sink);
void ip_router_destroy(ip_router_t *r);

bool ip_router_set_target(ip_router_t *r, struct consumer_state *new_s);
void ip_router_on_surface_ready(ip_router_t *r,
                                struct consumer_state *s,
                                uint64_t target_id,
                                bool ready,
                                uint64_t surface_epoch);
void ip_router_on_invalidate_target(ip_router_t *r,
                                    struct consumer_state *s,
                                    uint64_t target_id,
                                    uint64_t surface_epoch);

void ip_router_update_viewport(ip_router_t *r,
                               const ip_viewport_t *vp,
                               const ip_hud_rect_t *rects,
                               size_t rect_count);
void ip_router_set_shortcuts(ip_router_t *r,
                             const ip_shortcut_rule_t *rules,
                             size_t count);

void ip_router_register_device(ip_router_t *r, int dev_idx, uint64_t device_generation);
void ip_router_unregister_device(ip_router_t *r, int dev_idx, uint64_t device_generation);

void ip_router_process_decoded(ip_router_t *r,
                               int dev_idx,
                               uint64_t device_generation,
                               const ip_decoded_event_t *ev,
                               uint32_t time_msec);

int32_t ip_router_compute_wayland_slot(int dev_idx, int hw_slot);
void ip_router_map_coords(const ip_viewport_t *vp,
                          float norm_x,
                          float norm_y,
                          float *out_disp_x,
                          float *out_disp_y,
                          float *out_core_x,
                          float *out_core_y,
                          bool *out_in_core);

/* ---- Stage 2B-3: Binder Callback Queue (ring[256]) ---- */

#define IP_CB_RING_CAP      256
#define IP_CB_NORMAL_LIMIT  192

typedef enum ip_cb_event_type {
    IP_CB_EV_TOMBSTONE = 0,
    IP_CB_EV_HUD_TOUCH = 1,
    IP_CB_EV_LOCAL_SHORTCUT = 2,
    IP_CB_EV_INPUT_STATE = 3
} ip_cb_event_type_t;

typedef struct ip_cb_input_state {
    ip_target_state_t state;
    uint64_t target_id;
    uint64_t surface_epoch;
    uint64_t layout_version;
} ip_cb_input_state_t;

typedef struct ip_cb_event {
    ip_cb_event_type_t type;
    union {
        struct {
            ip_hud_touch_event_t ev;
            uint32_t pointer_seq;
            uint64_t stream_generation;
        } hud;
        struct {
            uint16_t keycode;
        } shortcut;
        ip_cb_input_state_t state;
    } u;
} ip_cb_event_t;

typedef struct ip_cb_sink {
    void (*on_hud_touch)(void *userdata,
                         const ip_hud_touch_event_t *ev,
                         uint32_t pointer_seq,
                         uint64_t stream_generation);
    void (*on_hud_cancel_all)(void *userdata, uint64_t cancel_generation);
    void (*on_local_shortcut)(void *userdata, uint16_t keycode);
    void (*on_input_state)(void *userdata, const ip_cb_input_state_t *state);
    void *userdata;
} ip_cb_sink_t;

typedef struct ip_cb_queue {
    pthread_mutex_t lock;
    pthread_cond_t cond;
    pthread_t thread;
    bool thread_running;
    bool stop_requested;

    ip_cb_event_t ring[IP_CB_RING_CAP];
    size_t head;
    size_t tail;
    size_t active_count;
    size_t hud_count;

    uint64_t hud_stream_generation;
    bool pending_hud_cancel_all;
    uint64_t cancel_generation;

    bool has_state_snapshot;
    ip_cb_input_state_t latest_state_snapshot;

    uint32_t next_pointer_seq[IP_MAX_DEVICES * IP_MAX_HW_SLOTS];
    ip_cb_sink_t sink;
} ip_cb_queue_t;

void ip_cb_queue_init(ip_cb_queue_t *q, const ip_cb_sink_t *sink);
void ip_cb_queue_destroy(ip_cb_queue_t *q);
bool ip_cb_queue_start(ip_cb_queue_t *q);
void ip_cb_queue_stop(ip_cb_queue_t *q);

bool ip_cb_queue_push_hud_touch(ip_cb_queue_t *q, const ip_hud_touch_event_t *ev);
bool ip_cb_queue_push_shortcut(ip_cb_queue_t *q, uint16_t keycode);
void ip_cb_queue_push_input_state(ip_cb_queue_t *q, const ip_cb_input_state_t *state);
void ip_cb_queue_trigger_cancel_all(ip_cb_queue_t *q);
void ip_cb_queue_on_binder_death(ip_cb_queue_t *q);
size_t ip_cb_queue_drain_once(ip_cb_queue_t *q);

/* ---- Stage 2B-3: Evdev Device Manager ---- */

typedef struct ip_dev_sys_ops {
    int (*open_fn)(const char *path, int flags);
    int (*close_fn)(int fd);
    ssize_t (*read_fn)(int fd, void *buf, size_t count);
    int (*ioctl_fn)(int fd, unsigned long req, void *arg);
    int (*poll_fn)(struct pollfd *fds, nfds_t nfds, int timeout_ms);
} ip_dev_sys_ops_t;

typedef struct ip_dev_slot {
    bool active;
    bool grabbed;
    int fd;
    uint32_t fd_readers;
    uint64_t generation;
    char path[128];
    evdev_decoder_t decoder;
} ip_dev_slot_t;

typedef struct ip_dev_mgr {
    pthread_mutex_t mgr_lock;
    pthread_cond_t fd_idle_cond;
    pthread_t poll_thread;
    bool thread_running;
    bool stop_requested;
    int wake_pipe[2];

    uint64_t next_generation;
    ip_dev_slot_t slots[IP_MAX_DEVICES];
    ip_router_t *router;
    ip_dev_sys_ops_t sys;
} ip_dev_mgr_t;

void ip_dev_sys_default_ops(ip_dev_sys_ops_t *out);
void ip_dev_mgr_init(ip_dev_mgr_t *m, ip_router_t *router, const ip_dev_sys_ops_t *sys_ops);
void ip_dev_mgr_destroy(ip_dev_mgr_t *m);
bool ip_dev_mgr_start(ip_dev_mgr_t *m);
void ip_dev_mgr_stop(ip_dev_mgr_t *m);

bool ip_dev_mgr_add_fd(ip_dev_mgr_t *m,
                       int fd,
                       const char *path,
                       const ip_decoder_config_t *cfg,
                       bool grab,
                       int *out_dev_idx,
                       uint64_t *out_generation);
bool ip_dev_mgr_add_path(ip_dev_mgr_t *m,
                         const char *path,
                         const ip_decoder_config_t *cfg,
                         bool grab,
                         int *out_dev_idx,
                         uint64_t *out_generation);
bool ip_dev_mgr_remove_device(ip_dev_mgr_t *m, int dev_idx, uint64_t generation);
void ip_dev_mgr_notify_syn_dropped(ip_dev_mgr_t *m, int dev_idx, uint64_t generation);

#ifdef __cplusplus
}
#endif

#endif /* WAYSHIM_INPUT_PIPELINE_H */
