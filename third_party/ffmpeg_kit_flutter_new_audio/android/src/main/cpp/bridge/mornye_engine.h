/* Mornye audio engine: FFaudio played through Oboe. Copyright (c) 2026 Mornye. GPL-3.0-or-later. */
#ifndef MORNYE_ENGINE_H
#define MORNYE_ENGINE_H

#include <stdint.h>

#ifdef __cplusplus
extern "C" {
#endif

#define ME_API __attribute__((visibility("default")))

/* me_init() channel values besides 1..8 */
enum { ME_CHANNELS_DEVICE = 0, ME_OFFLINE = -1 };

typedef struct {
    int32_t handle;       /* audible track, 0 = none */
    double position;      /* seconds, -1 = nothing plays */
    double duration;      /* seconds, -1 = unknown */
    int32_t paused;
    int32_t sample_rate;  /* format of the mix, 0 before the first render */
    int32_t channels;
} me_status_t;

typedef struct {
    int32_t type;         /* AU_EVENT */
    int32_t handle;
    int32_t reason;       /* AU_END, for AU_EVENT_TRACK_ENDED */
    int32_t error;        /* AU_RESULT, for AU_EVENT_TRACK_ENDED with AU_END_ERROR */
} me_event_t;

typedef struct {
    int32_t open;                 /* 1 while a stream is running */
    int32_t sample_rate;
    int32_t channels;
    int32_t channel_mask;
    int32_t frames_per_burst;
    int32_t buffer_size;          /* frames */
    int32_t buffer_capacity;      /* frames */
    int32_t audio_api;            /* oboe::AudioApi */
    int32_t sharing_mode;         /* oboe::SharingMode */
    int32_t performance_mode;     /* oboe::PerformanceMode */
    int32_t device_id;
    int32_t underruns;            /* of the current stream, -1 = not supported */
    int32_t latency_ms;
    int32_t reopen_count;
    int64_t callbacks;
    int64_t frames;               /* frames handed to Android */
    int64_t sound_frames;         /* of those, frames with a non-zero sample */
} me_output_t;

/* Returns 0 or a negative AU_RESULT. Messages and events never carry paths. */
/* channels: 0 = device default, ME_OFFLINE, or 1 to 8. 5 and 7 open the stream as 5.1 and 7.1. */
ME_API int me_init(int channels);
ME_API int me_shutdown(void);
ME_API int32_t me_play(const char *path);
ME_API int32_t me_queue(const char *path);
ME_API int me_pause(int paused);
ME_API int me_seek(double seconds);
ME_API int me_skip(void);
ME_API int me_stop(void);
ME_API int me_set_volume(float gain);
ME_API int me_get_status(me_status_t *out);
ME_API int me_poll_event(me_event_t *out);   /* 1 = an event was written */
ME_API int me_get_output(me_output_t *out);
/* Sample-exact rendering without a device, only after me_init(ME_OFFLINE). Returns frames with audio. */
ME_API int me_render_offline(float *out, int frames, int channels, int sample_rate);
/* Test hook: closes the stream as a lost device would; the control thread opens a new one. */
ME_API int me_debug_disconnect(void);

#ifdef __cplusplus
}
#endif
#endif
