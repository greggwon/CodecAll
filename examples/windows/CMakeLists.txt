# Windows example: builds the vocals library from the repository root and
# links vocals_win.exe against it. See README.md here.
cmake_minimum_required(VERSION 3.16)
project(vocals_win LANGUAGES C)

add_subdirectory(${CMAKE_CURRENT_SOURCE_DIR}/../.. vocals)

add_executable(vocals_win vocals_win.c)
target_link_libraries(vocals_win PRIVATE vocals winmm)
if(MSVC)
    target_compile_definitions(vocals_win PRIVATE _CRT_SECURE_NO_WARNINGS)
endif()
