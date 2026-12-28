#ifndef WAYSHIM_INPUT_PIPELINE_COORD_H
#define WAYSHIM_INPUT_PIPELINE_COORD_H

#include <jni.h>
#include <stdbool.h>
#include <stddef.h>
#include <stdint.h>

#ifdef __cplusplus
extern "C" {
#endif

struct consumer_state;

bool ip_coord_start(JNIEnv *env,
                    jobject cb_target,
                    bool grab_touch,
                    bool grab_pointer,
                    bool grab_keyboard,
                    bool ema_enabled,
                    float ema_alpha);
void ip_coord_stop(void);
bool ip_coord_set_target(struct consumer_state *s, uint64_t session_id);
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
                              size_t rect_count);
void ip_coord_update_prefs(bool ema_enabled,
                           float ema_alpha,
                           const uint16_t *shortcuts,
                           size_t shortcut_count);

#ifdef __cplusplus
}
#endif

#endif /* WAYSHIM_INPUT_PIPELINE_COORD_H */
