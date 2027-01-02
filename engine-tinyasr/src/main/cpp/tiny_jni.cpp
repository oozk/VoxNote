// JNI bridge to TinyASR (streaming sessions, file transcription) and tinylid (spoken-language detection).
#ifndef _GNU_SOURCE
#define _GNU_SOURCE
#endif
#include <jni.h>
#include <ctime>
#ifdef __linux__   // also Android
#include <sched.h>
#elif defined(__APPLE__)
#include <pthread/qos.h>
#endif

#include <cstdio>
#include <cstdlib>
#include <string>
#include <vector>

#include "tinyasr.h"
#include "tinylid.h"

// VoxNote additions to the vendored library (see rust/VENDORED.md)
extern "C" {
void tinyasr_session_set_phrases(tinyasr_session *s, const char *phrases, float score);
void tinyasr_file_set_phrases(tinyasr_file *f, const char *phrases, float score);
}

#define FN(ret, name) extern "C" JNIEXPORT ret JNICALL Java_com_offlinetranscriber_engine_tiny_TinyAsrNative_##name

namespace {

// Java strings <-> real UTF-8 (JNI's own "modified UTF-8" breaks on characters outside the BMP and on emoji).
std::string utf8(JNIEnv *env, jstring s) {
    std::string out;
    if (!s) return out;
    const jsize n = env->GetStringLength(s);
    const jchar *c = env->GetStringChars(s, nullptr);
    if (!c) return out;
    for (jsize i = 0; i < n; i++) {
        uint32_t u = c[i];
        if (u >= 0xD800 && u < 0xDC00 && i + 1 < n && c[i + 1] >= 0xDC00 && c[i + 1] < 0xE000)
            u = 0x10000 + ((u - 0xD800) << 10) + (c[++i] - 0xDC00);
        if (u < 0x80) out += char(u);
        else if (u < 0x800) { out += char(0xC0 | u >> 6); out += char(0x80 | (u & 63)); }
        else if (u < 0x10000) { out += char(0xE0 | u >> 12); out += char(0x80 | (u >> 6 & 63)); out += char(0x80 | (u & 63)); }
        else { out += char(0xF0 | u >> 18); out += char(0x80 | (u >> 12 & 63)); out += char(0x80 | (u >> 6 & 63)); out += char(0x80 | (u & 63)); }
    }
    env->ReleaseStringChars(s, c);
    return out;
}

jstring jstr(JNIEnv *env, const char *p) {
    if (!p) return nullptr;
    std::vector<jchar> out;
    for (const unsigned char *s = reinterpret_cast<const unsigned char *>(p); *s;) {
        uint32_t u = *s++;
        int extra = u >= 0xF0 ? 3 : u >= 0xE0 ? 2 : u >= 0xC0 ? 1 : 0;
        if (extra) u &= 0x3F >> extra;
        while (extra-- && (*s & 0xC0) == 0x80) u = u << 6 | (*s++ & 63);
        if (u < 0x10000) out.push_back(jchar(u));
        else { u -= 0x10000; out.push_back(jchar(0xD800 + (u >> 10))); out.push_back(jchar(0xDC00 + (u & 1023))); }
    }
    return env->NewString(out.data(), jsize(out.size()));
}

void fail(JNIEnv *env, const char *msg) {
    jclass c = env->FindClass("java/lang/IllegalStateException");
    if (c) env->ThrowNew(c, msg && *msg ? msg : "TinyASR error");
}

// A copy, not a critical section: inference takes long enough that the GC must not be held up.
std::vector<float> floats(JNIEnv *env, jfloatArray a) {
    std::vector<float> v(size_t(env->GetArrayLength(a)));
    env->GetFloatArrayRegion(a, 0, jsize(v.size()), v.data());
    return v;
}

// [path], or a part of a file as "path|first byte|length" (see open_part in rust/src/model.rs)
std::vector<uint8_t> readFile(const std::string &path) {
    std::vector<uint8_t> v;
    long base = 0, n = -1;
    std::string name = path;
    const size_t b = path.rfind('|'), a = b == std::string::npos || b == 0 ? std::string::npos : path.rfind('|', b - 1);
    if (a != std::string::npos) { name = path.substr(0, a); base = atol(path.c_str() + a + 1); n = atol(path.c_str() + b + 1); }
    FILE *f = fopen(name.c_str(), "rb");
    if (!f) return v;
    if (n < 0) { fseek(f, 0, SEEK_END); n = ftell(f); }
    fseek(f, base, SEEK_SET);
    if (n > 0) { v.resize(size_t(n)); if (fread(v.data(), 1, v.size(), f) != v.size()) v.clear(); }
    fclose(f);
    return v;
}

auto models(jlong h) { return reinterpret_cast<tinyasr_models *>(h); }
auto session(jlong h) { return reinterpret_cast<tinyasr_session *>(h); }
auto file(jlong h) { return reinterpret_cast<tinyasr_file *>(h); }
auto lid(jlong h) { return reinterpret_cast<TinylidModel *>(h); }

}  // namespace

