// Copyright 2026 distantsoil
// SPDX-License-Identifier: AGPL-3.0-only
#include <jni.h>
#include <android/log.h>
#include <dlfcn.h>
#include <pthread.h>
#include <stdbool.h>
#include <stdint.h>
#include <string.h>

/* Identifies copied binaries. tools/build.py requires it. */
__attribute__((used)) static const char origin[] =
    "HomeRoute by distantsoil, AGPL-3.0-only, https://github.com/distantsoil/homeroute";

#define EXPORT __attribute__((visibility("default")))
#define LOG(...) __android_log_print(ANDROID_LOG_INFO, "HomeRouteAA", __VA_ARGS__)

/* ARM32 layouts of the exact EV6 260507 receiver admitted by AaSession. */
_Static_assert(sizeof(void *) == 4, "Android Auto test requires the reviewed ARM32 receiver");
enum {
    MAIN_CHANNEL = 1, VIDEO_CHANNEL = 14, INPUT_CHANNEL = 15,
    ENDPOINT_OPEN = 4, ENDPOINT_ROUTER = 8, ENDPOINT_ID = 0xc,
    ROUTER_SERVICES = 0x100, ROUTER_CHANNEL_MANAGER = 0x4fc,
    RECEIVER_CHANNEL_MANAGER = 0x500, RECEIVER_AOAP_OWNER = 0xe30,
    MEDIA_CODEC = 0x14, MEDIA_SESSION = 0x18, MEDIA_CREDITS = 0x1c,
    VIDEO_AUTO_FOCUS = 0x34, VIDEO_CONFIGS_BEGIN = 0x40, VIDEO_CONFIGS_END = 0x44,
    RESPONSE_SERVICES = 0x24, RESPONSE_SERVICE_COUNT = 0x28,
    SERVICE_ID = 0x58, SERVICE_MEDIA = 0x28, SERVICE_INPUT = 0x2c,
    MEDIA_VIDEO_CONFIGS = 0x3c, MEDIA_VIDEO_CONFIG_COUNT = 0x40,
    VTABLE_PREFIX = 2, VIDEO_SLOTS = 16, INPUT_SLOTS = 8,
    V_CLOSE = 2, V_DISCOVERY = 7, V_CODEC = 9, V_DATA = 10, V_START = 11, V_STOP = 12,
    H264 = 3, RESOLUTION_800_480 = 1, RESOLUTION_1280_720 = 2, FRAME_RATE_30 = 2,
    PROFILE = 3, HD = 4, CLEAN = 8,
    MAX_CONFIG = 64 * 1024, MAX_FRAME = 2 * 1024 * 1024,
};

struct proto {
    void (*construct)(void *);
    void (*destroy)(void *);
    void (*merge)(void *, const void *);
};

struct session {
    void *library, *router, *video, *input;
    void **video_vtable, **input_vtable;
    void *video_copy[VTABLE_PREFIX + VIDEO_SLOTS], *input_copy[VTABLE_PREFIX + INPUT_SLOTS];
    jfieldID router_field;
    JavaVM *vm;
    jobject owner;
    jclass bridge;
    jmethodID config, frame, started, stopped;
    bool (*register_service)(void *, void *);
    bool (*ack)(void *, int, unsigned);
    struct proto media, inputs, video_config;
    uint32_t main_offer[0x50 / 4], aux_offer[0x50 / 4];
    uint32_t input_offer[0x60 / 4], codec_offer[0x48 / 4];
    bool metadata, active, configured, closing;
    unsigned callbacks, valid, rejected, acks, ack_errors;
    uint32_t done, latched, lost, recovery, paused;
    void (*focus)(void *, int, bool);
    int media_session;
};

static pthread_mutex_t lock = PTHREAD_MUTEX_INITIALIZER;
static struct session aux;
/* Never recycle on media restart or router replacement: GL completions can arrive late. */
static uint32_t next_ticket;

static uint8_t byte_at(const void *object, unsigned offset) {
    return ((const uint8_t *)object)[offset];
}

static uint32_t word_at(const void *object, unsigned offset) {
    return *(const uint32_t *)((const char *)object + offset);
}

static void *pointer_at(const void *object, unsigned offset) {
    return *(void *const *)((const char *)object + offset);
}

static void ***vptr(void *endpoint) {
    return endpoint;
}

static void **service_slots(void *router) {
    return (void **)((char *)router + ROUTER_SERVICES);
}

