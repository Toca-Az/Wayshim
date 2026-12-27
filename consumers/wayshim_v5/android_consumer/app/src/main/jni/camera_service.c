#define _GNU_SOURCE
#include "camera_service_internal.h"

#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/socket.h>
#include <unistd.h>

#include "socket_utils.h"

struct camera_hw g_cam;
pthread_mutex_t s_cam_sock_lock = PTHREAD_MUTEX_INITIALIZER;
char s_cam_socket_path[256];

/* --- JNI: camera service lifecycle (called from CameraServices, main thread) --- */

JNIEXPORT void JNICALL
Java_com_wayshim_consumer_CameraServices_nativeSetCameraSocketPath(
    JNIEnv *env, jclass clazz, jstring path)
{
    (void)clazz;
    if (!path) {
        camera_service_set_socket_path("");
        return;
    }
    const char *s = (*env)->GetStringUTFChars(env, path, NULL);
    if (s) {
        camera_service_set_socket_path(s);
        (*env)->ReleaseStringUTFChars(env, path, s);
    }
}

JNIEXPORT void JNICALL
Java_com_wayshim_consumer_CameraServices_nativeInitCameraService(
    JNIEnv *env, jclass clazz)
{ (void)env; (void)clazz; camera_service_init(); }

JNIEXPORT void JNICALL
Java_com_wayshim_consumer_CameraServices_nativeDestroyCameraService(
    JNIEnv *env, jclass clazz)
{ (void)env; (void)clazz; camera_service_destroy(); }

/* --- lifecycle --- */

void camera_service_set_socket_path(const char *path)
{
    int old_fd = -1;
    char old_path[256];
    old_path[0] = '\0';

    pthread_mutex_lock(&s_cam_sock_lock);
    const char *new_path = path ? path : "";
    if (strcmp(s_cam_socket_path, new_path) == 0) {
        if (g_cam.ready && g_cam.listen_fd < 0 && s_cam_socket_path[0] != '\0') {
            g_cam.listen_fd = open_unix_listener(s_cam_socket_path, SOCK_SEQPACKET, TAG);
        }
        pthread_mutex_unlock(&s_cam_sock_lock);
        cam_start_epoll_thread_if_needed();
        return;
    }

    if (g_cam.ready && g_cam.listen_fd >= 0) {
        old_fd = g_cam.listen_fd;
        g_cam.listen_fd = -1;
        snprintf(old_path, sizeof(old_path), "%s", s_cam_socket_path);
    }
    snprintf(s_cam_socket_path, sizeof(s_cam_socket_path), "%s", new_path);
    if (g_cam.ready && s_cam_socket_path[0] != '\0') {
        g_cam.listen_fd = open_unix_listener(s_cam_socket_path, SOCK_SEQPACKET, TAG);
    }
    pthread_mutex_unlock(&s_cam_sock_lock);

    cam_stop_epoll_thread();
    if (old_fd >= 0) {
        close(old_fd);
        if (old_path[0] != '\0')
            unlink(old_path);
    }
    cam_start_epoll_thread_if_needed();
}