FN(jint, nativeVersion)(JNIEnv *, jclass) { return jint(tinyasr_version()); }

// Keeps the calling thread (and the helper threads TinyASR starts from it) on the phone's fast cores.
// Returns how many there are; 0 when unknown (then nothing is changed).
FN(jint, nativePinToBigCores)(JNIEnv *, jclass) {
#ifndef __linux__
#ifdef __APPLE__
    // macOS has no pinning; this asks for the fast cores
    pthread_set_qos_class_self_np(QOS_CLASS_USER_INITIATED, 0);
#endif
    return 0;
#else
    int cap[CPU_SETSIZE], n = 0, max = 0, big = 0;
    for (; n < CPU_SETSIZE; n++) {
        char path[64];
        snprintf(path, sizeof path, "/sys/devices/system/cpu/cpu%d/cpu_capacity", n);
        FILE *f = fopen(path, "r");
        if (!f) break;
        if (fscanf(f, "%d", &cap[n]) != 1) cap[n] = 0;
        fclose(f);
        if (cap[n] > max) max = cap[n];
    }
    cpu_set_t set;
    CPU_ZERO(&set);
    for (int i = 0; i < n; i++) if (max > 0 && cap[i] * 10 >= max * 9) { CPU_SET(i, &set); big++; }
    if (big > 0) sched_setaffinity(0, sizeof set, &set);
    return big;
#endif
}

FN(jlong, nativeLoad)(JNIEnv *env, jclass, jstring asr, jstring vad, jint threads) {
    char err[512] = "";
    tinyasr_models *m = tinyasr_load_file(utf8(env, asr).c_str(), utf8(env, vad).c_str(), err, sizeof err);
    if (!m) { fail(env, err); return 0; }
    tinyasr_set_threads(m, uint32_t(threads < 1 ? 1 : threads));
    return reinterpret_cast<jlong>(m);
}
FN(void, nativeFree)(JNIEnv *, jclass, jlong h) { tinyasr_free(models(h)); }
FN(jstring, nativeLanguages)(JNIEnv *env, jclass, jlong h) {
    std::string out;
    for (uint32_t i = 0, n = tinyasr_lang_count(models(h)); i < n; i++) { if (i) out += ','; out += tinyasr_lang(models(h), i); }
    return jstr(env, out.c_str());
}

// lets a session measure its own work, so that slow phones refresh the text less often instead of falling behind
extern "C" double monotonic_seconds(void) {
    timespec t{};
    clock_gettime(CLOCK_MONOTONIC, &t);
    return double(t.tv_sec) + double(t.tv_nsec) * 1e-9;
}

