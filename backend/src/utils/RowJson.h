#pragma once
#include <drogon/orm/Field.h>
#include <drogon/orm/Row.h>
#include <cstring>
#include <string>
#include <string_view>
#include <vector>
#include "JsonWrite.h"

namespace utils
{
class RowJson
{
  public:
    explicit RowJson(std::string &out) : out_(out)
    {
    }
    void beginArray()
    {
        out_.push_back('[');
        itemStack_.push_back(true);
    }
    void endArray()
    {
        out_.push_back(']');
        if (!itemStack_.empty()) itemStack_.pop_back();
    }
    void beginObject()
    {
        out_.push_back('{');
        fieldStack_.push_back(true);
    }
    void endObject()
    {
        out_.push_back('}');
        if (!fieldStack_.empty()) fieldStack_.pop_back();
    }
    void nextItem()
    {
        if (!itemStack_.empty())
        {
            if (!itemStack_.back())
                out_.push_back(',');
            itemStack_.back() = false;
            return;
        }
        if (!firstItem_)
            out_.push_back(',');
        firstItem_ = false;
    }

    void key(const char *k)
    {
        if (!fieldStack_.empty())
        {
            if (!fieldStack_.back())
                out_.push_back(',');
            fieldStack_.back() = false;
        }
        else
        {
            if (!firstField_)
                out_.push_back(',');
            firstField_ = false;
        }
        detail::appendEscaped(out_, k, std::strlen(k));
        out_.push_back(':');
    }

    void value(std::string_view v)
    {
        detail::appendEscaped(out_, v.data(), v.size());
    }
    void value(const std::string &v)
    {
        detail::appendEscaped(out_, v.data(), v.size());
    }
    void value(const char *v)
    {
        detail::appendEscaped(out_, v, std::strlen(v));
    }
    void value(double v)
    {
        detail::appendNumber(out_, v);
    }
    void value(long long v)
    {
        detail::appendInteger(out_, v);
    }
    void value(int v)
    {
        detail::appendInteger(out_, v);
    }
    void value(bool v)
    {
        if (v)
            out_.append("true", 4);
        else
            out_.append("false", 5);
    }
    void strField(const char *k, const drogon::orm::Row &r, const char *col)
    {
        const auto &f = r[col];
        key(k);
        if (f.isNull())
        {
            out_.push_back('"');
            out_.push_back('"');
            return;
        }
        try
        {
            const std::string &v = f.as<std::string>();
            detail::appendEscaped(out_, v.data(), v.size());
        }
        catch (...)
        {
            out_.push_back('"');
            out_.push_back('"');
        }
    }
    bool strFieldTruncated(const char *k, const drogon::orm::Row &r,
                           const char *col, std::size_t maxBytes)
    {
        const auto &f = r[col];
        key(k);
        if (f.isNull())
        {
            out_.append("\"\"", 2);
            return false;
        }
        try
        {
            const std::string &v = f.as<std::string>();
            const bool truncated = v.size() > maxBytes;
            std::size_t bytes = v.size();
            if (truncated)
            {
                bytes = maxBytes;
                while (bytes > 0 &&
                       (static_cast<unsigned char>(v[bytes]) & 0xC0u) == 0x80u)
                    --bytes;
            }
            detail::appendEscaped(out_, v.data(), bytes);
            return truncated;
        }
        catch (...)
        {
            out_.append("\"\"", 2);
            return false;
        }
    }
    void strField(const char *k, const drogon::orm::Row &r, const char *col, const char *fallback)
    {
        const auto &f = r[col];
        key(k);
        if (f.isNull())
        {
            detail::appendEscaped(out_, fallback, std::strlen(fallback));
            return;
        }
        try
        {
            const std::string &v = f.as<std::string>();
            detail::appendEscaped(out_, v.data(), v.size());
        }
        catch (...)
        {
            detail::appendEscaped(out_, fallback, std::strlen(fallback));
        }
    }
    void optStrField(const char *k, const drogon::orm::Row &r, const char *col)
    {
        const auto &f = r[col];
        if (f.isNull())
            return;
        std::string v;
        try
        {
            v = f.as<std::string>();
        }
        catch (...)
        {
            return;
        }
        key(k);
        detail::appendEscaped(out_, v.data(), v.size());
    }
    void optI64Field(const char *k, const drogon::orm::Row &r, const char *col)
    {
        const auto &f = r[col];
        if (f.isNull())
            return;
        long long v = 0;
        try
        {
            v = f.as<long long>();
        }
        catch (...)
        {
            return;
        }
        key(k);
        detail::appendInteger(out_, v);
    }

    void numField(const char *k, const drogon::orm::Row &r, const char *col, double fallback)
    {
        const auto &f = r[col];
        key(k);
        if (f.isNull())
        {
            detail::appendNumber(out_, fallback);
            return;
        }
        try
        {
            detail::appendNumber(out_, f.as<double>());
        }
        catch (...)
        {
            detail::appendNumber(out_, fallback);
        }
    }

    void intField(const char *k, const drogon::orm::Row &r, const char *col, int fallback)
    {
        const auto &f = r[col];
        key(k);
        if (f.isNull())
        {
            detail::appendInteger(out_, static_cast<long long>(fallback));
            return;
        }
        try
        {
            detail::appendInteger(out_, static_cast<long long>(f.as<int>()));
        }
        catch (...)
        {
            detail::appendInteger(out_, static_cast<long long>(fallback));
        }
    }

    void i64Field(const char *k, const drogon::orm::Row &r, const char *col, long long fallback)
    {
        const auto &f = r[col];
        key(k);
        if (f.isNull())
        {
            detail::appendInteger(out_, fallback);
            return;
        }
        try
        {
            detail::appendInteger(out_, f.as<long long>());
        }
        catch (...)
        {
            detail::appendInteger(out_, fallback);
        }
    }
    void rawJsonField(const char *k, const drogon::orm::Row &r, const char *col, const char *fallbackJson)
    {
        const auto &f = r[col];
        key(k);
        if (f.isNull())
        {
            out_.append(fallbackJson);
            return;
        }
        try
        {
            const std::string &v = f.as<std::string>();
            const auto first = v.find_first_not_of(" \t\r\n");
            if (first == std::string::npos || (v[first] != '[' && v[first] != '{'))
            {
                out_.append(fallbackJson);
                return;
            }
            out_.append(v);
        }
        catch (...)
        {
            out_.append(fallbackJson);
        }
    }

    void boolField(const char *k, const drogon::orm::Row &r, const char *col, bool fallback)
    {
        const auto &f = r[col];
        key(k);
        bool v = fallback;
        if (!f.isNull())
        {
            try { v = f.as<bool>(); } catch (...) { v = fallback; }
        }
        value(v);
    }
    void boolField(const char *k, bool v)
    {
        key(k);
        value(v);
    }

  private:
    std::string &out_;
    bool firstItem_{true};
    bool firstField_{true};
    std::vector<char> itemStack_;
    std::vector<char> fieldStack_;
};
}
