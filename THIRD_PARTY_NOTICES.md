# 第三方组件与引用声明 / Third-Party Notices

本项目（FlymeGestureArch）本身以 GNU General Public License v3.0（GPL-3.0）发布，许可证全文见 [LICENSE](LICENSE)。

本项目在设计与实现过程中参考了以下开源项目，特此致谢并保留其版权与许可声明。

## GestureEVO

- 项目地址：<https://github.com/LumiaGG/GestureEVO>
- 版权：Copyright © 2026 GestureEVO contributors
- 许可：GNU General Public License v3.0 only（GPL-3.0-only），全文见 <https://github.com/LumiaGG/GestureEVO/blob/main/LICENSE>
- 第三方组件清单：<https://github.com/LumiaGG/GestureEVO/blob/main/NOTICE>

**本项目参考了 GestureEVO 的界面设计、交互流程、代码设计与界面文案；GestureEVO 版权归其贡献者所有，采用 GPL-3.0-only 许可。**

### 参考内容

- 界面设计：淡粉背景、大圆角卡片、胶囊按钮、圆形确认按钮、页面配色与字号体系等。
- 交互流程：卡片式轮盘组管理页、动作选择页、选择应用页（搜索、多选、批量添加）、轮盘预览与编辑流程等。
- 代码设计：轮盘环容量、半径步进、图标排布等布局算法与动作类型分类设计，早期实现曾对照其源码改写，当前版本在此基础上重写与扩展。
- 界面文案：部分按钮、标题与提示文案沿用了 GestureEVO 的表述并按需修改。

### 许可与合规

GestureEVO 采用 GNU GPL-3.0-only 许可，版权归其贡献者所有。本项目参考了其界面设计、交互流程、代码设计与界面文案，属于对 GPL 许可作品的参考、修改与衍生。因此本项目同样以 GNU GPL-3.0 发布（见 [LICENSE](LICENSE)），保留 GestureEVO 的版权声明与许可信息，公开完整对应源代码，并在本文件与版本历史中标注修改。

## 运行时第三方库

| 组件 | 版本 | 许可 |
| --- | --- | --- |
| androidx.core:core-ktx | 1.13.1 | Apache-2.0 |
| dev.rikka.shizuku:api / provider / aidl | 13.1.5 | Apache-2.0 |
| com.google.code.gson:gson | 2.11.0 | Apache-2.0 |

## 其他参考

- 手势判定流程移植自酷安 @万花使者 提供的 Tasker 脚本与 Flyme 系统日志观测结果，非第三方开源代码；特此致谢。
