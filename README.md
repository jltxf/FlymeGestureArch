# FlymeGestureArch（Flyme 手势拱形增强）

面向 Flyme 系统的侧边手势增强工具：使用 Shizuku 日志权限读取系统手势事件，在系统原生 7 图标弧线外围绘制辅助轮盘图标，点击后以小窗（`windowingMode=11`）打开应用；支持无障碍回退绘制与自动校准三列同心圆几何。

## 功能概览

- 纯日志判定：`SIDE` / `STOP` / `BLANK` / `PANEL_GONE` 四类日志事件驱动悬浮窗显示与收起，无需轮询。
- 三列同心圆轮盘：第 2 列为系统原生 7 图标弧，第 3 列固定 3 个槽位，第 1 列首环 7 个并支持 9、11…… 自动外扩；横屏左右下角手势同样按短边基准对齐。
- 自动校准：手势面板出现后通过无障碍节点聚类与圆拟合回归 7 图标弧，稳定后立即写回并重绘。
- 图标编辑：可视化轮盘编辑悬浮窗、选择应用页锁定已添加应用、批量添加优先填充第 3 列。
- 点击反馈：点击或长按轮盘图标时显示白圈扩散淡出动画并伴随短震动。
- 退出跟随：轮盘显示期间通过无障碍节点监测原生手势面板，面板被点击、取消或自行收起时同步收起轮盘；点击空白仍作为日志兜底。
- 内置图标：提供 57 个线性动作图标，覆盖系统、控制、屏幕、剪贴板与应用工具分类。
- 日志开关：日志打印默认关闭，可在实时日志页按需开启或关闭。
- 底部双导航：「轮盘组」与「设置」，设置页内含权限与状态、日志规则、实时日志。

## 构建

```bash
export ANDROID_HOME=/path/to/android-sdk
./gradlew :app:assembleDebug
```

调试包输出在 `app/build/outputs/apk/debug/app-debug.apk`，包名 `com.flyme.gesturearch.debug`，可与其他版本共存。

## 许可

本项目以 **GNU General Public License v3.0 only（GPL-3.0-only）** 发布，许可证全文见 [LICENSE](LICENSE)。

```
Copyright (C) 2026 FlymeGestureArch contributors

This program is free software: you can redistribute it and/or modify it
under the terms of the GNU General Public License as published by the
Free Software Foundation, version 3 of the License only (GPL-3.0-only).

This program is distributed in the hope that it will be useful, but
WITHOUT ANY WARRANTY; without even the implied warranty of
MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the GNU
General Public License for more details.
```

## 引用与致谢

感谢 **酷安 @万花使者** 提供最初的 Tasker 手势脚本：本项目的纯日志手势判定流程（`SIDE` / `STOP` / `BLANK` / `PANEL_GONE` 规则）即基于该脚本移植并扩展。

本项目的**界面视觉风格与交互流程**（淡粉大圆角卡片式页面、胶囊按钮、动作选择页、选择应用页、轮盘组管理等）参考自：

- **GestureEVO** — <https://github.com/LumiaGG/GestureEVO>
- 许可：**GNU GPL-3.0-only**（Copyright © 2026 GestureEVO contributors）
- 版权声明与第三方组件清单见其仓库内的 `LICENSE` 与 `NOTICE`。

本应用为独立实现，不包含 GestureEVO 的源代码、布局文件或图片资源；对其的参考仅限于界面布局思路、交互流程与配色风格的借鉴。详见 [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md)。

## 第三方依赖

| 组件 | 许可 |
| --- | --- |
| AndroidX Core KTX | Apache-2.0 |
| Shizuku API / Provider / AIDL | Apache-2.0 |
| Gson | Apache-2.0 |

## 说明

- 本项目仅用于个人学习与设备自动化研究；使用 Shizuku 等提权能力产生的一切后果由使用者自行承担。
- 本项目核心手势判定逻辑移植自酷安 @万花使者 提供的 Tasker 脚本；若涉及系统专有接口，请遵守所在地法律法规。
