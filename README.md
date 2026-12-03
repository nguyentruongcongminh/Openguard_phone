# OpenGuard Phone — mã nguồn

Hai app Android độc lập, nói chuyện trực tiếp qua Wi-Fi nhà (không server):

- **child/** — OGPhone Child (agent) chạy trên máy của bé: đếm thời gian dùng theo hạn mức/chính sách, khóa khi hết giờ hoặc vào giờ cấm. Bản hiện tại: **0.3.21 (versionCode 24)**.
- **parent/** — OGPhone Parent chạy trên máy phụ huynh: xem trạng thái/báo cáo, đặt chính sách, cộng giờ, mở khóa bằng PIN qua LAN. Bản hiện tại: **0.4.7 (versionCode 8)**.

Giao thức: mDNS phát hiện nhau, ghép đôi mã 6 số một lần, HTTPS tự ký có ghim vân tay (cổng 8471), chính sách v9, hạn mức mặc định 60 phút/ngày.

## Cấu trúc

- `child/src/main/java/vn/openguard/phone/child/` — mã nguồn agent (đếm giờ: `UsageTracker.kt`, `SessionLedger.kt`, phân loại game/media: `GamePackages.kt`, `MediaPackages.kt`; khóa/mở: `AgentService.kt`, `BlockAccessibilityService.kt`; LAN: `LanServer.kt`).
- `child/src/test/` — test JVM của agent (mỗi test là một `main()` độc lập).
- `parent/src/...` — tương tự cho app cha.
- `run-jvm-tests.sh` — chạy toàn bộ test JVM (13 suite).
- `run-tls-test.sh` — chạy riêng test tích hợp TLS.
- `child/build-manual.sh`, `parent/build-manual.sh` — pipeline build APK thủ công (aapt2 → kotlinc → d8 → zipalign → apksigner).

## Chạy test

Cần JDK 17 và Kotlin compiler (`kotlinc`) trên máy:

```bash
bash run-jvm-tests.sh            # tất cả 13 suite
bash run-jvm-tests.sh UsageTrackerTest GamePackagesTest   # chọn suite
```

Kết quả 0.3.21: 13 suite / 239 case PASS (child + parent biên dịch sạch `aapt2` + `kotlinc` + `d8 --min-api 30`).

## Build APK

Pipeline thủ công cần: JDK 17, Android SDK platform 34 + build-tools 34.0.0. Đường dẫn toolchain mặc định trỏ vào thư mục `tools/` cạnh project (KHÔNG kèm trong gói nguồn này — tải Android command-line tools + Temurin JDK 17 và đặt vào `tools/`, hoặc sửa đường dẫn trong `build-manual.sh`).

```bash
cd child && bash build-manual.sh   # ra child-debug.apk ở thư mục gốc project
cd parent && bash build-manual.sh  # ra parent-debug.apk
```

Lưu ý: các file `build.gradle.kts` vẫn có trong cây nguồn, nhưng trong môi trường làm việc hiện tại Gradle daemon không chạy được (lỗi loopback của máy ảo) nên pipeline thủ công ở trên là đường build chính thức.

## Chữ ký APK

APK ký bằng **debug keystore chuẩn Android** (`child/build/debug.keystore`, mật khẩu `android`), do `build-manual.sh` tự tạo nếu chưa có. File keystore này nằm trong thư mục `build/` nên không kèm trong gói nguồn. **Muốn cài đè lên bản đang chạy trên máy bé thì phải giữ nguyên file keystore đó** — tạo keystore mới sẽ đổi vân tay chữ ký và Android sẽ từ chối cài đè.

## Giới hạn đã biết

- Bằng chứng test ở trên là trên JVM/Linux; hành vi đếm giờ cuối cùng phải nghiệm thu trên máy thật (đặc biệt: phục hồi phiên sau khi tắt/mở máy ở 0.3.20).
- Module phát hiện phá hoại (tamper) và nhật ký sự kiện chi tiết chưa làm (đang hoãn theo kế hoạch).
