# Mean Next

独立 Android 写作样机 · 0.1.0 · 源码阶段

打开即可写。选一句话，在原处查看另一种表达，决定是否替换。应用采用独立 ID `io.github.wboat.mean.next`，面向 Android 14 及以上。与已有 Mean 分开安装，不读取旧应用的目录、模型或文稿。

## 第一轮试用路径

1. 首次进入新纸，点空心光标附近开始写。写下“她把车票放回了口袋。”，等底部显示“已存本机”。
2. 长按选句，点系统选区里的“改写”或底部“改写选文”。不选文字时可用“问伙伴”单独提问。
3. 未配置模型时进入“连接模型”，填写兼容 OpenAI Chat Completions 的 HTTPS 基址、模型 ID 和个人 API 密钥。地址以服务根路径结尾，例如 `https://api.openai.com/v1/`。不要附加 `chat/completions`。保存只写本机，不自动发送请求。
4. 输入“让她犹豫一下”，点“生成建议”。只发送选中的文字和这次要求，另附固定的写作系统指令。未选择正文时只发问题与系统指令。真实请求可能产生服务商费用。
5. 点“替换原句”，再用右上角撤销。提问模式会插入回答，原选文保留。收起只折叠面板，关闭会放弃当前问答。生成期间编辑正文会停止请求并阻止旧建议写入。
6. 从左上角打开“文稿”，按标题或摘要搜索。点“新建”开始另一篇。列表右上角的调节图标打开设置。支持字号、行距、宋体、深色、动效、光标呼吸、离线和连接设置。改动后点“保存”才生效。
7. 右上角导出通过系统文件选择器将正文写为 UTF-8 纯文本。导出文件由所选位置管理，不受应用内部加密保护。

## 实现范围

| 层 | 职责 |
|---|---|
| [界面与导航](app/src/main/kotlin/io/github/wboat/mean/next/ui/MainActivity.kt) | 写作、文稿两个主要页面，提问在同一张纸上展开，设置可原路返回 |
| [通用组件](app/src/main/kotlin/io/github/wboat/mean/next/ui/Design.kt) | 统一日夜配色、图标、标题、设置行和输入框 |
| [输入控件](app/src/main/kotlin/io/github/wboat/mean/next/editor/PaperEdit.kt) | EditText 维护输入法、选区和手柄，Canvas 绘制空心作者光标。蓝色伙伴光标位于提问面板与入口 |
| [编辑会话](app/src/main/kotlin/io/github/wboat/mean/next/text/Manuscript.kt) | 使用间隙缓冲区接收局部变化。采纳前校验文稿 ID、版本和原选文。撤销保留至多 128 步，所保留原文共 262144 个 UTF-16 单元，超大替换可能清空撤销栈 |
| [应用状态](app/src/main/kotlin/io/github/wboat/mean/next/ui/Studio.kt) | 合并输入后的写入请求，串行保存，提交中保护切稿，处理停止和过期回答 |
| [本机存储](app/src/main/kotlin/io/github/wboat/mean/next/store/Notebook.kt) | Android Keystore 与 AES-GCM，按稿原子写入、读回核对。列表读取加密摘要。密钥丢失或卸载后无法恢复本地密文 |
| [联网适配](app/src/main/kotlin/io/github/wboat/mean/next/ai/WriterClient.kt) | 单个兼容服务，HTTPS、SSE 流式回答、取消和长度限制。无自动重发、网页工具或后台学习 |

工程没有引入 Eta 业务代码、服务、原生 Hook、终端或 WebView。使用标准 Gradle Wrapper 和已获准使用的原型宋体，字体许可见 [OFL](app/src/main/res/raw/mean_page_license.txt)。应用自身清单只声明 `INTERNET`，最终合并清单需在构建后核对。

## 验证状态

独立仓库为 [W-Boat/Mean-Next](https://github.com/W-Boat/Mean-Next)。请在[远程构建记录](https://github.com/W-Boat/Mean-Next/actions)中按提交核对结果。下载 APK 时应一并核对制品中的 COMMIT 和 SHA256SUMS。Robolectric 截图只能用于静态界面审阅，真机输入法、流畅度与存储需要另行验证。

已准备[手动 GitHub Actions 入口](.github/workflows/verify.yml)。将此目录作为独立仓库根目录，获得发布和运行授权后，在获准的分支手动指定完整候选 SHA。入口依次执行 Lint、单元测试、Robolectric 取图和 Debug 构建，核对独立应用 ID。构建使用 JDK 25、Android SDK 37.2、AGP 9.5.3 与 Gradle 9.9.3。工作流没有接入旧版签名证书或设备服务。临时 Debug 证书不保证支持跨次覆盖安装。

测试覆盖增量编辑与 UTF-16、选区、组词、撤销、流式解析、加密存储、损坏隔离、跨稿失效、离线和重新打开。五张计划取景分别为新纸、连接提示、建议、文稿和设置。仅测试代码注入合成回答及测试密钥，不调用真实模型。

## 还需要验证的地方

- 设备上的中文输入法、软键盘升降、横屏小高度、不同字号和 TalkBack。进后台若尚有输入法预编辑文本，会按当时可见文字尝试保存，重新打开无法重建候选窗。
- 现阶段按稿做加密快照。恢复、导出和写入会取完整正文，下一步要测量 10 万与 30 万字场景，关注主线程复制、排版和内存占用。流式显示按约 32 ms 合并，真实卡顿和功耗尚未测量。
- 无模型也能写作。模型连接只支持兼容的流式 Chat Completions，暂不支持订阅登录或多模型。要求最多 4096 个 UTF-16 单元，选文 16384，回答 65536。提问草稿、回复和撤销仅保留在当前会话。
- 新建空稿在首次编辑前不会加入列表。标题从第一行提取，暂未提供独立改名、删除、回收站、附件、全文搜索、Markdown 渲染和同步。
