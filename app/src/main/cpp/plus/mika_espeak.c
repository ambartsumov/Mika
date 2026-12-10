// Mika Plus: JNI-обёртка espeak-ng «текст → фонемы IPA» в формате piper-phonemize.
// Возвращает строку: фонемы предложений через '\n'; после клауз — та же пунктуация, что ставит piper-phonemize
// (". ", "? ", "! ", ", ", ": ", "; "). Нормализацию NFD и вырезание (lang)-флагов делает Kotlin (EspeakPhonemizer).
#include <jni.h>
#include <stdlib.h>
#include <string.h>
#include <espeak-ng/speak_lib.h>
#include "translate.h"

static int initialized = 0;

JNIEXPORT jint JNICALL
Java_com_wangzan101_mika_plus_tts_EspeakPhonemizer_nativeInit(JNIEnv *env, jclass cls, jstring dataParent) {
    if (initialized) return 0;
    const char *path = (*env)->GetStringUTFChars(env, dataParent, NULL);
    int rate = espeak_Initialize(AUDIO_OUTPUT_SYNCHRONOUS, 0, path, 0);
    (*env)->ReleaseStringUTFChars(env, dataParent, path);
    if (rate <= 0) return -1;
    initialized = 1;
    return 0;
}

static void append(char **buf, size_t *len, size_t *cap, const char *s) {
    size_t n = strlen(s);
    if (*len + n + 1 > *cap) {
        while (*len + n + 1 > *cap) *cap *= 2;
        *buf = realloc(*buf, *cap);
    }
    memcpy(*buf + *len, s, n);
    *len += n;
    (*buf)[*len] = 0;
}

JNIEXPORT jstring JNICALL
Java_com_wangzan101_mika_plus_tts_EspeakPhonemizer_nativePhonemize(JNIEnv *env, jclass cls, jstring jvoice, jstring jtext) {
    if (!initialized) return NULL;
    const char *voice = (*env)->GetStringUTFChars(env, jvoice, NULL);
    int ok = espeak_SetVoiceByName(voice);
    (*env)->ReleaseStringUTFChars(env, jvoice, voice);
    if (ok != EE_OK) return NULL;

    const char *text = (*env)->GetStringUTFChars(env, jtext, NULL);
    char *copy = strdup(text);
    (*env)->ReleaseStringUTFChars(env, jtext, text);

    size_t cap = 256, len = 0;
    char *out = malloc(cap);
    out[0] = 0;
    const void *ptr = copy;
    int terminator = 0;
    while (ptr != NULL) {
        const char *ph = espeak_TextToPhonemesWithTerminator(&ptr, espeakCHARS_AUTO, 0x02, &terminator);
        if (ph) append(&out, &len, &cap, ph);
        int p = terminator & 0x000FFFFF;
        if (p == CLAUSE_PERIOD) append(&out, &len, &cap, ".");
        else if (p == CLAUSE_QUESTION) append(&out, &len, &cap, "?");
        else if (p == CLAUSE_EXCLAMATION) append(&out, &len, &cap, "!");
        else if (p == CLAUSE_COMMA) append(&out, &len, &cap, ", ");
        else if (p == CLAUSE_COLON) append(&out, &len, &cap, ": ");
        else if (p == CLAUSE_SEMICOLON) append(&out, &len, &cap, "; ");
        if ((terminator & CLAUSE_TYPE_SENTENCE) == CLAUSE_TYPE_SENTENCE) append(&out, &len, &cap, "\n");
    }
    free(copy);
    jstring result = (*env)->NewStringUTF(env, out);
    free(out);
    return result;
}
