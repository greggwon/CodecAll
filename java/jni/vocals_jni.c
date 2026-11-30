/*
 * vocals_jni.c - JNI bridge from org.wonderly.vocals.Vocals (java/src) to the
 * vocals C API (voc_codec.h). Encoders and decoders are passed to Java as
 * long handles; PCM is short[] (8 kHz mono), bits are byte[] with one bit
 * per byte, as in the C API.
 */
#include <jni.h>
#include <voc_codec.h>

#include <stdint.h>

#define JNI_FN(name) Java_org_wonderly_vocals_Vocals_##name

/* The modes this build has (voc_enc_new does not return NULL). */
JNIEXPORT jintArray JNICALL JNI_FN(modes)(JNIEnv *env, jclass cls)
{
    jint built[VOC_MODE_COUNT];
    jsize n = 0;
    jintArray out;
    int m;

    for (m = 0; m < VOC_MODE_COUNT; m++) {
        voc_enc *e = voc_enc_new((voc_mode)m);
        if (e) {
            built[n++] = m;
            voc_enc_free(e);
        }
    }
    out = (*env)->NewIntArray(env, n);
    if (out)
        (*env)->SetIntArrayRegion(env, out, 0, n, built);
    return out;
}

JNIEXPORT jstring JNICALL JNI_FN(modeName)(JNIEnv *env, jclass cls, jint mode)
{
    return (*env)->NewStringUTF(env, voc_mode_name((voc_mode)mode));
}

JNIEXPORT jlong JNICALL JNI_FN(encNew)(JNIEnv *env, jclass cls, jint mode)
{
    return (jlong)(intptr_t)voc_enc_new((voc_mode)mode);
}

JNIEXPORT jlong JNICALL JNI_FN(decNew)(JNIEnv *env, jclass cls, jint mode)
{
    return (jlong)(intptr_t)voc_dec_new((voc_mode)mode);
}

JNIEXPORT void JNICALL JNI_FN(encFree)(JNIEnv *env, jclass cls, jlong e)
{
    voc_enc_free((voc_enc *)(intptr_t)e);
}

JNIEXPORT void JNICALL JNI_FN(decFree)(JNIEnv *env, jclass cls, jlong d)
{
    voc_dec_free((voc_dec *)(intptr_t)d);
}

JNIEXPORT void JNICALL JNI_FN(link)(JNIEnv *env, jclass cls, jlong e, jlong d)
{
    voc_codec_link((voc_enc *)(intptr_t)e, (voc_dec *)(intptr_t)d);
}

JNIEXPORT jint JNICALL JNI_FN(encFrameSamples)(JNIEnv *env, jclass cls, jlong e)
{
    return voc_enc_frame_samples((const voc_enc *)(intptr_t)e);
}

JNIEXPORT jint JNICALL JNI_FN(encFrameBits)(JNIEnv *env, jclass cls, jlong e)
{
    return voc_enc_frame_bits((const voc_enc *)(intptr_t)e);
}

JNIEXPORT jint JNICALL JNI_FN(decFrameSamples)(JNIEnv *env, jclass cls, jlong d)
{
    return voc_dec_frame_samples((const voc_dec *)(intptr_t)d);
}

JNIEXPORT jint JNICALL JNI_FN(decFrameBits)(JNIEnv *env, jclass cls, jlong d)
{
    return voc_dec_frame_bits((const voc_dec *)(intptr_t)d);
}

/* pcm: frame samples from offset; bits: frame bits (one per byte). */
JNIEXPORT void JNICALL JNI_FN(encode)(JNIEnv *env, jclass cls, jlong e, jshortArray pcm, jint offset,
                                      jbyteArray bits)
{
    jshort *p = (*env)->GetShortArrayElements(env, pcm, NULL);
    jbyte *b = (*env)->GetByteArrayElements(env, bits, NULL);

    voc_encode((voc_enc *)(intptr_t)e, (const int16_t *)p + offset, (uint8_t *)b);
    (*env)->ReleaseByteArrayElements(env, bits, b, 0);
    (*env)->ReleaseShortArrayElements(env, pcm, p, JNI_ABORT);
}

/* Returns bit errors corrected, or -1 if the frame was concealed. */
JNIEXPORT jint JNICALL JNI_FN(decode)(JNIEnv *env, jclass cls, jlong d, jbyteArray bits, jshortArray pcm,
                                      jint offset)
{
    jbyte *b = (*env)->GetByteArrayElements(env, bits, NULL);
    jshort *p = (*env)->GetShortArrayElements(env, pcm, NULL);
    int r = voc_decode((voc_dec *)(intptr_t)d, (const uint8_t *)b, (int16_t *)p + offset);

    (*env)->ReleaseShortArrayElements(env, pcm, p, 0);
    (*env)->ReleaseByteArrayElements(env, bits, b, JNI_ABORT);
    return r;
}

JNIEXPORT void JNICALL JNI_FN(erasure)(JNIEnv *env, jclass cls, jlong d, jshortArray pcm, jint offset)
{
    jshort *p = (*env)->GetShortArrayElements(env, pcm, NULL);

    voc_decode_erasure((voc_dec *)(intptr_t)d, (int16_t *)p + offset);
    (*env)->ReleaseShortArrayElements(env, pcm, p, 0);
}
