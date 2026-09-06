# Moshi → kotlinx.serialization — migration plan (DEFERRED, deliberate)

## Why deferred, not done

Moshi 1.15.2 is abandoned upstream, but it is load-bearing in 20+ DTOs,
Retrofit converter, and hand-written `FlexibleString/Long` adapters that
paper over real C++ ↔ Kotlin type drift (numbers-as-strings, missing keys).
A compile-only migration proves nothing — behavioral parity needs the
round-trip tests. Rushing it risks silent field drops in payments/chat.

## What is ready TODAY

- `DtoParsingTest.kt` (pure JVM): 7 round-trip tests with REAL server JSON.
  **Rule: port this file FIRST.** Green here ⇔ parity.
- `CommonDtos.kt` already uses fully-defaulted tolerant DTOs — the exact
  shape kotlinx.serialization wants (`@Serializable` + defaults + explicit
  `@SerialName`, `coerceInputValues = true`, `ignoreUnknownKeys = true`).

## Checklist (in order, one PR per row)

1. [ ] Add `org.jetbrains.kotlin.plugin.serialization` + `kotlinx-serialization-json`
   + `retrofit-converter-kotlinx-serialization` to the catalog.
2. [ ] Port `DtoParsingTest.kt` to serialization (`Json { ignoreUnknownKeys = true; explicitNulls = false; coerceInputValues = true }`) — RED first.
3. [ ] Port `CommonDtos.kt` (`@JsonClass` → `@Serializable`, `@Json(name)` → `@SerialName`).
4. [ ] Replace `FlexibleString/Long` with `LongAsStringSerializer`-style custom
   `KSerializer`s (one for epoch-millis-or-string, one for string-or-number).
5. [ ] Port `AllAiDtos.kt`, `ChatDtos.kt`, `ProductAnalysisDto.kt`, `OrderDtos.kt`.
6. [ ] Swap `MoshiConverterFactory` → `json.asConverterFactory("application/json".toMediaType())`
   in `NetworkModule.provideRetrofit` (keep Moshi dep until step 8 is green).
7. [ ] Full `:app:testDebugUnitTest` + manual smoke (login → feed → chat → order).
8. [ ] Delete Moshi + KSP moshi-codegen.

## Deliberately NOT upgraded (with reasons)

| Dep | Decision | Reason |
|---|---|---|
| OkHttp 4.12 → 5.x | HOLD | 5.x is still alpha — prod networking stays on the stable line |
| facebook-sdk 17.0.2 → 18.x | HOLD | no 18.x release exists; 17.0.2 is current |
| osmdroid 6.1.20 → 6.1.21+ | HOLD | no newer release published; tile-cache concern needs rooted device to exploit |
| ffmpeg-kit-maintained 6.0.3 | WATCH | community fork, no SLA — track NDK CVEs manually; replacement = Media3 Transformer spike |
| Baseline Profiles | TODO | needs macrobenchmark module + physical device run (`./gradlew :benchmark:generateBaselineProfile`); `profileinstaller` consumer already integrated |
