#define _GNU_SOURCE
#include "input_pipeline_coord.h"
#include "input_pipeline/input_pipeline.h"
#include "native_consumer_internal.h"

#include <dirent.h>
#include <errno.h>
#include <fcntl.h>
#include <linux/input.h>
#include <pthread.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/inotify.h>
#include <sys/ioctl.h>
#include <unistd.h>

struct ip_input_mask {
    uint32_t type;
    uint32_t codes_size;
    uint64_t codes_ptr;
};
#ifndef EVIOCSMASK
#define EVIOCSMASK _IOW('E', 0x93, struct ip_input_mask)
#endif

#define BITS_PER_LONG_IP (sizeof(unsigned long) * 8U)
#define NBITS_IP(x) ((((x) - 1U) / BITS_PER_LONG_IP) + 1U)
#define TEST_BIT_IP(bit, arr) \
    (((arr)[(bit) / BITS_PER_LONG_IP] >> ((bit) % BITS_PER_LONG_IP)) & 1UL)

static struct {
    pthread_mutex_t lock;
    bool initialized;
    bool running;
    bool grab_touch;
    bool grab_pointer;
    bool grab_keyboard;
    bool ema_enabled;
    float ema_alpha;

    ip_router_t router;
    ip_cb_queue_t cb_queue;
    ip_dev_mgr_t dev_mgr;

    pthread_t hotplug_thread;
    bool hotplug_running;
    bool hotplug_stop;
    int hotplug_wake_pipe[2];

    uint64_t active_session_id;
    JavaVM *jvm;
    jobject cb_target;
    jmethodID mid_hud_touch;
    jmethodID mid_hud_cancel;
    jmethodID mid_local_shortcut;
    jmethodID mid_input_state;
} g_coord = {
    .lock = PTHREAD_MUTEX_INITIALIZER,
    .hotplug_wake_pipe = {-1, -1},
};

/* ---- Stage 2B-1 Hook forwarding (strictly no auto-target selection/recovery) ---- */

static void coord_hook_surface_ready(struct consumer_state *s,
                                     uint64_t target_id,
                                     bool ready,
                                     uint64_t surface_epoch)
{
    ip_router_on_surface_ready(&g_coord.router, s, target_id, ready, surface_epoch);
}

static void coord_hook_invalidate_target(struct consumer_state *s,
                                         uint64_t target_id,
                                         uint64_t surface_epoch)
{
    ip_router_on_invalidate_target(&g_coord.router, s, target_id, surface_epoch);
}

/* ---- Router -> Callback Queue sink ---- */

static void router_on_hud_touch(void *userdata, const ip_hud_touch_event_t *ev)
{
    (void)userdata;
    (void)ip_cb_queue_push_hud_touch(&g_coord.cb_queue, ev);
}

static void router_on_local_shortcut(void *userdata, uint16_t keycode)
{
    (void)userdata;
    (void)ip_cb_queue_push_shortcut(&g_coord.cb_queue, keycode);
}

/* ---- Callback Queue -> Java Binder sink ---- */

static bool coord_attach_jni(JNIEnv **out_env, bool *did_attach)
{
    *did_attach = false;
    JavaVM *vm = g_coord.jvm;
    if (!vm)
        return false;
    JNIEnv *env = NULL;
    jint rc = (*vm)->GetEnv(vm, (void **)&env, JNI_VERSION_1_6);
    if (rc == JNI_OK) {
        *out_env = env;
        return true;
    }
    if (rc == JNI_EDETACHED) {
        if ((*vm)->AttachCurrentThread(vm, &env, NULL) == JNI_OK) {
            *out_env = env;
            *did_attach = true;
            return true;
        }
    }
    return false;
}

static void coord_detach_jni(bool did_attach)
{
    if (did_attach && g_coord.jvm) {
        (*g_coord.jvm)->DetachCurrentThread(g_coord.jvm);
    }
}

