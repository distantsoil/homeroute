// Copyright 2026 distantsoil
// Includes work adapted from Nyx-Asteria's K5 port. See NOTICE.
// SPDX-License-Identifier: AGPL-3.0-only AND Apache-2.0
#define _GNU_SOURCE
#include <jni.h>
#include <android/log.h>
#include <dlfcn.h>
#include <pthread.h>
#include <stdatomic.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <unistd.h>
#include <errno.h>
#include <poll.h>
#include <time.h>
#include <sys/socket.h>
#include <sys/system_properties.h>
#include <netinet/in.h>

/* Identifies copied binaries. tools/build.py requires it. */
__attribute__((used)) static const char origin[] =
    "HomeRoute by distantsoil, AGPL-3.0-only, https://github.com/distantsoil/homeroute";

#define EXPORT __attribute__((visibility("default")))
#define MAX_FRAME (2u * 1024u * 1024u)
#define PORT 7136
#define LOG(...) __android_log_print(ANDROID_LOG_INFO,"HomeRoutes",__VA_ARGS__)
typedef const void *CF;
#define CFS(n,s) static const struct { uint32_t type, refs; char text[sizeof(s)]; } n = {0x10756,0x7fffffff,s}
CFS(kDisplays,"displays"); CFS(kType,"type"); CFS(kUUID,"uuid");
CFS(kID,"6e5ec292-3498-4ae7-9669-29760fba4321");
CFS(kWidth,"widthPixels"); CFS(kHeight,"heightPixels"); CFS(kFPS,"maxFPS");
CFS(kPhysicalW,"widthPhysical"); CFS(kPhysicalH,"heightPhysical"); CFS(kInput,"primaryInputDevice");
CFS(kFeatures,"features"); CFS(kEnabled,"enabledFeatures"); CFS(kAlt,"altScreen");
CFS(kInitialURL,"initialURL"); CFS(kMapURL,"maps:/car/instrumentcluster/map");
CFS(kInstructionURL,"maps:/car/instrumentcluster/instructioncard");
CFS(kClusterURL,"maps:/car/instrumentcluster");
CFS(kConnection,"streamConnectionID"); CFS(kPort,"dataPort"); CFS(kStreams,"streams");

static void *core, *coreutils;
static int family_b;
static JavaVM *vm;
static jclass bridge;
static jmethodID frame_method, started_method, stopped_method;
static atomic_int enabled;
static pthread_mutex_t control = PTHREAD_MUTEX_INITIALIZER;
static pthread_mutex_t registration = PTHREAD_MUTEX_INITIALIZER;
#define API(name,ret,args) static ret (*name) args
API(CFDictionaryGetValue,CF,(CF,CF)); API(CFDictionarySetValue,void,(CF,CF,CF));
API(CFDictionarySetInt64,int,(CF,CF,int64_t)); API(CFDictionaryGetInt64,int64_t,(CF,CF,int*));
API(CFArrayGetCount,long,(CF)); API(CFArrayGetValueAtIndex,CF,(CF,long));
API(CFArrayCreateMutable,CF,(CF,long,CF)); API(CFArrayAppendValue,void,(CF,CF));
API(CFDictionaryCreateMutable,CF,(CF,long,CF,CF)); API(CFRetain,CF,(CF)); API(CFRelease,void,(CF));
API(CFEqual,int,(CF,CF)); API(CFGetTypeID,unsigned long,(CF));
API(CFArrayGetTypeID,unsigned long,(void)); API(CFDictionaryGetTypeID,unsigned long,(void));
API(AirPlayReceiverSessionScreen_Create,int,(void**));
API(AirPlayReceiverSessionScreen_Setup,int,(void*,CF));
API(AirPlayReceiverSessionScreen_SetSecurityInfo,int,(void*,const void*,const void*));
API(AirPlayReceiverSessionScreen_SetChaChaSecurityInfo,int,(void*,const void*,size_t));
API(AirPlayReceiverSessionScreen_SetTimeSynchronizer,void,(void*,const void*));
API(AirPlayReceiverSessionScreen_StartSession,int,(void*,void*));
API(AirPlayReceiverSessionScreen_StopSession,void,(void*));
API(AirPlayReceiverSessionScreen_ProcessFrames,int,(void*,void*,int));
API(AirPlayReceiverSessionScreen_Delete,void,(void*));
API(AirPlay_DeriveAESKeySHA512ForScreen,void,(const void*,size_t,uint64_t,void*,void*));
API(NetSocket_CreateWithNative,int,(void**,int)); API(NetSocket_Delete,void,(void*));
API(UpTicks,uint64_t,(void));
API(AirPlayReceiverSessionGetDispatchQueue,void*,(void*));
API(dispatch_async_f,void,(void*,void*,void (*)(void*)));
static CF array_callbacks, key_callbacks, value_callbacks;
static int (*derive)(void*,int,uint64_t,unsigned,void*,void*);
static void (*idle_update)(void*,CF);

