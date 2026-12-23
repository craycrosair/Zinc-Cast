/*
 * FFmpeg's sound decoders for the phone player (com.zinccast.app.player.SoftSound).
 *
 * One decoder at a time per handle: a packet goes in, 16-bit PCM comes out. The first packet fixes
 * the sample rate and the number of channels; later changes in the stream (a broadcast switching
 * between stereo and surround) are converted to them, because Android's output can't change midway.
 *
 * Packets come from files and streams, so they are untrusted. They are copied into FFmpeg's own padded
 * buffers, and every size is checked before use.
 */
#include <jni.h>
#include <limits.h>
#include <stdlib.h>
#include <string.h>

#include <libavcodec/avcodec.h>
#include <libavutil/channel_layout.h>
#include <libavutil/mem.h>
#include <libswresample/swresample.h>

#define MAX_PACKET (4 * 1024 * 1024)
#define MAX_PCM (32 * 1024 * 1024)
#define MAX_SETUP (64 * 1024)
#define BAD_DATA (-1)
#define FAILED (-2)

typedef struct {
    const AVCodec *codec;
    uint8_t *setup;
    int setup_size;
    int hint_rate, hint_channels;

    AVCodecContext *ctx;
    AVPacket *packet;
    AVFrame *frame;

    SwrContext *swr;
    AVChannelLayout in_layout;
    int in_rate;
    enum AVSampleFormat in_format;
    AVChannelLayout out_layout;
    int out_rate; /* 0 until the first frame */

    uint8_t *pcm;
    unsigned pcm_capacity;
    int pcm_size;
} Decoder;

static int open_context(Decoder *d) {
    avcodec_free_context(&d->ctx);
    d->ctx = avcodec_alloc_context3(d->codec);
    if (!d->ctx) return AVERROR(ENOMEM);
    if (d->setup_size > 0) {
        d->ctx->extradata = av_mallocz(d->setup_size + AV_INPUT_BUFFER_PADDING_SIZE);
        if (!d->ctx->extradata) return AVERROR(ENOMEM);
        memcpy(d->ctx->extradata, d->setup, d->setup_size);
        d->ctx->extradata_size = d->setup_size;
    }
    if (d->hint_rate > 0) d->ctx->sample_rate = d->hint_rate;
    if (d->hint_channels > 0 && d->hint_channels <= 8) av_channel_layout_default(&d->ctx->ch_layout, d->hint_channels);
    d->ctx->thread_count = 1;
    d->ctx->err_recognition = AV_EF_IGNORE_ERR;
    return avcodec_open2(d->ctx, d->codec, NULL);
}

static void close_decoder(Decoder *d) {
    if (!d) return;
    avcodec_free_context(&d->ctx);
    av_packet_free(&d->packet);
    av_frame_free(&d->frame);
    swr_free(&d->swr);
    av_channel_layout_uninit(&d->in_layout);
    av_channel_layout_uninit(&d->out_layout);
    av_free(d->setup);
    av_free(d->pcm);
    av_free(d);
}

/* The channel orders Android's output expects for 1 to 8 channels. */
static uint64_t android_layout(int channels) {
    switch (channels) {
        case 1: return AV_CH_LAYOUT_MONO;
        case 2: return AV_CH_LAYOUT_STEREO;
        case 3: return AV_CH_LAYOUT_SURROUND;
        case 4: return AV_CH_LAYOUT_QUAD;
        case 5: return AV_CH_LAYOUT_5POINT0_BACK;
        case 6: return AV_CH_LAYOUT_5POINT1_BACK;
        case 7: return AV_CH_LAYOUT_6POINT1_BACK;
        default: return AV_CH_LAYOUT_7POINT1;
    }
}

/* Converts the frame to PCM behind what is already in d->pcm. */
static int add_frame(Decoder *d) {
    AVFrame *f = d->frame;
    AVChannelLayout in = {0};
    int err;
    if (f->sample_rate <= 0 || f->nb_samples <= 0 || f->ch_layout.nb_channels <= 0) return AVERROR_INVALIDDATA;
    if (f->ch_layout.order == AV_CHANNEL_ORDER_UNSPEC) av_channel_layout_default(&in, f->ch_layout.nb_channels);
    else if ((err = av_channel_layout_copy(&in, &f->ch_layout)) < 0) return err;

    if (!d->out_rate) {
        err = av_channel_layout_from_mask(&d->out_layout, android_layout(in.nb_channels));
        if (err < 0) goto done;
        d->out_rate = f->sample_rate;
    }
    if (!d->swr || d->in_rate != f->sample_rate || d->in_format != f->format || av_channel_layout_compare(&d->in_layout, &in)) {
        err = swr_alloc_set_opts2(&d->swr, &d->out_layout, AV_SAMPLE_FMT_S16, d->out_rate, &in, f->format, f->sample_rate, 0, NULL);
        if (err < 0) goto done;
        err = swr_init(d->swr);
        if (err < 0) { swr_free(&d->swr); goto done; }
        av_channel_layout_uninit(&d->in_layout);
        if ((err = av_channel_layout_copy(&d->in_layout, &in)) < 0) goto done;
        d->in_rate = f->sample_rate;
        d->in_format = f->format;
    }

    {
        int room = swr_get_out_samples(d->swr, f->nb_samples);
        int unit = d->out_layout.nb_channels * 2;
        uint8_t *grown, *out;
        int got;
        if (room < 0) { err = room; goto done; }
        if (room > (MAX_PCM - d->pcm_size) / unit) { err = AVERROR_INVALIDDATA; goto done; }
        grown = av_fast_realloc(d->pcm, &d->pcm_capacity, d->pcm_size + (size_t)room * unit);
        if (!grown) { err = AVERROR(ENOMEM); goto done; }
        d->pcm = grown;
        out = d->pcm + d->pcm_size;
        got = swr_convert(d->swr, &out, room, (const uint8_t **)f->extended_data, f->nb_samples);
        if (got < 0) { err = got; goto done; }
        d->pcm_size += got * unit;
        err = 0;
    }
done:
    av_channel_layout_uninit(&in);
    return err;
}