static void cb_sink_hud_touch(void *userdata,
                              const ip_hud_touch_event_t *ev,
                              uint32_t pointer_seq,
                              uint64_t stream_generation)
{
    (void)userdata;
    if (!ev)
        return;
    JNIEnv *env = NULL;
    bool did_attach = false;
    if (!coord_attach_jni(&env, &did_attach))
        return;

    pthread_mutex_lock(&g_coord.lock);
    jobject target = g_coord.cb_target ? (*env)->NewLocalRef(env, g_coord.cb_target) : NULL;
    jmethodID mid = g_coord.mid_hud_touch;
    uint64_t sid = g_coord.active_session_id;
    pthread_mutex_unlock(&g_coord.lock);

    if (target && mid && sid != 0) {
        (*env)->CallVoidMethod(env, target, mid,
                               (jlong)sid,
                               (jint)ev->action,
                               (jint)ev->pointer_id,
                               (jfloat)ev->x,
                               (jfloat)ev->y,
                               (jint)ev->time_msec,
                               (jlong)ev->layout_version,
                               (jint)pointer_seq,
                               (jlong)stream_generation);
        if ((*env)->ExceptionCheck(env))
            (*env)->ExceptionClear(env);
    }
    if (target)
        (*env)->DeleteLocalRef(env, target);
    coord_detach_jni(did_attach);
}

static void cb_sink_hud_cancel_all(void *userdata, uint64_t cancel_generation)
{
    (void)userdata;
    JNIEnv *env = NULL;
    bool did_attach = false;
    if (!coord_attach_jni(&env, &did_attach))
        return;

    pthread_mutex_lock(&g_coord.lock);
    jobject target = g_coord.cb_target ? (*env)->NewLocalRef(env, g_coord.cb_target) : NULL;
    jmethodID mid = g_coord.mid_hud_cancel;
    uint64_t sid = g_coord.active_session_id;
    pthread_mutex_unlock(&g_coord.lock);

    if (target && mid && sid != 0) {
        (*env)->CallVoidMethod(env, target, mid, (jlong)sid, (jlong)cancel_generation);
        if ((*env)->ExceptionCheck(env))
            (*env)->ExceptionClear(env);
    }
    if (target)
        (*env)->DeleteLocalRef(env, target);
    coord_detach_jni(did_attach);
}

static void cb_sink_local_shortcut(void *userdata, uint16_t keycode)
{
    (void)userdata;
    JNIEnv *env = NULL;
    bool did_attach = false;
    if (!coord_attach_jni(&env, &did_attach))
        return;

    pthread_mutex_lock(&g_coord.lock);
    jobject target = g_coord.cb_target ? (*env)->NewLocalRef(env, g_coord.cb_target) : NULL;
    jmethodID mid = g_coord.mid_local_shortcut;
    uint64_t sid = g_coord.active_session_id;
    pthread_mutex_unlock(&g_coord.lock);

    if (target && mid && sid != 0) {
        (*env)->CallVoidMethod(env, target, mid, (jlong)sid, (jint)keycode);
        if ((*env)->ExceptionCheck(env))
            (*env)->ExceptionClear(env);
    }
    if (target)
        (*env)->DeleteLocalRef(env, target);
    coord_detach_jni(did_attach);
}

static void cb_sink_input_state(void *userdata, const ip_cb_input_state_t *state)
{
    (void)userdata;
    if (!state)
        return;
    JNIEnv *env = NULL;
    bool did_attach = false;
    if (!coord_attach_jni(&env, &did_attach))
        return;

    pthread_mutex_lock(&g_coord.lock);
    jobject target = g_coord.cb_target ? (*env)->NewLocalRef(env, g_coord.cb_target) : NULL;
    jmethodID mid = g_coord.mid_input_state;
    uint64_t sid = g_coord.active_session_id;
    pthread_mutex_unlock(&g_coord.lock);

    if (target && mid && sid != 0) {
        (*env)->CallVoidMethod(env, target, mid,
                               (jlong)sid,
                               (jint)state->state,
                               (jlong)state->target_id,
                               (jlong)state->surface_epoch,
                               (jlong)state->layout_version);
        if ((*env)->ExceptionCheck(env))
            (*env)->ExceptionClear(env);
    }
    if (target)
        (*env)->DeleteLocalRef(env, target);
    coord_detach_jni(did_attach);
}

/* ---- Device discovery, classification & EVIOCSMASK ---- */

static int query_ioctl(int fd, unsigned long req, void *arg)
{
    int rc;
    do {
        rc = ioctl(fd, req, arg);
    } while (rc < 0 && errno == EINTR);
    return rc;
}