FN(jlong, nativeSessionNew)(JNIEnv *env, jclass, jlong h, jstring lang, jboolean lowCpu, jstring phrases, jfloat score) {
    char err[512] = "";
    tinyasr_session *s = tinyasr_session_new(models(h), utf8(env, lang).c_str(), monotonic_seconds, 0, lowCpu, err, sizeof err);
    if (!s) { fail(env, err); return 0; }
    if (phrases) tinyasr_session_set_phrases(s, utf8(env, phrases).c_str(), score);
    return reinterpret_cast<jlong>(s);
}
FN(void, nativeSessionSetPhrases)(JNIEnv *env, jclass, jlong h, jstring phrases, jfloat score) {
    tinyasr_session_set_phrases(session(h), phrases ? utf8(env, phrases).c_str() : "", score);
}
FN(jstring, nativeSessionPush)(JNIEnv *env, jclass, jlong h, jfloatArray pcm) {
    auto v = floats(env, pcm);
    return jstr(env, tinyasr_session_push(session(h), v.data(), v.size()));
}
FN(jstring, nativeSessionFinish)(JNIEnv *env, jclass, jlong h) { return jstr(env, tinyasr_session_finish(session(h))); }
FN(void, nativeSessionFree)(JNIEnv *, jclass, jlong h) { tinyasr_session_free(session(h)); }

FN(jlong, nativeFileNew)(JNIEnv *env, jclass, jlong h, jstring lang, jint beam, jstring phrases, jfloat score) {
    char err[512] = "";
    tinyasr_file *f = tinyasr_file_new(models(h), utf8(env, lang).c_str(), uint32_t(beam), err, sizeof err);
    if (!f) { fail(env, err); return 0; }
    if (phrases) tinyasr_file_set_phrases(f, utf8(env, phrases).c_str(), score);
    return reinterpret_cast<jlong>(f);
}
FN(void, nativeFilePush)(JNIEnv *env, jclass, jlong h, jfloatArray pcm) {
    auto v = floats(env, pcm);
    tinyasr_file_push(file(h), v.data(), v.size());
}
FN(void, nativeFileFinish)(JNIEnv *, jclass, jlong h) { tinyasr_file_finish(file(h)); }
FN(jstring, nativeFileNext)(JNIEnv *env, jclass, jlong h) { return jstr(env, tinyasr_file_next(file(h))); }
FN(void, nativeFileFree)(JNIEnv *, jclass, jlong h) { tinyasr_file_free(file(h)); }

FN(jlong, nativeLidLoad)(JNIEnv *env, jclass, jstring model, jstring vad) {
    auto m = readFile(utf8(env, model)), v = readFile(utf8(env, vad));
    TinylidModel *l = m.empty() ? nullptr : tinylid_load(m.data(), m.size());
    if (!l) { fail(env, "The language-detection model could not be loaded"); return 0; }
    if (v.empty() || tinylid_set_vad(l, v.data(), v.size()) != 0) {
        tinylid_free(l);
        fail(env, "The voice-activity model could not be loaded");
        return 0;
    }
    return reinterpret_cast<jlong>(l);
}
FN(void, nativeLidFree)(JNIEnv *, jclass, jlong h) { tinylid_free(lid(h)); }
// "<seconds of speech>\t<language>\t<probability>"; the language is empty when there was too little speech to tell.
FN(jstring, nativeLidDetect)(JNIEnv *env, jclass, jlong h, jfloatArray pcm, jstring candidates) {
    auto v = floats(env, pcm);
    std::vector<float> speech(v.size());
    const int64_t n = tinylid_speech(lid(h), v.data(), v.size(), speech.data());
    char lang[32] = "";
    float p = 0;
    if (n >= 8000) tinylid_detect(lid(h), v.data(), v.size(), utf8(env, candidates).c_str(), lang, sizeof lang, &p);
    char out[96];
    snprintf(out, sizeof out, "%.3f\t%s\t%.4f", double(n < 0 ? 0 : n) / 16000.0, lang, double(p));
    return jstr(env, out);
}
