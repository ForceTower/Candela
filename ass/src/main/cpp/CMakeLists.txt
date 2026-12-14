# libass for Candela: FreeType, FriBidi, HarfBuzz and libass, built from the sources that
# scripts/fetch-libass.sh puts in third_party/, linked into libcandelaass.so with the JNI glue.
cmake_minimum_required(VERSION 3.22)
project(candela_ass C CXX)

set(TP ${CMAKE_CURRENT_SOURCE_DIR}/third_party)
set(CMAKE_POSITION_INDEPENDENT_CODE ON)
set(BUILD_SHARED_LIBS OFF CACHE BOOL "" FORCE)

# FreeType: its own CMake build; only what libass needs (TrueType / OpenType / CFF), internal zlib.
set(FT_DISABLE_ZLIB ON CACHE BOOL "" FORCE)
set(FT_DISABLE_BZIP2 ON CACHE BOOL "" FORCE)
set(FT_DISABLE_PNG ON CACHE BOOL "" FORCE)
set(FT_DISABLE_HARFBUZZ ON CACHE BOOL "" FORCE)
set(FT_DISABLE_BROTLI ON CACHE BOOL "" FORCE)
add_subdirectory(${TP}/freetype freetype EXCLUDE_FROM_ALL)

# HarfBuzz: the single-file amalgamation, with FreeType support.
add_library(harfbuzz STATIC ${TP}/harfbuzz/src/harfbuzz.cc)
target_include_directories(harfbuzz PUBLIC ${TP}/harfbuzz/src)
target_compile_definitions(harfbuzz PRIVATE HAVE_FREETYPE=1 HAVE_PTHREAD=1)
target_compile_options(harfbuzz PRIVATE -fno-exceptions -fno-rtti -fvisibility=hidden -Wno-everything)
target_link_libraries(harfbuzz PRIVATE freetype)

# FriBidi: the library sources (their Unicode tables come pre-generated in the release).
file(GLOB FRIBIDI_SOURCES ${TP}/fribidi/lib/*.c)
add_library(fribidi STATIC ${FRIBIDI_SOURCES})
target_include_directories(fribidi PUBLIC ${CMAKE_CURRENT_SOURCE_DIR}/config ${TP}/fribidi/lib)
target_compile_definitions(fribidi PRIVATE HAVE_STDLIB_H=1 HAVE_STRING_H=1 HAVE_MEMORY_H=1 HAVE_STRINGIZE=1 FRIBIDI_LIB_STATIC)
target_compile_options(fribidi PRIVATE -fvisibility=hidden -Wno-everything)

# libass: portable C sources (the c/ fallbacks instead of assembly), no system font provider.
set(ASS ${TP}/libass/libass)
add_library(ass STATIC
    ${ASS}/ass.c ${ASS}/ass_bitmap.c ${ASS}/ass_bitmap_engine.c ${ASS}/ass_blur.c ${ASS}/ass_cache.c
    ${ASS}/ass_drawing.c ${ASS}/ass_filesystem.c ${ASS}/ass_font.c ${ASS}/ass_fontselect.c
    ${ASS}/ass_library.c ${ASS}/ass_outline.c ${ASS}/ass_parse.c ${ASS}/ass_rasterizer.c
    ${ASS}/ass_render.c ${ASS}/ass_render_api.c ${ASS}/ass_shaper.c ${ASS}/ass_string.c
    ${ASS}/ass_strtod.c ${ASS}/ass_utils.c
    ${ASS}/c/c_be_blur.c ${ASS}/c/c_blend_bitmaps.c ${ASS}/c/c_blur.c ${ASS}/c/c_rasterizer.c)
target_include_directories(ass PUBLIC ${ASS} PRIVATE ${CMAKE_CURRENT_SOURCE_DIR}/config ${TP}/libass)
target_compile_definitions(ass PRIVATE FRIBIDI_LIB_STATIC)
target_compile_options(ass PRIVATE -fvisibility=hidden -Wno-everything)
target_link_libraries(ass PUBLIC harfbuzz fribidi freetype m)

# JNI glue.
add_library(candelaass SHARED ass_jni.c)
target_link_libraries(candelaass PRIVATE ass jnigraphics log)
target_link_options(candelaass PRIVATE -Wl,--gc-sections -Wl,--exclude-libs,ALL)
