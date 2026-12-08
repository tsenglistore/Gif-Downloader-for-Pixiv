# 動圖轉 GIF（Pixiv ugoira → GIF）

Android App：貼上 pixiv 動圖連結，下載後轉成 GIF 存進相簿（`Pictures/Pixiv/作者名/作品名_ID/`）；也支援插畫、漫畫存成 PNG／JPG。

- 支援 Android 10 以上
- 可以直接在 pixiv App 按「分享」→ 選「動圖轉 GIF」，會自動開始下載
- 預設下載小尺寸（約 600px，檔案小、速度快）；勾選「高畫質」會用原始尺寸
- R-18 作品：先點 App 右上角的人像圖示登入 pixiv，並在 pixiv 網頁版「設定 → 顯示設定 → 瀏覽限制」開啟 R-18

---

## 下載

到 [Releases](../../releases/latest) 下載最新的 `UgoiraGif.apk`，在手機上開啟安裝。

## 自己編譯（不用裝任何開發工具）

由 GitHub 免費幫你編譯。

### 1. 上傳專案到 GitHub
1. 到 https://github.com 註冊／登入。
2. 右上角 **＋ → New repository**，名稱填 `UgoiraGif`，建議選 **Private**，按 **Create repository**。
3. 在新的 repo 頁面點 **uploading an existing file**。
4. 把解壓縮後 `UgoiraGif` 資料夾**裡面的所有東西**（包含 `.github` 資料夾）拖進網頁，按 **Commit changes**。

> ⚠️ `.github` 是隱藏資料夾，Mac 的 Finder 預設看不到（按 `Cmd + Shift + .` 顯示）。
> 如果上傳後 repo 裡沒有 `.github` 資料夾，請看下面「補救」。

### 2. 等它編譯
1. 點 repo 上方的 **Actions** 分頁，會看到「編譯 APK」正在跑（約 3–5 分鐘）。
2. 變成綠色勾勾後點進去，最下面 **Artifacts** 有 `UgoiraGif-apk`，點下去下載。
3. 下載的是 zip，解壓縮後就是 `UgoiraGif.apk`。

### 3. 裝到手機
1. 把 APK 傳到手機（LINE 傳給自己、Google Drive、USB 都可以）。
2. 在手機上點開 APK，系統會問要不要允許「安裝不明應用程式」，允許即可。
3. 如果 Google Play 安全防護跳警告，選「仍要安裝」（因為不是從商店下載）。

### 補救：沒有 `.github` 資料夾
在 repo 頁面點 **Add file → Create new file**，檔名輸入 `.github/workflows/build.yml`，
把專案裡同名檔案的內容貼上，按 **Commit changes**，Actions 就會開始跑。

---

## 之後想改功能
改完檔案再上傳一次（同名檔案會覆蓋），Actions 會自動重新編譯。
因為專案裡附了固定的簽名金鑰（`app/debug.keystore`），新版 APK 可以直接覆蓋安裝，不用先刪掉舊版。

## 檔案說明
| 檔案 | 內容 |
|---|---|
| `app/src/main/java/app/ugoiragif/MainActivity.java` | 畫面與按鈕 |
| `app/src/main/java/app/ugoiragif/UgoiraDownloader.java` | 向 pixiv 取資料、下載影格、存進相簿 |
| `app/src/main/java/app/ugoiragif/GifEncoder.java` | 把影格編碼成 GIF |
| `app/src/main/java/app/ugoiragif/PixivUrl.java` | 從連結抓出作品 ID |
| `.github/workflows/build.yml` | GitHub 自動編譯設定 |

## 運作原理
1. `https://www.pixiv.net/ajax/illust/{id}` 確認作品是動圖
2. `https://www.pixiv.net/ajax/illust/{id}/ugoira_meta` 取得影格 ZIP 網址與每格停留時間
3. 帶 `Referer: https://www.pixiv.net/` 下載 ZIP（沒有 Referer 會被 pixiv 擋）
4. 逐格解碼 JPG → 每格用 Median Cut 產生 256 色調色盤 → LZW 壓縮成 GIF

下載的作品請遵守 pixiv 使用規約與作者的授權，僅供個人收藏。
