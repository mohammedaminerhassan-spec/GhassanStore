#pragma once
#include <drogon/orm/DbClient.h>
#include <cstddef>
#include <string>

namespace utils {

enum class AssetKind { Product, Reel, Private, Comment, Avatar, Chat };
enum class StorageKind { Local, Cloudinary };

class MediaCleanup {
public:
    static std::string uploadBase();
    static std::string publicBaseUrl();
    static std::string publicUrlFor(const std::string& filename);
    static std::string privateUrlFor(const std::string& filename);
    static std::string mimeForExtension(const std::string& ext);
    static const char* assetKindName(AssetKind k);
    static const char* storageKindName(StorageKind k);

    static std::string localRelativePath(const std::string& url);
    static bool isLocalUrl(const std::string& url);
    static bool deleteLocalFile(const std::string& urlOrPath);
    static long long fileSizeOf(const std::string& url);

    static std::string cloudinaryPublicId(const std::string& url);

    static bool isAllowedMediaUrl(const std::string& u, bool allowEmpty);

    static bool validateFileSignature(const std::string& path, const std::string& ext, long long fileSize);

    static std::string extensionOf(const std::string& url);

    static void registerUpload(const drogon::orm::DbClientPtr& db,
                               StorageKind storage,
                               AssetKind kind,
                               const std::string& ownerId,
                               const std::string& localPath,
                               const std::string& remotePublicId,
                               long long byteSize,
                               const std::string& mimeType);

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
        const std::string publicId = localHit ? std::string() : cloudinaryPublicId(url);
        if (!localHit && publicId.empty()) return;
        const std::string storage = storageKindName(localHit ? StorageKind::Local : StorageKind::Cloudinary);
        const long long size = fileSizeOf(url);
        const std::string mime = mimeForExtension(extensionOf(url));
        const std::string kindName = assetKindName(kind);
        try {
            auto bound = exec->execSqlSync(
                "UPDATE media_assets SET ref_table=$1, ref_id=$2, kind=$3, owner_id=$4, "
                "deleted_at=NULL, purged_at=NULL, byte_size=$5::bigint, mime_type=$6 "
                "WHERE storage_kind=$7 AND local_path=$8 AND remote_public_id=$9 "
                "AND ref_table='' AND ref_id='' AND deleted_at IS NOT NULL",
                refTable, refId, kindName, ownerId, std::to_string(size), mime,
                storage, local, publicId);
            if (!bound.empty()) return;
        } catch (...) {}
        try {
            exec->execSqlSync(
                "INSERT INTO media_assets (storage_kind,local_path,remote_public_id,owner_id,kind,ref_table,ref_id,byte_size,mime_type) "
                "VALUES ($1,$2,$3,$4,$5,$6,$7,$8::bigint,$9) "
                "ON CONFLICT (storage_kind,local_path,remote_public_id,ref_table,ref_id) DO UPDATE SET "
                "deleted_at=NULL, purged_at=NULL, byte_size=EXCLUDED.byte_size, "
                "mime_type=EXCLUDED.mime_type, owner_id=EXCLUDED.owner_id",
                storage, local, publicId, ownerId, kindName,
                refTable, refId, std::to_string(size), mime);
        } catch (...) {}
    }

    static void markDeletedByRef(const drogon::orm::DbClientPtr& db,
                                 const std::string& refTable,
                                 const std::string& refId);

    static void markDeletedByOwner(const drogon::orm::DbClientPtr& db, const std::string& ownerId);

    static void sweepExpired(int retainDays, int orphanGraceDays, std::size_t batch);
};

}