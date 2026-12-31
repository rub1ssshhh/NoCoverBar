<div align="center">

# NoCoverBar

**彻底释放竖折手机外屏（Flex Window）空间：摄像头挖孔控制、360° 自动旋转与分应用 `dp` 缩放——无需修改系统组件，免重启生效。**

[![Release](https://img.shields.io/github/v/release/rub1ssshhh/NoCoverBar?style=flat-square&label=Release)](https://github.com/rub1ssshhh/NoCoverBar/releases/latest)
[![Android](https://img.shields.io/badge/Android-11%2B-3DDC84?style=flat-square&logo=android&logoColor=white)](#系统要求)
[![Xposed](https://img.shields.io/badge/LSPosed-%E4%BB%85%E9%92%88%E5%AF%B9%E5%BA%94%E7%94%A8-6E5494?style=flat-square)](#安装与使用)
[![Languages](https://img.shields.io/badge/%E7%95%8C%E9%9D%A2%E8%AF%AD%E8%A8%80-EN%20%7C%20RU%20%7C%20%E4%B8%AD%E6%96%87-blue?style=flat-square)](#)

[English](README.md) | [Русский](README_RU.md) | **简体中文**

<br>

<table>
  <tr>
    <td align="center" width="33%">
      <img src="docs/images/hero_stock.webp" width="255" alt="Galaxy Z Flip 5 外屏 Chrome 默认效果"><br>
      <sub><b>系统默认</b> — 底部留白浪费显示面积</sub>
    </td>
    <td align="center" width="33%">
      <img src="docs/images/hero_remove_bar.webp" width="255" alt="Chrome 开启移除底栏模式"><br>
      <sub><b>移除底栏</b> — 铺满整个异形外屏</sub>
    </td>
    <td align="center" width="33%">
      <img src="docs/images/hero_black_bar.webp" width="255" alt="Chrome 开启黑边保护与圆角过渡"><br>
      <sub><b>黑边保护</b> — 纯黑 #000000 与对称圆角</sub>
    </td>
  </tr>
</table>

</div>

---

## 为什么选择 NoCoverBar？

小折叠的外屏本就寸土寸金，但默认的底部导航条、被镜头遮挡的游戏按键、锁死的屏幕方向以及偏大的 UI 缩放，往往直接浪费掉近一半视野。**NoCoverBar** 以分应用的方式优雅解决以上痛点，且完全不触碰系统核心进程：

- **告别沉浸模式妥协：** 在*「移除底栏」*模式下，返回与主页手势依然一次滑动即可触发，输入法弹出时也正常避让输入框。
- **纯黑 AMOLED 黑边保护与原生感圆角：** 使用纯黑 `#000000` 填充摄像头区域，并可选将内侧直角修饰为与屏幕玻璃一致的对称圆角——即使在 `PPSSPP` 等 `SurfaceView` / Vulkan 游戏中也能从首帧起精准生效。
- **移除底栏精细控制：** 可将弹出菜单与对话框无缝延伸至底边，也可在视频播放器、游戏和 PDF 阅读器进入全屏时自动保留镜头安全边距。
- **折叠态 360° 自动旋转与按方向切换：** 即使手机完全合盖，也能将指定应用旋转至全部 4 个方向，并按 `0° / 90° / 180° / 270°` 自动切换显示模式；展开内屏瞬间恢复原样。
- **分应用最小宽度（`dp`）：** 单独调节外屏显示密度，在 3.4 英寸外屏上容纳更多内容（甚至触发双栏平板布局），或放大控件方便点按；展开主屏自动还原。
- **零后台耗电、零卡米风险：** 仅在您勾选的应用进程内生效，无常驻后台服务，无需勾选 *系统框架* 或 *SystemUI*，更无需重启手机。

---

## 模式与核心功能

### 底栏与摄像头区域控制
您可以为每个应用设置统一的运行模式，也可以针对 **`0°`、`90°`、`180°`、`270°` 分别指定模式**：

| 模式 | 效果说明 | 适用场景 |
| :--- | :--- | :--- |
| **移除底栏** | 将应用画面延伸至摄像头周围区域并移除底部留白，同时完整保留全面屏手势与输入法行为。 | 浏览器、聊天软件、文件管理器、信息流、地图、音乐播放器。 |
| **黑边保护** | 将界面严格限制在摄像头安全区域内，以纯黑（`#000000`）填充挖孔条，并可选开启对称圆角过渡。 | 游戏（如 `PPSSPP`、`Magic Survival`）及底部按钮紧贴镜头的应用。 |
| **系统默认** | 不修改底栏与挖孔区域。 | 仅需为该应用开启 **自动旋转（360°）** 或自定义 **`dp` 缩放**。 |
| **按方向分别设置** | 随手机旋转实时在*「移除底栏」*、*「黑边保护」*和*「系统默认」*之间自动切换（`0° / 90° / 180° / 270°`）。 | 例如：`0°` / `180°` 铺满全屏，`90°` / `270°` 在镜头侧启用干净的黑边保护。 |

> **智能默认策略：** *「黑边保护」*的对称圆角过渡在 **Galaxy Z Flip 5（`SM-F731*`）**、**Z Flip 6（`SM-F741*`）** 和 **Z Flip 7 FE（`SM-F761*`）** 上默认开启，在其他机型上默认关闭（均可随时手动开关）。

#### Vulkan / `SurfaceView` 游戏黑边保护
在全屏渲染的游戏中（如 `PPSSPP`、Unity、Vulkan/OpenGL 游戏），底部触控按键与状态栏很容易被摄像头遮挡。开启**黑边保护**后，游戏画面与触控区域会整体避开镜头并呈现自然圆角：

<div align="center">
  <table>
    <tr>
      <td align="center" width="50%">
        <img src="docs/images/ppsspp_before.webp" width="280" alt="PPSSPP 开启前按键与氮气表被摄像头遮挡"><br>
        <sub><b>开启前（`PPSSPP`）</b> — 底部按键与氮气表被镜头裁切</sub>
      </td>
      <td align="center" width="50%">
        <img src="docs/images/ppsspp_black_bar.webp" width="280" alt="PPSSPP 开启黑边保护与圆角过渡"><br>
        <sub><b>黑边保护 + 圆角过渡</b> — 画面完整、圆角自然、触控精准</sub>
      </td>
    </tr>
  </table>
</div>

#### 「移除底栏」进阶微调
两个可选开关让*「移除底栏」*更好地适配特殊界面：

- **扩展弹出窗口和菜单：** 消除下拉菜单、对话框与上下文弹窗底部的黑边间隙（如 `ZArchiver`）。
- **视频、游戏和 PDF 全屏时避开镜头：** 当应用主动隐藏系统栏进入全屏（如 `mpv`、`VLC`、`WPS Office` 阅读 PDF）时自动保留镜头边距，防止底部工具栏滑入摄像头下方。

<div align="center">
  <table>
    <tr>
      <td align="center" width="50%">
        <img src="docs/images/popups_off.webp" width="270" alt="ZArchiver 弹窗未扩展时底部留空"><br>
        <sub><b>扩展弹窗：关闭（`ZArchiver`）</b> — 菜单下方留有空隙</sub>
      </td>
      <td align="center" width="50%">
        <img src="docs/images/popups_on.webp" width="270" alt="ZArchiver 弹窗扩展到底部边缘"><br>
        <sub><b>扩展弹窗：开启（`ZArchiver`）</b> — 菜单完整延伸至底边</sub>
      </td>
    </tr>
    <tr>
      <td align="center" width="50%">
        <img src="docs/images/fullscreen_off.webp" width="270" alt="WPS Office PDF 工具栏被摄像头遮挡"><br>
        <sub><b>全屏避让镜头：关闭（`WPS Office`）</b> — 底部工具栏被镜头遮挡</sub>
      </td>
      <td align="center" width="50%">
        <img src="docs/images/fullscreen_on.webp" width="270" alt="WPS Office PDF 工具栏完整显示在镜头上方"><br>
        <sub><b>全屏避让镜头：开启（`WPS Office`）</b> — 工具栏完整保留在安全区</sub>
      </td>
    </tr>
  </table>
</div>

---

### 360° 自动旋转与按方向设置
开启 **自动旋转（360°）** 后，即使在合盖状态下也能将目标应用自由旋转至 `0°`、`90°`、`180°`、`270°`。搭配 **按方向分别设置**，即可在镜头遮挡文字的方向自动切为*「黑边保护」*，在其他方向保持*「移除底栏」*：

<div align="center">
  <table>
    <tr>
      <td align="center" width="50%">
        <img src="docs/images/rotate_90_black_bar.webp" width="310" alt="AIDA64 旋转 90 度开启黑边保护"><br>
        <sub><b>旋转 90° — 黑边保护</b> — 画面规整避开右侧镜头</sub>
      </td>
      <td align="center" width="50%">
        <img src="docs/images/rotate_270_remove_bar.webp" width="310" alt="AIDA64 旋转 270 度开启移除底栏"><br>
        <sub><b>旋转 270° — 移除底栏</b> — 合盖状态下完整支持 360° 旋转</sub>
      </td>
    </tr>
  </table>
</div>

---

### 分应用最小宽度（`dp`）
为每个应用单独设置外屏 **最小宽度（`200–960 dp`）**——原理与系统开发者选项一致，但严格隔离在外屏生效：
- **数值越小** = 字体与按钮越大，单手操作更轻松。
- **数值越大** = 界面越精致紧凑，一屏展示更多内容（在 `AIDA64` 等应用中甚至可直接触发双栏布局）。
- 同时兼容原生外屏应用（如 Chrome）与系统兼容缩放应用，展开主屏即自动还原默认密度。

<div align="center">
  <table>
    <tr>
      <td align="center" width="33%">
        <img src="docs/images/scale_large_ui.webp" width="255" alt="AIDA64 较低 dp 数值放大界面"><br>
        <sub><b>较低 `dp`</b> — 大字号、易点按</sub>
      </td>
      <td align="center" width="33%">
        <img src="docs/images/scale_stock.webp" width="255" alt="AIDA64 系统默认外屏缩放"><br>
        <sub><b>系统默认</b> — 常规单栏列表</sub>
      </td>
      <td align="center" width="33%">
        <img src="docs/images/scale_compact_ui.webp" width="255" alt="AIDA64 较高 dp 数值双栏紧凑布局"><br>
        <sub><b>较高 `dp`</b> — 紧凑双栏高信息密度</sub>
      </td>
    </tr>
  </table>
</div>

---

### 专为外屏优化的原生轻量化界面
完全基于 Android 原生 Framework 构建（零第三方 UI 库，安装包极简）。已配置的应用自动置顶并展示状态标签；点开即可在一张紧凑卡片中完成全部设置，支持顶部总暂停开关（保留已配置项）、模式 `(i)` 说明、一键强行停止弹窗，并内置 **简体中文 / English / Русский** 三语切换：

<div align="center">
  <table>
    <tr>
      <td align="center" valign="bottom" width="40%">
        <img src="docs/images/ui_app_list.webp" width="250" alt="外屏上的 NoCoverBar 应用列表"><br>
        <sub><b>外屏应用列表</b><br>当前模式与参数一目了然</sub>
      </td>
      <td align="center" valign="bottom" width="30%">
        <img src="docs/images/ui_app_card.webp" width="175" alt="NoCoverBar 单应用设置卡片"><br>
        <sub><b>单应用设置卡片</b><br>全部选项集中呈现</sub>
      </td>
      <td align="center" valign="bottom" width="30%">
        <img src="docs/images/ui_per_orientation.webp" width="175" alt="NoCoverBar 按方向分别设置界面"><br>
        <sub><b>按方向分别设置</b><br>0° / 90° / 180° / 270°</sub>
      </td>
    </tr>
  </table>
</div>

---

## 系统要求

- **Android 11+**（推荐使用 Android 12+ 以自动读取屏幕物理圆角半径；已在 **Samsung Galaxy Z Flip 5** Android 16 / One UI 8.0 上充分测试）
- **LSPosed**（或其他兼容的 Xposed 管理器，如 Vector）

---

## 安装与使用

1. 前往 [GitHub Releases](https://github.com/rub1ssshhh/NoCoverBar/releases/latest) 下载最新版 APK 并安装。
2. 打开 **LSPosed** 管理器，启用 **NoCoverBar**，并**仅勾选需要启用的应用**。
   > **注意：** **切勿**勾选 *系统框架*（`android`）或 *SystemUI*——本模块完全在单个应用内工作，无需重启设备。同时也请勿勾选带反篡改检测的银行或金融类应用。
3. 打开 **NoCoverBar**，点选应用并设置显示模式、360° 自动旋转或 `dp` 最小宽度。
4. **强行停止**目标应用（修改后 NoCoverBar 会自动弹出快捷停止提示：有 Root 权限可直接停止，无 Root 时将跳转至系统应用详情页），随后在外屏重新打开即可生效。

---

## 常见问题

<details>
<summary><b>NoCoverBar 会影响内屏（主屏幕）、DeX 或外接显示器吗？</b></summary>

不会。所有底栏模式、360° 自动旋转与 `dp` 缩放均严格限定于内置外屏（`Display.TYPE_INTERNAL` 且 `displayId != 0`）。展开手机或连接 DeX / HDMI 时，应用会自动恢复主屏原生行为。
</details>

<details>
<summary><b>为什么 One UI 在半折叠（约 60° 帐篷模式）并倒置 180° 时，顶部仍会出现黑边？</b></summary>

在 Samsung One UI 中，当手机同时处于**半折叠（约 60° 帐篷模式）**且旋转至 **180°**（镜头朝上）时，系统本身会强制从顶部裁切 `66 px`。由于 NoCoverBar 坚持不修改 *系统框架*，无法从应用层绕过该系统级限制。在**完全合盖**状态下，全部 4 个方向（包括 `180°`）均可正常铺满全屏。
</details>

<details>
<summary><b>如果某个应用的底部固定按钮被摄像头挡住了怎么办？</b></summary>

将该应用从*「移除底栏」*切换为 **「黑边保护」** 模式即可（或使用 **「按方向分别设置」**，仅在镜头遮挡按钮的角度启用*「黑边保护」*）。
</details>

<details>
<summary><b>从源码构建与技术规范</b></summary>

```bash
./gradlew assembleDebug
```

面向开发者与 AI 编程助手：模块架构规范请参阅 [`docs/SPEC.md`](docs/SPEC.md)，基于真机实测整理的 Android 11–16 与 One UI 外屏底层机制技术参考请参阅 [`docs/COVER_SCREEN_INTERNALS.md`](docs/COVER_SCREEN_INTERNALS.md)。
</details>

---

## 开源协议

本项目基于 [MIT License](LICENSE) 开源。

---
<sub>在 AI 编程助手（Gemini Neon）的协助下完成，并在 Samsung Galaxy Z Flip 5 真机上反复测试与调试。</sub>
