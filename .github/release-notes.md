# v0.4 — 内置 Key 真正打进去了

## 这次修的关键两处
- 打包时从 Actions Secret `NVAPI_KEY` 注入，APK 里真带上了那把编译台同款 key：装上就能直接点「AI 诊断当前结果」，不用填。
- 额度用尽时不再刷一串 HTTP 报错：直接告诉你「额度按账号每 7 天算，用完等提示时间恢复，想马上用就换成自己的 key 或中转地址」，也不会再无脑换模型重试。

## 已有的能力（没动）
- ① 提取原厂 VENDOR_BOOT 并分析 → ② 重新分析 → 查看可用档位 → ③ 生成镜像 → ④ 刷入并重启 / 回滚
- 全机型通用：自动扫 ramdisk 里的 `panel-*.ko`，认符号 `mode_*hz`，按 `clock = fps × htotal × vtotal / 1000` 算，不写死机型、文件名
- 两处白名单补丁一起打（`mtk_panel_ext_param_set` + `mode_switch`），不打必触摸死
- 自动 AI 诊断：分析完 / 生成完自动跑一次，不用手点
- Key 只存本机 SharedPreferences，代码里没有硬编码明文（CI 有 `nvapi-` 明文扫描，命中即失败）

## 验证
- 7 个单元测试全绿，算法一行没改
- CI 编译通过后由 workflow 自己建 tag、发 Release、挂 APK
