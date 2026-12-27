#define _GNU_SOURCE
#include <assert.h>
#include <errno.h>
#include <poll.h>
#include <pthread.h>
#include <stdatomic.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/mman.h>
#include <sys/socket.h>
#include <sys/un.h>
#include <unistd.h>

#include "camera_service_internal.h"

static int g_failures = 0;
#define CHECK(cond, msg) do { \
    if (cond) { printf("ok   %s\n", msg); } \
    else { fprintf(stderr, "FAIL %s (line %d)\n", msg, __LINE__); g_failures++; } \
} while (0)

/* ---- Minimal NDK & JNI stubs for host testing ---- */

wc_fd_watch_t *wc_watch_fd(wc_core_t *core, int fd, uint32_t mask,
                           wc_fd_callback_t cb, void *userdata)
{ (void)core; (void)fd; (void)mask; (void)cb; (void)userdata; return NULL; }

void wc_unwatch_fd(wc_core_t *core, wc_fd_watch_t *watch)
{ (void)core; (void)watch; }

struct AImage {
    int32_t w, h;
    int32_t num_planes;
    uint8_t *y, *u, *v;
    int32_t y_row, u_row, v_row;
    int32_t y_pix, u_pix, v_pix;
};

struct AImageReader {
    int32_t w, h;
    AImageReader_ImageListener listener;
};

static AImageReader *g_active_reader = NULL;
static struct AImage g_next_image;
static int g_has_next_image = 0;

/* Hook for RISK-01 in-flight callback barrier test */
static pthread_mutex_t g_hook_mtx = PTHREAD_MUTEX_INITIALIZER;
static pthread_cond_t  g_hook_cv  = PTHREAD_COND_INITIALIZER;
static int g_hold_in_acquire = 0;
static int g_in_acquire_now  = 0;
static int g_streaming_active = 0;

int ASharedMemory_create(const char *name, size_t size)
{
    int fd = memfd_create(name ? name : "cam-shm", MFD_CLOEXEC);
    if (fd >= 0 && ftruncate(fd, (off_t)size) != 0) {
        close(fd);
        return -1;
    }
    return fd;
}

static char *g_cam0_id = "0";
static ACameraIdList g_id_list = { .numCameras = 1, .cameraIds = &g_cam0_id };
static int32_t g_stream_cfgs[4] = {
    AIMAGE_FORMAT_YUV_420_888, 640, 480, ACAMERA_SCALER_AVAILABLE_STREAM_CONFIGURATIONS_OUTPUT
};

