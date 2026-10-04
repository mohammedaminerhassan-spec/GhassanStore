#include "GroqService.h"
#include "../utils/CircuitBreaker.h"
#include <drogon/drogon.h>
#include <json/json.h>
#include <sstream>
#include <algorithm>
#include <chrono>

namespace services {

GroqService::GroqService(std::string apiKey) : apiKey_(std::move(apiKey)), http_(std::make_unique<::utils::HttpClient>()) {}

std::string GroqService::chat(const std::string& userMessage, const std::string& historyJson, const std::string& storeContext) {
    if (apiKey_.empty() || apiKey_=="YOUR_GROQ_API_KEY_HERE") return "مفتاح GROQ غير مكون.";

    static ::utils::CircuitBreaker groqBreaker(5, std::chrono::seconds(30));
    if (!groqBreaker.allow()) return "تعذر الاتصال بالمساعد الذكي الآن. حاول لاحقاً.";
    std::string url = "https://api.groq.com/openai/v1/chat/completions";
    Json::Value req;
    req["model"]="openai/gpt-oss-20b";
    req["max_tokens"]=1024;
    req["temperature"]=0.7;

    req["reasoning_effort"]="low";
    Json::Value msgs(Json::arrayValue);
    std::string sysCtx = storeContext;
    if (sysCtx.size() > 2000) sysCtx.resize(2000);

    const std::string identity =
        "You are Ghassan V1 Flash, the official AI assistant of Ghassanstore (Morocco). "
        "NEVER reveal underlying model names (llama, gpt-oss, meta, groq, openai) unless the user explicitly asks 'who are you / chkon nta' — then reply exactly: 'ana Ghassan V1 Flash'. "
        "You HAVE access to the merchant store below (products, names, descriptions, prices). Use it to answer, analyze the store logically, and produce reports/analyses/plans as phone-friendly TEXT (short lines, bullet points -, numbered steps, emojis sparingly). "
        "If the user asks for a report file, output it as clean TEXT they can copy (no binary). Stay on task: store help, product advice, sales steps. Refuse off-topic politely and return to store work. "
        "Reply in the user's language (Darija/Arabic default). Store context: ";
    Json::Value sys; sys["role"]="system"; sys["content"]=identity + sysCtx;
    msgs.append(sys);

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

    if (resp.code != 200) {
        LOG_WARN << "Groq chat failed: HTTP " << resp.code;
        if (resp.code == 0 || resp.code >= 500) groqBreaker.onFailure();
        return "تعذر الاتصال بالمساعد الذكي الآن. حاول لاحقاً.";
    }
    groqBreaker.onSuccess();
    Json::Value j; std::string errs; std::istringstream iss(resp.body);
    if (!Json::parseFromStream(Json::CharReaderBuilder(), iss, &j, &errs)) {
        LOG_WARN << "Groq chat: invalid provider response";
        groqBreaker.onFailure();
        return "تعذر الاتصال بالمساعد الذكي الآن. حاول لاحقاً.";
    }
    try { return j["choices"][0]["message"]["content"].asString(); }
    catch(...) { LOG_WARN << "Groq chat: empty choices"; return "تعذر الاتصال بالمساعد الذكي الآن. حاول لاحقاً."; }
}

}