static bool router_unopened(void *router) {
    if (pointer_at(router, ROUTER_CHANNEL_MANAGER) != (char *)router + RECEIVER_CHANNEL_MANAGER ||
        pointer_at(router, RECEIVER_AOAP_OWNER) || byte_at(router, 0) != 0) return false;
    for (unsigned channel = 1; channel < 256; ++channel) {
        if (byte_at(router, channel) != 0xff) return false;
    }
    return true;
}

static bool load_proto(struct proto *proto, const char *construct, const char *destroy, const char *merge) {
    proto->construct = dlsym(aux.library, construct);
    proto->destroy = dlsym(aux.library, destroy);
    proto->merge = dlsym(aux.library, merge);
    return proto->construct && proto->destroy && proto->merge;
}

static bool prepare_metadata(int options) {
    int profile = options & PROFILE;
    /* Parse into separate stock messages: parsing directly into a descriptor would clear it. */
    static const uint8_t main[] = {0x30, 0, 0x38, 0};
    /* Auxiliary keycodes: navigation 65538 or turn card 65544. Cluster omits field 8. */
    uint8_t video[] = {0x10, 0, 0x30, 1, 0x38, 2, 0x40, 0x82, 0x80, 0x04};
    if (profile == 2) video[7] = 0x88;
    if (profile == 3) video[5] = 1;
    static const uint8_t input[] = {0x28, 1};
    static const uint8_t h264[] = {0x50, H264};
    bool (*parse)(void *, const void *, int) = dlsym(aux.library,
        "_ZN6google8protobuf11MessageLite21ParsePartialFromArrayEPKvi");
    if (!parse ||
        !load_proto(&aux.media, "_ZN16MediaSinkServiceC1Ev", "_ZN16MediaSinkServiceD1Ev",
                    "_ZN16MediaSinkService9MergeFromERKS_") ||
        !load_proto(&aux.inputs, "_ZN18InputSourceServiceC1Ev", "_ZN18InputSourceServiceD1Ev",
                    "_ZN18InputSourceService9MergeFromERKS_") ||
        !load_proto(&aux.video_config, "_ZN18VideoConfigurationC1Ev", "_ZN18VideoConfigurationD1Ev",
                    "_ZN18VideoConfiguration9MergeFromERKS_")) return false;
    aux.media.construct(aux.main_offer);
    aux.media.construct(aux.aux_offer);
    aux.inputs.construct(aux.input_offer);
    aux.video_config.construct(aux.codec_offer);
    aux.metadata = true;
    return parse(aux.main_offer, main, sizeof(main)) &&
           parse(aux.aux_offer, video, profile == 3 ? 6 : sizeof(video)) &&
           parse(aux.input_offer, input, sizeof(input)) &&
           parse(aux.codec_offer, h264, sizeof(h264));
}

static void discard(JNIEnv *env) {
    if (aux.metadata) {
        aux.video_config.destroy(aux.codec_offer);
        aux.inputs.destroy(aux.input_offer);
        aux.media.destroy(aux.aux_offer);
        aux.media.destroy(aux.main_offer);
    }
    if (aux.bridge) (*env)->DeleteGlobalRef(env, aux.bridge);
    if (aux.owner) (*env)->DeleteGlobalRef(env, aux.owner);
    if (aux.library) dlclose(aux.library);
    memset(&aux, 0, sizeof(aux));
}

static void video_discovery(void *self, void *response) {
    pthread_mutex_lock(&lock);
    unsigned before = word_at(response, RESPONSE_SERVICE_COUNT);
    ((void (*)(void *, void *))aux.video_vtable[V_DISCOVERY])(self, response);
    if (word_at(response, RESPONSE_SERVICE_COUNT) == before + 1) {
        void **services = pointer_at(response, RESPONSE_SERVICES);
        void *last = services[before];
        void *media = pointer_at(last, SERVICE_MEDIA);
        if (word_at(last, SERVICE_ID) == VIDEO_CHANNEL && media &&
            word_at(media, MEDIA_VIDEO_CONFIG_COUNT) == 1) {
            for (unsigned i = 0; i < before; ++i) {
                if (word_at(services[i], SERVICE_ID) != MAIN_CHANNEL) continue;
                void *primary = pointer_at(services[i], SERVICE_MEDIA);
                if (!primary) break;
                void **configs = pointer_at(media, MEDIA_VIDEO_CONFIGS);
                aux.media.merge(primary, aux.main_offer);
                aux.media.merge(media, aux.aux_offer);
                aux.video_config.merge(configs[0], aux.codec_offer);
                LOG("AA auxiliary display offered on channel %d", VIDEO_CHANNEL);
                break;
            }
        }
    }
    pthread_mutex_unlock(&lock);
}