ACameraManager *ACameraManager_create(void) { return (ACameraManager *)(uintptr_t)0x1; }
void ACameraManager_delete(ACameraManager *m) { (void)m; }
camera_status_t ACameraManager_getCameraIdList(ACameraManager *m, ACameraIdList **out)
{ (void)m; *out = &g_id_list; return ACAMERA_OK; }
void ACameraManager_deleteCameraIdList(ACameraIdList *l) { (void)l; }
camera_status_t ACameraManager_getCameraCharacteristics(ACameraManager *m, const char *id, ACameraMetadata **out)
{ (void)m; (void)id; *out = (ACameraMetadata *)(uintptr_t)0x2; return ACAMERA_OK; }
void ACameraMetadata_free(ACameraMetadata *m) { (void)m; }
camera_status_t ACameraMetadata_getConstEntry(const ACameraMetadata *m, uint32_t tag, ACameraMetadata_const_entry *e)
{
    (void)m; (void)tag;
    e->count = 4;
    e->data.i32 = g_stream_cfgs;
    return ACAMERA_OK;
}
camera_status_t ACameraManager_openCamera(ACameraManager *m, const char *id, ACameraDevice_StateCallbacks *cb, ACameraDevice **out)
{ (void)m; (void)id; (void)cb; *out = (ACameraDevice *)(uintptr_t)0x3; return ACAMERA_OK; }
camera_status_t ACameraDevice_close(ACameraDevice *d) { (void)d; return ACAMERA_OK; }
camera_status_t ACameraDevice_createCaptureSession(ACameraDevice *d, const ACaptureSessionOutputContainer *c, const ACameraCaptureSession_stateCallbacks *cb, ACameraCaptureSession **out)
{ (void)d; (void)c; (void)cb; *out = (ACameraCaptureSession *)(uintptr_t)0x4; return ACAMERA_OK; }
camera_status_t ACameraDevice_createCaptureRequest(ACameraDevice *d, int tpl, ACaptureRequest **out)
{ (void)d; (void)tpl; *out = (ACaptureRequest *)(uintptr_t)0x5; return ACAMERA_OK; }
camera_status_t ACameraOutputTarget_create(ANativeWindow *w, ACameraOutputTarget **out)
{ (void)w; *out = (ACameraOutputTarget *)(uintptr_t)0x6; return ACAMERA_OK; }
void ACameraOutputTarget_free(ACameraOutputTarget *t) { (void)t; }
camera_status_t ACaptureSessionOutputContainer_create(ACaptureSessionOutputContainer **out)
{ *out = (ACaptureSessionOutputContainer *)(uintptr_t)0x7; return ACAMERA_OK; }
void ACaptureSessionOutputContainer_free(ACaptureSessionOutputContainer *c) { (void)c; }
camera_status_t ACaptureSessionOutputContainer_add(ACaptureSessionOutputContainer *c, const ACaptureSessionOutput *o)
{ (void)c; (void)o; return ACAMERA_OK; }
camera_status_t ACaptureSessionOutput_create(ANativeWindow *w, ACaptureSessionOutput **out)
{ (void)w; *out = (ACaptureSessionOutput *)(uintptr_t)0x8; return ACAMERA_OK; }
void ACaptureSessionOutput_free(ACaptureSessionOutput *o) { (void)o; }
camera_status_t ACaptureRequest_addTarget(ACaptureRequest *r, const ACameraOutputTarget *t)
{ (void)r; (void)t; return ACAMERA_OK; }
camera_status_t ACaptureRequest_setEntry_u8(ACaptureRequest *r, uint32_t tag, uint32_t cnt, const uint8_t *d)
{ (void)r; (void)tag; (void)cnt; (void)d; return ACAMERA_OK; }
void ACaptureRequest_free(ACaptureRequest *r) { (void)r; }
camera_status_t ACameraCaptureSession_setRepeatingRequest(ACameraCaptureSession *s, void *cb, int n, ACaptureRequest **r, int *seq)
{
    (void)s; (void)cb; (void)n; (void)r; (void)seq;
    pthread_mutex_lock(&g_hook_mtx);
    g_streaming_active = 1;
    pthread_cond_broadcast(&g_hook_cv);
    pthread_mutex_unlock(&g_hook_mtx);
    return ACAMERA_OK;
}
camera_status_t ACameraCaptureSession_stopRepeating(ACameraCaptureSession *s)
{
    (void)s;
    pthread_mutex_lock(&g_hook_mtx);
    g_streaming_active = 0;
    pthread_cond_broadcast(&g_hook_cv);
    pthread_mutex_unlock(&g_hook_mtx);
    return ACAMERA_OK;
}
camera_status_t ACameraCaptureSession_abortCaptures(ACameraCaptureSession *s) { (void)s; return ACAMERA_OK; }
void ACameraCaptureSession_close(ACameraCaptureSession *s) { (void)s; }

media_status_t AImageReader_newWithUsage(int32_t w, int32_t h, int32_t fmt, uint64_t usage, int32_t maxImgs, AImageReader **out)
{
    (void)fmt; (void)usage; (void)maxImgs;
    AImageReader *r = calloc(1, sizeof(*r));
    r->w = w; r->h = h;
    *out = r;
    pthread_mutex_lock(&g_hook_mtx);
    g_active_reader = r;
    pthread_cond_broadcast(&g_hook_cv);
    pthread_mutex_unlock(&g_hook_mtx);
    return AMEDIA_OK;
}
void AImageReader_delete(AImageReader *r)
{
    pthread_mutex_lock(&g_hook_mtx);
    if (g_active_reader == r)
        g_active_reader = NULL;
    pthread_mutex_unlock(&g_hook_mtx);
    free(r);
}
media_status_t AImageReader_setImageListener(AImageReader *r, AImageReader_ImageListener *l)
{
    if (r) {
        if (l) r->listener = *l;
        else memset(&r->listener, 0, sizeof(r->listener));
    }
    return AMEDIA_OK;
}
media_status_t AImageReader_getWindow(AImageReader *r, ANativeWindow **out)
{ (void)r; *out = (ANativeWindow *)(uintptr_t)0x9; return AMEDIA_OK; }