static bool has_gamepad_bits(const unsigned long *key)
{
    for (int c = BTN_JOYSTICK; c < BTN_DIGI; c++) {
        if (TEST_BIT_IP(c, key))
            return true;
    }
    for (int c = BTN_DPAD_UP; c <= BTN_DPAD_RIGHT; c++) {
        if (TEST_BIT_IP(c, key))
            return true;
    }
    return false;
}

static bool is_path_already_open(const char *path)
{
    bool found = false;
    pthread_mutex_lock(&g_coord.dev_mgr.mgr_lock);
    for (int i = 0; i < IP_MAX_DEVICES; i++) {
        if (g_coord.dev_mgr.slots[i].active &&
            strcmp(g_coord.dev_mgr.slots[i].path, path) == 0) {
            found = true;
            break;
        }
    }
    pthread_mutex_unlock(&g_coord.dev_mgr.mgr_lock);
    return found;
}

static void apply_gamepad_mask(int fd)
{
    uint32_t empty_mask[4] = {0, 0, 0, 0};
    static const uint32_t ev_types[] = {EV_SYN, EV_KEY, EV_REL, EV_ABS, EV_MSC, EV_SW};
    for (size_t i = 0; i < sizeof(ev_types) / sizeof(ev_types[0]); i++) {
        struct ip_input_mask m;
        memset(&m, 0, sizeof(m));
        m.type = ev_types[i];
        m.codes_size = sizeof(empty_mask);
        m.codes_ptr = (uint64_t)(uintptr_t)empty_mask;
        (void)query_ioctl(fd, EVIOCSMASK, &m);
    }
}

