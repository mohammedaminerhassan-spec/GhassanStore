#pragma once
#include <drogon/HttpController.h>

// Prometheus-format process metrics for internal scraping (Grafana/Prometheus).
// Served WITHOUT auth but firewalled: nginx exposes it on 127.0.0.1 only
// (see nginx.conf /metrics block) — never publish this path publicly.
// All values are lock-free snapshots; the handler never touches the DB
// (a scrape storm must not become a DB storm).
class MetricsController : public drogon::HttpController<MetricsController> {
public:
    METHOD_LIST_BEGIN
        ADD_METHOD_TO(MetricsController::metrics, "/metrics", drogon::Get);
    METHOD_LIST_END

    void metrics(const drogon::HttpRequestPtr&, std::function<void(const drogon::HttpResponsePtr&)>&&);
};