typedef uint64_t (*read_fn)(void*,uint32_t,uint32_t,void*,uint32_t,uint32_t,uint32_t,uint32_t);
struct stream {
    void *screen, *network;
    int listener, client, modern;
    struct sockaddr_storage peer;
    pthread_t thread;
    pthread_mutex_t io;
    atomic_int stop;
    read_fn read;
    int header;
    void *core_session;
    jlong session;
};
static struct stream *current;
/* registration pins the stream for stop requests; control/io may take it, never the reverse. */
static struct stream *registered;
static _Atomic(void *) alternate_owner;
static atomic_uint idle_generation;

/* registration is held; op4 sees only the Core identity. */
static int clear_owner(struct stream *s) {
    void *owner=s->core_session;
    return owner && atomic_compare_exchange_strong(&alternate_owner,&owner,0);
}

struct idle_event {
    void *owner;
    unsigned generation;
};

static void reconcile_idle(void *context) {
    struct idle_event *event=context;
    if (!atomic_load(&alternate_owner) && atomic_load(&idle_generation)==event->generation)
        idle_update(event->owner,0);
    CFRelease(event->owner);
    free(event);
}

static CF dict(void) { return CFDictionaryCreateMutable(0,0,key_callbacks,value_callbacks); }
static CF array(void) { return CFArrayCreateMutable(0,0,array_callbacks); }
static int is_array(CF x) { return x && CFGetTypeID(x)==CFArrayGetTypeID(); }
static int is_dict(CF x) { return x && CFGetTypeID(x)==CFDictionaryGetTypeID(); }
static void erase(void *p,size_t n) { volatile unsigned char *b=p; while(n--) *b++=0; }

static JNIEnv *env(void) {
    JNIEnv *e=0;
    if (!vm || (*vm)->GetEnv(vm,(void**)&e,JNI_VERSION_1_6)!=JNI_OK) return 0;
    return e;
}
static void stopped(jlong token) {
    JNIEnv *e=env();
    __system_property_set("sys.ehr.status","loaded");
    if (e && token) {
        (*e)->CallStaticVoidMethod(e,bridge,stopped_method,token);
        if ((*e)->ExceptionCheck(e)) { (*e)->ExceptionClear(e); LOG("Renderer stop failed"); }
    }
}

static int same_peer(const struct sockaddr_storage *a,const struct sockaddr_storage *b) {
    if (a->ss_family!=b->ss_family) return 0;
    if (a->ss_family==AF_INET)
        return ((const struct sockaddr_in*)a)->sin_addr.s_addr==((const struct sockaddr_in*)b)->sin_addr.s_addr;
    if (a->ss_family==AF_INET6)
        return !memcmp(&((const struct sockaddr_in6*)a)->sin6_addr,&((const struct sockaddr_in6*)b)->sin6_addr,16)
            && ((const struct sockaddr_in6*)a)->sin6_scope_id==((const struct sockaddr_in6*)b)->sin6_scope_id;
    return 0;
}

/* Preserve the stock transport ABI; reject oversized framing before its allocator runs. */
static uint64_t bounded_read(void *net,uint32_t a,uint32_t b,void *dst,uint32_t c,uint32_t d,uint32_t e,uint32_t f) {
    struct stream *s=current;
    if (!s || net!=s->network || a>MAX_FRAME || b>MAX_FRAME) return (uint32_t)-6700;
    uint64_t result=s->read(net,a,b,dst,c,d,e,f);
    if ((int32_t)result==0) {
        if (s->header) {
            if (a!=128 || b!=128) return (uint32_t)-6700;
            uint32_t size; memcpy(&size,dst,4);
            unsigned type=((unsigned char*)dst)[4];
            if (size>MAX_FRAME || (type==1 && size>65536) ||
                (type==0 && size<(s->modern ? 20u : 4u))) return (uint32_t)-6700;
            s->header=size==0;
        } else s->header=1;
    }
    return result;
}