static void try_add_evdev_node(const char *path)
{
    if (!path || is_path_already_open(path))
        return;

    int fd = open(path, O_RDONLY | O_NONBLOCK | O_CLOEXEC);
    if (fd < 0)
        return;

    unsigned long ev[NBITS_IP(EV_MAX + 1)];
    unsigned long key[NBITS_IP(KEY_MAX + 1)];
    unsigned long abs[NBITS_IP(ABS_MAX + 1)];
    unsigned long rel[NBITS_IP(REL_MAX + 1)];
    unsigned long prop[NBITS_IP(INPUT_PROP_MAX + 1)];
    memset(ev, 0, sizeof(ev));
    memset(key, 0, sizeof(key));
    memset(abs, 0, sizeof(abs));
    memset(rel, 0, sizeof(rel));
    memset(prop, 0, sizeof(prop));

    if (query_ioctl(fd, EVIOCGBIT(0, sizeof(ev)), ev) < 0) {
        close(fd);
        return;
    }
    if (TEST_BIT_IP(EV_KEY, ev))
        (void)query_ioctl(fd, EVIOCGBIT(EV_KEY, sizeof(key)), key);
    if (TEST_BIT_IP(EV_ABS, ev))
        (void)query_ioctl(fd, EVIOCGBIT(EV_ABS, sizeof(abs)), abs);
    if (TEST_BIT_IP(EV_REL, ev))
        (void)query_ioctl(fd, EVIOCGBIT(EV_REL, sizeof(rel)), rel);
    (void)query_ioctl(fd, EVIOCGPROP(sizeof(prop)), prop);

    char name[128] = {0};
    (void)query_ioctl(fd, EVIOCGNAME(sizeof(name)), name);
    if (strcmp(name, "wayshim-android-keys") == 0) {
        close(fd);
        return;
    }

    bool mt = TEST_BIT_IP(ABS_MT_POSITION_X, abs) && TEST_BIT_IP(ABS_MT_POSITION_Y, abs);
    bool abs_xy = TEST_BIT_IP(ABS_X, abs) && TEST_BIT_IP(ABS_Y, abs);
    bool rel_xy = TEST_BIT_IP(REL_X, rel) && TEST_BIT_IP(REL_Y, rel);
    bool direct = TEST_BIT_IP(INPUT_PROP_DIRECT, prop);
    bool pointer = TEST_BIT_IP(INPUT_PROP_POINTER, prop);
    bool touch = TEST_BIT_IP(BTN_TOUCH, key);
    bool click = TEST_BIT_IP(BTN_LEFT, key);
    bool pen = TEST_BIT_IP(BTN_TOOL_PEN, key) || TEST_BIT_IP(BTN_STYLUS, key);
    bool gamepad = has_gamepad_bits(key);

    if (gamepad) {
        apply_gamepad_mask(fd);
        /* Gamepads are suppressed on Android via EVIOCSMASK without EVIOCGRAB */
        close(fd);
        return;
    }

    ip_decoder_config_t cfg;
    memset(&cfg, 0, sizeof(cfg));
    cfg.ema_enabled = g_coord.ema_enabled;
    cfg.ema_alpha = g_coord.ema_alpha;

    bool want_grab = false;
    bool contacts = mt || (abs_xy && (direct || pointer || touch));
    if (pen && !mt) {
        if (!g_coord.grab_touch) {
            close(fd);
            return;
        }
        cfg.kind = IP_KIND_TABLET;
        want_grab = true;
    } else if (contacts) {
        if (direct || !pointer) {
            if (!g_coord.grab_touch) {
                close(fd);
                return;
            }
            cfg.kind = IP_KIND_TOUCHSCREEN;
            want_grab = true;
        } else {
            if (!g_coord.grab_pointer) {
                close(fd);
                return;
            }
            cfg.kind = IP_KIND_TOUCHPAD;
            cfg.clickpad = TEST_BIT_IP(INPUT_PROP_BUTTONPAD, prop) || (click && !TEST_BIT_IP(BTN_RIGHT, key));
            want_grab = true;
        }
    } else if (rel_xy) {
        if (!g_coord.grab_pointer) {
            close(fd);
            return;
        }
        cfg.kind = IP_KIND_KEYBOARD_MOUSE;
        want_grab = true;
    } else if (TEST_BIT_IP(EV_KEY, ev)) {
        if (!g_coord.grab_keyboard) {
            close(fd);
            return;
        }
        cfg.kind = IP_KIND_KEYBOARD_MOUSE;
        want_grab = true;
    } else {
        close(fd);
        return;
    }

    if (cfg.kind == IP_KIND_TOUCHSCREEN || cfg.kind == IP_KIND_TOUCHPAD || cfg.kind == IP_KIND_TABLET) {
        cfg.protocol_b = TEST_BIT_IP(ABS_MT_SLOT, abs);
        if (cfg.protocol_b) {
            struct input_absinfo slot_info;
            if (query_ioctl(fd, EVIOCGABS(ABS_MT_SLOT), &slot_info) == 0) {
                cfg.slot_min = slot_info.minimum;
                cfg.slot_max = slot_info.maximum;
            } else {
                cfg.slot_min = 0;
                cfg.slot_max = IP_MAX_HW_SLOTS - 1;
            }
        }
        struct input_absinfo ax, ay;
        memset(&ax, 0, sizeof(ax));
        memset(&ay, 0, sizeof(ay));
        if (mt) {
            (void)query_ioctl(fd, EVIOCGABS(ABS_MT_POSITION_X), &ax);
            (void)query_ioctl(fd, EVIOCGABS(ABS_MT_POSITION_Y), &ay);
        }
        if (ax.maximum <= ax.minimum && TEST_BIT_IP(ABS_X, abs))
            (void)query_ioctl(fd, EVIOCGABS(ABS_X), &ax);
        if (ay.maximum <= ay.minimum && TEST_BIT_IP(ABS_Y, abs))
            (void)query_ioctl(fd, EVIOCGABS(ABS_Y), &ay);
        cfg.abs_x_min = ax.minimum;
        cfg.abs_x_max = ax.maximum;
        cfg.abs_y_min = ay.minimum;
        cfg.abs_y_max = ay.maximum;
    }

    if (!ip_dev_mgr_add_fd(&g_coord.dev_mgr, fd, path, &cfg, want_grab, NULL, NULL)) {
        close(fd);
    }
}

static void scan_dev_input(void)
{
    DIR *dir = opendir("/dev/input");
    if (!dir)
        return;
    struct dirent *de;
    while ((de = readdir(dir)) != NULL) {
        if (strncmp(de->d_name, "event", 5) != 0)
            continue;
        if (strlen(de->d_name) > 100)
            continue;
        char path[128];
        snprintf(path, sizeof(path), "/dev/input/%.100s", de->d_name);
        try_add_evdev_node(path);
    }
    closedir(dir);
}

