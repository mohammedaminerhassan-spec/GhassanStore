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
// Direct-to-buffer JSON serialiser for database rows.
//
// The product and reel feeds used to be built by copying every column of
// every row into a value tree and then serialising that tree with a tree
// writer. A 50 item page allocated roughly 4500 value-tree
// nodes (one map entry plus one string copy per field) and then walked the
// tree a second time to write it out. Writing straight from the row into the
// response buffer removes the tree entirely.
//
// The output is equivalent JSON, not necessarily byte identical: floating
// point values are written with the shortest round-trippable representation
// instead of jsoncpp's "%.17g", which is the same number written shorter.
class RowJson
{
  public:
    explicit RowJson(std::string &out) : out_(out)
    {
    }

    // Separator state is a stack (like JsonBuilder): a nested begin/end
    // must restore the outer container's first-flag, otherwise an outer
    // key after a nested object loses its comma and corrupts the JSON.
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
    // Separator between two array elements.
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

    // --- null aware column helpers -------------------------------------
    // Every helper resolves the column exactly once: the previous code did
    // row["x"].isNull() and then row["x"].as<...>(), which was two map
    // lookups per field.

    // Text column. A NULL becomes an empty string, matching the old
    // `row["x"].isNull() ? "" : row["x"].as<std::string>()` behaviour.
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
            // A column that cannot be read as text must not take the whole
            // feed page down: emit an empty string instead.
            out_.push_back('"');
            out_.push_back('"');
        }
    }

    // Serialise a UTF-8 string up to a byte limit without allocating a
    // temporary std::string or substring. Returns true when the source field
    // was longer than maxBytes (matching the feed's truncation flag).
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
                // Back up over UTF-8 continuation bytes so the JSON contains
                // valid UTF-8 and never splits a multi-byte code point.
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

    // Text column with a non empty fallback, used for the few columns that
    // carry a default (for example the currency).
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

    // Text column that is only emitted when it is present. The old code did
    // `if (!row["x"].isNull()) pp["x"] = ...`, so the key was simply absent
    // for a NULL value.
    void optStrField(const char *k, const drogon::orm::Row &r, const char *col)
    {
        const auto &f = r[col];
        if (f.isNull())
            return;
        // Convert before emitting the key (mirrors optI64Field): a failed
        // conversion (e.g. numeric column) omits the field instead of
        // throwing and killing the whole feed page.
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

    // The old code emitted the key only when the column was present, so a
    // missing date_added produced an object without that key at all. The
    // value is read before the key is written, so a failed conversion leaves
    // the object untouched instead of producing invalid JSON.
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

    // Insert a database jsonb text value verbatim (it is already JSON).
    // Only for columns declared jsonb in the schema — never for free-text
    // input. Falls back when absent or not object/array shaped.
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

    // The old code emitted the key only when the column was present, so a
    // missing date_added produced an object without that key at all.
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
}  // namespace utils