/* Independent navigation has no audio clock: present frames on arrival. */
static uint64_t now(void *ignored,uint64_t stamp) { (void)ignored; (void)stamp; return UpTicks(); }

static int64_t monotonic_ms(void) {
    struct timespec time;
    if (clock_gettime(CLOCK_MONOTONIC,&time)) return -1;
    return (int64_t)time.tv_sec*1000+time.tv_nsec/1000000;
}

static void *receive(void *arg) {
    struct stream *s=arg;
    JNIEnv *e=0;
    int attached=(*vm)->AttachCurrentThread(vm,&e,0)==JNI_OK;
    if (!attached) goto done;
    int64_t start=monotonic_ms();
    if (start<0) goto done;
    /* Match the stock initial accept budget, even across unrelated peers or EINTR. */
    int64_t deadline=start+10000;
    while (!atomic_load(&s->stop)) {
        int64_t tick=monotonic_ms();
        if (tick<0 || tick>=deadline) break;
        int remaining=(int)(deadline-tick);
        struct pollfd p={s->listener,POLLIN,0};
        int status=poll(&p,1,remaining<100 ? remaining : 100);
        if (status<0 && errno==EINTR) continue;
        if (status<0 || (status>0 && (p.revents&(POLLERR|POLLHUP|POLLNVAL)))) break;
        if (!status) continue;
        tick=monotonic_ms();
        if (tick<0 || tick>=deadline) break;
        struct sockaddr_storage peer; socklen_t size=sizeof peer;
        int fd=accept(s->listener,(struct sockaddr*)&peer,&size);
        if (fd<0) { if(errno==EINTR || errno==EAGAIN || errno==EWOULDBLOCK) continue; break; }
        if (!same_peer(&s->peer,&peer)) { close(fd); continue; }
        pthread_mutex_lock(&s->io);
        pthread_mutex_lock(&registration);
        int stopping=atomic_load(&s->stop);
        if (!stopping) s->client=fd;
        pthread_mutex_unlock(&registration);
        if (stopping) { close(fd); pthread_mutex_unlock(&s->io); break; }
        int status_net=NetSocket_CreateWithNative(&s->network,fd);
        if (!status_net) {
            s->header=1;
            s->read=*(read_fn*)((char*)s->network+0x14);
            *(read_fn*)((char*)s->network+0x14)=bounded_read;
        }
        pthread_mutex_unlock(&s->io);
        if (status_net || atomic_load(&s->stop)) break;
        void *clock[3]={s,0,(void*)now};
        AirPlayReceiverSessionScreen_SetTimeSynchronizer(s->screen,clock);
        int result=AirPlayReceiverSessionScreen_StartSession(s->screen,(void*)1);
        if (!result) {
            LOG("Secondary screen connected");
            result=AirPlayReceiverSessionScreen_ProcessFrames(s->screen,s->network,30);
        }
        LOG("Secondary screen ended (%d)",result);
        break;
    }
done:
    pthread_mutex_lock(&s->io);
    pthread_mutex_lock(&registration);
    int reconcile=clear_owner(s);
    unsigned generation=reconcile ? atomic_load(&idle_generation) : 0;
    atomic_store(&s->stop,1);
    // End the accepted connection now; NetSocket still owns its descriptor until join.
    if (s->client>=0) shutdown(s->client,SHUT_RDWR);
    if (s->listener>=0) { close(s->listener); s->listener=-1; }
    pthread_mutex_unlock(&registration);
    pthread_mutex_unlock(&s->io);
    if (reconcile) {
        struct idle_event *event=malloc(sizeof *event);
        if (event) {
            *event=(struct idle_event){s->core_session,generation};
            CFRetain(event->owner);
            dispatch_async_f(AirPlayReceiverSessionGetDispatchQueue(event->owner),event,reconcile_idle);
        }
    }
    AirPlayReceiverSessionScreen_StopSession(s->screen);
    stopped(s->session);
    if (attached) (*vm)->DetachCurrentThread(vm);
    return 0;
}

