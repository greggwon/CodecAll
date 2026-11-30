/*
 * jni_md.h - the machine-dependent JNI types for Windows, for building
 * vocals_jni.dll with MinGW on a machine whose JDK has no include/win32
 * (tools/jni_cross.sh). The JNI ABI on Windows: exported functions are
 * __declspec(dllexport), calls are __stdcall (ignored on x86-64), jint is
 * 32 bits, jlong 64.
 */
#ifndef VOCALS_JNI_MD_H
#define VOCALS_JNI_MD_H

#define JNIEXPORT __declspec(dllexport)
#define JNIIMPORT __declspec(dllimport)
#define JNICALL __stdcall

typedef long jint;
typedef __int64 jlong;
typedef signed char jbyte;

#endif
