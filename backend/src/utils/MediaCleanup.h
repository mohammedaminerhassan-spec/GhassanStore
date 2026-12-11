#pragma once
#include <drogon/orm/DbClient.h>
#include <trantor/utils/Logger.h>
#include <cstddef>
#include <string>
#include <vector>
#include <unordered_set>
#include "JsonWrite.h"
#include "Presign.h"
namespace utils {
enum class AssetKind { Product, Reel, Private, Comment, Avatar, Chat };
enum class StorageKind { Local, Object };
class MediaCleanup {
public:
    static std::string storageMode();
    static std::string uploadBase();
    static std::string publicBaseUrl();
    static std::string publicUrlFor(const std::string& filename);
    static std::string privateUrlFor(const std::string& filename);
    static std::string mimeForExtension(const std::string& ext);
    static const char* assetKindName(AssetKind k);
    static const char* storageKindName(StorageKind k);
    static std::string localRelativePath(const std::string& url);
    static bool isPrivateMediaUrl(const std::string& url);
    static bool ownsPrivateMedia(const drogon::orm::DbClientPtr& db,
                                 const std::string& ownerId,
                                 const std::string& url);
    static bool deleteLocalFile(const std::string& urlOrPath);
    static long long fileSizeOf(const std::string& url);
    static std::string objectKeyOf(const std::string& url);
    static bool isAllowedMediaUrl(const std::string& u, bool allowEmpty);
    static bool isAllowedPublicMediaUrl(const std::string& u, bool allowEmpty);
    static bool isAllowedPublicMediaReference(const std::string& u, bool allowEmpty);
    static bool isSafePublicMediaPath(const std::string& u);
    static bool validateFileSignature(const std::string& path, const std::string& ext, long long fileSize);
    static bool validateRemoteFileSignature(const std::string& ext, long long fileSize,
                                            const std::string& headerBytes, const std::string& tailBytes);
    static std::string extensionOf(const std::string& url);
    static bool registerUpload(const drogon::orm::DbClientPtr& db,
                               StorageKind storage,
                               AssetKind kind,
                               const std::string& ownerId,
                               const std::string& localPath,
                               const std::string& remotePublicId,
                               long long byteSize,
                               const std::string& mimeType);
    template <typename Exec, typename... Args>
    static bool runOptional(const Exec& exec, const char* sql, Args&&... args) {
        bool savepoint = false;
        try {
            exec->execSqlSync("SAVEPOINT media_assets_optional");
            savepoint = true;
        } catch (...) {}
        try {
            exec->execSqlSync(sql, args...);
        } catch (const std::exception& e) {
            LOG_WARN << "media_assets bookkeeping skipped: " << e.what();
            try { exec->execSqlSync("ROLLBACK TO SAVEPOINT media_assets_optional"); } catch (...) {}
            return false;
        }
        if (savepoint) {
            try { exec->execSqlSync("RELEASE SAVEPOINT media_assets_optional"); } catch (...) {}
        }
        return true;
    }
    template <typename Exec, typename Result, typename... Args>
    static bool runOptionalInto(const Exec& exec, Result& out, const char* sql, Args&&... args) {
        bool savepoint = false;
        try {
            exec->execSqlSync("SAVEPOINT media_assets_optional");
            savepoint = true;
        } catch (...) {}
        try {
            out = exec->execSqlSync(sql, args...);
        } catch (const std::exception& e) {
            LOG_WARN << "media_assets bookkeeping skipped: " << e.what();
            try { exec->execSqlSync("ROLLBACK TO SAVEPOINT media_assets_optional"); } catch (...) {}
            return false;
        }
        if (savepoint) {
            try { exec->execSqlSync("RELEASE SAVEPOINT media_assets_optional"); } catch (...) {}
        }
        return true;
    }
    template <typename Exec>
    static void attachUrls(const Exec& exec,
                           AssetKind kind,
                           const std::string& ownerId,
                           const std::string& refTable,
                           const std::string& refId,
                           const std::vector<std::string>& urls) {
        if (!exec) return;
        if (refTable.empty() || refId.empty() || refId.size() > 128 || refTable.size() > 64) return;
        if (ownerId.empty() || ownerId.size() > 128) return;
        if (urls.empty()) return;
        std::string batch;
        batch.reserve(urls.size() * 160 + 2);
        batch.push_back('[');
        const auto quoted = [](const std::string& s) {
            std::string o;
            o.reserve(s.size() + 2);
            ::utils::detail::appendEscaped(o, s.data(), s.size());
            return o;
        };
        bool first = true;
        std::unordered_set<std::string> seenKeys;
        for (const auto& url : urls) {
            if (url.empty() || url.size() > 2048) continue;
            const std::string local = localRelativePath(url);
            const bool localHit = !local.empty();
            const std::string objectKey = localHit ? std::string() : objectKeyOf(url);
            if (!localHit && objectKey.empty()) continue;
            const std::string storage = storageKindName(
                localHit ? StorageKind::Local : StorageKind::Object);
            const std::string key = storage + "\x1f" + local + "\x1f" + "" + "\x1f" + objectKey;
            if (!seenKeys.insert(key).second) continue;
            const long long size = localHit ? fileSizeOf(url) : 0;
            const std::string mime = mimeForExtension(extensionOf(url));
            if (!first) batch.push_back(',');
            first = false;
            batch += "{\"storage_kind\":";
            batch += quoted(storage);
            batch += ",\"local_path\":";
            batch += quoted(local);
            batch += ",\"remote_public_id\":";
            batch += quoted("");
            batch += ",\"object_key\":";
            batch += quoted(objectKey);
            batch += ",\"public_url\":";
            batch += quoted(url);
            batch += ",\"byte_size\":";
            batch += std::to_string(size < 0 ? 0 : size);
            batch += ",\"mime_type\":";
            batch += quoted(mime);
            batch += "}";
        }
        batch.push_back(']');
        if (first) return;

        const std::string kindName = assetKindName(kind);
        bool sp = false;
        try { exec->execSqlSync("SAVEPOINT media_attach"); sp = true; } catch (...) {}
        try {
            exec->execSqlSync(
                "UPDATE media_assets m SET ref_table=$1, ref_id=$2, kind=$3, owner_id=$4, "
                "deleted_at=NULL, purged_at=NULL, byte_size=COALESCE(NULLIF(v.byte_size,0), m.byte_size), mime_type=v.mime_type, "
                "public_url=v.public_url "
                "FROM jsonb_to_recordset($5::jsonb) AS v(storage_kind text, local_path text, "
                "remote_public_id text, object_key text, public_url text, byte_size bigint, mime_type text) "
                "WHERE m.storage_kind=v.storage_kind AND m.local_path=v.local_path "
                "AND m.remote_public_id=v.remote_public_id AND m.object_key=v.object_key "
                "AND m.owner_id=$4 AND m.ref_table='' AND m.ref_id=''",
                refTable, refId, kindName, ownerId, batch);
            exec->execSqlSync(
                "INSERT INTO media_assets (storage_kind,local_path,remote_public_id,object_key,public_url,owner_id,kind,ref_table,ref_id,byte_size,mime_type) "
                "SELECT v.storage_kind, v.local_path, v.remote_public_id, v.object_key, v.public_url, $1, $2, $3, $4, v.byte_size, v.mime_type "
                "FROM jsonb_to_recordset($5::jsonb) AS v(storage_kind text, local_path text, "
                "remote_public_id text, object_key text, public_url text, byte_size bigint, mime_type text) "
                "WHERE NOT EXISTS ("
                "  SELECT 1 FROM media_assets e "
                "  WHERE e.storage_kind = v.storage_kind AND e.local_path = v.local_path "
                "    AND e.remote_public_id = v.remote_public_id AND e.object_key = v.object_key "
                "    AND e.owner_id IS NOT NULL AND e.owner_id <> $1) "
                "ON CONFLICT (storage_kind,local_path,remote_public_id,ref_table,ref_id,object_key) DO UPDATE SET "
                "deleted_at=NULL, purged_at=NULL, byte_size=COALESCE(NULLIF(EXCLUDED.byte_size,0), media_assets.byte_size), "
                "mime_type=EXCLUDED.mime_type, owner_id=EXCLUDED.owner_id, public_url=EXCLUDED.public_url",
                ownerId, kindName, refTable, refId, batch);
            if (sp) { try { exec->execSqlSync("RELEASE SAVEPOINT media_attach"); } catch (...) {} }
        } catch (const std::exception& e) {
            LOG_WARN << "media_assets attach skipped: " << e.what();
            try { exec->execSqlSync("ROLLBACK TO SAVEPOINT media_attach"); } catch (...) {}
            try { exec->execSqlSync("RELEASE SAVEPOINT media_attach"); } catch (...) {}
        }
    }
    static void markDeletedByRef(const drogon::orm::DbClientPtr& db,
                                 const std::string& refTable,
                                 const std::string& refId);
    static void sweepExpired(int retainDays, int orphanGraceDays, std::size_t batch);
};
}
