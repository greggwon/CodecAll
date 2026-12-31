# CMake build of the vocals library, for platforms the Makefile does not
# reach: Windows (MSVC or MinGW) and Android (the NDK builds through CMake).
# It builds the same sources with the same switches as the Makefile:
#
#   cmake -B build-cmake [-DVOCALS_HR=ON] [-DVOCALS_FIXED=ON] [-DVOCALS_FAST=ON]
#   cmake --build build-cmake
#
# Another project can add_subdirectory() this directory and link `vocals`;
# the public headers (include/) come with it. examples/windows and
# examples/android do that. -DVOCALS_JNI=ON adds the Java binding's
# native library (java/README.md).

cmake_minimum_required(VERSION 3.16)
project(vocals VERSION 0.12.0 LANGUAGES C)

# AMBE+2-compatible half-rate frame (US 8,359,197, in force in the US until
# ~2028-05-20; see docs/PATENTS.md). Off by default, as in the Makefile.
option(VOCALS_HR "Build the AMBE+2-compatible half-rate modes (hr, hr72)" OFF)
option(VOCALS_FIXED "Integer synthesiser for CPUs without an FPU" OFF)
option(VOCALS_FAST "Faster encoder pitch search for small CPUs" OFF)
# The Java binding (java/): libvocals_jni for org.wonderly.vocals.Vocals,
# on Android, Linux, Windows or macOS.
option(VOCALS_JNI "Build the JNI library for the Java binding" OFF)

set(VOCALS_SOURCES
    src/fft.c src/analysis.c src/wav.c
    src/ambe2hr.c src/ambe2hr_tables.c src/tonedet.c src/fec.c src/fec_tables.c
    src/dstar.c src/dstar_tables.c src/dstar_enc_tables.c
    src/imbe.c src/imbe_tables.c src/gsm610.c src/codec.c src/ysf.c)
if(VOCALS_FIXED)
    list(APPEND VOCALS_SOURCES src/synthesis_fx.c src/costab_fx.c)
else()
    list(APPEND VOCALS_SOURCES src/synthesis.c)
endif()

add_library(vocals STATIC ${VOCALS_SOURCES})
target_include_directories(vocals
    PUBLIC  ${CMAKE_CURRENT_SOURCE_DIR}/include
    PRIVATE ${CMAKE_CURRENT_SOURCE_DIR}/src)
set_target_properties(vocals PROPERTIES C_STANDARD 99 C_STANDARD_REQUIRED ON
                                        POSITION_INDEPENDENT_CODE ON)
if(VOCALS_HR)
    target_compile_definitions(vocals PRIVATE VOC_ENABLE_AMBE2_HR)
endif()
if(VOCALS_FIXED)
    target_compile_definitions(vocals PRIVATE VOC_FIXED_SYNTH)
endif()
if(VOCALS_FAST)
    target_compile_definitions(vocals PRIVATE AN_GRID=1.012f AN_MAXCAND=6 AN_REFINE_IT=14)
endif()
if(MSVC)
    # M_PI and friends, and the plain C stdio calls without _s warnings.
    target_compile_definitions(vocals PRIVATE _USE_MATH_DEFINES _CRT_SECURE_NO_WARNINGS)
    target_compile_options(vocals PRIVATE /W3)
else()
    target_compile_definitions(vocals PRIVATE _DEFAULT_SOURCE)
    target_compile_options(vocals PRIVATE -Wall -Wextra -Wno-unused-parameter)
    find_library(VOCALS_LIBM m)
    if(VOCALS_LIBM)
        target_link_libraries(vocals PUBLIC ${VOCALS_LIBM})
    endif()
endif()

if(VOCALS_JNI)
    add_library(vocals_jni SHARED java/jni/vocals_jni.c)
    target_link_libraries(vocals_jni PRIVATE vocals)
    if(NOT ANDROID)
        # The NDK has jni.h in its sysroot; elsewhere it comes from the JDK.
        find_package(JNI REQUIRED)
        target_include_directories(vocals_jni PRIVATE ${JNI_INCLUDE_DIRS})
    endif()
endif()

if(CMAKE_SOURCE_DIR STREQUAL CMAKE_CURRENT_SOURCE_DIR)
    add_executable(example_minimal examples/minimal.c)
    target_link_libraries(example_minimal PRIVATE vocals)
    if(MSVC)
        target_compile_definitions(example_minimal PRIVATE _USE_MATH_DEFINES)
    endif()
endif()
