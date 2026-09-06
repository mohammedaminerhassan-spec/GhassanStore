#include "GroqService.h"
#include <drogon/drogon.h>
#include <json/json.h>
#include <sstream>
#include <algorithm>

namespace services {

GroqService::GroqService(std::string apiKey) : apiKey_(std::move(apiKey)), http_(std::make_unique<::utils::HttpClient>()) {}

std::string GroqService::chat(const std::string& userMessage, const std::string& historyJson, const std::string& storeContext) {
    if (apiKey_.empty() || apiKey_=="YOUR_GROQ_API_KEY_HERE") return "مفتاح GROQ غير مكون.";
    std::string url = "https://api.groq.com/openai/v1/chat/completions";
    Json::Value req;
    req["model"]="llama-3.3-70b-versatile";
    req["max_tokens"]=1024;
    req["temperature"]=0.7;
    Json::Value msgs(Json::arrayValue);
    std::string sysCtx = storeContext;
    if (sysCtx.size() > 2000) sysCtx.resize(2000);
    Json::Value sys; sys["role"]="system"; sys["content"]="You are Ghassanstore AI assistant. Store context: " + sysCtx;
    msgs.append(sys);
    // history is json array of {role,content}. Bounded to prevent a client from
    // pushing an unbounded transcript into the prompt (RAM + cost + context limit).
    if (!historyJson.empty()) {
        Json::Value h; std::string errs; std::istringstream iss(historyJson);
        if (Json::parseFromStream(Json::CharReaderBuilder(), iss, &h, &errs) && h.isArray()) {
            const int total = static_cast<int>(h.size());
            const int keep = std::min(total, 12);
            for (int i = total - keep; i < total; ++i) {
                Json::Value m = h[i];
                std::string c = m.get("content","").asString();
                if (c.size() > 4000) c.resize(4000);
                m["content"] = c;
                msgs.append(std::move(m));
            }
        }
    }
    std::string usrMsg = userMessage;
    if (usrMsg.size() > 4000) usrMsg.resize(4000);
    Json::Value usr; usr["role"]="user"; usr["content"]=usrMsg;
    msgs.append(usr);
    req["messages"]=msgs;
    Json::StreamWriterBuilder wb; wb["indentation"]="";
    std::string body = Json::writeString(wb, req);
    auto resp = http_->postJson(url, body, apiKey_, true);
    // Root-cause fix: never surface provider status codes / parse internals
    // as chat replies — log them, show a generic message instead.
    if (resp.code != 200) {
        LOG_WARN << "Groq chat failed: HTTP " << resp.code;
        return "تعذر الاتصال بالمساعد الذكي الآن. حاول لاحقاً.";
    }
    Json::Value j; std::string errs; std::istringstream iss(resp.body);
    if (!Json::parseFromStream(Json::CharReaderBuilder(), iss, &j, &errs)) {
        LOG_WARN << "Groq chat: invalid provider response";
        return "تعذر الاتصال بالمساعد الذكي الآن. حاول لاحقاً.";
    }
    try { return j["choices"][0]["message"]["content"].asString(); }
    catch(...) { LOG_WARN << "Groq chat: empty choices"; return "تعذر الاتصال بالمساعد الذكي الآن. حاول لاحقاً."; }
}

} // namespace services