/* registration is held. Neither this request nor op5 waits for the worker. */
static void request_stop(struct stream *s) {
    atomic_fetch_add(&idle_generation,1);
    clear_owner(s);
    if (!atomic_exchange(&s->stop,1)) {
        // If the listener is retired, the worker also shut down the client.
        if (s->listener>=0 && s->client>=0) shutdown(s->client,SHUT_RDWR);
    }
}

/* control is held; drop registration before joining and return the Core ref. */
static void *stop_locked(void) {
    struct stream *s=current;
    if (!s) return 0;
    pthread_mutex_lock(&registration);
    request_stop(s);
    registered=0;
    pthread_mutex_unlock(&registration);
    pthread_join(s->thread,0);
    if (s->network) { *(read_fn*)((char*)s->network+0x14)=s->read; NetSocket_Delete(s->network); }
    else if (s->client>=0) close(s->client);
    if (s->listener>=0) close(s->listener);
    AirPlayReceiverSessionScreen_Delete(s->screen);
    pthread_mutex_destroy(&s->io);
    void *owner=s->core_session;
    current=0; free(s);
    return owner;
}

static int add_reply(CF reply) {
    CF existing=CFDictionaryGetValue(reply,&kStreams);
    if (existing && !is_array(existing)) return 0;
    CF list=array(), item=dict();
    if (!list || !item || CFDictionarySetInt64(item,&kType,111) || CFDictionarySetInt64(item,&kPort,PORT)) {
        if(list)CFRelease(list); if(item)CFRelease(item); return 0;
    }
    if (existing) for (long i=0;i<CFArrayGetCount(existing);i++) CFArrayAppendValue(list,CFArrayGetValueAtIndex(existing,i));
    CFArrayAppendValue(list,item); CFDictionarySetValue(reply,&kStreams,list);
    CFRelease(item); CFRelease(list); return 1;
}

static int setup_stream(void *session,CF request,CF reply,int type) {
    if (type!=111 || !is_dict(request) || !is_dict(reply)) return 0;
    int err=0;
    uint64_t seed=(uint64_t)CFDictionaryGetInt64(request,&kConnection,&err);
    if (err || !seed) return 0;
    CFRetain(session);
    pthread_mutex_lock(&control);
    void *retired=stop_locked();
    int accepted=0;
    struct stream *s=calloc(1,sizeof *s);
    if (!s) goto unlock;
    s->listener=s->client=-1; pthread_mutex_init(&s->io,0);
    s->core_session=session;
    memcpy(&s->peer,(char*)session+0x84,sizeof s->peer);
    if (s->peer.ss_family!=AF_INET && s->peer.ss_family!=AF_INET6) goto fail;
    if (AirPlayReceiverSessionScreen_Create(&s->screen)) goto fail;
    if (AirPlayReceiverSessionScreen_Setup(s->screen,request)) goto fail;
    unsigned char read_key[32]={0}, iv[16]={0};
    s->modern=*(void**)((char*)session+0x3e4)!=0;
    if (s->modern) {
        err=derive(session,0,seed,0,0,read_key);
        if (!err) err=AirPlayReceiverSessionScreen_SetChaChaSecurityInfo(s->screen,read_key,32);
    } else {
        AirPlay_DeriveAESKeySHA512ForScreen((char*)session+0x1f8,16,seed,read_key,iv);
        err=AirPlayReceiverSessionScreen_SetSecurityInfo(s->screen,read_key,iv);
    }
    erase(read_key,sizeof read_key); erase(iv,sizeof iv);
    if (err) goto fail;
    s->listener=socket(s->peer.ss_family,SOCK_STREAM|SOCK_NONBLOCK,0);
    if(s->listener<0) goto fail;
    int one=1; setsockopt(s->listener,SOL_SOCKET,SO_REUSEADDR,&one,sizeof one);
    struct sockaddr_storage bind_address; memset(&bind_address,0,sizeof bind_address);
    bind_address.ss_family=s->peer.ss_family;
    socklen_t length;
    if(bind_address.ss_family==AF_INET) { ((struct sockaddr_in*)&bind_address)->sin_port=htons(PORT); length=sizeof(struct sockaddr_in); }
    else { ((struct sockaddr_in6*)&bind_address)->sin6_port=htons(PORT); length=sizeof(struct sockaddr_in6); }
    if (bind(s->listener,(struct sockaddr*)&bind_address,length) || listen(s->listener,2)) goto fail;
    current=s;
    /* An early accept must wait for reply and registration publication. */
    pthread_mutex_lock(&s->io);
    if (pthread_create(&s->thread,0,receive,s)) {
        pthread_mutex_unlock(&s->io);
        current=0;
        goto fail;
    }
    accepted=add_reply(reply);
    if (accepted) {
        pthread_mutex_lock(&registration);
        registered=s;
        atomic_store(&alternate_owner,s->core_session);
        pthread_mutex_unlock(&registration);
    }
    pthread_mutex_unlock(&s->io);
    if (!accepted) stop_locked();
    goto unlock;
fail:
    if(s->listener>=0)close(s->listener);
    if(s->screen)AirPlayReceiverSessionScreen_Delete(s->screen);
    pthread_mutex_destroy(&s->io); free(s);
    LOG("Secondary stream setup refused");
unlock:
    pthread_mutex_unlock(&control);
    if (retired) CFRelease(retired);
    if (!accepted) CFRelease(session);
    else LOG("Secondary map stream negotiated");
    return accepted;
}