static void input_discovery(void *self, void *response) {
    pthread_mutex_lock(&lock);
    unsigned before = word_at(response, RESPONSE_SERVICE_COUNT);
    ((void (*)(void *, void *))aux.input_vtable[V_DISCOVERY])(self, response);
    if (word_at(response, RESPONSE_SERVICE_COUNT) == before + 1) {
        void **services = pointer_at(response, RESPONSE_SERVICES);
        void *last = services[before];
        void *input = pointer_at(last, SERVICE_INPUT);
        if (word_at(last, SERVICE_ID) == INPUT_CHANNEL && input) {
            aux.inputs.merge(input, aux.input_offer);
            LOG("AA auxiliary input paired on channel %d", INPUT_CHANNEL);
        }
    }
    pthread_mutex_unlock(&lock);
}

/* The Java callback copies any bytes it needs before the stock buffer is released. */
static bool deliver(jmethodID method, const void *bytes, unsigned size) {
    JNIEnv *env = 0;
    bool queued = false;
    jint status = (*aux.vm)->GetEnv(aux.vm, (void **)&env, JNI_VERSION_1_6);
    bool attached = status == JNI_EDETACHED;
    if (attached) status = (*aux.vm)->AttachCurrentThread(aux.vm, &env, 0);
    if (status != JNI_OK) return false;
    if (!(*env)->ExceptionCheck(env)) {
        if (bytes) {
            jobject buffer = (*env)->NewDirectByteBuffer(env, (void *)bytes, size);
            if (buffer) {
                if (method == aux.frame) {
                    if (!++next_ticket) ++next_ticket;
                    queued = (*env)->CallStaticBooleanMethod(env, aux.bridge, method, buffer, (jint)next_ticket);
                } else (*env)->CallStaticVoidMethod(env, aux.bridge, method, buffer);
                (*env)->DeleteLocalRef(env, buffer);
            }
        } else {
            (*env)->CallStaticVoidMethod(env, aux.bridge, method);
        }
        if ((*env)->ExceptionCheck(env)) {
            (*env)->ExceptionClear(env);
            queued = false;
        }
    }
    if (attached) (*aux.vm)->DetachCurrentThread(aux.vm);
    return queued;
}

static int codec_config(void *self, const void *bytes, unsigned size) {
    pthread_mutex_lock(&lock);
    if (!aux.closing && byte_at(self, ENDPOINT_OPEN) && bytes && size && size <= MAX_CONFIG) {
        if (!aux.configured) LOG("AA auxiliary codec configuration received");
        aux.configured = true;
        deliver(aux.config, bytes, size);
    }
    pthread_mutex_unlock(&lock);
    return 0;
}

static void return_credit(void) {
    /* The reviewed GAL ackFrames returns nonzero on queue failure. */
    if (aux.ack(aux.video, aux.media_session, 1)) {
        if (++aux.ack_errors == 1) LOG("AA auxiliary ACK enqueue failed");
    } else ++aux.acks;
}

EXPORT JNIEXPORT void JNICALL Java_ev_homeroutes_Video_aaConsumed(
        JNIEnv *env, jclass type, jint ticket, jboolean latched) {
    (void)env; (void)type;
    pthread_mutex_lock(&lock);
    /* GL completes in ticket order. Repeats and tickets from before MEDIA_START earn nothing. */
    if (ticket && (uint32_t)ticket - aux.done - 1 < next_ticket - aux.done) {
        aux.done = (uint32_t)ticket;
        if (aux.active && !aux.closing && byte_at(aux.video, ENDPOINT_OPEN) &&
            word_at(aux.video, MEDIA_SESSION) == (uint32_t)aux.media_session) {
            if (latched) {
                /* Retire only losses up to this picture. Newer arrivals may already have overflowed. */
                if (aux.lost - aux.latched <= aux.done - aux.latched) aux.lost = aux.done;
                aux.latched = aux.done;
                aux.recovery = 0;
            }
            return_credit();
        }
    }
    pthread_mutex_unlock(&lock);
}

/* STOP and the GL timeout compete for the same pause under lock. */
static bool resume_focus(uint32_t token, const char *reason) {
    if (!token || token != aux.paused || aux.closing || !byte_at(aux.video, ENDPOINT_OPEN)) return false;
    aux.paused = 0;
    aux.focus(aux.video, 1, true);
    LOG("AA recovery focus=1 %s", reason);
    return true;
}

