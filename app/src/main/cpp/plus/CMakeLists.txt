# Mika Plus: фонемизатор espeak-ng для офлайн-голоса «Джарвис» (Piper/VITS в sherpa-onnx >= 2.0 ждёт готовые фонемы).
# Берём ту же ревизию rhasspy/espeak-ng, на которой обучались голоса Piper (как в piper-phonemize), и собираем только
# библиотеку текст → фонемы IPA: без звука, mbrola, klatt и асинхронности. Данные (espeak-ng-data) приходят с голосом.
cmake_minimum_required(VERSION 3.22)
project(mikaespeak C)

include(FetchContent)
# локально можно подложить уже распакованные исходники: MIKA_ESPEAK_SRC=<каталог> (в CI качаются по URL)
if(DEFINED ENV{MIKA_ESPEAK_SRC})
  set(FETCHCONTENT_SOURCE_DIR_ESPEAK $ENV{MIKA_ESPEAK_SRC})
endif()
FetchContent_Declare(espeak
  URL https://github.com/rhasspy/espeak-ng/archive/0f65aa301e0d6bae5e172cc74197d32a6182200f.zip
  URL_HASH SHA256=150fc955926a084a77ebe25c9e8287bde2e2a17bbf9b23a25c147b556837949f
)
FetchContent_GetProperties(espeak)
if(NOT espeak_POPULATED)
  FetchContent_Populate(espeak)
endif()
set(E ${espeak_SOURCE_DIR}/src)

set(HAVE_MKSTEMP 1)
set(USE_ASYNC 0)
set(USE_KLATT 0)
set(USE_LIBPCAUDIO 0)
set(USE_LIBSONIC 0)
set(USE_MBROLA 0)
set(USE_SPEECHPLAYER 0)
set(PROJECT_VERSION 1.52.0.1)
configure_file(${E}/libespeak-ng/config.h.in ${CMAKE_CURRENT_BINARY_DIR}/include/config.h)

add_library(ucd STATIC
  ${E}/ucd-tools/src/case.c ${E}/ucd-tools/src/categories.c ${E}/ucd-tools/src/ctype.c
  ${E}/ucd-tools/src/proplist.c ${E}/ucd-tools/src/scripts.c ${E}/ucd-tools/src/tostring.c)
target_include_directories(ucd PUBLIC ${E}/ucd-tools/src/include)

set(L ${E}/libespeak-ng)
add_library(espeak-ng STATIC
  ${L}/common.c ${L}/mnemonics.c ${L}/error.c ${L}/ieee80.c ${L}/compiledata.c ${L}/compiledict.c
  ${L}/dictionary.c ${L}/encoding.c ${L}/intonation.c ${L}/langopts.c ${L}/numbers.c ${L}/phoneme.c
  ${L}/phonemelist.c ${L}/readclause.c ${L}/setlengths.c ${L}/soundicon.c ${L}/spect.c ${L}/ssml.c
  ${L}/synthdata.c ${L}/synthesize.c ${L}/tr_languages.c ${L}/translate.c ${L}/translateword.c
  ${L}/voices.c ${L}/wavegen.c ${L}/speech.c ${L}/espeak_api.c)
target_include_directories(espeak-ng PUBLIC ${E}/include ${E}/include/compat ${L} PRIVATE ${CMAKE_CURRENT_BINARY_DIR}/include)
target_compile_definitions(espeak-ng PUBLIC LIBESPEAK_NG_EXPORT=1)
target_compile_options(espeak-ng PRIVATE -fPIC -fno-exceptions -fwrapv -w)
target_link_libraries(espeak-ng PRIVATE ucd m)

add_library(mikaespeak SHARED mika_espeak.c)
target_include_directories(mikaespeak PRIVATE ${CMAKE_CURRENT_BINARY_DIR}/include)
target_link_libraries(mikaespeak PRIVATE espeak-ng ucd log m)
target_link_options(mikaespeak PRIVATE "-Wl,-z,max-page-size=16384")