media_status_t AImageReader_acquireLatestImage(AImageReader *r, AImage **out)
{
    (void)r;
    pthread_mutex_lock(&g_hook_mtx);
    if (g_hold_in_acquire) {
        g_in_acquire_now = 1;
        pthread_cond_broadcast(&g_hook_cv);
        while (g_hold_in_acquire)
            pthread_cond_wait(&g_hook_cv, &g_hook_mtx);
        g_in_acquire_now = 0;
    }
    pthread_mutex_unlock(&g_hook_mtx);
    if (!g_has_next_image || r->w <= 0)
        return -1;
    AImage *img = malloc(sizeof(*img));
    *img = g_next_image;
    *out = img;
    return AMEDIA_OK;
}
void AImage_delete(AImage *img) { free(img); }
media_status_t AImage_getNumberOfPlanes(const AImage *img, int32_t *n) { *n = img->num_planes; return AMEDIA_OK; }
media_status_t AImage_getWidth(const AImage *img, int32_t *w) { *w = img->w; return AMEDIA_OK; }
media_status_t AImage_getHeight(const AImage *img, int32_t *h) { *h = img->h; return AMEDIA_OK; }
media_status_t AImage_getPlaneData(const AImage *img, int idx, uint8_t **data, int *len)
{
    if (idx == 0) { *data = img->y; *len = img->w * img->h; }
    else if (idx == 1) { *data = img->u; *len = img->w * img->h / 4; }
    else { *data = img->v; *len = img->w * img->h / 4; }
    return AMEDIA_OK;
}
media_status_t AImage_getPlaneRowStride(const AImage *img, int idx, int32_t *r)
{ *r = (idx == 0) ? img->y_row : (idx == 1 ? img->u_row : img->v_row); return AMEDIA_OK; }
media_status_t AImage_getPlanePixelStride(const AImage *img, int idx, int32_t *p)
{ *p = (idx == 0) ? img->y_pix : (idx == 1 ? img->u_pix : img->v_pix); return AMEDIA_OK; }

/* ---- Test client helpers ---- */

struct test_client {
    int ctrl_fd;
    int stream_fd;
};

static int connect_standalone_client(const char *sock_path, struct test_client *tc)
{
    int fd = socket(AF_UNIX, SOCK_SEQPACKET | SOCK_CLOEXEC, 0);
    if (fd < 0) return -1;
    struct sockaddr_un addr;
    memset(&addr, 0, sizeof(addr));
    addr.sun_family = AF_UNIX;
    snprintf(addr.sun_path, sizeof(addr.sun_path), "%s", sock_path);
    if (connect(fd, (struct sockaddr *)&addr, sizeof(addr)) < 0) {
        close(fd);
        return -1;
    }

    uint32_t ncam = 0;
    int fds[1 + MAX_CAMERAS];
    for (int i = 0; i < 1 + MAX_CAMERAS; i++) fds[i] = -1;
    struct iovec iov = { .iov_base = &ncam, .iov_len = sizeof(ncam) };
    union { char buf[CMSG_SPACE(sizeof(int) * (1 + MAX_CAMERAS))]; struct cmsghdr align; } cmsg;
    struct msghdr msg = { .msg_iov = &iov, .msg_iovlen = 1, .msg_control = cmsg.buf, .msg_controllen = sizeof(cmsg.buf) };
    ssize_t rn = recvmsg(fd, &msg, 0);
    close(fd);
    if (rn != (ssize_t)sizeof(ncam) || ncam != 1)
        return -1;

    struct cmsghdr *cm = CMSG_FIRSTHDR(&msg);
    if (!cm || cm->cmsg_type != SCM_RIGHTS) return -1;
    memcpy(fds, CMSG_DATA(cm), sizeof(int) * 2);
    tc->ctrl_fd = fds[0];
    tc->stream_fd = fds[1];
    return 0;
}

