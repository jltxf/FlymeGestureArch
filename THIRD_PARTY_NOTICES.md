# 第三方组件与引用声明 / Third-Party Notices

本项目（FlymeGestureArch）本身以 GNU GPL-3.0-only 发布，许可证全文见 [LICENSE](LICENSE)。

本项目在设计与实现过程中参考了以下开源项目，特此致谢并保留其版权与许可声明。

## GestureEVO

- 项目地址：<https://github.com/LumiaGG/GestureEVO>
- 版权：Copyright © 2026 GestureEVO contributors
- 许可：GNU General Public License v3.0 only（GPL-3.0-only），全文见 <https://github.com/LumiaGG/GestureEVO/blob/main/LICENSE>
- 第三方组件清单：<https://github.com/LumiaGG/GestureEVO/blob/main/NOTICE>

### 引用范围

- 界面视觉风格：淡粉背景、大圆角卡片、胶囊按钮、圆形确认按钮、页面配色与字号体系。
- 交互流程：卡片式轮盘组管理页、动作选择页、选择应用页（搜索、多选、批量添加）、轮盘预览与编辑流程。
- 概念性设计：动作类型分类、图标与内边距规格、矩形网格布局的列数配置思路。

### 未引用范围

- 未复制或改写 GestureEVO 的源代码、布局 XML、图片/图标/字体资源与文案。
- 本项目的核心能力（Flyme 手势日志判定、三列同心圆几何与自动校准、Shizuku/无障碍悬浮窗绘制、小窗启动等）为独立实现，GestureEVO 不包含对应实现。

### 合规说明

GestureEVO 采用 GPL-3.0-only。GPL 以著作权为基础保护“代码表达”；仅借鉴交互流程、视觉风格与设计思路、且未使用其受版权保护的代码或资源时，不构成 GPL 意义上的衍生作品，本项目无需整体按 GPL-3.0 授权。若后续引入或移植 GestureEVO 的任何源代码、资源文件，则本项目整体须以 GPL-3.0-only 发布，保留其版权声明、附上完整许可证与对应源码，并标注修改。

## 运行时第三方库

| 组件 | 版本 | 许可 |
| --- | --- | --- |
| androidx.core:core-ktx | 1.13.1 | Apache-2.0 |
| dev.rikka.shizuku:api / provider / aidl | 13.1.5 | Apache-2.0 |
| com.google.code.gson:gson | 2.11.0 | Apache-2.0 |

## 其他参考

- 手势判定流程移植自酷安 @万花使者 提供的 Tasker 脚本与 Flyme 系统日志观测结果，非第三方开源代码；特此致谢。