/* GL calls outside both Java monitors. Only the auxiliary sink may be refocused. */
EXPORT JNIEXPORT jboolean JNICALL Java_ev_homeroutes_Video_aaFocus(
        JNIEnv *env, jclass type, jint ticket, jboolean resume) {
    (void)env; (void)type;
    uint32_t token = (uint32_t)ticket;
    pthread_mutex_lock(&lock);
    bool allowed;
    if (resume) {
        allowed = resume_focus(token, "timeout");
    } else {
        /* Pending losses range from the last usable picture (exclusive) to the latest refusal. */
        bool lost = token - aux.latched - 1 < aux.lost - aux.latched;
        allowed = token && !aux.closing && !aux.paused && aux.video && byte_at(aux.video, ENDPOINT_OPEN) &&
            (aux.recovery ? token == aux.recovery : aux.active && lost) &&
            (!aux.active || word_at(aux.video, MEDIA_SESSION) == (uint32_t)aux.media_session);
        if (allowed) {
            aux.recovery = aux.paused = token;
            /* The stock auxiliary ProjectionRenderer never starts. Focus 2 just marks it stopped. */
            aux.focus(aux.video, 2, true);
        }
        LOG("AA recovery focus=2%s", allowed ? "" : " refused");
    }
    pthread_mutex_unlock(&lock);
    return allowed ? JNI_TRUE : JNI_FALSE;
}

/* Runs before GPM tears down either transport. */
EXPORT JNIEXPORT void JNICALL Java_ev_homeroutes_AaSession_nativeClosing(JNIEnv *env, jclass type) {
    (void)env; (void)type;
    pthread_mutex_lock(&lock);
    aux.closing = true;
    aux.recovery = aux.paused = 0;
    pthread_mutex_unlock(&lock);
}

static void media_data(void *self, uint64_t timestamp, const void *shared, unsigned offset) {
    (void)timestamp;
    pthread_mutex_lock(&lock);
    ++aux.callbacks;
    if (!aux.closing && aux.active && byte_at(self, ENDPOINT_OPEN) &&
        word_at(self, MEDIA_SESSION) == (uint32_t)aux.media_session) {
        bool queued = false;
        uint32_t before = next_ticket;
        /* Stock shared_ptr grants the IoBuffer for this call; do not retain it. */
        const void *buffer = pointer_at(shared, 4);
        if (buffer) {
            const uint8_t *data = pointer_at(buffer, 0);
            unsigned begin = word_at(buffer, 8), end = word_at(buffer, 12);
            if (data && end >= begin && offset < end - begin && end - begin - offset <= MAX_FRAME) {
                ++aux.valid;
                queued = deliver(aux.frame, data + begin + offset, end - begin - offset);
            }
        }
        if (!queued) {
            /* Queue admission is not a picture. A malformed buffer has no Java ticket. */
            if (next_ticket != before) aux.lost = next_ticket;
            ++aux.rejected;
            return_credit();
        }
        if (aux.callbacks <= 16 || aux.callbacks % 30 == 0)
            LOG("AA rx=%u valid=%u refused=%u ack=%u errors=%u", aux.callbacks, aux.valid,
                aux.rejected, aux.acks, aux.ack_errors);
    }
    pthread_mutex_unlock(&lock);
}

static void stop_playback(void) {
    if (aux.active || aux.configured) {
        LOG("AA auxiliary stopped: rx=%u valid=%u refused=%u ack=%u errors=%u pending=%u",
            aux.callbacks, aux.valid, aux.rejected, aux.acks, aux.ack_errors,
            aux.callbacks - aux.acks - aux.ack_errors);
        deliver(aux.stopped, 0, 0);
    }
    aux.callbacks = aux.valid = aux.rejected = aux.acks = aux.ack_errors = 0;
    aux.active = false;
    aux.configured = false;
}

static void media_start(void *self, int session) {
    pthread_mutex_lock(&lock);
    if (!aux.closing && byte_at(self, ENDPOINT_OPEN) && (!aux.active || aux.media_session != session)) {
        if (aux.active) stop_playback();
        aux.media_session = session;
        aux.done = aux.latched = aux.lost = next_ticket;
        aux.active = true;
        deliver(aux.started, 0, 0);
        LOG("AA auxiliary video started");
    }
    pthread_mutex_unlock(&lock);
}