static void *hotplug_worker(void *arg)
{
    (void)arg;
    int inot_fd = inotify_init1(IN_NONBLOCK | IN_CLOEXEC);
    int wd = (inot_fd >= 0) ? inotify_add_watch(inot_fd, "/dev/input", IN_CREATE | IN_DELETE) : -1;

    scan_dev_input();

    struct pollfd pfds[2];
    for (;;) {
        pthread_mutex_lock(&g_coord.lock);
        bool stop = g_coord.hotplug_stop;
        int wake_rd = g_coord.hotplug_wake_pipe[0];
        pthread_mutex_unlock(&g_coord.lock);
        if (stop)
            break;

        nfds_t nfds = 0;
        if (wake_rd >= 0) {
            pfds[nfds].fd = wake_rd;
            pfds[nfds].events = POLLIN;
            pfds[nfds].revents = 0;
            nfds++;
        }
        if (inot_fd >= 0 && wd >= 0) {
            pfds[nfds].fd = inot_fd;
            pfds[nfds].events = POLLIN;
            pfds[nfds].revents = 0;
            nfds++;
        }
        if (nfds == 0)
            break;

        int rc = poll(pfds, nfds, 1000);
        if (rc <= 0)
            continue;
        if (wake_rd >= 0 && (pfds[0].revents & POLLIN)) {
            uint8_t buf[32];
            while (read(wake_rd, buf, sizeof(buf)) > 0) {
            }
        }
        if (inot_fd >= 0 && nfds > 1 && (pfds[1].revents & POLLIN)) {
            char evbuf[1024];
            ssize_t n = read(inot_fd, evbuf, sizeof(evbuf));
            if (n > 0) {
                ssize_t off = 0;
                while (off < n) {
                    const struct inotify_event *ie =
                        (const struct inotify_event *)(evbuf + off);
                    if (ie->len > 0 && strncmp(ie->name, "event", 5) == 0 && strlen(ie->name) <= 100) {
                        char path[128];
                        snprintf(path, sizeof(path), "/dev/input/%.100s", ie->name);
                        if (ie->mask & IN_CREATE) {
                            try_add_evdev_node(path);
                        } else if (ie->mask & IN_DELETE) {
                            int rm_idx = -1;
                            uint64_t rm_gen = 0;
                            pthread_mutex_lock(&g_coord.dev_mgr.mgr_lock);
                            for (int i = 0; i < IP_MAX_DEVICES; i++) {
                                if (g_coord.dev_mgr.slots[i].active &&
                                    strcmp(g_coord.dev_mgr.slots[i].path, path) == 0) {
                                    rm_idx = i;
                                    rm_gen = g_coord.dev_mgr.slots[i].generation;
                                    break;
                                }
                            }
                            pthread_mutex_unlock(&g_coord.dev_mgr.mgr_lock);
                            if (rm_idx >= 0)
                                (void)ip_dev_mgr_remove_device(&g_coord.dev_mgr, rm_idx, rm_gen);
                        }
                    }
                    off += (ssize_t)(sizeof(struct inotify_event) + ie->len);
                }
            }
        }
    }
    if (inot_fd >= 0)
        close(inot_fd);
    return NULL;
}

static void init_coord_once_locked(void)
{
    if (g_coord.initialized)
        return;

    ip_hud_sink_t hs;
    memset(&hs, 0, sizeof(hs));
    hs.on_hud_touch = router_on_hud_touch;
    hs.on_local_shortcut = router_on_local_shortcut;
    ip_router_init(&g_coord.router, NULL, &hs);

    ip_cb_sink_t cbs;
    memset(&cbs, 0, sizeof(cbs));
    cbs.on_hud_touch = cb_sink_hud_touch;
    cbs.on_hud_cancel_all = cb_sink_hud_cancel_all;
    cbs.on_local_shortcut = cb_sink_local_shortcut;
    cbs.on_input_state = cb_sink_input_state;
    ip_cb_queue_init(&g_coord.cb_queue, &cbs);

    ip_dev_mgr_init(&g_coord.dev_mgr, &g_coord.router, NULL);
    g_coord.initialized = true;
}