#define JNI(type, name) JNIEXPORT type JNICALL Java_com_zinccast_app_player_SoftSound_##name

JNI(jlong, nativeOpen)(JNIEnv *env, jclass cls, jstring name, jbyteArray setup, jint rate, jint channels) {
    const char *codec_name = (*env)->GetStringUTFChars(env, name, NULL);
    Decoder *d;
    (void)cls;
    if (!codec_name) return 0;
    d = av_mallocz(sizeof(*d));
    if (d) d->codec = avcodec_find_decoder_by_name(codec_name);
    (*env)->ReleaseStringUTFChars(env, name, codec_name);
    if (!d || !d->codec) goto fail;
    if (setup) {
        jsize size = (*env)->GetArrayLength(env, setup);
        if (size > MAX_SETUP) goto fail;
        d->setup = av_malloc(size + 1);
        if (!d->setup) goto fail;
        (*env)->GetByteArrayRegion(env, setup, 0, size, (jbyte *)d->setup);
        if ((*env)->ExceptionCheck(env)) goto fail;
        d->setup_size = size;
    }
    d->hint_rate = rate;
    d->hint_channels = channels;
    d->packet = av_packet_alloc();
    d->frame = av_frame_alloc();
    if (!d->packet || !d->frame || open_context(d) < 0) goto fail;
    return (jlong)(intptr_t)d;
fail:
    close_decoder(d);
    return 0;
}

JNI(jint, nativeDecode)(JNIEnv *env, jclass cls, jlong handle, jobject input, jint size) {
    Decoder *d = (Decoder *)(intptr_t)handle;
    const uint8_t *data = (*env)->GetDirectBufferAddress(env, input);
    jlong capacity = (*env)->GetDirectBufferCapacity(env, input);
    int err;
    (void)cls;
    if (!d || !data || size < 0 || size > capacity || size > MAX_PACKET) return FAILED;
    d->pcm_size = 0;
    if (size == 0) return 0;
    if (av_new_packet(d->packet, size) < 0) return FAILED;
    memcpy(d->packet->data, data, size);
    err = avcodec_send_packet(d->ctx, d->packet);
    av_packet_unref(d->packet);
    if (err < 0) return err == AVERROR(ENOMEM) ? FAILED : BAD_DATA;
    for (;;) {
        err = avcodec_receive_frame(d->ctx, d->frame);
        if (err == AVERROR(EAGAIN) || err == AVERROR_EOF) break;
        if (err >= 0) {
            err = add_frame(d);
            av_frame_unref(d->frame);
        }
        if (err < 0) {
            if (err == AVERROR(ENOMEM)) return FAILED;
            return d->pcm_size > 0 ? d->pcm_size : BAD_DATA; /* keep what came before the damage */
        }
    }
    return d->pcm_size;
}

JNI(void, nativeTake)(JNIEnv *env, jclass cls, jlong handle, jobject output, jint size) {
    Decoder *d = (Decoder *)(intptr_t)handle;
    uint8_t *out = (*env)->GetDirectBufferAddress(env, output);
    (void)cls;
    if (!d || !out || size < 0 || size > d->pcm_size || size > (*env)->GetDirectBufferCapacity(env, output)) return;
    memcpy(out, d->pcm, size);
}

JNI(jint, nativeSampleRate)(JNIEnv *env, jclass cls, jlong handle) {
    (void)env; (void)cls;
    return handle ? ((Decoder *)(intptr_t)handle)->out_rate : 0;
}

JNI(jint, nativeChannels)(JNIEnv *env, jclass cls, jlong handle) {
    (void)env; (void)cls;
    return handle ? ((Decoder *)(intptr_t)handle)->out_layout.nb_channels : 0;
}

/* After a skip. A new context costs next to nothing and, unlike a flush, also works for TrueHD. */
JNI(jboolean, nativeReset)(JNIEnv *env, jclass cls, jlong handle) {
    Decoder *d = (Decoder *)(intptr_t)handle;
    (void)env; (void)cls;
    if (!d) return JNI_FALSE;
    swr_free(&d->swr);
    d->pcm_size = 0;
    return open_context(d) >= 0 ? JNI_TRUE : JNI_FALSE;
}

JNI(void, nativeClose)(JNIEnv *env, jclass cls, jlong handle) {
    (void)env; (void)cls;
    close_decoder((Decoder *)(intptr_t)handle);
}