static void media_stop(void *self, int session) {
    pthread_mutex_lock(&lock);
    if (self == aux.video && (!aux.active || aux.media_session == session)) {
        stop_playback();
        if (aux.media_session == session) resume_focus(aux.paused, "MEDIA_STOP");
    }
    pthread_mutex_unlock(&lock);
}

static bool video_close(void *self, uint8_t channel) {
    pthread_mutex_lock(&lock);
    bool closed = ((bool (*)(void *, uint8_t))aux.video_vtable[V_CLOSE])(self, channel);
    if (closed) {
        /* Focus belongs to the channel, not to a single STOP/START pair. */
        aux.recovery = aux.paused = 0;
        stop_playback();
    }
    pthread_mutex_unlock(&lock);
    return closed;
}

static jfieldID native_field(JNIEnv *env, jobject object, const char *name) {
    jclass type = (*env)->GetObjectClass(env, object);
    return type ? (*env)->GetFieldID(env, type, name, "J") : 0;
}

static void *native_value(JNIEnv *env, jobject object, jfieldID field) {
    /* Stock widens the native ARM pointer to jlong with sign extension. */
    return (void *)(uintptr_t)(*env)->GetLongField(env, object, field);
}

static bool prepare_endpoints(int options) {
    void **slot = service_slots(aux.router);
    void **video_table = dlsym(aux.library, "_ZTV9VideoSink");
    void **input_table = dlsym(aux.library, "_ZTV11InputSource");
    if (!video_table || !input_table || !router_unopened(aux.router) ||
        slot[VIDEO_CHANNEL] || slot[INPUT_CHANNEL] || !slot[MAIN_CHANNEL]) return false;
    aux.video_vtable = video_table + VTABLE_PREFIX;
    aux.input_vtable = input_table + VTABLE_PREFIX;
    if (*vptr(slot[MAIN_CHANNEL]) != aux.video_vtable || byte_at(slot[MAIN_CHANNEL], ENDPOINT_ID) != MAIN_CHANNEL ||
        *vptr(aux.video) != aux.video_vtable || byte_at(aux.video, ENDPOINT_ID) != VIDEO_CHANNEL ||
        *vptr(aux.input) != aux.input_vtable || byte_at(aux.input, ENDPOINT_ID) != INPUT_CHANNEL ||
        pointer_at(aux.video, ENDPOINT_ROUTER) != aux.router || pointer_at(aux.input, ENDPOINT_ROUTER) != aux.router ||
        byte_at(aux.video, ENDPOINT_OPEN) || byte_at(aux.input, ENDPOINT_OPEN) ||
        word_at(aux.video, MEDIA_CODEC) != H264 || word_at(aux.video, MEDIA_CREDITS) != 1 ||
        !byte_at(aux.video, VIDEO_AUTO_FOCUS)) return false;
    const char *begin = pointer_at(aux.video, VIDEO_CONFIGS_BEGIN);
    if (!begin || pointer_at(aux.video, VIDEO_CONFIGS_END) != begin + 8) return false;
    const void *config = pointer_at(begin, 4);
    unsigned resolution = options & HD ? RESOLUTION_1280_720 : RESOLUTION_800_480;
    if (!config || word_at(config, 0x24) != resolution ||
        word_at(config, 0x28) != FRAME_RATE_30) return false;

    memcpy(aux.video_copy, video_table, sizeof(aux.video_copy));
    memcpy(aux.input_copy, input_table, sizeof(aux.input_copy));
    aux.video_copy[VTABLE_PREFIX + V_DISCOVERY] = video_discovery;
    aux.video_copy[VTABLE_PREFIX + V_CLOSE] = video_close;
    aux.video_copy[VTABLE_PREFIX + V_CODEC] = codec_config;
    aux.video_copy[VTABLE_PREFIX + V_DATA] = media_data;
    aux.video_copy[VTABLE_PREFIX + V_START] = media_start;
    aux.video_copy[VTABLE_PREFIX + V_STOP] = media_stop;
    aux.input_copy[VTABLE_PREFIX + V_DISCOVERY] = input_discovery;
    return true;
}

