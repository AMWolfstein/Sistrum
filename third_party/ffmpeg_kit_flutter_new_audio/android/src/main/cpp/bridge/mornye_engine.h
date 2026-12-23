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
    /* Frames a track was asked for and did not have, since me_init(). Never taken from sample values. */
    int64_t shortfall_frames;     /* the decoder fell behind */
    int64_t start_frames;         /* before the first audio or after a seek */
    int64_t network_frames;       /* waiting for the network */
} me_output_t;

/* Returns 0 or a negative AU_RESULT. Messages and events never carry paths. */
/* channels: 0 = device default, ME_OFFLINE, or 1 to 8. 5 and 7 open the stream as 5.1 and 7.1. */
ME_API int me_init(int channels);
/*
 * In this order: no new renders or decodes; the stream stops and its callback has returned; running renders and
 * decodes are ended and waited for; au_shutdown() joins the readers and decoders; the engine is free for me_init().
 */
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
/* Ends the current or queued track at this position in seconds; 0 = the whole file. */
ME_API int me_set_track_end(int32_t handle, double seconds);
/* Linear crossfade into the queued track at a track's end; 0 = gapless. */
ME_API int me_set_crossfade(double seconds);
/*
 * Decodes a whole file beside playback, on the calling thread. Returns its frames or a negative AU_RESULT.
 * me_shutdown() ends a running decode; an open still waiting for a stalled network source ends by its own time-out.
 */
ME_API int64_t me_decode(const char *path);
/* Test hook: the log level of the shared FFmpeg, which the engine must never change. */
ME_API int me_debug_ffmpeg_log_level(void);
/* Sample-exact rendering without a device, only after me_init(ME_OFFLINE). Returns frames with audio. */
ME_API int me_render_offline(float *out, int frames, int channels, int sample_rate);
/* Test hook: closes the stream as a lost device would; the control thread opens a new one. */
ME_API int me_debug_disconnect(void);

#ifdef __cplusplus
}
#endif
#endif
