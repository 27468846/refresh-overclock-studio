# 刷新率超频工作台（Refresh Overclock Studio）

给 Android 手机做**屏幕刷新率超频**的工具，形态是一个 App：自动分析你的 `vendor_boot`，
把面板驱动的时序改掉、把驱动里的刷新率白名单打通，再一键刷入，出问题能一键回滚。

不是「改设置里那个数字」，是真的让屏幕按新的行频扫描。

```
提取原厂镜像 → 自动识别面板驱动 → 算时钟 → 改时序 → 打通白名单 → 重压缩 → 刷入
```

## 现在能做什么

- 从分区里备份原厂 `vendor_boot.img`，随时回滚
- 自动在 199 个内核模块里找出真正的面板驱动（不写死机型、不写死文件名）
- 自动读出现有档位和消隐参数（htotal / vtotal），算出目标刷新率需要的像素时钟
- 自动定位面板驱动里「只认原厂档位」的两处白名单判断，按指令模式打补丁，不写死偏移
- 重新压缩 ramdisk、重建镜像、**回读自校验**（压缩器出问题会中止，不会写出坏镜像）
- 一键刷入 + 一键回滚；可选把新档位写进现有的档位模块

## 现在不能做什么

- **CPU / GPU 真超频**：MTK 机型的 OPP 表上限就是标称频率，GPU 顶档也到顶；温控表是加密的。没有档位可加，这个工具不做。
- **骁龙机型的刷新率**：骁龙平台的面板时序在 `dtbo` 的设备树节点里，不在 ko 里，需要另一套后端。当前版本只处理 MTK 的 `panel-*.ko` 结构。
- **全部机型一键出结果**：不同面板的时序、白名单形态都可能不同，工具在识别不了的时候会明确报错停下，不会瞎刷。

## 适用的机器

| 条件 | 说明 |
|---|---|
| 平台 | MTK（天玑系列为主） |
| 显示驱动形态 | `vendor_boot` 的 first-stage ramdisk 里带 `lib/modules/panel-*.ko`，且符号里有 `mode_144hz` 一类命名 |
| 面板白名单 | 驱动里有 `mtk_panel_ext_param_set` / `mode_switch` |
| 权限 | 已解锁 BL + root（KernelSU / SukiSU / Magisk 均可，只要 `su` 能起 shell） |

已在 Redmi Note 11T Pro+（`xagapro`，天玑 8100，MIUI 14 `V14.0.7.0.TLOCNXM`，内核 5.10.168）上验证：
144 → 165 长期稳定，144 → 176 可正常驱动（链路占用 92%）。

## 用法

1. 装 App，给 root 权限
2. **① 提取原厂 vendor_boot** —— 会 `dd` 出当前槽位的 `vendor_boot` 分区，存到 App 私有目录当备份
3. 自动分析：列出面板模块、支持的档位、消隐参数、以及「能精确匹配的更高档位」清单
4. 填目标刷新率（默认 176，App 会先检查能不能过 float32 精确匹配）
5. **③ 生成镜像** —— 日志里能看到改了哪个符号、时钟从多少到多少、补丁打在哪个偏移、sha256
6. **④ 刷入并重启** —— 写入 `vendor_boot` 分区后 `sync`，重启生效
7. 想在设置里选到新档位，再点「把新档位写进档位模块」，重启

回滚：点「回滚到原厂」，或 fastboot 刷回官方镜像。

## 为什么有的刷新率「能算出来但用不了」

SurfaceFlinger 的换算链是：

```
vrefresh = round(clock × 1000 / (htotal × vtotal))
period   = round(1e9 / vrefresh)
fps      = float32(1e9 / period)
```

系统拿 `fps` 和设置里注入的值做**浮点精确比较**：

- 165 → `1e9/6060606 = 165.0000016` → float32 正好 **165.0** ✅
- 180 → `1e9/5555556 = 179.999986` → float32 是 **179.99998** ❌ 永远选不上

所以 150~200 之间只有这些整数能真正生效：

```
150 153 155 157 158 159 160 161 164 165 167 168 169 170 171 173 176 179 181 183 186 188 190
```

App 里的「查看可用档位」就是算这张表。（原厂自带的 60 / 90 / 120 / 144 不走这条路，不受影响。）

## 为什么改完刷新率触摸会死

面板驱动的 `mtk_panel_ext_param_set` / `mode_switch` 里有一串「只认原厂档位」的判断，
不匹配就 `mov w0,#1` 直接返回失败（连 ext_params 指针都不设），于是触摸控制器收不到正确时序。

补丁办法是把失败分支改成「跳到最高档的处理块」，让未知刷新率沿用最高档那套 DDR 参数。
两处各 4 字节，工具会自动找、自动编码跳转。

## 工程结构

```
app/src/main/java/com/doubao/ocstudio/
  Lz4.kt        LZ4 legacy frame 编解码（纯 Kotlin，无原生依赖）
  Cpio.kt       newc cpio 解析
  Elf.kt        最小 ELF64 解析（节区 + 符号表）
  VendorBoot.kt vendor_boot 头解析与重建（只认 page_size / ramdisk_size / dtb_size）
  PanelPatch.kt 时序改写 + 白名单指令模式定位
  Engine.kt     分析 / 生成 / 校验 编排
  RootShell.kt  root shell（不用 su -c）
  MainActivity.kt 界面
app/src/test/   单元测试：LZ4 往返、跳转编码、时序读写、cpio 解析
```

构建：GitHub Actions（`.github/workflows/build.yml`），跑单元测试 + 出 debug APK。

## 风险

- 刷错 `vendor_boot` 会开不了机；不动 `boot` / `vbmeta` 的话，一般还能进 fastboot 刷回
- 超频超出面板设计范围，长期可靠性没有保证；刷新率越高越热越费电
- 自担风险。动手前先确认你有原厂镜像（或另一台能救砖的设备）

原厂 `vendor_boot.img` 涉及厂商版权，本仓库不提供。
