<p align="center">
  <img src="screenshots/app-icon.png" width="88" alt="漫译 · MangaGlass" />
</p>

<h1 align="center">漫译 · MangaGlass</h1>

<p align="center">
  Android 悬浮截图翻译与漫画连续翻页翻译工具，内置本地离线 OCR，自备 API Key 即可使用。
</p>

<p align="center"><a href="https://github.com/DS-BigMountain/MangaGlass/releases/latest"><img src="https://img.shields.io/github/v/release/DS-BigMountain/MangaGlass?style=flat-square" alt="发布页" /></a> <img src="https://img.shields.io/badge/Android-8.0%2B-3DDC84?style=flat-square" alt="Android 8.0+" /> <a href="LICENSE"><img src="https://img.shields.io/github/license/DS-BigMountain/MangaGlass?style=flat-square" alt="MIT License" /></a></p>

<table>
  <tr>
    <td align="center" valign="top" width="50%">
      <img src="screenshots/demo-single-page.gif" width="340" alt="单页漫画翻译全过程演示" />
      <br />
      <sub>单次翻译 · 点球翻译、原图对照与退出（1.8× 加速）</sub>
    </td>
    <td align="center" valign="top" width="50%">
      <img src="screenshots/demo-continuous-3pages.gif" width="340" alt="连续翻译模式三页滑动演示" />
      <br />
      <sub>连续翻页 · 滑屏自动隐去并重译（1.8× 加速）</sub>
      <br />
      <sub>注：连续模式需保持触摸穿透翻页，受 Android 12+ 安全限制译文层会呈轻微半透明</sub>
    </td>
  </tr>
</table>

<p align="center">
  <sub>演示漫画素材：《向黑杰克问好》（『ブラックジャックによろしく』），作者：佐藤秀峰，依据作者公开的免费二次利用授权使用。</sub>
</p>

## 主要功能

- **单次翻译**：点击悬浮球翻译当前画面，译文原位覆盖在原文字位置；点按画面切换原图对照，长按译文放大阅读，系统返回或点击「×」关闭译文层。
- **连续翻页**：点击绿球开启连续模式后可直接滑动翻页，触屏瞬间译文自动隐去，画面停稳后自动识别并翻译下一屏；长按悬浮球 0.75 秒可在单次与连续模式间切换。
- **双路翻译方式**：支持**本地 OCR**（离线识字后仅上传文本，可自动识别或指定日语、英语、韩语）与**AI 识图**（直接发送整张截图，需视觉模型），译文统一输出为简体中文。
- **原位漫画排版**：适配横排与竖排对白，保留原有气泡版面与背景层次。
- **系统集成与统计**：支持控制中心快捷开关、返回桌面或锁屏自动退出译文层，内置本机按日 Token 用量与最近 30 次翻译耗时记录。

## 效果对比

<p align="center">
  <img src="screenshots/example-1.jpg" width="780" alt="日文竖排对白页面的翻译前后对照" />
</p>

<p align="center">
  <img src="screenshots/example-2.jpg" width="780" alt="密集多气泡对白页面的翻译前后对照" />
</p>

## 支持的服务

| 类别 | 内置预设 |
| --- | --- |
| OpenAI 兼容模型 | OpenAI、DeepSeek、阿里云百炼（中国内地 / 国际 / 美国）、OpenRouter、自定义 OpenAI 兼容服务 |

支持填写接口地址、模型名称与 API 密钥，支持自动拉取模型列表与连接测试。使用**本地 OCR** 时仅上传识别出的文本，Token 消耗较低；为兼顾连续翻页速度，建议优先选用响应快的轻量级 **Flash** 或非推理模型。

## 运行条件

- Android 8.0 及以上，联网环境
- 兼容 HTTPS Chat Completions 的 API 服务与密钥（AI 识图需视觉模型，本地 OCR 使用文本模型即可）
- 悬浮窗权限与屏幕捕获权限（捕获范围选择**整个屏幕**）
- 首次使用本地 OCR 需预留约 250 MB 存储空间

## 使用方法

1. 前往 [Releases](https://github.com/DS-BigMountain/MangaGlass/releases/latest) 下载并安装 APK。
2. 打开应用进入**API 模型**，选择服务提供方并填写密钥与模型（可获取模型列表并测试），验证后保存。
3. 在首页选择**单次翻译 / 连续翻页**及**翻译方式**（本地 OCR 可直接点选识别语言）。
4. 点击中央悬浮球启动服务，授予悬浮窗与整个屏幕捕获权限。
5. 切至漫画或游戏画面：单次模式点「译」球翻译，连续模式点「连」球后直接翻页；长按悬浮球 0.75 秒切换模式，长按 1.5 秒停止服务。

> 受系统安全策略限制，带有防截屏保护的页面无法捕获画面。

## 隐私与本地数据

- API 密钥通过 Android Keystore 加密存储于本机。
- 本地 OCR 模式仅上传识别出的文字，AI 识图模式会上传当前截图；二者均直接发送至你配置的 API 服务并按服务商计费。
- 应用不留存截图、原文或译文，仅在本机保存按日 Token 用量与最近 30 次耗时记录。

## 从源码构建

构建环境：Windows、JDK 17+、Android SDK（API 35）、PowerShell。

```powershell
./scripts/build.ps1
```

## 许可证

[MIT License](LICENSE)
