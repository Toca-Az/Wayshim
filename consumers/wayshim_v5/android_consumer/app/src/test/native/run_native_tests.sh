#!/bin/sh
set -eu
script_dir=$(CDPATH= cd -- "$(dirname -- "$0")" && pwd)
repo_dir=$(CDPATH= cd -- "$script_dir/../../../../../../.." && pwd)
: "${CC:=gcc}"
: "${SANITIZE_FLAGS:=-fsanitize=address,undefined -fno-omit-frame-pointer}"

work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT INT TERM
mkdir -p "$work/android"
cat > "$work/android/log.h" <<'HEADER'
#define ANDROID_LOG_ERROR 6
#define ANDROID_LOG_INFO 4
static inline int __android_log_print(int priority, const char *tag, const char *format, ...) {
    (void)priority; (void)tag; (void)format;
    return 0;
}
HEADER

jni_dir="$repo_dir/consumers/wayshim_v5/android_consumer/app/src/main/jni"
wc_inc="$repo_dir/wayland_core/include"
cflags="-std=c11 -O1 -g -Wall -Wextra -Werror $SANITIZE_FLAGS"

echo "=== [1/4] input_grab_ready_test ==="
$CC $cflags -I "$work" -I "$jni_dir" \
    "$script_dir/input_grab_ready_test.c" \
    "$jni_dir/input_grab_wire.c" \
    "$jni_dir/input_grab_devices.c" \
    "$jni_dir/input_grab_lease.c" \
    "$jni_dir/socket_utils.c" \
    -o "$work/input_grab_ready_test"
"$work/input_grab_ready_test"

echo "=== [2/4] input_grab_unit_test ==="
$CC $cflags -I "$work" -I "$jni_dir" \
    "$script_dir/input_grab_unit_test.c" \
    "$jni_dir/input_grab_wire.c" \
    "$jni_dir/input_grab_devices.c" \
    "$jni_dir/input_grab_lease.c" \
    "$jni_dir/socket_utils.c" \
    -o "$work/input_grab_unit_test"
"$work/input_grab_unit_test"

echo "=== [3/4] socket_utils_test ==="
$CC $cflags -I "$work" -I "$jni_dir" \
    "$script_dir/socket_utils_test.c" \
    "$jni_dir/socket_utils.c" \
    -o "$work/socket_utils_test"
"$work/socket_utils_test"

echo "=== [4/5] clipboard_bridge_test ==="
$CC $cflags -I "$work" -I "$jni_dir" -I "$wc_inc" \
    "$script_dir/clipboard_bridge_test.c" \
    "$jni_dir/clipboard_bridge.c" \
    "$jni_dir/socket_utils.c" \
    -lpthread -o "$work/clipboard_bridge_test"
"$work/clipboard_bridge_test"

mkdir -p "$work/cam_ndk/camera" "$work/cam_ndk/media" "$work/cam_ndk/android"
cat > "$work/cam_ndk/jni.h" <<'HEADER'
#ifndef TEST_JNI_H
#define TEST_JNI_H
#include <stdint.h>
typedef void* jobject;
typedef void* jclass;
typedef void* jstring;
struct JNINativeInterface {
    const char *(*GetStringUTFChars)(void *, jstring, void *);
    void (*ReleaseStringUTFChars)(void *, jstring, const char *);
};
typedef const struct JNINativeInterface *JNIEnv;
#define JNIEXPORT
#define JNICALL
#endif
HEADER

cat > "$work/cam_ndk/android/hardware_buffer.h" <<'HEADER'
#ifndef TEST_AHB_H
#define TEST_AHB_H
#define AHARDWAREBUFFER_USAGE_CPU_READ_OFTEN (1ULL << 1)
typedef struct ANativeWindow ANativeWindow;
#endif
HEADER

cat > "$work/cam_ndk/android/sharedmem.h" <<'HEADER'
#ifndef TEST_SHM_H
#define TEST_SHM_H
#include <stddef.h>
int ASharedMemory_create(const char *name, size_t size);
#endif
HEADER

