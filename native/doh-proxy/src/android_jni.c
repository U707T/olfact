// Thin JNI shim used by cn.olfact.web.doh.NativeDohProxy.
// All protocol logic stays in the Rust crate; these functions only marshal UTF-8
// strings and hand allocated JSON results back to the JVM.
#include <jni.h>
#include <stddef.h>

extern int doh_proxy_start_with_config_json(const char *config_json);
extern void doh_proxy_stop(void);
extern int doh_proxy_is_running(void);
extern char *doh_proxy_select_status(void);
extern int doh_proxy_select_rerace(void);
extern int doh_proxy_network_changed(const char *sig);
extern int doh_proxy_clear_dns_cache(void);
extern char *doh_proxy_net_stats(void);
extern char *doh_proxy_take_accel_update(void);
extern void doh_proxy_free_string(char *ptr);

static jstring return_owned_json(JNIEnv *env, char *value) {
    if (value == NULL) {
        return (*env)->NewStringUTF(env, "{\"ok\":false,\"error\":\"native returned null\"}");
    }
    jstring result = (*env)->NewStringUTF(env, value);
    doh_proxy_free_string(value);
    return result;
}

JNIEXPORT jint JNICALL
Java_cn_olfact_web_doh_NativeDohProxy_nativeStart(JNIEnv *env, jobject self, jstring config) {
    (void)self;
    if (config == NULL) return -1;
    const char *raw = (*env)->GetStringUTFChars(env, config, NULL);
    if (raw == NULL) return -1;
    jint result = (jint)doh_proxy_start_with_config_json(raw);
    (*env)->ReleaseStringUTFChars(env, config, raw);
    return result;
}

JNIEXPORT void JNICALL
Java_cn_olfact_web_doh_NativeDohProxy_nativeStop(JNIEnv *env, jobject self) {
    (void)env;
    (void)self;
    doh_proxy_stop();
}

JNIEXPORT jint JNICALL
Java_cn_olfact_web_doh_NativeDohProxy_nativeIsRunning(JNIEnv *env, jobject self) {
    (void)env;
    (void)self;
    return (jint)doh_proxy_is_running();
}

JNIEXPORT jstring JNICALL
Java_cn_olfact_web_doh_NativeDohProxy_nativeSelectStatus(JNIEnv *env, jobject self) {
    (void)self;
    return return_owned_json(env, doh_proxy_select_status());
}

JNIEXPORT jint JNICALL
Java_cn_olfact_web_doh_NativeDohProxy_nativeSelectRerace(JNIEnv *env, jobject self) {
    (void)env;
    (void)self;
    return (jint)doh_proxy_select_rerace();
}

JNIEXPORT jint JNICALL
Java_cn_olfact_web_doh_NativeDohProxy_nativeNetworkChanged(JNIEnv *env, jobject self, jstring sig) {
    (void)self;
    if (sig == NULL) return -1;
    const char *raw = (*env)->GetStringUTFChars(env, sig, NULL);
    if (raw == NULL) return -1;
    jint result = (jint)doh_proxy_network_changed(raw);
    (*env)->ReleaseStringUTFChars(env, sig, raw);
    return result;
}

JNIEXPORT jint JNICALL
Java_cn_olfact_web_doh_NativeDohProxy_nativeClearDnsCache(JNIEnv *env, jobject self) {
    (void)env;
    (void)self;
    return (jint)doh_proxy_clear_dns_cache();
}

JNIEXPORT jstring JNICALL
Java_cn_olfact_web_doh_NativeDohProxy_nativeNetStats(JNIEnv *env, jobject self) {
    (void)self;
    return return_owned_json(env, doh_proxy_net_stats());
}

JNIEXPORT jstring JNICALL
Java_cn_olfact_web_doh_NativeDohProxy_nativeTakeAccelUpdate(JNIEnv *env, jobject self) {
    (void)self;
    return return_owned_json(env, doh_proxy_take_accel_update());
}

// Cargo links a native static archive with --gc-sections. These JNI functions are
// only referenced by the JVM, so a normal archive member would otherwise be
// dropped before it reaches the .dynsym. Rust exports olfact_doh_jni_anchor and
// calls this function, which keeps every JNI entry reachable without changing
// how JVM resolves them.
volatile unsigned long olfact_jni_anchor_sink;

void olfact_jni_anchor(void) {
    unsigned long keep = 0;
    keep ^= (unsigned long)(&Java_cn_olfact_web_doh_NativeDohProxy_nativeStart);
    keep ^= (unsigned long)(&Java_cn_olfact_web_doh_NativeDohProxy_nativeStop);
    keep ^= (unsigned long)(&Java_cn_olfact_web_doh_NativeDohProxy_nativeIsRunning);
    keep ^= (unsigned long)(&Java_cn_olfact_web_doh_NativeDohProxy_nativeSelectStatus);
    keep ^= (unsigned long)(&Java_cn_olfact_web_doh_NativeDohProxy_nativeSelectRerace);
    keep ^= (unsigned long)(&Java_cn_olfact_web_doh_NativeDohProxy_nativeNetworkChanged);
    keep ^= (unsigned long)(&Java_cn_olfact_web_doh_NativeDohProxy_nativeClearDnsCache);
    keep ^= (unsigned long)(&Java_cn_olfact_web_doh_NativeDohProxy_nativeNetStats);
    keep ^= (unsigned long)(&Java_cn_olfact_web_doh_NativeDohProxy_nativeTakeAccelUpdate);
    olfact_jni_anchor_sink = keep;
}