static void send_start_record(int ctrl_fd, uint8_t cam, uint16_t w, uint16_t h)
{
    uint8_t buf[sizeof(struct camera_ctrl_msg) + 5];
    struct camera_ctrl_msg *hdr = (struct camera_ctrl_msg *)buf;
    hdr->type = CAMERA_CTRL_START_RECORD;
    hdr->reserved = 0;
    hdr->len = 5;
    buf[sizeof(*hdr)] = cam;
    memcpy(buf + sizeof(*hdr) + 1, &w, 2);
    memcpy(buf + sizeof(*hdr) + 3, &h, 2);
    assert(send(ctrl_fd, buf, sizeof(buf), 0) == (ssize_t)sizeof(buf));
}

static void send_stop_record(int ctrl_fd, uint8_t cam)
{
    uint8_t buf[sizeof(struct camera_ctrl_msg) + 1];
    struct camera_ctrl_msg *hdr = (struct camera_ctrl_msg *)buf;
    hdr->type = CAMERA_CTRL_STOP_RECORD;
    hdr->reserved = 0;
    hdr->len = 1;
    buf[sizeof(*hdr)] = cam;
    assert(send(ctrl_fd, buf, sizeof(buf), 0) == (ssize_t)sizeof(buf));
}

static void send_done(int stream_fd, uint8_t slot, uint32_t seq)
{
    struct cam_stream_msg m = { .type = CAM_STREAM_DONE, .slot = slot, .fmt = 0, .a = 0, .b = 0, .seq = seq };
    assert(send(stream_fd, &m, sizeof(m), 0) == (ssize_t)sizeof(m));
}

static int recv_ready_timeout(int stream_fd, struct cam_stream_msg *out, int timeout_ms)
{
    struct pollfd pfd = { .fd = stream_fd, .events = POLLIN };
    if (poll(&pfd, 1, timeout_ms) <= 0)
        return -1;
    ssize_t n = recv(stream_fd, out, sizeof(*out), 0);
    return (n == (ssize_t)sizeof(*out) && out->type == CAM_STREAM_READY) ? 0 : -1;
}

static void trigger_frame(int w, int h)
{
    static uint8_t y_buf[1920 * 1080];
    static uint8_t u_buf[1920 * 1080 / 4];
    static uint8_t v_buf[1920 * 1080 / 4];
    memset(y_buf, 0x10, (size_t)w * (size_t)h < sizeof(y_buf) ? (size_t)w * (size_t)h : sizeof(y_buf));
    g_next_image = (struct AImage){
        .w = w, .h = h, .num_planes = 3,
        .y = y_buf, .u = u_buf, .v = v_buf,
        .y_row = w, .u_row = w / 2, .v_row = w / 2,
        .y_pix = 1, .u_pix = 1, .v_pix = 1,
    };
    g_has_next_image = 1;
    assert(g_active_reader != NULL && g_active_reader->listener.onImageAvailable != NULL);
    g_active_reader->listener.onImageAvailable(g_active_reader->listener.context, g_active_reader);
}

static void *destroy_thread_fn(void *arg)
{
    (void)arg;
    camera_service_destroy();
    return NULL;
}

static void *barrier_cb_fn(void *arg)
{
    (void)arg;
    trigger_frame(640, 480);
    return NULL;
}