static const char *after_prefix(const char *text,const char *prefix) {
    while(*prefix && *text==*prefix) { text++; prefix++; }
    return *prefix ? 0 : text;
}

static int setting_word(const char *value,const char *word) {
    const char *p=after_prefix(value,word);
    if(!p) return 0;
    while(*p==' ' || *p=='\t' || *p=='\r' || *p=='\n') p++;
    return !*p;
}

struct display_settings { int content, reduced; };

/* First entry wins for each NEMESIS key, even if its value falls back to the default. */
static struct display_settings read_display_settings(void) {
    struct display_settings settings={0};
    FILE *file=fopen("/data/nemesis/settings/homeroute","r");
    if(!file) return settings;
    char line[128];
    int have_content=0, have_resolution=0;
    while((!have_content || !have_resolution) && fgets(line,sizeof line,file)) {
        const char *p;
        if(!have_content && (p=after_prefix(line,"map-content="))) {
            have_content=1;
            if(setting_word(p,"card")) settings.content=1;
            else if(setting_word(p,"both")) settings.content=2;
        } else if(!have_resolution && (p=after_prefix(line,"cp-resolution="))) {
            have_resolution=1;
            settings.reduced=setting_word(p,"540p");
        }
    }
    fclose(file);
    return settings;
}

static void info(CF value) {
    if (!is_dict(value)) return;
    CF old=CFDictionaryGetValue(value,&kDisplays);
    if(!is_array(old)) return;
    for(long i=0;i<CFArrayGetCount(old);i++) {
        CF d=CFArrayGetValueAtIndex(old,i); int err=0;
        if(is_dict(d) && CFDictionaryGetInt64(d,&kType,&err)==111 && !err) return;
    }
    CF list=array(), display=dict();
    if(!list || !display) { if(list)CFRelease(list); if(display)CFRelease(display); return; }
    for(long i=0;i<CFArrayGetCount(old);i++) CFArrayAppendValue(list,CFArrayGetValueAtIndex(old,i));
    struct display_settings settings=read_display_settings();
    int width=settings.reduced ? 624 : 832, height=settings.reduced ? 540 : 720;
    CFDictionarySetValue(display,&kUUID,&kID);
    CF initial=settings.content==1 ? (CF)&kInstructionURL : settings.content==2 ? (CF)&kClusterURL : (CF)&kMapURL;
    CFDictionarySetValue(display,&kInitialURL,initial);
    CFDictionarySetInt64(display,&kType,111); CFDictionarySetInt64(display,&kWidth,width);
    CFDictionarySetInt64(display,&kHeight,height); CFDictionarySetInt64(display,&kFPS,15);
    CFDictionarySetInt64(display,&kPhysicalW,105); CFDictionarySetInt64(display,&kPhysicalH,92);
    CFDictionarySetInt64(display,&kFeatures,0); CFDictionarySetInt64(display,&kInput,0);
    CFArrayAppendValue(list,display); CFDictionarySetValue(value,&kDisplays,list);
    CFRelease(display); CFRelease(list);
    LOG("Independent map display advertised (%dx%d, content %d)",width,height,settings.content);
}

