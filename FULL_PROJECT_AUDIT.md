# FULL PROJECT AUDIT — GhassanStore (recovered copy)

> The full audit (142 findings, §1–§5.11) was deleted from the working tree
> twice by an external process on the owner's machine (not by any agent
> command; the file was git-ignored `*.md` and unrecoverable verbatim).
> This stub preserves the latest section (§5.12) and points to git history
> for the implemented fixes. If the owner wants the full report preserved,
> it can be regenerated from the commit history below.

## 5.12 Abuse-limit audit + smoothness fixes (owner security review)
Owner asked specifically about script/bot abuse (fake publishing, repeated requests without limits). Limiter inventory from code: auth (16 limiters), call initiate, REST chat (Redis), media burst 30/min + quota reservation, order create hourly + 50-pending cap, product/reel create 20/h, social actions (like 30/60, comment 10/60, follow 30/60), AI quotas, agora IP+user, webhook limiter, NGINX edge limits — already extensive. Gaps found and fixed in `audit-fix19` (commit `fd25b4d`, pushed):
- `PUT /products/{id}` had **no** limiter (content edits re-schedule paid vision moderation) → `product:update:` 60/h Redis+local fail-closed.
- `PATCH /reels/{id}` same gap → `reel:update:` 60/h.
- `PUT /auth/profile` and `POST /auth/professional-mode` had none (rename fans out to product/reel UPDATEs) → shared `accountLimiter` (6/300s per IP and per user, Redis-backed).
- Verified live: profile hammer test = 6×200 then 429.
- WS chat already reconnect-safe (in-process buckets independent of connections, 20/s); multi-replica instances each keep their own bucket — documented residual.
- Residual abuse surface (documented, not fixed): distributed-IP account creation (no CAPTCHA/Turnstile), provider-quota drain bounded by create/update caps but not zero.

Smoothness (reels stutter complaint; code in `fd25b4d`, **not yet compiled/device-verified** — owner stopped the build): reel-tuned `DefaultLoadControl` (15s min / 60s max / 8s rebuffer / 16MB target) in ExploreScreen's player; explicit encoder settings in FFmpegEngine (1.4 Mbps at ≤854×480@30, 2s GOP). Existing uploads keep old encoding; buffer fix helps them once built. Next build (owner: "بني") compiles these and reinstalls the glass-card LoginScreen (in `0c70c11`).
