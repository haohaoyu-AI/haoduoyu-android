# Current website modules, 2026-11-09

This is a module/route reference, not a replacement for the accepted historical 3.0.1 visual style. It is derived from a real HTTP 200 read of the public deployed index and its exact versioned app.js. No authenticated/private API data was retrieved.

- Public index: https://haoduoyu.xyz/
- Shell identifier: 9ee30aaf90e1117f092292da432619cecbc62abd63443b5bd4c8b06d92e9d59a
- app.js SHA256: 209767820e131e0e4315a2dca6afcbe74e7b2a3b4d0b632d8a279af04d1cc226
- Receipt: LIVE_RECEIPT.json. HTTP Date is the server response timestamp, not a device inspection timestamp.

Mobile navigation in web/ui/workbench.mjs, mobileNavigation():
1. todos / 待办 (native internal core key todo)
2. notes / 碎碎念
3. review / 复盘
4. ai-reports / AI 日报
5. ai-diagnosis / AI诊断

Settings is accessed from the gear. Memos are absent from the catalog and normal routes; a memo-trash route redirects to workspace settings. No memo data/code deletion is requested. Old reminders routes redirect to ai-reports.

AI 日报: 每日提醒 and AI汇报, month calendar, selected day defaults to today. The source groups reports by Grok bot, Gemini, GPT and preserves other authors. Work-date header and Shanghai timestamp fallback remain distinct from submission time. Selecting daily date D shows reminders for D and reports whose work date is D−1; changing the visible month alone does not change the selected day (live script reportsForDailyDate).

AI诊断: 求助API and 诊断报告. The latter has its own date calendar and per-run historical reports. Running an external paid API is not implied by merely opening this native module; no automatic generation, credential collection, configuration write or online request may occur on a default local open.

Explicit user instructions from 2026-11-06 and reaffirmed 2026-11-09: hide memos and corresponding trash while retaining code; merge reports/reminders into AI日报; retain common todo archive/restore; add todo remarks. Historical 3.0.1 five-tab screenshots do not authorize outdated navigation.