static void setup_features(CF request,CF reply) {
    if(!is_dict(request) || !is_dict(reply)) return;
    CF offered=CFDictionaryGetValue(request,&kFeatures), old=CFDictionaryGetValue(reply,&kEnabled);
    if(!is_array(offered) || (old && !is_array(old))) return;
    int found=0;
    for(long i=0;i<CFArrayGetCount(offered);i++) if(CFEqual(CFArrayGetValueAtIndex(offered,i),&kAlt)) found=1;
    if(!found) { LOG("Phone did not offer altScreen"); return; }
    if(old) for(long i=0;i<CFArrayGetCount(old);i++) if(CFEqual(CFArrayGetValueAtIndex(old,i),&kAlt)) return;
    CF list=array(); if(!list) return;
    if(old) for(long i=0;i<CFArrayGetCount(old);i++) CFArrayAppendValue(list,CFArrayGetValueAtIndex(old,i));
    CFArrayAppendValue(list,&kAlt); CFDictionarySetValue(reply,&kEnabled,list); CFRelease(list);
    LOG("Phone secondary-screen feature accepted");
}

/* Only a matching Core/Utils handshake can supply the private marker. */
static int dispatch(int expected_b,void *marker,unsigned operation,void **arguments) {
    if(marker!=(void*)1 || !atomic_load(&enabled) || family_b!=expected_b) return 0;
    if(operation==1) { info(arguments); return 0; }
    if(operation==2) { setup_features(arguments[0],arguments[1]); return 0; }
    if(operation==3) return setup_stream(arguments[0],arguments[1],arguments[2],(int)(uintptr_t)arguments[3]);
    if(operation==4) {
        void *owner=atomic_load(&alternate_owner);
        return owner && owner==arguments[0];
    }
    if(operation==5) {
        pthread_mutex_lock(&registration);
        struct stream *s=registered;
        int requested=s && s->core_session==arguments[0];
        if (requested) {
            registered=0;
            request_stop(s);
        }
        pthread_mutex_unlock(&registration);
        return requested;
    }
    return 0;
}

EXPORT int ehr_dispatch(void *marker,unsigned operation,void **arguments) {
    return dispatch(0,marker,operation,arguments);
}
EXPORT int ehr_dispatch_b(void *marker,unsigned operation,void **arguments) {
    return dispatch(1,marker,operation,arguments);
}

/* The session screen holds the callback ScreenStream until Stop returns. */
static int owns_screen(const struct stream *s,void *screen) {
    if (!s || !s->screen || !screen) return 0;
    void *inner;
    memcpy(&inner,(const char*)s->screen+0x2f0,sizeof inner);
    return inner==screen;
}

/* registration is held; a stopped stream cannot start or deliver frames. */
static struct stream *rendering(void *screen) {
    struct stream *s=registered;
    return s && !atomic_load(&s->stop) && owns_screen(s,screen) ? s : 0;
}

EXPORT int ehr_screen_start(void *screen) {
    JNIEnv *e=env();
    if (!atomic_load(&enabled) || !e) return -6700;
    pthread_mutex_lock(&registration);
    int ready=rendering(screen)!=0;
    pthread_mutex_unlock(&registration);
    if (!ready) return -6700;
    jlong token=(*e)->CallStaticLongMethod(e,bridge,started_method);
    if ((*e)->ExceptionCheck(e)) { (*e)->ExceptionClear(e); LOG("Renderer start failed"); return -6700; }
    pthread_mutex_lock(&registration);
    struct stream *s=rendering(screen);
    ready=s!=0;
    if (ready) s->session=token;
    pthread_mutex_unlock(&registration);
    if (!ready && token) stopped(token);
    return ready && token ? 0 : -6700;
}
EXPORT void ehr_screen_stop(void *screen) {
    /* The worker still owns its screen after deregistration, until join. */
    pthread_mutex_lock(&registration);
    struct stream *s=current;
    if (!owns_screen(s,screen)) {
        pthread_mutex_unlock(&registration);
        return;
    }
    jlong token=s->session;
    s->session=0;
    pthread_mutex_unlock(&registration);
    void **config=(void**)((char*)screen+0xc);
    free(*config); *config=0;
    stopped(token);
}

