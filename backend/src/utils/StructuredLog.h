#pragma once
#include <string>
#include <sstream>
#include <iomanip>
#include <chrono>
#include <thread>
#include <atomic>
#include <cstdarg>
#include <cstdio>
#include <ctime>
#include <trantor/utils/Logger.h>
#include <drogon/HttpRequest.h>
namespace utils {
class StructuredLogger {
public:
    enum class Level { Trace, Debug, Info, Warn, Error, Fatal };
    struct Context {
        std::string correlationId;
        std::string userId;
        std::string requestId;
        std::string endpoint;
        std::string method;
        long long durationMs = -1;
    };
    static void log(Level level, const Context& ctx, const char* file, int line, const char* format, ...) {
        char buffer[4096];
        va_list args;
        va_start(args, format);
        vsnprintf(buffer, sizeof(buffer), format, args);
        va_end(args);
        std::ostringstream oss;
        auto now = std::chrono::system_clock::now();
        auto time_t = std::chrono::system_clock::to_time_t(now);
        auto ms = std::chrono::duration_cast<std::chrono::milliseconds>(now.time_since_epoch()).count() % 1000;
        char timebuf[32];
        std::tm tmBuf{};
#ifdef _WIN32
        localtime_s(&tmBuf, &time_t);
#else
        localtime_r(&time_t, &tmBuf);
#endif
        std::strftime(timebuf, sizeof(timebuf), "%Y-%m-%d %H:%M:%S", &tmBuf);
        oss << timebuf << '.' << std::setw(3) << std::setfill('0') << ms;
        oss << " [";
        switch (level) {
            case Level::Trace: oss << "TRC"; break;
            case Level::Debug: oss << "DBG"; break;
            case Level::Info:  oss << "INF"; break;
            case Level::Warn:  oss << "WRN"; break;
            case Level::Error: oss << "ERR"; break;
            case Level::Fatal: oss << "FTL"; break;
        }
        oss << "] ";
        if (!ctx.correlationId.empty()) oss << "corr=" << ctx.correlationId << " ";
        if (!ctx.requestId.empty()) oss << "req=" << ctx.requestId << " ";
        if (!ctx.userId.empty()) oss << "uid=" << ctx.userId << " ";
        if (!ctx.endpoint.empty()) oss << "ep=" << ctx.endpoint << " ";
        if (!ctx.method.empty()) oss << "m=" << ctx.method << " ";
        if (ctx.durationMs >= 0) oss << "dur=" << ctx.durationMs << "ms ";
        oss << buffer;
        std::string msg = oss.str();
        switch (level) {
            case Level::Trace: LOG_TRACE << msg; break;
            case Level::Debug: LOG_DEBUG << msg; break;
            case Level::Info:  LOG_INFO  << msg; break;
            case Level::Warn:  LOG_WARN  << msg; break;
            case Level::Error: LOG_ERROR << msg; break;
            case Level::Fatal: LOG_FATAL << msg; break;
        }
    }
    static Context extractFromRequest(const drogon::HttpRequestPtr& req) {
        Context ctx;
        ctx.correlationId = req->getHeader("X-Correlation-ID");
        if (ctx.correlationId.empty()) ctx.correlationId = req->getHeader("X-Request-ID");
        if (ctx.correlationId.empty() || ctx.correlationId.size() > 128) {
            static std::atomic<unsigned long long> seq{0};
            auto us = std::chrono::duration_cast<std::chrono::microseconds>(
                std::chrono::system_clock::now().time_since_epoch()).count();
            char buf[40];
            snprintf(buf, sizeof(buf), "%llx%08llx",
                     static_cast<unsigned long long>(us),
                     static_cast<unsigned long long>(seq.fetch_add(1) & 0xffffffffULL));
            ctx.correlationId = buf;
        }
        ctx.requestId = ctx.correlationId;
        ctx.endpoint = req->getPath();
        ctx.method = req->getMethodString();
        const std::string auth = req->getHeader("Authorization");
        if (auth.rfind("Bearer ", 0) == 0) {
            // Could extract userId from JWT here if needed
        }
        return ctx;
    }
};
#define SLOG_TRACE(ctx, ...) ::utils::StructuredLogger::log(::utils::StructuredLogger::Level::Trace, ctx, __FILE__, __LINE__, __VA_ARGS__)
#define SLOG_DEBUG(ctx, ...) ::utils::StructuredLogger::log(::utils::StructuredLogger::Level::Debug, ctx, __FILE__, __LINE__, __VA_ARGS__)
#define SLOG_INFO(ctx, ...)  ::utils::StructuredLogger::log(::utils::StructuredLogger::Level::Info, ctx, __FILE__, __LINE__, __VA_ARGS__)
#define SLOG_WARN(ctx, ...)  ::utils::StructuredLogger::log(::utils::StructuredLogger::Level::Warn, ctx, __FILE__, __LINE__, __VA_ARGS__)
#define SLOG_ERROR(ctx, ...) ::utils::StructuredLogger::log(::utils::StructuredLogger::Level::Error, ctx, __FILE__, __LINE__, __VA_ARGS__)
#define SLOG_FATAL(ctx, ...) ::utils::StructuredLogger::log(::utils::StructuredLogger::Level::Fatal, ctx, __FILE__, __LINE__, __VA_ARGS__)
} // namespace utils