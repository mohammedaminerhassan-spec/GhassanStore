# بصمات التوقيع — GhassanStore

> كلمات السر ديال الـkeystore ما تبدلاتش: باقية كيفما هي في `local.properties`
> (STORE_PASSWORD / KEY_PASSWORD). هاد الملف فيه غير البصمات العمومية.

## البصمات الأربعة

| البيئة | SHA-1 | SHA-256 |
|---|---|---|
| **Release** (`ghassanstore-release.jks`, alias `ghassanstore`) | `A1:B0:4C:4B:3A:05:E6:2A:12:83:FE:AA:40:30:B0:4C:7C:18:95:19` | `13:93:09:FC:1B:6D:10:90:64:9A:C3:C4:20:C8:00:BB:EE:ED:D4:E7:D1:06:E2:52:B3:78:40:A0:DD:49:30:A9` |
| **Debug** (`~/.android/debug.keystore`, alias `androiddebugkey`) | `D1:F7:21:45:E7:B2:89:64:27:83:4D:0D:D9:1A:CB:64:A1:41:83:58` | `EE:58:0B:B1:82:7C:98:E7:A6:57:9B:F0:C8:37:54:AB:64:C1:02:BA:77:7B:C5:F2:CD:B6:7C:AB:29:FE:7D:C4` |

- الـRelease SHA-256 هو اللي خاصو يكون في `ANDROID_SHA256_FINGERPRINT` ديال الباك (تم تحديثو في `backend/.env`).
- الـDebug SHA-1 مطابق لـ`certificate_hash` اللي كان في `google-services.json` القديم.

## باش تسجيل الدخول بـGoogle يخدم في Firebase

1. Firebase Console ← Project settings ← **Add app → Android**.
2. الـpackage name الجديد: `com.ghassanstore.app`
3. زيد جوج بصمات للدخول: **Debug SHA-1 + Debug SHA-256** (للتجربة)، ومن بعد زيد **Release SHA-1 + SHA-256** قبل أي نشر.
4. حمّل `google-services.json` الجديد وحطو في `app/google-services.json`.
5. FCM: نفس مشروع Firebase — سيرفر الباك خدام بالـservice account الحالي بلا تغيير.

## ملاحظات

- الـkeystore القديم `my-upload-key.jks` ما تمسش (باقي في الجذر كاحتياطي) — الـrelease build الجديد غادي يقرا `KEYSTORE_PATH` من `local.properties`.
- الـdebug keystore كان موجودا من قبل على هاد الجهاز (بصماته مطابقة لملف google-services القديم). إلا تحذف وتولّد واحد جديد، البصمات غادي تبدل وخاص تحديثها هنا وفي Firebase Console.