static bool load_bridge(JNIEnv *env, jobject gal) {
    if ((*env)->GetJavaVM(env, &aux.vm) != JNI_OK) return false;
    jclass type = (*env)->FindClass(env, "ev/homeroutes/Bridge");
    if (!type) return false;
    aux.bridge = (*env)->NewGlobalRef(env, type);
    if (!aux.bridge) return false;
    aux.owner = (*env)->NewGlobalRef(env, gal);
    if (!aux.owner) return false;
    aux.config = (*env)->GetStaticMethodID(env, aux.bridge, "aaConfig", "(Ljava/nio/ByteBuffer;)V");
    if (!aux.config) return false;
    aux.frame = (*env)->GetStaticMethodID(env, aux.bridge, "aaFrame", "(Ljava/nio/ByteBuffer;I)Z");
    if (!aux.frame) return false;
    aux.started = (*env)->GetStaticMethodID(env, aux.bridge, "aaStarted", "()V");
    if (!aux.started) return false;
    aux.stopped = (*env)->GetStaticMethodID(env, aux.bridge, "aaStopped", "()V");
    return aux.stopped != 0;
}

EXPORT JNIEXPORT jboolean JNICALL Java_ev_homeroutes_AaSession_nativeAttach(
        JNIEnv *env, jclass type, jobject gal, jobject video, jobject input, jint profile) {
    (void)type;
    if (!gal || !video || !input || !(profile & PROFILE) || (profile & ~(PROFILE | HD | CLEAN)) ||
        ((profile & CLEAN) && (profile & PROFILE) != 3)) return JNI_FALSE;
    pthread_mutex_lock(&lock);
    if (aux.owner) {
        pthread_mutex_unlock(&lock);
        return JNI_FALSE;
    }
    bool accepted = false;
    aux.router_field = native_field(env, gal, "mNativeGalReceiver");
    if (!aux.router_field) goto done;
    jfieldID video_field = native_field(env, video, "mNativeVideoSink");
    if (!video_field) goto done;
    jfieldID input_field = native_field(env, input, "mNativeInputSource");
    if (!input_field) goto done;
    aux.router = native_value(env, gal, aux.router_field);
    aux.video = native_value(env, video, video_field);
    aux.input = native_value(env, input, input_field);
    if (!aux.router || !aux.video || !aux.input) goto done;
    aux.library = dlopen("libautoreceiver_infobank.so", RTLD_NOW);
    if (!aux.library) goto done;
    aux.register_service = dlsym(aux.library, "_ZN13MessageRouter15registerServiceEP20ProtocolEndpointBase");
    aux.ack = dlsym(aux.library, "_ZN13MediaSinkBase9ackFramesEij");
    aux.focus = dlsym(aux.library, "_ZN9VideoSink13setVideoFocusEib");
    if (!aux.register_service || !aux.ack || !aux.focus || !prepare_endpoints(profile) || !load_bridge(env, gal) ||
        !prepare_metadata(profile)) goto done;

    /* Java calls immediately before stock nativeStart, after its existing registrations. */
    void **slot = service_slots(aux.router);
    if (!aux.register_service(aux.router, aux.video)) goto done;
    if (!aux.register_service(aux.router, aux.input)) {
        slot[VIDEO_CHANNEL] = 0;  /* No OEM unregister; the router has no active channels here. */
        goto done;
    }
    *vptr(aux.video) = aux.video_copy + VTABLE_PREFIX;
    *vptr(aux.input) = aux.input_copy + VTABLE_PREFIX;
    accepted = true;
    LOG("AA auxiliary endpoint pair registered");
done:
    if ((*env)->ExceptionCheck(env)) (*env)->ExceptionClear(env);
    if (!accepted) discard(env);
    pthread_mutex_unlock(&lock);
    return accepted ? JNI_TRUE : JNI_FALSE;
}

EXPORT JNIEXPORT void JNICALL Java_ev_homeroutes_AaSession_nativeDetach(JNIEnv *env, jclass type, jobject gal) {
    (void)type;
    pthread_mutex_lock(&lock);
    bool unsafe = aux.owner && (!(*env)->IsSameObject(env, aux.owner, gal) ||
                                native_value(env, gal, aux.router_field));
    /* Stock shutdown stops the transport, destroys its router and then zeros this field. */
    if (aux.owner && !unsafe) {
        stop_playback();
        *vptr(aux.video) = aux.video_vtable;
        *vptr(aux.input) = aux.input_vtable;
        discard(env);
    }
    pthread_mutex_unlock(&lock);
    if (unsafe) {
        jclass exception = (*env)->FindClass(env, "java/lang/IllegalStateException");
        if (exception) (*env)->ThrowNew(env, exception, "AA auxiliary detach requires stock nativeShutdown");
    }
}
