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
    int32_t error;        /* AU_RESULT or ME_ERR_TRUNCATED, for AU_EVENT_TRACK_ENDED with AU_END_ERROR */
    double duration;      /* seconds, -1 = unknown; for AU_EVENT_TRACK_OPENED and AU_EVENT_DURATION */
    int32_t live;         /* a stream with no end, for AU_EVENT_TRACK_OPENED */
} me_event_t;

/* A local file ended well before its declared length: what was there has been played. */
enum { ME_ERR_TRUNCATED = -100 };

typedef struct me_decoder me_decoder_t;

typedef struct {
    int32_t channels;
    int32_t sample_rate;
    double duration;      /* seconds, -1 = unknown */
} me_pcm_format_t;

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
/*
 * No call here waits for a source to open: play and queue return a handle, and stop, skip, a newer play and
 * shutdown end an open that waits for a stalled server.
 */
ME_API int me_clear_queue(void);
/* 0.25 to 4; keep_pitch 0 = the pitch follows the speed. Positions stay in file time. */
ME_API int me_set_speed(double speed, int keep_pitch);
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
 * me_shutdown() ends a running decode. It does not wait for a decode that is still opening a stalled network
 * source: that open ends by its own time-out.
 */
ME_API int64_t me_decode(const char *path);
/* Test hook: the log level of the shared FFmpeg, which the engine must never change. */
ME_API int me_debug_ffmpeg_log_level(void);
/* Sample-exact rendering without a device, only after me_init(ME_OFFLINE). Returns frames with audio. */
ME_API int me_render_offline(float *out, int frames, int channels, int sample_rate);
/*
 * PCM of a file or descriptor path, beside playback and without me_init(): interleaved floats of the source's own
 * channels, at its own rate or converted to sample_rate (0 = own). Open, read and seek block; one thread at a time.
 */
ME_API me_decoder_t *me_decoder_open(const char *path, int sample_rate, me_pcm_format_t *format, int *error);
/* Frames written, 0 at the end, or a negative AU_RESULT. */
ME_API int me_decoder_read(me_decoder_t *decoder, float *out, int frames);
ME_API int me_decoder_seek(me_decoder_t *decoder, double seconds);
/* From any thread, before me_decoder_close(): ends a waiting read and every later one with AU_ERR_CANCELLED. */
ME_API void me_decoder_interrupt(me_decoder_t *decoder);
ME_API void me_decoder_close(me_decoder_t *decoder);
/* Test hook: while set, every output open is refused. */
ME_API void me_debug_refuse_output(int refuse);
/* Test hook: closes the stream as a lost device would; the control thread opens a new one. */
ME_API int me_debug_disconnect(void);

#ifdef __cplusplus
}
#endif
#endif