static jlong frame_token(void *screen) {
    pthread_mutex_lock(&registration);
    struct stream *s=rendering(screen);
    jlong token=s ? s->session : 0;
    pthread_mutex_unlock(&registration);
    return token;
}
EXPORT int ehr_screen_process(void *screen,void *bytes,size_t size,unsigned padding,
        uint32_t tick_lo,uint32_t tick_hi,uint32_t options,void (*completion)(void*),void *completion_arg) {
    (void)padding; (void)tick_lo; (void)tick_hi; (void)options;
    int result=-6700; JNIEnv *e=env();
    jlong token=e && size<=MAX_FRAME ? frame_token(screen) : 0;
    if(token && *(void**)((char*)screen+0xc)) {
        void *config=*(void**)((char*)screen+0xc); size_t config_len=*(uint32_t*)((char*)screen+0x10);
        unsigned nal=*(uint32_t*)((char*)screen+0x18), width=*(uint32_t*)((char*)screen+0x1c), height=*(uint32_t*)((char*)screen+0x20);
        if(config_len<=65536 && nal>=1 && nal<=4 && width && height && width<=1920 && height<=1080) {
            jobject h=(*e)->NewDirectByteBuffer(e,config,config_len), p=(*e)->NewDirectByteBuffer(e,bytes,size);
            if(h && p && frame_token(screen)==token)
                result=(*e)->CallStaticIntMethod(e,bridge,frame_method,h,p,(jint)nal,(jint)width,(jint)height,
                    (jboolean)(*((unsigned char*)screen+0x14)==0),token);
            if((*e)->ExceptionCheck(e)) { (*e)->ExceptionClear(e); result=-6700; LOG("Renderer callback failed"); }
            if(h)(*e)->DeleteLocalRef(e,h); if(p)(*e)->DeleteLocalRef(e,p);
            if (!result && !*((unsigned char*)screen+0x14)) {
                *((unsigned char*)screen+0x14)=1;
                __system_property_set("sys.ehr.status","receiving");
            }
        }
    }
    if(completion)completion(completion_arg);
    return result;
}

