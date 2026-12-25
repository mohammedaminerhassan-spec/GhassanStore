-- 0071_publish_immediately.sql
-- Moderation was removed: publishing is immediate. Approve anything still
-- pending from the old flow so existing content becomes visible.
UPDATE products
   SET moderation_status = 'approved', is_visible = TRUE
 WHERE moderation_status = 'pending' AND NOT is_deleted;

UPDATE reels
   SET moderation_status = 'approved', is_visible = TRUE
 WHERE moderation_status = 'pending' AND NOT is_deleted;
