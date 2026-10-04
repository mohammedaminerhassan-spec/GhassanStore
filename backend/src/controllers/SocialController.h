#pragma once
#include <drogon/HttpController.h>
#include <memory>
#include "../utils/JwtUtil.h"

using namespace drogon;

class SocialController : public drogon::HttpController<SocialController> {
public:
    METHOD_LIST_BEGIN

        ADD_METHOD_TO(SocialController::follow,      "/api/v1/users/follow",              Post);
        ADD_METHOD_TO(SocialController::unfollow,    "/api/v1/users/follow/{id}",         Delete);
        ADD_METHOD_TO(SocialController::following,   "/api/ai/following",                 Get);
        ADD_METHOD_TO(SocialController::following,   "/api/v1/users/following",           Get);

        ADD_METHOD_TO(SocialController::notificationsById, "/api/v1/ai/notifications/{id}",       Get);
        ADD_METHOD_TO(SocialController::notificationsList, "/api/v1/notifications",               Get);
        ADD_METHOD_TO(SocialController::markRead,          "/api/ai/notifications/{id}/read",     Post);
        ADD_METHOD_TO(SocialController::markRead,          "/api/v1/notifications/{id}/read",     Post);
        ADD_METHOD_TO(SocialController::markAllRead,       "/api/ai/notifications/read-all",      Post);
        ADD_METHOD_TO(SocialController::markAllRead,       "/api/v1/notifications/read-all",      Post);
        ADD_METHOD_TO(SocialController::deleteNotification, "/api/v1/notifications/{id}",         Delete);

        ADD_METHOD_TO(SocialController::listComments,  "/api/ai/reels/{id}/comments",  Get);
        ADD_METHOD_TO(SocialController::addComment,    "/api/ai/reels/{id}/comments",  Post);
        ADD_METHOD_TO(SocialController::listComments,  "/api/v1/reels/{id}/comments",  Get);
        ADD_METHOD_TO(SocialController::addComment,    "/api/v1/reels/{id}/comments",  Post);

        ADD_METHOD_TO(SocialController::deleteComment, "/api/v1/reels/{reelId}/comments/{commentId}", Delete);

        ADD_METHOD_TO(SocialController::likeReel,      "/api/ai/reels/{id}/like",  Post);
        ADD_METHOD_TO(SocialController::likeReel,      "/api/v1/reels/{id}/like",  Post);

        ADD_METHOD_TO(SocialController::listMerchants, "/api/v1/users",            Get);
    METHOD_LIST_END

    void follow(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb);
    void unfollow(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb, std::string id);
    void following(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb);
    void notificationsById(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb, std::string id);
    void notificationsList(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb);
    void markRead(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb, std::string id);
    void markAllRead(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb);
    void deleteNotification(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb, std::string id);
    void listComments(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb, std::string id);
    void addComment(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb, std::string id);
    void deleteComment(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb, std::string reelId, std::string commentId);
    void likeReel(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb, std::string id);
    void listMerchants(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb);

private:
    void followBlocking(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb);
    void unfollowBlocking(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb, std::string id);
    void followingBlocking(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb);
    void notificationsByIdBlocking(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb, std::string id);
    void notificationsListBlocking(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb);
    void markReadBlocking(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb, std::string id);
    void markAllReadBlocking(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb);
    void deleteNotificationBlocking(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb, std::string id);
    void listCommentsBlocking(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb, std::string reelId);
    void addCommentBlocking(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb, std::string reelId);
    void deleteCommentBlocking(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb, std::string reelId, std::string commentId);
    void likeReelBlocking(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb, std::string reelId);
    void listMerchantsBlocking(const HttpRequestPtr& req, std::function<void(const HttpResponsePtr&)>&& cb);
    static std::string extractUserId(const HttpRequestPtr& req);
};
