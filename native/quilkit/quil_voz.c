// Fala offline com o eSpeak NG (GPL-3.0-or-later). Uma síntese por vez no processo; o som sai em PCM 16 bits mono pelo retorno de chamada.
#define _GNU_SOURCE // funopen
#include <jni.h>
#include <stdint.h>
#include <stdlib.h>
#include <string.h>
#include <espeak-ng/espeak_ng.h>
#include <espeak-ng/speak_lib.h>
#include <android/asset_manager_jni.h>
#include <errno.h>
#include <stdio.h>
#include <sys/stat.h>

// Os dados de voz são lidos direto do APK: o processo de fala é ISOLADO e não enxerga pasta nenhuma do Quil. O ligador
// troca o fopen e o stat do eSpeak por estes (-Wl,--wrap); fora de "/quil/" valem os do sistema.
#define ROOT "/quil/"
#define FOLDER "voz/"
static AAssetManager *g_assets;
FILE *__real_fopen(const char *path, const char *mode);
int __real_stat(const char *path, struct stat *st);

static const char *asset(const char *path, char *out, size_t n) {
    if (!g_assets || strncmp(path, ROOT, sizeof ROOT - 1) != 0) return NULL;
    const char *p = path + sizeof ROOT - 1; if (strstr(p, "..") || (size_t) snprintf(out, n, FOLDER "%s", p) >= n) return NULL;
    char *v = strstr(out, "/!v/"); if (v) { memmove(v + 1, v + 2, strlen(v + 2) + 1); } // a pasta "!v" vai no APK como "v"
    return out;
}
static int a_read(void *c, char *b, int n) { return AAsset_read(c, b, (size_t) n); }
static fpos_t a_seek(void *c, fpos_t off, int whence) { return (fpos_t) AAsset_seek(c, (off_t) off, whence); }
static int a_close(void *c) { AAsset_close(c); return 0; }
FILE *__wrap_fopen(const char *path, const char *mode) {
    char b[256]; const char *p = asset(path, b, sizeof b);
    if (!p) return __real_fopen(path, mode);
    AAsset *a = AAssetManager_open(g_assets, p, AASSET_MODE_BUFFER);
    if (!a) { errno = ENOENT; return NULL; }
    FILE *f = funopen(a, a_read, NULL, a_seek, a_close); if (!f) AAsset_close(a); return f;
}
int __wrap_stat(const char *path, struct stat *st) {
    char b[256]; const char *p = asset(path, b, sizeof b);
    if (!p) return __real_stat(path, st);
    memset(st, 0, sizeof *st);
    AAsset *a = AAssetManager_open(g_assets, p, AASSET_MODE_UNKNOWN);
    if (a) { st->st_mode = S_IFREG | 0444; st->st_size = AAsset_getLength(a); AAsset_close(a); return 0; }
    if (!strcmp(p, FOLDER "espeak-ng-data")) { st->st_mode = S_IFDIR | 0555; return 0; }
    errno = ENOENT; return -1;
}

static JNIEnv *g_env;
static jobject g_sink;
static jmethodID g_audio;
static int g_stop;

static int on_audio(short *wav, int samples, espeak_EVENT *ev) {
    if (g_stop) return 1;
    int from = -1, chars = 0;
    for (; ev && ev->type != espeakEVENT_LIST_TERMINATED; ev++) if (ev->type == espeakEVENT_WORD && from < 0) { from = ev->text_position; chars = ev->length; }
    if ((!wav || samples <= 0) && from < 0) return 0;
    jshortArray a = (*g_env)->NewShortArray(g_env, wav && samples > 0 ? samples : 0);
    if (!a) { (*g_env)->ExceptionClear(g_env); return 1; }
    if (wav && samples > 0) (*g_env)->SetShortArrayRegion(g_env, a, 0, samples, wav);
    jboolean go = (*g_env)->CallBooleanMethod(g_env, g_sink, g_audio, a, from, chars);
    (*g_env)->DeleteLocalRef(g_env, a);
    if ((*g_env)->ExceptionCheck(g_env)) { (*g_env)->ExceptionClear(g_env); return 1; }
    return go ? 0 : 1;
}

