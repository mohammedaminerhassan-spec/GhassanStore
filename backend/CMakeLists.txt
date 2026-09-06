cmake_minimum_required(VERSION 3.16)
project(ghassanstore_backend CXX)

set(CMAKE_CXX_STANDARD 20)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
set(CMAKE_CXX_EXTENSIONS OFF)

# Build profiles are deliberately separated. Debug builds keep assertions and
# easy symbols; RelWithDebInfo is intended for production-like profiling; Release
# enables stronger optimization. We do not make unverified claims about RAM or
# latency from compiler flags alone — those numbers must come from benchmarks.
if(NOT CMAKE_BUILD_TYPE)
    set(CMAKE_BUILD_TYPE RelWithDebInfo CACHE STRING "Build type" FORCE)
endif()
set_property(CACHE CMAKE_BUILD_TYPE PROPERTY STRINGS Debug RelWithDebInfo Release ASAN UBSAN)

add_compile_options(-Wall -Wextra -Wpedantic -ffunction-sections -fdata-sections)
add_link_options(-Wl,--gc-sections -Wl,--as-needed)

if(CMAKE_BUILD_TYPE STREQUAL "Debug")
    add_compile_options(-O0 -g -Wconversion -Wshadow -Wnull-dereference -Wformat=2)
elseif(CMAKE_BUILD_TYPE STREQUAL "RelWithDebInfo")
    add_compile_options(-O2 -g -fno-omit-frame-pointer)
    add_link_options(-g)
elseif(CMAKE_BUILD_TYPE STREQUAL "Release")
    add_compile_options(-O3 -DNDEBUG)
    add_link_options(-flto)
    set(CMAKE_INTERPROCEDURAL_OPTIMIZATION ON)
    add_compile_definitions(NDEBUG)
elseif(CMAKE_BUILD_TYPE STREQUAL "ASAN")
    # P1.115: ASAN+UBSAN for stress tests (not for prod): -fsanitize=address,undefined
    add_compile_options(-O1 -g -fno-omit-frame-pointer -fsanitize=address,undefined -fno-sanitize-recover=all)
    add_link_options(-fsanitize=address,undefined -g)
    add_compile_definitions(ASAN_BUILD)
elseif(CMAKE_BUILD_TYPE STREQUAL "UBSAN")
    add_compile_options(-O1 -g -fsanitize=undefined -fno-sanitize-recover=all)
    add_link_options(-fsanitize=undefined -g)
endif()

# Memory allocators are mutually exclusive. The default remains the system
# allocator until a benchmark proves that mimalloc is better for this workload.
option(USE_MIMALLOC "Use mimalloc instead of the system allocator" OFF)
if(USE_MIMALLOC)
    find_library(MIMALLOC_LIB mimalloc REQUIRED)
    message(STATUS "mimalloc enabled explicitly: ${MIMALLOC_LIB}")
    add_compile_definitions(USE_MIMALLOC)
endif()

find_package(Drogon CONFIG REQUIRED)
find_package(PkgConfig REQUIRED)
pkg_check_modules(JSONCPP REQUIRED jsoncpp)
pkg_check_modules(LIBCURL REQUIRED libcurl)
find_package(OpenSSL REQUIRED)
find_package(Threads REQUIRED)

# hiredis remains optional. When Redis is unavailable the application can keep
# working through its L1 cache / direct database path according to cache policy.
find_library(HIREDIS_LIB hiredis)
if(HIREDIS_LIB)
    message(STATUS "hiredis found: ${HIREDIS_LIB} -> Redis L2 enabled")
    add_compile_definitions(HAVE_HIREDIS)
else()
    message(STATUS "hiredis not found -> Redis L2 disabled")
endif()

find_library(PQ_LIB pq)

file(GLOB_RECURSE SRC CONFIGURE_DEPENDS
    src/*.cc
    src/controllers/*.cc
    src/services/*.cc
    src/utils/*.cc
)

add_executable(${PROJECT_NAME} ${SRC})

target_include_directories(${PROJECT_NAME} PRIVATE
    src
    src/controllers
    src/services
    src/utils
    ${JSONCPP_INCLUDE_DIRS}
    ${LIBCURL_INCLUDE_DIRS}
)

target_link_libraries(${PROJECT_NAME} PRIVATE
    Drogon::Drogon
    ${JSONCPP_LIBRARIES}
    ${LIBCURL_LIBRARIES}
    OpenSSL::SSL OpenSSL::Crypto
    ${PQ_LIB}
    Threads::Threads
    uuid
)

if(HIREDIS_LIB)
    target_link_libraries(${PROJECT_NAME} PRIVATE ${HIREDIS_LIB})
endif()

if(USE_MIMALLOC)
    target_link_libraries(${PROJECT_NAME} PRIVATE ${MIMALLOC_LIB})
endif()

add_custom_command(TARGET ${PROJECT_NAME} POST_BUILD
    COMMAND ${CMAKE_COMMAND} -E copy_if_different
    ${CMAKE_SOURCE_DIR}/config.json $<TARGET_FILE_DIR:${PROJECT_NAME}>/config.json
)
