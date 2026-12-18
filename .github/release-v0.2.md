v0.1 只做本地算法，这一版把 AI 接进来了。

## 新增：AI 诊断

界面下面多了硬件无关的三行设置：接口地址、模型名、API Key，默认填好英伟达的
`https://integrate.api.nvidia.com/v1` + `deepseek-ai/deepseek-r1`，Key 自己粘。
点「AI 诊断当前结果」，App 会把下面这些打包发给模型，流式打在日志区：

- 设备 / 系统 / 内核 / 当前 slot
- 分析结果：面板模块、现有档位、htotal / vtotal、能精确匹配的更高档
- 构建日志：改了哪个符号、时钟从多少到多少、补丁偏移、sha256
- 运行时证据：`mActiveSfDisplayMode`、`VSYNC period`、`dmesg` 里 `not support dst mode` 的条数、最近显示相关内核日志

问的是三件事：这档能不能稳、瓶颈在带宽还是面板、下一步验证哪条命令。
Key 只存在本机 SharedPreferences，代码里没有硬编码，也不经过任何中间服务器。
接口是 OpenAI 兼容的，所以换成任何中转或本地模型（填 `http://ip:port/v1`）都能用。

## 其他

- 版本号 0.2，其余功能与 v0.1 一致
- 算法未改动，7 个单元测试仍全绿
