#include "services/PasswordService.h"
#include "utils/CircuitBreaker.h"
#include "utils/FastJson.h"
#include "utils/Governor.h"
#include "utils/JsonWrite.h"
#include "utils/JwtUtil.h"
#include "utils/ApiUtil.h"
#include "utils/Config.h"
#include "utils/TextUtil.h"

#include <algorithm>
#include <array>
#include <atomic>
#include <chrono>
#include <cmath>
#include <cstdlib>
#include <iostream>
#include <limits>
#include <numeric>
#include <optional>
#include <string>
#include <thread>
#include <utility>
#include <vector>

namespace {
int failures = 0;
int checks = 0;

void check(bool condition, const char* expression, int line) {
    ++checks;
    if (!condition) {
        ++failures;
        std::cerr << "FAIL line " << line << ": " << expression << '\n';
    }
}
#define CHECK(expr) check(static_cast<bool>(expr), #expr, __LINE__)

void testUtf8Truncation() {
    const std::string value = std::string("A") + "\xE2\x82\xAC" + "B";
    CHECK(value.size() == 5);
    CHECK(utils::truncateUtf8(value, 0).empty());
    CHECK(utils::truncateUtf8(value, 1) == "A");
    CHECK(utils::truncateUtf8(value, 2) == "A");
    CHECK(utils::truncateUtf8(value, 3) == "A");
    CHECK(utils::truncateUtf8(value, 4) == std::string("A") + "\xE2\x82\xAC");
    CHECK(utils::truncateUtf8(value, 100) == value);
    CHECK(utils::utf8SafeCut(value, 2) == 1);
    CHECK(utils::utf8SafeCut(value, 4) == 4);
}

void testFastJson() {
    Json::Value object;
    const std::string input =
        R"({"name":"Ghassan","active":true,"price":12.5,"items":[1,false,null,"ok"]})";
    CHECK(utils::parseFast(input, object));
    CHECK(object.isObject());
    CHECK(object["name"].asString() == "Ghassan");
    CHECK(object["active"].asBool());
    CHECK(std::abs(object["price"].asDouble() - 12.5) < 0.000001);
    CHECK(object["items"].isArray());
    CHECK(object["items"].size() == 4);
    CHECK(object["items"][0].asInt() == 1);
    CHECK(!object["items"][1].asBool());
    CHECK(object["items"][2].isNull());
    CHECK(object["items"][3].asString() == "ok");

    Json::Value array;
    CHECK(utils::parseFast(R"(["a",2,{"nested":true}])", array));
    CHECK(array.isArray());
    CHECK(array.size() == 3);
    CHECK(array[2]["nested"].asBool());

    CHECK(!utils::parseFast("", object));
    CHECK(!utils::parseFast("{not-json", object));
    CHECK(!utils::parseFast(R"({"unterminated":)", object));
    CHECK(!utils::parseFast(R"({"valid":true} trailing)", object));
}

std::string signedToken(const utils::JwtUtil& jwt,
                        const Json::Value& payload,
                        const std::string& headerJson = R"({"alg":"HS256","typ":"JWT"})") {
    Json::StreamWriterBuilder writer;
    writer["indentation"] = "";
    const std::string encodedHeader = utils::JwtUtil::base64UrlEncode(headerJson);
    const std::string encodedPayload =
        utils::JwtUtil::base64UrlEncode(Json::writeString(writer, payload));
    const std::string signingInput = encodedHeader + "." + encodedPayload;
    return signingInput + "." +
        utils::JwtUtil::base64UrlEncode(utils::JwtUtil::hmacSha256(jwt.getSecret(), signingInput));
}

void testJwtTokens() {
    utils::JwtUtil jwt("test-secret-with-enough-entropy-for-unit-tests-0123456789");
    const std::string token = jwt.generateAccessToken("user-123", "user@example.test");
    CHECK(!token.empty());
    CHECK(jwt.verifyAccessToken(token) == "user-123");
    CHECK(jwt.verifyAccessToken(token) == "user-123"); // cached verification
    CHECK(jwt.verifyAccessToken("") .empty());
    CHECK(jwt.verifyAccessToken("not-a-jwt").empty());
    CHECK(jwt.verifyAccessToken(std::string(8193, 'x')).empty());

    std::string tampered = token;
    tampered.back() = tampered.back() == 'A' ? 'B' : 'A';
    CHECK(jwt.verifyAccessToken(tampered).empty());

    utils::JwtUtil differentSecret("a-different-secret-that-must-not-verify-the-token");
    CHECK(differentSecret.verifyAccessToken(token).empty());
    CHECK(jwt.verifyAccessToken(jwt.generateRefreshToken("user-123")).empty());

    const auto now = std::chrono::duration_cast<std::chrono::seconds>(
        std::chrono::system_clock::now().time_since_epoch()).count();
    Json::Value expired;
    expired["sub"] = "user-123";
    expired["iat"] = Json::Int64(now - 120);
    expired["exp"] = Json::Int64(now - 60);
    expired["type"] = "access";
    expired["iss"] = utils::JwtUtil::kIssuer;
    expired["aud"] = utils::JwtUtil::kAudience;
    CHECK(jwt.verifyAccessToken(signedToken(jwt, expired)).empty());

    Json::Value wrongAudience = expired;
    wrongAudience["exp"] = Json::Int64(now + 300);
    wrongAudience["aud"] = "other-api";
    CHECK(jwt.verifyAccessToken(signedToken(jwt, wrongAudience)).empty());

    Json::Value wrongType = wrongAudience;
    wrongType["aud"] = utils::JwtUtil::kAudience;
    wrongType["type"] = "refresh";
    CHECK(jwt.verifyAccessToken(signedToken(jwt, wrongType)).empty());

    const std::string noneHeader = utils::JwtUtil::base64UrlEncode(R"({"alg":"none","typ":"JWT"})");
    const std::string payloadPart = utils::JwtUtil::base64UrlEncode(R"({"sub":"attacker","exp":4102444800,"type":"access"})");
    CHECK(jwt.verifyAccessToken(noneHeader + "." + payloadPart + ".").empty());
}

std::optional<std::string> savedEnvironmentValue(const char* key) {
    const char* value = std::getenv(key);
    if (!value) return std::nullopt;
    return std::string(value);
}

void setTestEnvironmentValue(const char* key, const char* value) {
#ifdef _WIN32
    (void)_putenv_s(key, value ? value : "");
#else
    if (value) (void)setenv(key, value, 1);
    else (void)unsetenv(key);
#endif
}

void restoreEnvironmentValue(const char* key, const std::optional<std::string>& value) {
    setTestEnvironmentValue(key, value ? value->c_str() : nullptr);
}

void testStrictEnvironmentIntegerParsing() {
    const auto oldDbConnections = savedEnvironmentValue("DB_CONNS");
    const auto oldCpuQueue = savedEnvironmentValue("CPU_QUEUE_CAPACITY");

    setTestEnvironmentValue("DB_CONNS", "8junk");
    setTestEnvironmentValue("CPU_QUEUE_CAPACITY", "64items");
    auto& config = utils::Config::instance();
    config.loadFromEnv();
    CHECK(config.get().database.maxConnections == 10); // malformed input uses the default
    CHECK(config.get().workerPools.cpuQueueCapacity == 128);

    setTestEnvironmentValue("DB_CONNS", "8");
    setTestEnvironmentValue("CPU_QUEUE_CAPACITY", "64");
    config.loadFromEnv();
    CHECK(config.get().database.maxConnections == 8);
    CHECK(config.get().workerPools.cpuQueueCapacity == 64);

    restoreEnvironmentValue("DB_CONNS", oldDbConnections);
    restoreEnvironmentValue("CPU_QUEUE_CAPACITY", oldCpuQueue);
    config.loadFromEnv();
}

void testCurrencyAmountParsing() {
    CHECK(utils::parseCents("0") == 0);
    CHECK(utils::parseCents("49") == 4900);
    CHECK(utils::parseCents("49.0") == 4900);
    CHECK(utils::parseCents("49.99") == 4999);
    CHECK(utils::parseCents("0.01") == 1);
    CHECK(utils::parseCents("92233720368547758.07") == std::numeric_limits<long long>::max());

    CHECK(utils::parseCents("") == -1);
    CHECK(utils::parseCents(".5") == -1);
    CHECK(utils::parseCents("49.") == -1);
    CHECK(utils::parseCents("49.999") == -1);
    CHECK(utils::parseCents("49junk") == -1);
    CHECK(utils::parseCents("49.9junk") == -1);
    CHECK(utils::parseCents("1.2.3") == -1);
    CHECK(utils::parseCents("-1") == -1);
    CHECK(utils::parseCents("+1") == -1);
    CHECK(utils::parseCents(" 49") == -1);
    CHECK(utils::parseCents("92233720368547759") == -1);
    CHECK(utils::parseCents(std::string(33, '1')) == -1);
}

void testPasswordHashing() {
    const std::string password = "GhassanStore-Test-Pass-2026";
    std::string encoded;
    CHECK(services::PasswordService::hashPbkdf2(password, encoded));
    CHECK(encoded.rfind("PBKDF2$", 0) == 0);
    CHECK(services::PasswordService::verifyPbkdf2(password, encoded));
    CHECK(!services::PasswordService::verifyPbkdf2("wrong-password", encoded));
    CHECK(!services::PasswordService::verifyPbkdf2("", encoded));
    CHECK(!services::PasswordService::verifyPbkdf2(password, "malformed"));
    CHECK(!services::PasswordService::verifyPbkdf2(password, std::string(257, 'x')));
    CHECK(!services::PasswordService::hashPbkdf2(std::string(257, 'x'), encoded));
    CHECK(!services::PasswordService::needsRehash(encoded));
    CHECK(services::PasswordService::needsRehash("PBKDF2$50000$invalid"));
}

void testJsonWriterHelpers() {
    std::string escaped;
    const std::string raw = std::string("quote\"") + "\n";
    utils::detail::appendEscaped(escaped, raw.data(), raw.size());
    Json::Value parsed;
    CHECK(utils::parseFast(std::string("{\"value\":") + escaped + "}", parsed));
    CHECK(parsed["value"].asString() == raw);

    std::string number;
    utils::detail::appendNumber(number, -0.0);
    CHECK(number == "-0");
    number.clear();
    utils::detail::appendNumber(number, std::numeric_limits<double>::infinity());
    CHECK(number == "null");
    number.clear();
    utils::detail::appendNumber(number, 42.0);
    CHECK(number == "42");

    bool valid = false;
    CHECK(utils::asIntStrict(Json::Value(12), -1, 0, 100, valid) == 12);
    CHECK(valid);
    CHECK(utils::asIntStrict(Json::Value(120), -1, 0, 100, valid) == 100);
    CHECK(valid);
    CHECK(utils::asIntStrict(Json::Value("12"), -1, 0, 100, valid) == -1);
    CHECK(!valid);
}

void testGovernorAdmissionAndTickets() {
    auto& governor = utils::Governor::instance();
    const auto original = governor.limits();
    governor.configure(utils::Governor::Limits{1, 1, 1, 1});

    CHECK(governor.admit(utils::Governor::Class::Light));
    CHECK(!governor.admit(utils::Governor::Class::Light));
    CHECK(governor.admit(utils::Governor::Class::Normal)); // separate class budget
    governor.release(utils::Governor::Class::Light);
    governor.release(utils::Governor::Class::Normal);

    {
        utils::Governor::Ticket first(utils::Governor::Class::Heavy);
        CHECK(first.admitted());
        utils::Governor::Ticket second(utils::Governor::Class::Heavy);
        CHECK(!second.admitted());
    } // the RAII ticket releases its slot
    CHECK(governor.admit(utils::Governor::Class::Heavy));
    governor.release(utils::Governor::Class::Heavy);
    CHECK(!governor.admit(static_cast<utils::Governor::Class>(99)));

    governor.configure(utils::Governor::Limits{4, 1, 1, 1});
    std::array<int, 32> held{};
    std::vector<std::thread> workers;
    workers.reserve(held.size());
    for (std::size_t i = 0; i < held.size(); ++i) {
        workers.emplace_back([&, i] {
            held[i] = governor.admit(utils::Governor::Class::Light) ? 1 : 0;
        });
    }
    for (auto& worker : workers) worker.join();
    const int acquired = std::accumulate(held.begin(), held.end(), 0);
    CHECK(acquired == 4);
    for (int n = 0; n < acquired; ++n) governor.release(utils::Governor::Class::Light);
    CHECK(governor.stats().inFlight[0] == 0);
    governor.configure(original);
}

void testCircuitBreaker() {
    utils::CircuitBreaker breaker(2, std::chrono::seconds(30));
    CHECK(!breaker.isOpen());
    CHECK(breaker.allow());
    breaker.onFailure();
    CHECK(!breaker.isOpen());
    breaker.onFailure();
    CHECK(breaker.isOpen());
    CHECK(!breaker.allow()); // open circuit denies new work during its cooldown
}


} // namespace

int main() {
    testUtf8Truncation();
    testFastJson();
    testJwtTokens();
    testPasswordHashing();
    testCurrencyAmountParsing();
    testStrictEnvironmentIntegerParsing();
    testJsonWriterHelpers();
    testGovernorAdmissionAndTickets();
    testCircuitBreaker();

    if (failures != 0) {
        std::cerr << "Backend unit tests failed: " << failures << " / " << checks << " checks\n";
        return 1;
    }
    std::cout << "Backend unit tests passed: " << checks << " checks\n";
    return 0;
}
