#pragma once

#include <drogon/orm/DbClient.h>
#include <memory>

// Global DB client created in main.cc from DATABASE_URL.
// Controllers must use this instead of app().getDbClient(), which is
// unreliable before run() and depends on config-defined client creation.
extern std::shared_ptr<drogon::orm::DbClient> g_db;