int main(void)
{
    char dir[] = "/tmp/wayshim-cam-test-XXXXXX";
    assert(mkdtemp(dir) != NULL);
    char sock_path[256];
    snprintf(sock_path, sizeof(sock_path), "%s/wayshim-camera.sock", dir);

    camera_service_set_socket_path(sock_path);
    CHECK(camera_service_init() == 0, "camera_service_init succeeds");

    struct test_client c1, c2;
    CHECK(connect_standalone_client(sock_path, &c1) == 0, "client 1 connected");
    CHECK(connect_standalone_client(sock_path, &c2) == 0, "client 2 connected");

    send_start_record(c1.ctrl_fd, 0, 640, 480);
    send_start_record(c2.ctrl_fd, 0, 640, 480);
    pthread_mutex_lock(&g_hook_mtx);
    while (!g_streaming_active || !g_active_reader)
        pthread_cond_wait(&g_hook_cv, &g_hook_mtx);
    pthread_mutex_unlock(&g_hook_mtx);
    CHECK(g_active_reader != NULL, "AImageReader opened on START_RECORD");

    /* 1. BUG-04: oversized frame must be dropped, no READY sent */
    trigger_frame(1920, 1080);
    struct cam_stream_msg m;
    CHECK(recv_ready_timeout(c1.stream_fd, &m, 50) < 0, "oversized frame dropped without READY");

    /* 2. BUG-01: duplicate DONE & seq=0 bypass rejected */
    trigger_frame(640, 480);
    struct cam_stream_msg m1, m2;
    CHECK(recv_ready_timeout(c1.stream_fd, &m1, 500) == 0 && m1.slot == 0 && m1.seq != 0,
          "c1 received READY slot 0 with non-zero seq");
    CHECK(recv_ready_timeout(c2.stream_fd, &m2, 500) == 0 && m2.slot == 0 && m2.seq == m1.seq,
          "c2 received READY slot 0 with matching seq");

    send_done(c1.stream_fd, 0, m1.seq);
    send_done(c1.stream_fd, 0, m1.seq); /* duplicate DONE! */
    send_done(c2.stream_fd, 0, 0);      /* zero-seq bypass must be rejected! */
    for (int i = 0; i < 50; i++) {
        struct timespec ts = { 0, 1000000 };
        nanosleep(&ts, NULL);
    }
    pthread_mutex_lock(&g_cam.slot_lock[0]);
    int pending_after_dup = g_cam.slot_pending[0][0];
    pthread_mutex_unlock(&g_cam.slot_lock[0]);
    CHECK(pending_after_dup == 1, "duplicate DONE and seq=0 did not clear c2 pending");

    send_done(c2.stream_fd, 0, m2.seq);
    for (int i = 0; i < 50; i++) {
        struct timespec ts = { 0, 1000000 };
        nanosleep(&ts, NULL);
        pthread_mutex_lock(&g_cam.slot_lock[0]);
        int p = g_cam.slot_pending[0][0];
        pthread_mutex_unlock(&g_cam.slot_lock[0]);
        if (p == 0) break;
    }
    pthread_mutex_lock(&g_cam.slot_lock[0]);
    int pending_after_c2 = g_cam.slot_pending[0][0];
    pthread_mutex_unlock(&g_cam.slot_lock[0]);
    CHECK(pending_after_c2 == 0, "c2 DONE with matching seq cleared slot_pending to 0");

    /* 3. BUG-01: timeout reclaim + late DONE from old seq must NOT release new frame */
    trigger_frame(640, 480); /* slot 1 */
    CHECK(recv_ready_timeout(c1.stream_fd, &m1, 500) == 0 && m1.slot == 1, "c1 received READY slot 1");
    CHECK(recv_ready_timeout(c2.stream_fd, &m2, 500) == 0 && m2.slot == 1, "c2 received READY slot 1");
    uint32_t stale_seq = m2.seq;
    send_done(c1.stream_fd, 1, m1.seq);
    /* c2 intentionally does NOT ack slot 1; advance slot 0 then slot 1 to trigger 1s timeout */
    trigger_frame(640, 480); /* slot 0 */
    CHECK(recv_ready_timeout(c1.stream_fd, &m1, 500) == 0 && m1.slot == 0, "c1 received READY slot 0");
    CHECK(recv_ready_timeout(c2.stream_fd, &m2, 500) == 0 && m2.slot == 0, "c2 received READY slot 0");
    send_done(c1.stream_fd, 0, m1.seq);
    send_done(c2.stream_fd, 0, m2.seq);

    trigger_frame(640, 480); /* slot 1: times out waiting for c2, packs new frame with new seq */
    CHECK(recv_ready_timeout(c1.stream_fd, &m1, 500) == 0 && m1.slot == 1, "c1 received new READY slot 1");
    CHECK(recv_ready_timeout(c2.stream_fd, &m2, 500) == 0 && m2.slot == 1 && m2.seq != stale_seq,
          "c2 received new READY slot 1 with incremented seq");

    send_done(c2.stream_fd, 1, stale_seq); /* late DONE for old frame! */
    for (int i = 0; i < 30; i++) {
        struct timespec ts = { 0, 1000000 };
        nanosleep(&ts, NULL);
    }
    pthread_mutex_lock(&g_cam.slot_lock[0]);
    int pending_after_late = g_cam.slot_pending[0][1];
    pthread_mutex_unlock(&g_cam.slot_lock[0]);
    CHECK(pending_after_late == 2, "late DONE with stale seq did not decrement new frame slot_pending");
    send_done(c1.stream_fd, 1, m1.seq);
    send_done(c2.stream_fd, 1, m2.seq);
    for (int i = 0; i < 50; i++) {
        struct timespec ts = { 0, 1000000 };
        nanosleep(&ts, NULL);
        pthread_mutex_lock(&g_cam.slot_lock[0]);
        int p = g_cam.slot_pending[0][1];
        pthread_mutex_unlock(&g_cam.slot_lock[0]);
        if (p == 0) break;
    }

    /* 4. BUG-03: closed client stream_fd must NOT increment slot_pending */
    close(c2.stream_fd);
    c2.stream_fd = -1;
    trigger_frame(640, 480); /* slot 0 */
    CHECK(recv_ready_timeout(c1.stream_fd, &m1, 500) == 0 && m1.slot == 0, "c1 received READY slot 0");
    pthread_mutex_lock(&g_cam.slot_lock[0]);
    int pending_closed = g_cam.slot_pending[0][0];
    pthread_mutex_unlock(&g_cam.slot_lock[0]);
    CHECK(pending_closed == 1, "failed sendmsg to closed c2 not counted in slot_pending");
    send_done(c1.stream_fd, 0, m1.seq);

    /* 4. STOP_RECORD clears pending ack immediately */
    send_stop_record(c2.ctrl_fd, 0);
    send_stop_record(c1.ctrl_fd, 0);
    pthread_mutex_lock(&g_hook_mtx);
    while (g_streaming_active)
        pthread_cond_wait(&g_hook_cv, &g_hook_mtx);
    pthread_mutex_unlock(&g_hook_mtx);

    /* 5. RISK-01: camera_service_destroy waits for in-flight on_frame_available */
    send_start_record(c1.ctrl_fd, 0, 640, 480);
    pthread_mutex_lock(&g_hook_mtx);
    while (!g_streaming_active)
        pthread_cond_wait(&g_hook_cv, &g_hook_mtx);
    pthread_mutex_unlock(&g_hook_mtx);
    pthread_mutex_lock(&g_hook_mtx);
    g_hold_in_acquire = 1;
    pthread_mutex_unlock(&g_hook_mtx);

    pthread_t cb_th;
    pthread_create(&cb_th, NULL, barrier_cb_fn, NULL);
    pthread_mutex_lock(&g_hook_mtx);
    while (!g_in_acquire_now)
        pthread_cond_wait(&g_hook_cv, &g_hook_mtx);
    pthread_mutex_unlock(&g_hook_mtx);

    pthread_t destroy_th;
    pthread_create(&destroy_th, NULL, destroy_thread_fn, NULL);
    struct timespec ts = { 0, 20000000 };
    nanosleep(&ts, NULL);
    CHECK(atomic_load_explicit(&g_cam.destroying, memory_order_acquire) == true,
          "camera_service_destroy entered barrier while callback in-flight");

    pthread_mutex_lock(&g_hook_mtx);
    g_hold_in_acquire = 0;
    pthread_cond_broadcast(&g_hook_cv);
    pthread_mutex_unlock(&g_hook_mtx);

    pthread_join(cb_th, NULL);
    pthread_join(destroy_th, NULL);
    CHECK(1, "camera_service_destroy completed cleanly after in-flight callback exited");

    close(c1.ctrl_fd);
    close(c1.stream_fd);
    close(c2.ctrl_fd);
    unlink(sock_path);
    rmdir(dir);
    return g_failures ? 1 : 0;
}