EXPORT JNIEXPORT jboolean JNICALL Java_ev_homeroutes_Bridge_initialize(JNIEnv *e,jclass cls) {
    if(bridge)return JNI_TRUE;
    __system_property_set("sys.ehr.status","native-binding");
    if(!core)core=dlopen("libCarPlayCore.so",RTLD_NOW);
    if(!core) { LOG("Cannot open libCarPlayCore.so: %s",dlerror()); __system_property_set("sys.ehr.status","core-open-failed"); return JNI_FALSE; }
    if(!coreutils)coreutils=dlopen("libCarPlayCoreUtils.so",RTLD_NOW);
    if(!coreutils) { LOG("Cannot open libCarPlayCoreUtils.so: %s",dlerror()); __system_property_set("sys.ehr.status","coreutils-open-failed"); return JNI_FALSE; }
    /* Android 19 dlsym(handle) does not search dependencies: bind each actual exporter. */
#define LOAD_FROM(handle,n,symbol) do { *(void**)(&n)=dlsym(handle,symbol); if(!n) { LOG("Missing receiver API " symbol ": %s",dlerror()); __system_property_set("sys.ehr.status","missing:" symbol); return JNI_FALSE; } } while(0)
#define LOAD(handle,n) LOAD_FROM(handle,n,#n)
    LOAD(coreutils,CFDictionaryGetValue); LOAD(coreutils,CFDictionarySetValue); LOAD(coreutils,CFDictionarySetInt64); LOAD(coreutils,CFDictionaryGetInt64);
    LOAD(coreutils,CFArrayGetCount); LOAD(coreutils,CFArrayGetValueAtIndex); LOAD(coreutils,CFArrayCreateMutable); LOAD(coreutils,CFArrayAppendValue);
    LOAD(coreutils,CFDictionaryCreateMutable); LOAD(coreutils,CFRetain); LOAD(coreutils,CFRelease); LOAD(coreutils,CFEqual); LOAD(coreutils,CFGetTypeID); LOAD(coreutils,CFArrayGetTypeID); LOAD(coreutils,CFDictionaryGetTypeID);
    LOAD(core,AirPlayReceiverSessionGetDispatchQueue); LOAD(coreutils,dispatch_async_f);
    LOAD(core,AirPlayReceiverSessionScreen_Create); LOAD(core,AirPlayReceiverSessionScreen_Setup);
    LOAD(core,AirPlayReceiverSessionScreen_SetSecurityInfo); LOAD(core,AirPlayReceiverSessionScreen_SetChaChaSecurityInfo);
    LOAD(core,AirPlayReceiverSessionScreen_SetTimeSynchronizer); LOAD(core,AirPlayReceiverSessionScreen_StartSession);
    LOAD(core,AirPlayReceiverSessionScreen_StopSession);
    LOAD(core,AirPlayReceiverSessionScreen_ProcessFrames); LOAD(core,AirPlayReceiverSessionScreen_Delete);
    LOAD(core,AirPlay_DeriveAESKeySHA512ForScreen); LOAD(coreutils,NetSocket_CreateWithNative); LOAD(coreutils,NetSocket_Delete); LOAD(coreutils,UpTicks);
    LOAD_FROM(coreutils,array_callbacks,"kCFLArrayCallBacksCFLTypes");
    LOAD_FROM(coreutils,key_callbacks,"kCFLDictionaryKeyCallBacksCFLTypes");
    LOAD_FROM(coreutils,value_callbacks,"kCFLDictionaryValueCallBacksCFLTypes");
    void *setup;
    LOAD_FROM(core,setup,"AirPlayReceiverSessionSetup");
#undef LOAD
#undef LOAD_FROM
    Dl_info identity;
    if(!dladdr((void*)AirPlayReceiverSessionScreen_Create,&identity)) { LOG("Cannot locate receiver base"); __system_property_set("sys.ehr.status","core-base-failed"); return JNI_FALSE; }
    /* Check the loaded Core as well as the build-time fingerprint. Both
     * profiles use the original receiver's authenticated session APIs. */
    uintptr_t base=(uintptr_t)identity.dli_fbase;
    uintptr_t create=(uintptr_t)AirPlayReceiverSessionScreen_Create-base;
    if (create==0x14515 && (uintptr_t)setup-base==0x10ed1) {
        family_b=0;
        derive=(void*)(base+0xf015);
        idle_update=(void*)(base+0xd8e1);
    } else if (create==0x1459d && (uintptr_t)setup-base==0x10f59) {
        family_b=1;
        derive=(void*)(base+0xf095);
        idle_update=(void*)(base+0xd961);
    } else {
        LOG("Unsupported receiver profile");
        __system_property_set("sys.ehr.status","unsupported-receiver-profile");
        return JNI_FALSE;
    }
    __system_property_set("sys.ehr.status","jni:vm");
    if((*e)->GetJavaVM(e,&vm)!=JNI_OK) { LOG("Cannot obtain receiver Java VM"); return JNI_FALSE; }
    __system_property_set("sys.ehr.status","jni:frame");
    frame_method=(*e)->GetStaticMethodID(e,cls,"frame","(Ljava/nio/ByteBuffer;Ljava/nio/ByteBuffer;IIIZJ)I");
    if(!frame_method)return JNI_FALSE;
    __system_property_set("sys.ehr.status","jni:started");
    started_method=(*e)->GetStaticMethodID(e,cls,"started","()J");
    if(!started_method)return JNI_FALSE;
    __system_property_set("sys.ehr.status","jni:stopped");
    stopped_method=(*e)->GetStaticMethodID(e,cls,"stopped","(J)V");
    if(!stopped_method)return JNI_FALSE;
    __system_property_set("sys.ehr.status","jni:bridge-ref");
    bridge=(*e)->NewGlobalRef(e,cls);
    if(!bridge)return JNI_FALSE;
    __system_property_set("sys.ehr.status","native-bound");
    return JNI_TRUE;
}
EXPORT JNIEXPORT void JNICALL Java_ev_homeroutes_Bridge_ready(JNIEnv *e,jclass cls) {
    (void)e; (void)cls; atomic_store(&enabled,1); __system_property_set("sys.ehr.status","loaded");
}
EXPORT JNIEXPORT void JNICALL Java_ev_homeroutes_Bridge_shutdown(JNIEnv *e,jclass cls) {
    (void)e; (void)cls;
    pthread_mutex_lock(&control);
    void *retired=stop_locked();
    pthread_mutex_unlock(&control);
    if (retired) CFRelease(retired);
}
