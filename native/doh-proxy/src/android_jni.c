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
extern char *doh_proxy_mitm_leaf_pem(const char *host);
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
olfact_jni_nativeStart(JNIEnv *env, jobject self, jstring config) {
    (void)self;
    if (config == NULL) return -1;
    const char *raw = (*env)->GetStringUTFChars(env, config, NULL);
    if (raw == NULL) return -1;
    jint result = (jint)doh_proxy_start_with_config_json(raw);
    (*env)->ReleaseStringUTFChars(env, config, raw);
    return result;
}

JNIEXPORT jstring JNICALL
olfact_jni_nativeLeaf(JNIEnv *env, jobject self, jstring host) {
    (void)self;
    if (host == NULL) return NULL;
    const char *raw = (*env)->GetStringUTFChars(env, host, NULL);
    if (raw == NULL) return NULL;
    char *json = doh_proxy_mitm_leaf_pem(raw);
    (*env)->ReleaseStringUTFChars(env, host, raw);
    return return_owned_json(env, json);
}

JNIEXPORT void JNICALL
olfact_jni_nativeStop(JNIEnv *env, jobject self) {
    (void)env;
    (void)self;
    doh_proxy_stop();
}

JNIEXPORT jint JNICALL
olfact_jni_nativeIsRunning(JNIEnv *env, jobject self) {
    (void)env;
    (void)self;
    return (jint)doh_proxy_is_running();
}

JNIEXPORT jstring JNICALL
olfact_jni_nativeSelectStatus(JNIEnv *env, jobject self) {
    (void)self;
    return return_owned_json(env, doh_proxy_select_status());
}

JNIEXPORT jint JNICALL
olfact_jni_nativeSelectRerace(JNIEnv *env, jobject self) {
    (void)env;
    (void)self;
    return (jint)doh_proxy_select_rerace();
}

JNIEXPORT jint JNICALL
olfact_jni_nativeNetworkChanged(JNIEnv *env, jobject self, jstring sig) {
    (void)self;
    if (sig == NULL) return -1;
    const char *raw = (*env)->GetStringUTFChars(env, sig, NULL);
    if (raw == NULL) return -1;
    jint result = (jint)doh_proxy_network_changed(raw);
    (*env)->ReleaseStringUTFChars(env, sig, raw);
    return result;
}

JNIEXPORT jint JNICALL
olfact_jni_nativeClearDnsCache(JNIEnv *env, jobject self) {
    (void)env;
    (void)self;
    return (jint)doh_proxy_clear_dns_cache();
}

JNIEXPORT jstring JNICALL
olfact_jni_nativeNetStats(JNIEnv *env, jobject self) {
    (void)self;
    return return_owned_json(env, doh_proxy_net_stats());
}

JNIEXPORT jstring JNICALL
olfact_jni_nativeTakeAccelUpdate(JNIEnv *env, jobject self) {
    (void)self;
    return return_owned_json(env, doh_proxy_take_accel_update());
}

// The C entry points above are deliberately not JNI-named globals: rustc's
// cdylib version script hides C archive globals. lib.rs owns the exported
// Java_* wrappers and calls these helpers; inlining the JNI marshalling here
// keeps the Rust side independent of the jni crate.