bool ip_coord_start(JNIEnv *env,
                    jobject cb_target,
                    bool grab_touch,
                    bool grab_pointer,
                    bool grab_keyboard,
                    bool ema_enabled,
                    float ema_alpha)
{
    if (!env)
        return false;

    pthread_mutex_lock(&g_coord.lock);
    init_coord_once_locked();

    if (!g_coord.jvm)
        (void)(*env)->GetJavaVM(env, &g_coord.jvm);

    if (g_coord.cb_target) {
        (*env)->DeleteGlobalRef(env, g_coord.cb_target);
        g_coord.cb_target = NULL;
    }
    if (cb_target) {
        g_coord.cb_target = (*env)->NewGlobalRef(env, cb_target);
        jclass cls = (*env)->GetObjectClass(env, cb_target);
        if (cls) {
            g_coord.mid_hud_touch = (*env)->GetMethodID(
                env, cls, "onHudTouch", "(JIIFFIJIJ)V");
            if ((*env)->ExceptionCheck(env)) {
                (*env)->ExceptionClear(env);
                g_coord.mid_hud_touch = NULL;
            }
            g_coord.mid_hud_cancel = (*env)->GetMethodID(
                env, cls, "onHudCancelAll", "(JJ)V");
            if ((*env)->ExceptionCheck(env)) {
                (*env)->ExceptionClear(env);
                g_coord.mid_hud_cancel = NULL;
            }
            g_coord.mid_local_shortcut = (*env)->GetMethodID(
                env, cls, "onLocalShortcut", "(JI)V");
            if ((*env)->ExceptionCheck(env)) {
                (*env)->ExceptionClear(env);
                g_coord.mid_local_shortcut = NULL;
            }
            g_coord.mid_input_state = (*env)->GetMethodID(
                env, cls, "onNativeInputState", "(JIJJJ)V");
            if ((*env)->ExceptionCheck(env)) {
                (*env)->ExceptionClear(env);
                g_coord.mid_input_state = NULL;
            }
            (*env)->DeleteLocalRef(env, cls);
        }
    }

    g_coord.grab_touch = grab_touch;
    g_coord.grab_pointer = grab_pointer;
    g_coord.grab_keyboard = grab_keyboard;
    g_coord.ema_enabled = ema_enabled;
    g_coord.ema_alpha = ema_alpha;

    pthread_mutex_lock(&g_coord.dev_mgr.mgr_lock);
    for (int i = 0; i < IP_MAX_DEVICES; i++) {
        if (g_coord.dev_mgr.slots[i].active) {
            g_coord.dev_mgr.slots[i].decoder.cfg.ema_enabled = ema_enabled;
            g_coord.dev_mgr.slots[i].decoder.cfg.ema_alpha = ema_alpha;
        }
    }
    pthread_mutex_unlock(&g_coord.dev_mgr.mgr_lock);

    if (g_coord.running) {
        pthread_mutex_unlock(&g_coord.lock);
        return true;
    }

    if (!ip_cb_queue_start(&g_coord.cb_queue) || !ip_dev_mgr_start(&g_coord.dev_mgr)) {
        ip_dev_mgr_stop(&g_coord.dev_mgr);
        ip_cb_queue_stop(&g_coord.cb_queue);
        pthread_mutex_unlock(&g_coord.lock);
        return false;
    }

    wc_input_target_hooks_t hooks;
    hooks.on_surface_ready = coord_hook_surface_ready;
    hooks.on_invalidate_target = coord_hook_invalidate_target;
    (void)wc_set_input_target_hooks(&hooks);

    if (pipe2(g_coord.hotplug_wake_pipe, O_NONBLOCK | O_CLOEXEC) == 0) {
        g_coord.hotplug_stop = false;
        if (pthread_create(&g_coord.hotplug_thread, NULL, hotplug_worker, NULL) == 0) {
            g_coord.hotplug_running = true;
        } else {
            close(g_coord.hotplug_wake_pipe[0]);
            close(g_coord.hotplug_wake_pipe[1]);
            g_coord.hotplug_wake_pipe[0] = -1;
            g_coord.hotplug_wake_pipe[1] = -1;
        }
    }

    g_coord.running = true;
    pthread_mutex_unlock(&g_coord.lock);
    return true;
}

