#pragma once
#include <drogon/orm/DbClient.h>
#include <trantor/utils/Logger.h>
#include <cstddef>
#include <string>
#include <vector>
#include <unordered_set>
#include <json/json.h>
#include "JsonWrite.h"
#include "Presign.h"
namespace utils {
enum class AssetKind { Product, Reel, Private, Comment, Avatar, Chat };
// The object store is a third kind of storage: the bytes live in an S3
// compatible bucket and the backend only keeps the coordinates.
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
    // True when the URL points at the private media route (chat attachments).
    static bool isPrivateMediaUrl(const std::string& url);
    // For a private media URL: the caller must own the registered asset.
    // Public/empty URLs always pass.
    static bool ownsPrivateMedia(const drogon::orm::DbClientPtr& db,
                                 const std::string& ownerId,
                                 const std::string& url);
    static bool deleteLocalFile(const std::string& urlOrPath);
    static long long fileSizeOf(const std::string& url);
    // The object key of a URL that belongs to the configured object store.
    // Empty for every other URL.
    static std::string objectKeyOf(const std::string& url);
    static bool isAllowedMediaUrl(const std::string& u, bool allowEmpty);
    // Public media fields must not point at private/temp routes or paths that
    // escape their upload directory through dot-segments/percent-encoding.
    static bool isAllowedPublicMediaUrl(const std::string& u, bool allowEmpty);
    // Same checks, but also accepts a relative /uploads/products/... path.
    // Those URLs are served by nginx and are the normal result of a local
    // upload when no CDN_BASE_URL is configured.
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
    // Runs a statement that is allowed to fail without breaking the
    // surrounding transaction.
    //
    // In PostgreSQL a failed statement aborts the whole transaction, so the
    // error cannot simply be swallowed: the transaction stays unusable and
    // the COMMIT rolls everything back. The statement therefore runs inside
    // a SAVEPOINT that is rolled back when it fails, and the transaction
    // stays usable.
    //
    // This is what made a product disappear: one duplicate media URL made
    // the ON CONFLICT DO UPDATE fail, the aborted transaction silently
    // rolled the product back and the API still answered "created".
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
            if (savepoint) {
                try { exec->execSqlSync("ROLLBACK TO SAVEPOINT media_assets_optional"); } catch (...) {}
            }
            return false;
        }
        if (savepoint) {
            try { exec->execSqlSync("RELEASE SAVEPOINT media_assets_optional"); } catch (...) {}
        }
        return true;
    }
    // Same as runOptional(), but keeps the result of the statement.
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
            if (savepoint) {
                try { exec->execSqlSync("ROLLBACK TO SAVEPOINT media_assets_optional"); } catch (...) {}
            }
            return false;
        }
        if (savepoint) {
            try { exec->execSqlSync("RELEASE SAVEPOINT media_assets_optional"); } catch (...) {}
        }
        return true;
    }
    template <typename Exec>
    static void attachUrl(const Exec& exec,
                          AssetKind kind,
                          const std::string& ownerId,
                          const std::string& refTable,
                          const std::string& refId,
                          const std::string& url) {
        if (url.empty() || url.size() > 2048) return;
        if (refTable.empty() || refId.empty() || refId.size() > 128 || refTable.size() > 64) return;
        if (ownerId.empty() || ownerId.size() > 128) return;
        const std::string local = localRelativePath(url);
        const bool localHit = !local.empty();
        const std::string objectKey = localHit ? std::string() : objectKeyOf(url);
        if (!localHit && objectKey.empty()) return;
        const std::string storage = storageKindName(
            localHit ? StorageKind::Local : StorageKind::Object);
        const long long size = fileSizeOf(url);
        const std::string mime = mimeForExtension(extensionOf(url));
        const std::string kindName = assetKindName(kind);
        {
            drogon::orm::Result bound;
            if (runOptionalInto(exec, bound,
                "UPDATE media_assets SET ref_table=$1, ref_id=$2, kind=$3, owner_id=$4, "
                "deleted_at=NULL, purged_at=NULL, byte_size=$5::bigint, mime_type=$6, public_url=$10 "
                "WHERE storage_kind=$7 AND local_path=$8 AND remote_public_id=$9 AND object_key=$11 "
                "AND owner_id=$4 AND ref_table='' AND ref_id=''",
                refTable, refId, kindName, ownerId, std::to_string(size), mime,
                storage, local, "", url, objectKey)) {
                if (!bound.empty()) return;
            }
        }
        runOptional(exec,
            "INSERT INTO media_assets (storage_kind,local_path,remote_public_id,object_key,public_url,owner_id,kind,ref_table,ref_id,byte_size,mime_type) "
            "SELECT $1,$2,$3,$4,$5,$6,$7,$8,$9,$10::bigint,$11 "
            "WHERE NOT EXISTS ("
            "  SELECT 1 FROM media_assets e "
            "  WHERE e.storage_kind=$1 AND e.local_path=$2 AND e.remote_public_id=$3 AND e.object_key=$4 "
            "    AND e.owner_id IS NOT NULL AND e.owner_id <> $6) "
            "ON CONFLICT (storage_kind,local_path,remote_public_id,ref_table,ref_id,object_key) DO UPDATE SET "
            "deleted_at=NULL, purged_at=NULL, byte_size=COALESCE(NULLIF(EXCLUDED.byte_size,0), media_assets.byte_size), "
            "mime_type=EXCLUDED.mime_type, public_url=EXCLUDED.public_url",
            storage, local, "", objectKey, url, ownerId, kindName,
            refTable, refId, std::to_string(size), mime);
    }

    // Batched variant of attachUrl().
    //
    // attachUrl() issues two statements per media URL. A product with twelve
    // images therefore performed up to thirty round-trips to PostgreSQL while
    // holding a transaction (and therefore a pooled connection) open. This
    // version performs the same work in exactly two statements, whatever the
    // number of URLs, by passing the whole batch as one JSONB array and
    // expanding it with jsonb_to_recordset().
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

        // Build one JSONB array describing every asset of this batch.
        //
        // The same URL can appear more than once in one batch: a product
        // that uses the same picture as its logo and as its first image
        // sends it twice. Both entries map to the same
        // (storage_kind, local_path, remote_public_id, ref_table, ref_id,
        // object_key) key, and "ON CONFLICT DO UPDATE" refuses to touch the
        // same row twice in one statement:
        //
        //   ERROR: ON CONFLICT DO UPDATE command cannot affect row a
        //   second time
        //
        // So the batch is deduplicated on that key first.
        std::string batch;
        batch.reserve(urls.size() * 160 + 2);
        batch.push_back('[');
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
            if (!seenKeys.insert(key).second) continue;  // already in this batch
            const long long size = fileSizeOf(url);
            const std::string mime = mimeForExtension(extensionOf(url));
            if (!first) batch.push_back(',');
            first = false;
            batch += "{\"storage_kind\":";
            batch += ::utils::jsonString(Json::Value(storage));
            batch += ",\"local_path\":";
            batch += ::utils::jsonString(Json::Value(local));
            batch += ",\"remote_public_id\":";
            batch += ::utils::jsonString(Json::Value(""));
            batch += ",\"object_key\":";
            batch += ::utils::jsonString(Json::Value(objectKey));
            batch += ",\"public_url\":";
            batch += ::utils::jsonString(Json::Value(url));
            batch += ",\"byte_size\":";
            batch += std::to_string(size < 0 ? 0 : size);
            batch += ",\"mime_type\":";
            batch += ::utils::jsonString(Json::Value(mime));
            batch += "}";
        }
        batch.push_back(']');
        if (first) return;  // nothing usable in the batch

        const std::string kindName = assetKindName(kind);
        // The two bookkeeping statements below are optional: the media
        // itself is already stored and the product row is already written.
        //
        // They run through runOptional(), which wraps them in a SAVEPOINT.
        // A failed statement aborts the whole transaction in PostgreSQL, so
        // swallowing the error left the transaction unusable: the COMMIT
        // silently rolled the product back and the API still answered
        // "created", so the product existed nowhere.
        //
        // 1) Bind an unreferenced upload (including a brand-new upload whose
        //    deleted_at is NULL) to the product/reel that now owns its URL.
        runOptional(exec,
            "UPDATE media_assets m SET ref_table=$1, ref_id=$2, kind=$3, owner_id=$4, "
            "deleted_at=NULL, purged_at=NULL, byte_size=COALESCE(NULLIF(v.byte_size,0), m.byte_size), mime_type=v.mime_type, "
            "public_url=v.public_url "
            "FROM jsonb_to_recordset($5::jsonb) AS v(storage_kind text, local_path text, "
            "remote_public_id text, object_key text, public_url text, byte_size bigint, mime_type text) "
            "WHERE m.storage_kind=v.storage_kind AND m.local_path=v.local_path "
            "AND m.remote_public_id=v.remote_public_id AND m.object_key=v.object_key "
            "AND m.owner_id=$4 AND m.ref_table='' AND m.ref_id=''",
            refTable, refId, kindName, ownerId, batch);
        // 2) Register the assets that are still unknown.
        // Never adopt bytes that another caller owns: an attacker who references
        // a victim's unclaimed upload must not end up with a row pointing at
        // those bytes (which would let them trigger the purge later).
        runOptional(exec,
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
    }
    static void markDeletedByRef(const drogon::orm::DbClientPtr& db,
                                 const std::string& refTable,
                                 const std::string& refId);
    static void sweepExpired(int retainDays, int orphanGraceDays, std::size_t batch);
};
}
