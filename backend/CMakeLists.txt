cmake_minimum_required(VERSION 3.16)
project(ghassanstore_backend CXX)

set(CMAKE_CXX_STANDARD 20)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
set(CMAKE_CXX_EXTENSIONS OFF)

# Smart pointers, no raw new/delete — enforce via clang-tidy later
add_compile_options(-Wall -Wextra -Wpedantic -O2)

find_package(Drogon CONFIG REQUIRED)
find_package(PkgConfig REQUIRED)
pkg_check_modules(JSONCPP REQUIRED jsoncpp)
pkg_check_modules(LIBCURL REQUIRED libcurl)
find_package(OpenSSL REQUIRED)
find_package(Threads REQUIRED)
# hiredis optional — if not found fallback to in-memory LRU (no RAM bloat)
find_library(HIREDIS_LIB hiredis)
if(HIREDIS_LIB)
    message(STATUS "hiredis found: ${HIREDIS_LIB} -> Redis L2 enabled")
    add_compile_definitions(HAVE_HIREDIS)
else()
    message(STATUS "hiredis not found -> using in-memory LRU only (lightweight)")
endif()

# PostgreSQL libpq for direct DB (also Drogon ORM uses it)
find_library(PQ_LIB pq)

file(GLOB_RECURSE SRC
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
    src/models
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
    $<$<BOOL:${HIREDIS_LIB}>:${HIREDIS_LIB}>
)

# Copy config
add_custom_command(TARGET ${PROJECT_NAME} POST_BUILD
    COMMAND ${CMAKE_COMMAND} -E copy_if_different
    ${CMAKE_SOURCE_DIR}/config.json $<TARGET_FILE_DIR:${PROJECT_NAME}>/config.json
)