#define F(name) Java_com_santiovox_quilproduction_runtime_NativeVoice_##name

/** Taxa de amostragem, ou um número negativo se os dados não servem. */
JNIEXPORT jint JNICALL F(init)(JNIEnv *env, jclass c, jobject assets) {
    (void) c; g_assets = AAssetManager_fromJava(env, (*env)->NewGlobalRef(env, assets));
    int rate = espeak_Initialize(AUDIO_OUTPUT_SYNCHRONOUS, 60, "/quil", espeakINITIALIZE_DONT_EXIT);
    if (rate > 0) espeak_SetSynthCallback(on_audio);
    return rate;
}

/** 0 = falou; 1 = voz desconhecida; 2 = falha. [utf8] termina em zero. */
JNIEXPORT jint JNICALL F(speak)(JNIEnv *env, jclass c, jbyteArray utf8, jstring voice, jint rate, jint pitch, jint range, jint volume, jint gap, jboolean ssml, jobject sink) {
    (void) c;
    const char *name = (*env)->GetStringUTFChars(env, voice, NULL);
    espeak_ERROR e = espeak_SetVoiceByName(name); // o arquivo da voz ("roa/pt-BR", com variante "+f2"); quem conhece os idiomas é o indice.txt
    (*env)->ReleaseStringUTFChars(env, voice, name);
    if (e != EE_OK) return 1;
    espeak_SetParameter(espeakRATE, rate, 0); espeak_SetParameter(espeakPITCH, pitch, 0); espeak_SetParameter(espeakRANGE, range, 0);
    espeak_SetParameter(espeakVOLUME, volume, 0); espeak_SetParameter(espeakWORDGAP, gap, 0);
    jsize n = (*env)->GetArrayLength(env, utf8); jbyte *b = (*env)->GetByteArrayElements(env, utf8, NULL);
    g_env = env; g_sink = sink; g_stop = 0; g_audio = (*env)->GetMethodID(env, (*env)->GetObjectClass(env, sink), "audio", "([SII)Z");
    e = g_audio ? espeak_Synth(b, (size_t) n, 0, POS_CHARACTER, 0, espeakCHARS_UTF8 | (ssml ? espeakSSML : 0), NULL, NULL) : EE_INTERNAL_ERROR;
    if (e == EE_OK) espeak_Synchronize();
    (*env)->ReleaseByteArrayElements(env, utf8, b, JNI_ABORT); g_sink = NULL;
    return e == EE_OK ? 0 : 2;
}

/** Fonemas (alfabeto IPA) de um texto curto na voz atual. */
JNIEXPORT jstring JNICALL F(phonemes)(JNIEnv *env, jclass c, jbyteArray utf8, jstring voice) {
    (void) c; const char *name = (*env)->GetStringUTFChars(env, voice, NULL); espeak_ERROR e = espeak_SetVoiceByName(name); (*env)->ReleaseStringUTFChars(env, voice, name);
    if (e != EE_OK) return NULL;
    jbyte *b = (*env)->GetByteArrayElements(env, utf8, NULL); const void *at = b; char *s = calloc(1, 32768); size_t n = 0;
    while (s && at) { const char *p = espeak_TextToPhonemes(&at, espeakCHARS_UTF8, 0x02); size_t k = p ? strlen(p) : 0; if (n + k + 2 >= 32768) break; if (k) { if (n) s[n++] = ' '; memcpy(s + n, p, k); n += k; s[n] = 0; } }
    (*env)->ReleaseByteArrayElements(env, utf8, b, JNI_ABORT);
    jstring out = s ? (*env)->NewStringUTF(env, s) : NULL; free(s); return out;
}