cat > "$work/cam_ndk/media/NdkImageReader.h" <<'HEADER'
#ifndef TEST_NDK_IMAGEREADER_H
#define TEST_NDK_IMAGEREADER_H
#include <stdint.h>
#include <android/hardware_buffer.h>
typedef int32_t media_status_t;
#define AMEDIA_OK 0
#define AIMAGE_FORMAT_YUV_420_888 0x23
typedef struct AImageReader AImageReader;
typedef struct AImage AImage;
typedef struct AImageReader_ImageListener {
    void *context;
    void (*onImageAvailable)(void *context, AImageReader *reader);
} AImageReader_ImageListener;
media_status_t AImageReader_newWithUsage(int32_t w, int32_t h, int32_t fmt, uint64_t usage, int32_t maxImgs, AImageReader **out);
void AImageReader_delete(AImageReader *r);
media_status_t AImageReader_setImageListener(AImageReader *r, AImageReader_ImageListener *l);
media_status_t AImageReader_getWindow(AImageReader *r, ANativeWindow **out);
media_status_t AImageReader_acquireLatestImage(AImageReader *r, AImage **out);
void AImage_delete(AImage *img);
media_status_t AImage_getNumberOfPlanes(const AImage *img, int32_t *n);
media_status_t AImage_getWidth(const AImage *img, int32_t *w);
media_status_t AImage_getHeight(const AImage *img, int32_t *h);
media_status_t AImage_getPlaneData(const AImage *img, int idx, uint8_t **data, int *len);
media_status_t AImage_getPlaneRowStride(const AImage *img, int idx, int32_t *r);
media_status_t AImage_getPlanePixelStride(const AImage *img, int idx, int32_t *p);
#endif
HEADER

cat > "$work/cam_ndk/camera/NdkCameraMetadata.h" <<'HEADER'
#ifndef TEST_NDK_CAM_META_H
#define TEST_NDK_CAM_META_H
#include <stdint.h>
typedef struct ACameraMetadata ACameraMetadata;
typedef struct ACameraMetadata_const_entry {
    uint32_t count;
    union { const int32_t *i32; } data;
} ACameraMetadata_const_entry;
typedef int32_t camera_status_t;
#define ACAMERA_OK 0
#define ACAMERA_SCALER_AVAILABLE_STREAM_CONFIGURATIONS 1
#define ACAMERA_SCALER_AVAILABLE_STREAM_CONFIGURATIONS_OUTPUT 0
camera_status_t ACameraMetadata_getConstEntry(const ACameraMetadata *m, uint32_t tag, ACameraMetadata_const_entry *e);
void ACameraMetadata_free(ACameraMetadata *m);
#endif
HEADER

cat > "$work/cam_ndk/camera/NdkCameraDevice.h" <<'HEADER'
#ifndef TEST_NDK_CAM_DEV_H
#define TEST_NDK_CAM_DEV_H
#include <stdint.h>
#include <android/hardware_buffer.h>
typedef struct ACameraDevice ACameraDevice;
typedef struct ACameraOutputTarget ACameraOutputTarget;
typedef struct ACaptureRequest ACaptureRequest;
typedef struct ACameraCaptureSession ACameraCaptureSession;
typedef struct ACaptureSessionOutputContainer ACaptureSessionOutputContainer;
typedef struct ACaptureSessionOutput ACaptureSessionOutput;
typedef struct ACameraDevice_StateCallbacks {
    void *context;
    void (*onDisconnected)(void *context, ACameraDevice *dev);
    void (*onError)(void *context, ACameraDevice *dev, int error);
} ACameraDevice_StateCallbacks;
typedef struct ACameraCaptureSession_stateCallbacks {
    void *context;
    void (*onClosed)(void *context, ACameraCaptureSession *s);
    void (*onReady)(void *context, ACameraCaptureSession *s);
    void (*onActive)(void *context, ACameraCaptureSession *s);
} ACameraCaptureSession_stateCallbacks;
#define TEMPLATE_RECORD 3
int32_t ACameraDevice_close(ACameraDevice *d);
int32_t ACameraDevice_createCaptureSession(ACameraDevice *d, const ACaptureSessionOutputContainer *c, const ACameraCaptureSession_stateCallbacks *cb, ACameraCaptureSession **out);
int32_t ACameraDevice_createCaptureRequest(ACameraDevice *d, int tpl, ACaptureRequest **out);
int32_t ACameraOutputTarget_create(ANativeWindow *w, ACameraOutputTarget **out);
void ACameraOutputTarget_free(ACameraOutputTarget *t);
#endif
HEADER

