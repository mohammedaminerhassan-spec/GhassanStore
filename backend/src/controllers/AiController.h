#pragma once
#include <drogon/HttpController.h>

class AiController : public drogon::HttpController<AiController> {
public:
    METHOD_LIST_BEGIN
        ADD_METHOD_TO(AiController::productAnalyze, "/api/v1/ai/products/analyze", drogon::Post);
        ADD_METHOD_TO(AiController::productScore, "/api/v1/ai/product/{id}/score", drogon::Get);
        ADD_METHOD_TO(AiController::rankedFeed, "/api/v1/ai/feed/ranked", drogon::Post);
        ADD_METHOD_TO(AiController::rankingSignal, "/api/v1/ai/feed/signal", drogon::Post);
        ADD_METHOD_TO(AiController::search, "/api/v1/ai/search", drogon::Post);
        ADD_METHOD_TO(AiController::autocomplete, "/api/v1/ai/search/autocomplete", drogon::Get);
        ADD_METHOD_TO(AiController::trending, "/api/v1/ai/search/trending", drogon::Get);
        ADD_METHOD_TO(AiController::recommendations, "/api/v1/ai/recommendations", drogon::Post);
        ADD_METHOD_TO(AiController::visionAnalyze, "/api/v1/ai/vision/analyze", drogon::Post);
        ADD_METHOD_TO(AiController::analyticsReport, "/api/v1/ai/analytics/report", drogon::Get);
        ADD_METHOD_TO(AiController::analyticsTrack, "/api/v1/ai/analytics/track", drogon::Post);
        ADD_METHOD_TO(AiController::priceRange, "/api/v1/ai/products/price-range", drogon::Post);
        ADD_METHOD_TO(AiController::salesCoachChat, "/api/v1/ai/salescoach/chat", drogon::Post);
    METHOD_LIST_END

    void productAnalyze(const drogon::HttpRequestPtr&, std::function<void(const drogon::HttpResponsePtr&)>&&);
    void productScore(const drogon::HttpRequestPtr&, std::function<void(const drogon::HttpResponsePtr&)>&&, std::string id);
    void rankedFeed(const drogon::HttpRequestPtr&, std::function<void(const drogon::HttpResponsePtr&)>&&);
    void rankingSignal(const drogon::HttpRequestPtr&, std::function<void(const drogon::HttpResponsePtr&)>&&);
    void search(const drogon::HttpRequestPtr&, std::function<void(const drogon::HttpResponsePtr&)>&&);
    void autocomplete(const drogon::HttpRequestPtr&, std::function<void(const drogon::HttpResponsePtr&)>&&);
    void trending(const drogon::HttpRequestPtr&, std::function<void(const drogon::HttpResponsePtr&)>&&);
    void recommendations(const drogon::HttpRequestPtr&, std::function<void(const drogon::HttpResponsePtr&)>&&);
    void visionAnalyze(const drogon::HttpRequestPtr&, std::function<void(const drogon::HttpResponsePtr&)>&&);
    void analyticsReport(const drogon::HttpRequestPtr&, std::function<void(const drogon::HttpResponsePtr&)>&&);
    void analyticsTrack(const drogon::HttpRequestPtr&, std::function<void(const drogon::HttpResponsePtr&)>&&);
    void priceRange(const drogon::HttpRequestPtr&, std::function<void(const drogon::HttpResponsePtr&)>&&);
    void salesCoachChat(const drogon::HttpRequestPtr&, std::function<void(const drogon::HttpResponsePtr&)>&&);
};
