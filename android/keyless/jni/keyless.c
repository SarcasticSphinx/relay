/* The few calls Keyless needs of tinyasr, for Java. */
#include <jni.h>
#include "tinyasr.h"
#define J(t, n) JNIEXPORT t JNICALL Java_dev_relayapp_Ear_##n
int sched_setaffinity(int pid, unsigned long size, const void *set);

/* `cores` has a bit for each core this thread, and those it starts, may run on; 0 leaves it to Android. */
J(void, pin)(JNIEnv *e, jclass c, jlong cores) {
    unsigned long set[16] = {(unsigned long) cores};
    if (cores) sched_setaffinity(0, sizeof set, set);
}
J(jlong, load)(JNIEnv *e, jclass c, jstring asr, jstring vad, jint threads) {
    const char *a = (*e)->GetStringUTFChars(e, asr, 0), *v = (*e)->GetStringUTFChars(e, vad, 0);
    char err[256];
    tinyasr_models *m = tinyasr_load_file(a, v, err, sizeof err);
    (*e)->ReleaseStringUTFChars(e, asr, a);
    (*e)->ReleaseStringUTFChars(e, vad, v);
    if (m) tinyasr_set_threads(m, (uint32_t) threads);
    return (jlong) m;
}
J(void, unload)(JNIEnv *e, jclass c, jlong m) { tinyasr_free((tinyasr_models *) m); }
J(jlong, open)(JNIEnv *e, jclass c, jlong m, jstring lang, jint beam, jboolean low) {
    const char *l = (*e)->GetStringUTFChars(e, lang, 0);
    char err[256];
    tinyasr_session *s = tinyasr_session_new((tinyasr_models *) m, l, 0, (uint32_t) beam, low, err, sizeof err);
    (*e)->ReleaseStringUTFChars(e, lang, l);
    return (jlong) s;
}
J(jstring, push)(JNIEnv *e, jclass c, jlong s, jfloatArray x, jint n) {
    jfloat *f = (*e)->GetFloatArrayElements(e, x, 0);
    const char *r = tinyasr_session_push((tinyasr_session *) s, f, (size_t) n);
    (*e)->ReleaseFloatArrayElements(e, x, f, JNI_ABORT);
    return r ? (*e)->NewStringUTF(e, r) : 0;
}
J(jstring, finish)(JNIEnv *e, jclass c, jlong s) {
    const char *r = tinyasr_session_finish((tinyasr_session *) s);
    return r ? (*e)->NewStringUTF(e, r) : 0;
}
J(void, louder)(JNIEnv *e, jclass c, jlong s, jfloat times) { tinyasr_session_louder((tinyasr_session *) s, times); }
J(jfloat, quiet)(JNIEnv *e, jclass c, jlong s) { return tinyasr_session_quiet((tinyasr_session *) s); }
J(void, resume)(JNIEnv *e, jclass c, jlong s) { tinyasr_session_resume((tinyasr_session *) s); }
J(void, close)(JNIEnv *e, jclass c, jlong s) { tinyasr_session_free((tinyasr_session *) s); }
static jfloatArray floats(JNIEnv *e, const jfloat *x, size_t n) {
    jfloatArray r = (*e)->NewFloatArray(e, (jsize) n);
    if (r) (*e)->SetFloatArrayRegion(e, r, 0, (jsize) n, x);
    return r;
}
/* How well other words, one on each line, fit a place in a piece of sound; see tinyasr_fit. */
J(jfloatArray, fit)(JNIEnv *e, jclass c, jlong m, jstring lang, jfloatArray x, jint n, jfloat from, jfloat until, jstring texts) {
    const char *l = (*e)->GetStringUTFChars(e, lang, 0), *t = (*e)->GetStringUTFChars(e, texts, 0);
    jfloat *s = (*e)->GetFloatArrayElements(e, x, 0), out[16];
    size_t k = tinyasr_fit((tinyasr_models *) m, l, s, (size_t) n, from, until, t, out, 16);
    (*e)->ReleaseFloatArrayElements(e, x, s, JNI_ABORT);
    (*e)->ReleaseStringUTFChars(e, lang, l);
    (*e)->ReleaseStringUTFChars(e, texts, t);
    return floats(e, out, k);
}
/* The larger model for English. */
J(jlong, loadEnglish)(JNIEnv *e, jclass c, jstring file, jint threads) {
    const char *f = (*e)->GetStringUTFChars(e, file, 0);
    keyless_english *m = keyless_english_load(f, (uint32_t) threads);
    (*e)->ReleaseStringUTFChars(e, file, f);
    return (jlong) m;
}
J(void, unloadEnglish)(JNIEnv *e, jclass c, jlong m) { keyless_english_free((keyless_english *) m); }
J(jstring, hearEnglish)(JNIEnv *e, jclass c, jlong m, jfloatArray x, jint n) {
    jfloat *s = (*e)->GetFloatArrayElements(e, x, 0);
    const char *r = keyless_english_hear((keyless_english *) m, s, (size_t) n);
    (*e)->ReleaseFloatArrayElements(e, x, s, JNI_ABORT);
    return r ? (*e)->NewStringUTF(e, r) : 0;
}
J(jfloatArray, fitEnglish)(JNIEnv *e, jclass c, jlong m, jfloatArray x, jint n, jfloat from, jfloat until, jstring texts) {
    const char *t = (*e)->GetStringUTFChars(e, texts, 0);
    jfloat *s = (*e)->GetFloatArrayElements(e, x, 0), out[16];
    size_t k = keyless_english_fit((keyless_english *) m, s, (size_t) n, from, until, t, out, 16);
    (*e)->ReleaseFloatArrayElements(e, x, s, JNI_ABORT);
    (*e)->ReleaseStringUTFChars(e, texts, t);
    return floats(e, out, k);
}