cat > "$work/cam_ndk/camera/NdkCameraManager.h" <<'HEADER'
#ifndef TEST_NDK_CAM_MGR_H
#define TEST_NDK_CAM_MGR_H
#include <camera/NdkCameraDevice.h>
#include <camera/NdkCameraMetadata.h>
typedef struct ACameraManager ACameraManager;
typedef struct ACameraIdList {
    int numCameras;
    char **cameraIds;
} ACameraIdList;
ACameraManager *ACameraManager_create(void);
void ACameraManager_delete(ACameraManager *m);
camera_status_t ACameraManager_getCameraIdList(ACameraManager *m, ACameraIdList **out);
void ACameraManager_deleteCameraIdList(ACameraIdList *l);
camera_status_t ACameraManager_getCameraCharacteristics(ACameraManager *m, const char *id, ACameraMetadata **out);
camera_status_t ACameraManager_openCamera(ACameraManager *m, const char *id, ACameraDevice_StateCallbacks *cb, ACameraDevice **out);
#endif
HEADER

cat > "$work/cam_ndk/camera/NdkCaptureRequest.h" <<'HEADER'
#ifndef TEST_NDK_CAP_REQ_H
#define TEST_NDK_CAP_REQ_H
#include <camera/NdkCameraDevice.h>
#define ACAMERA_CONTROL_AE_MODE 1
#define ACAMERA_CONTROL_AWB_MODE 2
#define ACAMERA_CONTROL_AF_MODE 3
#define ACAMERA_CONTROL_AE_MODE_ON 1
#define ACAMERA_CONTROL_AWB_MODE_AUTO 1
#define ACAMERA_CONTROL_AF_MODE_CONTINUOUS_VIDEO 3
camera_status_t ACaptureSessionOutputContainer_create(ACaptureSessionOutputContainer **out);
void ACaptureSessionOutputContainer_free(ACaptureSessionOutputContainer *c);
camera_status_t ACaptureSessionOutputContainer_add(ACaptureSessionOutputContainer *c, const ACaptureSessionOutput *o);
camera_status_t ACaptureSessionOutput_create(ANativeWindow *w, ACaptureSessionOutput **out);
void ACaptureSessionOutput_free(ACaptureSessionOutput *o);
camera_status_t ACaptureRequest_addTarget(ACaptureRequest *r, const ACameraOutputTarget *t);
camera_status_t ACaptureRequest_setEntry_u8(ACaptureRequest *r, uint32_t tag, uint32_t cnt, const uint8_t *d);
void ACaptureRequest_free(ACaptureRequest *r);
camera_status_t ACameraCaptureSession_setRepeatingRequest(ACameraCaptureSession *s, void *cb, int n, ACaptureRequest **r, int *seq);
camera_status_t ACameraCaptureSession_stopRepeating(ACameraCaptureSession *s);
camera_status_t ACameraCaptureSession_abortCaptures(ACameraCaptureSession *s);
void ACameraCaptureSession_close(ACameraCaptureSession *s);
#endif
HEADER

echo "=== [5/5] camera_protocol_test ==="
$CC $cflags -I "$work" -I "$work/cam_ndk" -I "$jni_dir" -I "$wc_inc" \
    "$script_dir/camera_protocol_test.c" \
    "$jni_dir/camera_service.c" \
    "$jni_dir/camera_capture.c" \
    "$jni_dir/camera_transport.c" \
    "$jni_dir/socket_utils.c" \
    -lpthread -o "$work/camera_protocol_test"
"$work/camera_protocol_test"

echo "=== ALL NATIVE JNI HOST TESTS PASSED ==="
