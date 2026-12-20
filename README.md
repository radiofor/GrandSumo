# 大相撲大鑑 / GrandSumo

<p align="center">
  <a href="#日本語">日本語</a> ·
  <a href="#中文">中文</a> ·
  <a href="#english">English</a>
</p>

---

<a id="日本語"></a>
## 日本語

大相撲ファン向けの**オフラインファースト Android 大相撲データベース・成績検索アプリ**（Jetpack Compose + Material 3）です。スマートフォンおよびタブレット（縦画面・横画面2ペイン・画面分割）に対応しています。

### 非営利・著作権・免責事項

> 1. **完全非営利・非商用**：本プロジェクトは個人の趣味・学習研究を目的とした**完全無料・広告なし・非営利**のオープンソースプロジェクトであり、いかなる商業利用・課金・収益化も行いません。
> 2. **著作権の帰属**：本アプリで表示される番付・取組・力士情報・部屋・決まり手等の公開データおよび力士・技画像の著作権は、すべて**公益財団法人 日本相撲協会（JSA）**、**Sumo Reference（SumoDB）** および各原権利者に帰属します。
> 3. **軽量 APK 構成**：本リポジトリで配布する Android インストールパッケージ（APK）にはクライアントプログラムのみが含まれ、**第三者の画像やデータベースは一切同梱していません**。初回起動時に必要なオフラインデータを同期する設計となっており、個人的な閲覧・学習研究用途に限定されます。商業利用や二次配布はお控えください。
> 4. **権利者様へのお願い**：記載内容やデータ参照に不適切な点がございましたら、GitHub Issue よりご連絡ください。確認次第、速やかに対応・削除いたします。

### 主な機能

- **番付表（1757年〜現在）**：幕内・十両・幕下・三段目・序二段・序ノ口・前相撲・番付外、および改名・新弟子・引退情報を収録。星取表示、部屋・出身地フィルター、番付昇降表示に対応。
- **取組一覧・優勝争い**：全6段の取組結果、優勝決定戦、通算対戦成績（H2H）、優勝争いを一覧表示。
- **力士図鑑・詳細検索**：歴代・現役12,700名以上の力士を収録。四股名・かな・ローマ字・旧四股名・本名での検索に加え、部屋・出身地・最高位・出身大学での絞り込み、生涯星取表、体格推移グラフ、対戦相手別成績、決まり手統計を閲覧可能。
- **記録・図鑑**：歴代横綱・大関図鑑、各段歴代優勝、三賞記録、部屋名鑑、全100手の決まり手・非技図鑑を収録。
- **自動増分更新＋本場所即時取得**：GitHub Actions による日次増分パッチ同期に加え、起動時のバックグラウンド更新確認とホーム画面からのワンタップ「最新取得」に対応。

### インストール・利用方法

