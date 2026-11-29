# ML10 - Restore Descubra-me on approved 1648

Base: 23558981652b7a902e60f661f92f294e58d9e737 (published 1648, user approved).
Historical UI: 37591d34f0eee45bfb59f2b988a1c0d5bb99cc8a, immediately before 6b921c6 (cinema sessions).
Branch: feat/danplus-ml10-descubra-me-20261129.

- Restore ScoutScreen and ScoutTasteScreen from historical UI, keeping pending cinema attendance cancellation on entry.
- Restore original localized menu/action labels; PT-BR Descubra-me, Me surpreenda, Mais tres. Preserve DanPlus branding elsewhere.
- Enable Scout by default; final release build must explicitly use -PscoutEnabled=true (previous ML09 gate used false).
- Cinema dialog and companion onboarding have no call sites in restored screen; implementations and saved data retained. No rollback of current ScoutViewModel, recommendation engine, Brazilian age policy, Drive, profile/history/PIN, player, ML09 navigation or browse panels.
- This is selective UI rollback, not a whole-app or complete engine rollback. Menu still respects saved per-profile showInMenu preference. Current advanced filters and language selection retained.
- Source audit: historical screens match (one safety call retained), XML parse, PT-BR labels, allowlisted paths and git diff --check PASS. Compilation, runtime, OTA and physical UI NOT TESTED.
- Do NOT build now, publish, or modify 1648. Next single final gate after all requested changes: compile and focused tests in consolidated round, signed Shield ARM64 and Fire ARMv7 sequentially, explicit scoutEnabled=true, monotonic versionCode above 1648, preserve original signing and artifacts. Check profile isolation, PIN, kids filtering, recommendations, watched toggle, renewal, language, D-pad, Home menu on both devices. Confirm no cinema popup and approved ML09 header/panels unchanged.
- Codex optional for final audit and troubleshooting only. No Codex usage for this patch.