void ip_coord_stop(void)
{
    pthread_mutex_lock(&g_coord.lock);
    if (!g_coord.initialized || !g_coord.running) {
        pthread_mutex_unlock(&g_coord.lock);
        return;
    }
    g_coord.hotplug_stop = true;
    if (g_coord.hotplug_wake_pipe[1] >= 0) {
        uint8_t b = 1;
        ssize_t n = write(g_coord.hotplug_wake_pipe[1], &b, 1);
        (void)n;
    }
    bool join_hotplug = g_coord.hotplug_running;
    pthread_t hp = g_coord.hotplug_thread;
    g_coord.hotplug_running = false;
    g_coord.running = false;
    g_coord.active_session_id = 0;
    pthread_mutex_unlock(&g_coord.lock);

    if (join_hotplug)
        pthread_join(hp, NULL);

    pthread_mutex_lock(&g_coord.lock);
    if (g_coord.hotplug_wake_pipe[0] >= 0) {
        close(g_coord.hotplug_wake_pipe[0]);
        g_coord.hotplug_wake_pipe[0] = -1;
    }
    if (g_coord.hotplug_wake_pipe[1] >= 0) {
        close(g_coord.hotplug_wake_pipe[1]);
        g_coord.hotplug_wake_pipe[1] = -1;
    }
    pthread_mutex_unlock(&g_coord.lock);

    (void)wc_set_input_target_hooks(NULL);
    (void)ip_router_set_target(&g_coord.router, NULL);
    ip_dev_mgr_stop(&g_coord.dev_mgr);
    ip_cb_queue_stop(&g_coord.cb_queue);
}

bool ip_coord_set_target(struct consumer_state *s, uint64_t session_id)
{
    pthread_mutex_lock(&g_coord.lock);
    init_coord_once_locked();
    bool ok = ip_router_set_target(&g_coord.router, s);
    if (ok) {
        g_coord.active_session_id = (s != NULL) ? session_id : 0;
    }
    pthread_mutex_unlock(&g_coord.lock);
    return ok;
}

void ip_coord_update_viewport(int32_t rotation,
                              float phys_w,
                              float phys_h,
                              float vp_x,
                              float vp_y,
                              float vp_w,
                              float vp_h,
                              float core_w,
                              float core_h,
                              bool auto_stretch,
                              uint64_t layout_version,
                              const float *hud_rects_flat,
                              size_t rect_count)
{
    pthread_mutex_lock(&g_coord.lock);
    init_coord_once_locked();

    ip_viewport_t vp;
    memset(&vp, 0, sizeof(vp));
    vp.rotation = rotation;
    vp.phys_width = phys_w;
    vp.phys_height = phys_h;
    vp.vp_x = vp_x;
    vp.vp_y = vp_y;
    vp.vp_w = vp_w;
    vp.vp_h = vp_h;
    vp.core_w = core_w;
    vp.core_h = core_h;
    vp.auto_stretch = auto_stretch;
    vp.layout_version = layout_version;

    ip_hud_rect_t rects[IP_MAX_HUD_RECTS];
    size_t n = rect_count;
    if (n > IP_MAX_HUD_RECTS)
        n = IP_MAX_HUD_RECTS;
    for (size_t i = 0; i < n; i++) {
        rects[i].left = hud_rects_flat[i * 4 + 0];
        rects[i].top = hud_rects_flat[i * 4 + 1];
        rects[i].right = hud_rects_flat[i * 4 + 2];
        rects[i].bottom = hud_rects_flat[i * 4 + 3];
    }

    ip_router_update_viewport(&g_coord.router, &vp, rects, n);
    pthread_mutex_unlock(&g_coord.lock);
}

void ip_coord_update_prefs(bool ema_enabled,
                           float ema_alpha,
                           const uint16_t *shortcuts,
                           size_t shortcut_count)
{
    pthread_mutex_lock(&g_coord.lock);
    init_coord_once_locked();
    g_coord.ema_enabled = ema_enabled;
    g_coord.ema_alpha = ema_alpha;

    pthread_mutex_lock(&g_coord.dev_mgr.mgr_lock);
    for (int i = 0; i < IP_MAX_DEVICES; i++) {
        if (g_coord.dev_mgr.slots[i].active) {
            g_coord.dev_mgr.slots[i].decoder.cfg.ema_enabled = ema_enabled;
            g_coord.dev_mgr.slots[i].decoder.cfg.ema_alpha = ema_alpha;
        }
    }
    pthread_mutex_unlock(&g_coord.dev_mgr.mgr_lock);

    ip_shortcut_rule_t rules[IP_MAX_SHORTCUTS];
    size_t n = shortcut_count;
    if (n > IP_MAX_SHORTCUTS)
        n = IP_MAX_SHORTCUTS;
    for (size_t i = 0; i < n; i++) {
        rules[i].keycode = shortcuts[i];
    }
    ip_router_set_shortcuts(&g_coord.router, rules, n);
    pthread_mutex_unlock(&g_coord.lock);
}