1. [Releases](https://github.com/radiofor/GrandSumo/releases) ページから最新の軽量 APK（例：`grandsumo-v1.0.0-release.apk`、約 **2 MB**）をダウンロードしてインストールします（対応環境：**Android 8.0 / API 26 以上**、ホーム画面表示名：**大相撲**）。
2. **初回起動時の初期化**：起動すると本リポジトリの `data-latest` からオフラインデータベース（約 72 MB）と画像パック（約 72 MB）を自動取得・検証します。HTTP Range（206）レジューム（中断再開）および SHA-256 / SQLite 整合性チェックに対応しており、完了後は完全オフラインで快適に閲覧できます。
3. **アプリのアップデート**：新しい APK を上書きインストールしても、取得済みのローカルデータベースと画像はそのまま引き継がれます。

---

<a id="中文"></a>
## 中文

一款面向相扑爱好者的 **离线优先（Offline-First）Android 大相扑资料与战绩检索应用**（Jetpack Compose + Material 3），适配主流手机与平板设备（含竖屏、横屏双栏与分屏布局）。

### 非盈利性质与版权免责声明

> 1. **纯非盈利与非商业用途**：本项目为个人兴趣驱动的**完全免费、无广告、非盈利性质**学习研究项目，不涉及任何形式的商业变现、收费或盈利行为。
> 2. **版权归属**：本应用所展示的大相扑番付、取組、力士履历、部屋、決まり手等公开历史资料及力士/招式图片，其原始版权均归 **公益財団法人 日本相撲協会（JSA）**、**Sumo Reference（SumoDB）** 及各原始权利方所有。
> 3. **轻量安装包架构**：本仓库发布的 Android 安装包（APK）仅包含客户端程序代码，**不内置任何第三方图片或数据库文件**；用户首次启动时可按需同步离线数据包，仅供个人离线查阅与学习研究，请勿用于任何商业用途或二次分发。
> 4. **权利人联系**：如任何原始权利方认为本项目内容或数据引用存在不妥之处，请通过 GitHub Issue 联系，我们将在第一时间配合处理或移除相关内容。

### 主要功能

- **番付表（1757 年至今）**：完整收录幕内、十两、幕下、三段目、序二段、序ノ口、前相扑、番付外及改名/新弟子/引退记录，支持星取展示、部屋/出身地筛选与段位升跌标记。
- **取組与优胜争い**：支持全 6 段每日取組、优胜决定战、历史对战成绩（H2H）及优胜争い实时统计。
- **力士百科与深度检索**：覆盖 12,700+ 历代与现役力士，支持四股名/假名/罗马音/旧四股名/本名精准检索，配合部屋、出身地、最高位、出身大学下拉筛选，以及生涯星取表、体格推移图、对手战绩与决まり手统计。
- **记录与图鉴**：历代横纲·大关图鉴、各段位历代优胜、三赏记录、部屋名鉴、全 100 种决まり手与非技图鉴。
- **云端增量更新 + 本场所即时拉取**：支持启动后台自动同步（先 GitHub 增量补丁，再智能检测最新取組）及主页一键「最新取得」。

### 安装与使用

1. 前往 [Releases](https://github.com/radiofor/GrandSumo/releases) 页面下载最新轻量安装包（例如 `grandsumo-v1.0.0-release.apk`，仅约 **2 MB**；要求 **Android 8.0 / API 26 及以上**，桌面名称为 **大相撲**）。
2. **首次启动初始化**：打开后将自动从本仓库 `data-latest` 同步离线数据库（约 72 MB）与图库包（约 72 MB），全程支持 HTTP Range（206）断点续传、暂停/继续与 SHA-256 / SQLite 完整性校验，完成后即可全程离线流畅浏览。
3. **版本覆盖升级**：后续更新只需直接覆盖安装新版 APK，已下载的本地数据库与图库会自动复用，无需重复下载。

---

<a id="english"></a>
## English

An **offline-first Android Grand Sumo encyclopedia and records app** built with Jetpack Compose and Material 3, optimized for both phones and tablets (portrait, landscape two-pane, and split-screen layouts).

### Non-Commercial & Copyright Disclaimer

> 1. **Strictly Non-Commercial**: This project is a hobbyist, **completely free, ad-free, and non-commercial** project created solely for personal study and reference. It involves no monetization, fees, or commercial use of any kind.
> 2. **Copyright Ownership**: All original copyrights for Grand Sumo banzuke rankings, torikumi bout records, rikishi biographies, heya information, kimarite techniques, and related portraits/illustrations belong to the **Japan Sumo Association (JSA)**, **Sumo Reference (SumoDB)**, and their respective rights holders.
> 3. **Lightweight APK Architecture**: The distributed Android APK contains **only client application code** and bundles **no third-party images or database files**. Users may optionally sync offline data packages on first launch strictly for personal offline reference and research; commercial use or redistribution is prohibited.
> 4. **Rights Holder Contact**: If any rights holder has concerns regarding content or data references in this repository, please open a GitHub Issue and we will respond and remove or adjust the content promptly.

### Key Features

- **Banzuke Archive (1757–Present)**: Complete rankings across all 8 divisions (Makuuchi through Banzuke-gai), plus shikona changes, new recruits, retirements, hoshi stars, rank movement indicators, and heya/origin filters.
- **Torikumi & Yusho Race**: Daily bouts across all 6 divisions, championship playoffs, head-to-head (H2H) career records, and live yusho race standings.
- **Rikishi Encyclopedia & Search**: Over 12,700 historical and active wrestlers with name/kana/romaji/former-name search, dedicated heya/birthplace/highest-rank/university filters, career hoshi matrix, height/weight charts, opponent records, and kimarite stats.
- **Records & Guides**: Historical Yokozuna & Ozeki gallery, all-time division championships, Sansho (special prizes), heya directory, and all 100 kimarite & non-technique winning moves.
- **Cloud Incremental Sync + Live Match-Day Refresh**: Daily automated incremental patches via GitHub Actions, background launch checks, and one-tap live match-day refresh from the Home screen.

### Installation & Setup

1. Download the latest lightweight APK from [Releases](https://github.com/radiofor/GrandSumo/releases) (e.g., `grandsumo-v1.0.0-release.apk`, ~**2 MB**; requires **Android 8.0 / API 26+**; launcher label: **大相撲**).
2. **First-Launch Setup**: On first launch, the app downloads and verifies the offline SQLite database (~72 MB) and image pack (~72 MB) from this repository's `data-latest` release, with full HTTP Range (206) resume, pause/continue, SHA-256 verification, and SQLite integrity checks.
3. **Seamless Upgrades**: Installing newer APK versions directly over an existing installation preserves and reuses your local database and image library without re-downloading.
