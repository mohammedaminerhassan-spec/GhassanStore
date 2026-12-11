# 3.18 is required for find_library(... REQUIRED) used below for simdjson.
cmake_minimum_required(VERSION 3.18)
project(ghassanstore_backend CXX)
set(CMAKE_CXX_STANDARD 20)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
set(CMAKE_CXX_EXTENSIONS OFF)
set(CMAKE_EXPORT_COMPILE_COMMANDS ON)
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
    if(CMAKE_SYSTEM_PROCESSOR MATCHES "aarch64|arm64")
        add_compile_options(-mcpu=neoverse-n1+crypto -march=armv8.2-a+crypto)
    endif()
elseif(CMAKE_BUILD_TYPE STREQUAL "ASAN")
    add_compile_options(-O1 -g -fno-omit-frame-pointer -fsanitize=address,undefined -fno-sanitize-recover=all)
    add_link_options(-fsanitize=address,undefined -g)
    add_compile_definitions(ASAN_BUILD)
elseif(CMAKE_BUILD_TYPE STREQUAL "UBSAN")
    add_compile_options(-O1 -g -fsanitize=undefined -fno-sanitize-recover=all)
    add_link_options(-fsanitize=undefined -g)
endif()
option(USE_MIMALLOC "Use mimalloc instead of the system allocator" OFF)
if(USE_MIMALLOC)
    find_library(MIMALLOC_LIB mimalloc REQUIRED)
    message(STATUS "mimalloc enabled explicitly: ${MIMALLOC_LIB}")
    add_compile_definitions(USE_MIMALLOC)
endif()
find_package(Drogon CONFIG REQUIRED)
find_package(PkgConfig REQUIRED)
pkg_check_modules(FMT REQUIRED fmt)
# HttpClient uses the libcurl easy API directly (streaming byte caps during
# transfer); libcurl4-openssl-dev is installed in the Dockerfile builder.
pkg_check_modules(CURL REQUIRED libcurl)
find_package(OpenSSL REQUIRED)
find_package(Threads REQUIRED)
find_library(ARGON2_LIB argon2)
if(ARGON2_LIB)
    message(STATUS "argon2 found: ${ARGON2_LIB} -> Argon2id password hashing enabled")
    add_compile_definitions(HAVE_ARGON2)
else()
    message(STATUS "argon2 not found -> falling back to PBKDF2 only")
endif()
find_library(HIREDIS_LIB hiredis)
find_library(REDIS_PLUS_PLUS_LIB redis++)
if(HIREDIS_LIB AND REDIS_PLUS_PLUS_LIB)
    message(STATUS "hiredis and redis++ found: -> Redis L2 enabled")
    add_compile_definitions(HAVE_HIREDIS)
else()
    message(WARNING "hiredis/redis++ not found -> Redis L2 DISABLED (in-process fallbacks only; production Docker builds install both)")
endif()
find_library(XXHASH_LIB xxhash)
if(XXHASH_LIB)
    message(STATUS "xxhash found: ${XXHASH_LIB} -> fast shard hashing enabled")
else()
    message(STATUS "xxhash not found -> falling back to std::hash (no functional impact)")
endif()
find_library(SIMDJSON_LIB simdjson REQUIRED)
find_path(SIMDJSON_INCLUDE_DIR simdjson.h REQUIRED)
# simdjson is now the request parser (utils/JsonIn.h), so it is a hard
# dependency rather than an optional accelerator.
add_compile_definitions(GS_HAVE_SIMDJSON)
message(STATUS "simdjson: ${SIMDJSON_LIB} -> request JSON parsing")
find_library(PQ_LIB pq REQUIRED)
find_library(UUID_LIB uuid REQUIRED)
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
    ${SIMDJSON_INCLUDE_DIR}
)
target_link_libraries(${PROJECT_NAME} PRIVATE
    Drogon::Drogon
    ${FMT_LIBRARIES}
    ${CURL_LIBRARIES}
    OpenSSL::SSL OpenSSL::Crypto
    ${PQ_LIB}
    ${SIMDJSON_LIB}
    Threads::Threads
    ${UUID_LIB}
)
if(ARGON2_LIB)
    target_link_libraries(${PROJECT_NAME} PRIVATE ${ARGON2_LIB})
endif()
if(HIREDIS_LIB AND REDIS_PLUS_PLUS_LIB)
    target_link_libraries(${PROJECT_NAME} PRIVATE ${REDIS_PLUS_PLUS_LIB} ${HIREDIS_LIB})
endif()
if(XXHASH_LIB)
    target_link_libraries(${PROJECT_NAME} PRIVATE ${XXHASH_LIB})
endif()
if(USE_MIMALLOC)
    target_link_libraries(${PROJECT_NAME} PRIVATE ${MIMALLOC_LIB})
endif()
if(EXISTS ${CMAKE_SOURCE_DIR}/config.json)
    set(CONFIG_JSON_SRC ${CMAKE_SOURCE_DIR}/config.json)
else()
    set(CONFIG_JSON_SRC ${CMAKE_SOURCE_DIR}/config.json.template)
endif()
add_custom_command(TARGET ${PROJECT_NAME} POST_BUILD
    COMMAND ${CMAKE_COMMAND} -E copy_if_different
    ${CONFIG_JSON_SRC} $<TARGET_FILE_DIR:${PROJECT_NAME}>/config.json
)
# NOTE: compile_commands.json is intentionally NOT copied into the source
# tree (read-only checkouts / containers must build cleanly).

# Utility unit tests are opt-in so normal production builds stay lean.
# Skipped automatically when the test source is not part of the checkout.
option(GS_BUILD_TESTS "Build backend unit tests" OFF)
if(GS_BUILD_TESTS AND NOT EXISTS ${CMAKE_SOURCE_DIR}/tests/BackendUnitTests.cc)
    message(WARNING "GS_BUILD_TESTS=ON but tests/BackendUnitTests.cc is missing; skipping unit tests")
endif()
if(GS_BUILD_TESTS AND EXISTS ${CMAKE_SOURCE_DIR}/tests/BackendUnitTests.cc)
    enable_testing()
    add_executable(ghassanstore_backend_unit_tests
        tests/BackendUnitTests.cc
        src/utils/JsonIn.cc
        src/utils/JwtUtil.cc
        src/services/PasswordService.cc
    )
    target_include_directories(ghassanstore_backend_unit_tests PRIVATE
        src
        src/controllers
        src/services
        src/utils
    )
    target_link_libraries(ghassanstore_backend_unit_tests PRIVATE
        Drogon::Drogon
        OpenSSL::SSL OpenSSL::Crypto
        ${SIMDJSON_LIB}
        Threads::Threads
    )
    if(ARGON2_LIB)
        target_link_libraries(ghassanstore_backend_unit_tests PRIVATE ${ARGON2_LIB})
    endif()
    add_test(NAME backend_unit_tests COMMAND ghassanstore_backend_unit_tests)
    set_tests_properties(backend_unit_tests PROPERTIES
        ENVIRONMENT "PBKDF2_ITERATIONS=100000"
    )
endif()
