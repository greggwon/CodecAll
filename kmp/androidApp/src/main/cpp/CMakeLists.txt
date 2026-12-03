# The vocals library and its JNI bridge (java/jni) from the repository
# root; the shared code loads libvocals_jni.so through org.wonderly.vocals.Vocals.
cmake_minimum_required(VERSION 3.16)
project(codecall_android LANGUAGES C)

set(VOCALS_JNI ON CACHE BOOL "" FORCE)
add_subdirectory(${CMAKE_CURRENT_SOURCE_DIR}/../../../../.. vocals)