int camera_service_init(void)
{
    if (g_cam.ready)
        return 0;                    /* idempotent */

    memset(&g_cam, 0, sizeof(g_cam));
    g_cam.listen_fd = -1;
    g_cam.epoll_fd = -1;
    g_cam.wake_efd = -1;
    pthread_mutex_init(&g_cam.clients_lock, NULL);
    pthread_cond_init(&g_cam.clients_cond, NULL);
    pthread_mutex_init(&g_cam.cb_barrier_lock, NULL);
    pthread_cond_init(&g_cam.cb_barrier_cond, NULL);
    atomic_init(&g_cam.destroying, false);
    pthread_mutex_init(&g_cam.cap_lock, NULL);
    for (int i = 0; i < MAX_CAMERAS; i++) {
        pthread_mutex_init(&g_cam.slot_lock[i], NULL);
        pthread_cond_init(&g_cam.slot_cond[i], NULL);
        g_cam.shm_fd[i] = -1;
    }

    g_cam.num_cameras = discover_cameras();
    LOGI("init: %d camera(s)", g_cam.num_cameras);

    /* One shared frame buffer per camera, sized for its max resolution. */
    for (int i = 0; i < g_cam.num_cameras; i++)
        if (cam_shm_create(i) < 0)
            LOGE("init: shared shm for cam %d failed", i);

    pthread_mutex_lock(&s_cam_sock_lock);
    if (s_cam_socket_path[0] != '\0')
        g_cam.listen_fd = open_unix_listener(s_cam_socket_path, SOCK_SEQPACKET, TAG);
    pthread_mutex_unlock(&s_cam_sock_lock);

    atomic_store_explicit(&g_cam.running, true, memory_order_release);
    atomic_store_explicit(&g_cam.ready, true, memory_order_release);
    cam_start_epoll_thread_if_needed();
    LOGI("camera service initialised (standalone zero-polling epoll)");
    return 0;
}

void camera_service_destroy(void)
{
    if (!g_cam.ready)
        return;
    LOGI("camera service destroying");

    atomic_store_explicit(&g_cam.ready, false, memory_order_release);
    atomic_store_explicit(&g_cam.running, false, memory_order_release);
    cam_stop_epoll_thread();

    pthread_mutex_lock(&s_cam_sock_lock);
    if (g_cam.listen_fd >= 0) {
        close(g_cam.listen_fd);
        g_cam.listen_fd = -1;
        if (s_cam_socket_path[0] != '\0')
            unlink(s_cam_socket_path);
    }
    pthread_mutex_unlock(&s_cam_sock_lock);

    pthread_mutex_lock(&g_cam.cb_barrier_lock);
    atomic_store_explicit(&g_cam.destroying, true, memory_order_release);
    pthread_mutex_unlock(&g_cam.cb_barrier_lock);

    /* cam_stop_recording() disarms the ImageReader listener and waits for
     * in_flight_callbacks == 0 before calling AImageReader_delete(). */
    for (int i = 0; i < g_cam.num_cameras; i++) {
        pthread_mutex_lock(&g_cam.slot_lock[i]);
        pthread_cond_broadcast(&g_cam.slot_cond[i]);
        pthread_mutex_unlock(&g_cam.slot_lock[i]);
        cam_stop_recording(i);
    }

    pthread_mutex_lock(&g_cam.clients_lock);
    struct camera_client **all = g_cam.clients;
    size_t cap = g_cam.clients_cap;
    g_cam.clients = NULL;
    g_cam.clients_cap = 0;
    pthread_mutex_unlock(&g_cam.clients_lock);
    for (size_t i = 0; i < cap; i++)
        if (all[i]) cam_client_destroy_now(all[i]);   /* io/reader threads are stopped */
    free(all);

    for (int i = 0; i < g_cam.num_cameras; i++)
        cam_shm_destroy(i);   /* reader/io threads are stopped -> safe to unmap */
    for (int i = 0; i < MAX_CAMERAS; i++) {
        pthread_mutex_destroy(&g_cam.slot_lock[i]);
        pthread_cond_destroy(&g_cam.slot_cond[i]);
    }
    pthread_mutex_destroy(&g_cam.cap_lock);
    for (int i = 0; i < g_cam.num_cameras; i++)
        free(g_cam.cam_ids[i]);
    if (g_cam.cam_mgr) { ACameraManager_delete(g_cam.cam_mgr); g_cam.cam_mgr = NULL; }

    pthread_cond_destroy(&g_cam.clients_cond);
    pthread_mutex_destroy(&g_cam.clients_lock);
    pthread_cond_destroy(&g_cam.cb_barrier_cond);
    pthread_mutex_destroy(&g_cam.cb_barrier_lock);

    memset(&g_cam, 0, sizeof(g_cam));
    g_cam.listen_fd = -1;
    g_cam.epoll_fd = -1;
    g_cam.wake_efd = -1;
}
