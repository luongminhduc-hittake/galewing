[English](README.md) | [Tiếng Việt](README.vi.md)

# Galewing

Phù phép kiếm rời khỏi tay bạn và đi săn.

![Galewing đang hoạt động — thanh kiếm rời tay người chơi và lao đi chém quái](docs/demo.gif)

[Xem bản đầy đủ 1080p](https://github.com/luongminhduc-hittake/galewing/releases/download/v1.0.0/galewing-demo-1080p.mp4)

Galewing biến một cú vung kiếm bình thường thành một lần triệu hồi. Thanh kiếm nhấc khỏi tay bạn,
tự bay tới kẻ địch gần nhất, né vật cản, và chém. Xong việc thì kiếm về tay.

---

## Tính năng nổi bật

- **Kiếm rời khỏi tay khi kích hoạt.** Một armor stand vô hình cầm chính thanh kiếm của bạn — đúng
  item đó, giữ nguyên phù phép và tên — và bay nó tới đích.
- **Tự tìm đường vòng qua vật cản.** Khi đường thẳng bị chắn, kiếm quét bảy hướng thay thế và đi
  theo hướng tốt nhất, thay vì đứng lại trước bức tường đầu tiên.
- **Xuyên qua mob không phải đích.** Chỉ đúng mục tiêu đang khoá mới ăn sát thương; mọi thứ nằm
  giữa đều bị bay xuyên qua, không bị gì.
- **Vệt hạt liền mạch.** Hạt được rải dọc đoạn đã bay, kể cả cú nhảy từ đích này sang đích kế, nên
  đường bay đọc ra như một nét liền chứ không phải từng cụm rời.
- **Đích luân phiên.** Kiếm xoay vòng qua các địch gần đó thay vì dồn vào con gần nhất, và nếu chỉ
  còn một đích thì chém tới chết.
- **Không cooldown kích hoạt.** Giới hạn duy nhất là một bầy mỗi người chơi, nên không chồng được
  hai bầy.
- **Không bao giờ mất kiếm.** Bản gốc được cất vào persistent data ngay lúc rời tay, và được trả lại
  khi bầy kết thúc, khi vào server, khi hồi sinh, và khi plugin tắt.

## Cài đặt

1. Bỏ `Galewing-1.0.0.jar` vào thư mục `plugins/` của server.
2. Khởi động server.
3. **Khởi động lại server một lần sau khi cài.** Phù phép được đăng ký bằng một datapack, và
   Minecraft chỉ đọc datapack lúc nạp world. `/reload` không đủ.

Galewing tự ghi datapack vào `<world>/datapacks/galewing/`. Bạn không phải bật gì trong
`server.properties`, và không phải chạy `/datapack`.

Cần Paper (hoặc bản fork của Paper như Leaf) **26.3+** và Java 25.

Giữa lần khởi động đầu và lần restart, thanh kiếm đã dùng được: kiếm phát bằng `/galewing give` chém
được ngay khi vào tay. Dòng phù phép trong tooltip và mục trong bàn phù phép xuất hiện sau khi
datapack được đọc, tức là sau lần restart đó.

## Lấy phù phép

| Ở đâu | Cách |
|---|---|
| Lệnh | `/galewing give <player>` đưa một thanh kiếm Galewing |
| Lệnh | `/galewing book <player>` đưa một quyển sách phù phép |
| Bàn phù phép | phù phép nằm trong `#minecraft:in_enchanting_table`, cấp 25–45 |
| Loot, giao dịch | phù phép nằm trong các tag loot và trade của vanilla |

## Lệnh

| Lệnh | Quyền | Việc nó làm |
|---|---|---|
| `/galewing give <player>` | `galewing.admin` | Đưa một thanh kiếm Galewing |
| `/galewing book <player>` | `galewing.admin` | Đưa một quyển sách phù phép Galewing |
| `/galewing reload` | `galewing.admin` | Nạp lại `config.yml` và file ngôn ngữ |

`galewing.admin` mặc định thuộc về operator. Người chơi không có quyền nhận một câu từ chối, không
phải im lặng.

## Cấu hình

Mọi thứ ảnh hưởng tới cảm giác của thanh kiếm đều nằm trong `config.yml`:

| Key | Mặc định | Nó điều khiển gì |
|---|---|---|
| `language` | `en` | Ngôn ngữ tin nhắn. Có sẵn: `en`, `vi` |
| `enchant.display-name` | `Galewing` | Tên trong bàn phù phép, trên item, trong tin nhắn |
| `combat.windup-ticks` | `30` | Số tick kiếm đứng cạnh bạn trước lần phóng đầu |
| `combat.lifetime-ticks` | `600` | Số tick bầy tồn tại |
| `combat.strike-cooldown-ticks` | `5` | Số tick tối thiểu giữa hai nhát chém |
| `combat.damage-scale` | `0.5` | Hệ số nhân lên sát thương của chính thanh kiếm |
| `combat.player-base-attack-damage` | `1.0` | Sát thương nền trước modifier của kiếm |
| `targeting.radius` | `16.0` | Bán kính tìm đích, và dây buộc của đích đang khoá |
| `targeting.rotation-refresh-ticks` | `20` | Số tick giữa hai lần dựng lại danh sách đích |
| `targeting.detour-retry-ticks` | `10` | Nhịp thử lại cho đích vừa hỏng đường |
| `flight.speed` | `1.6` | Tốc độ bay danh nghĩa, block mỗi tick |
| `flight.path-recompute-ticks` | `5` | Số tick giữa hai lần quét lại hướng |
| `flight.no-progress-ticks` | `20` | Số tick không tiến gần hơn thì quét lại |
| `trail.spacing` | `0.35` | Khoảng cách giữa hai hạt trail, block |
| `trail.jump-min` | `1.0` | Đoạn ngắn hơn mức này thì không vẽ |
| `trail.jump-max-points` | `92` | Trần số hạt cho một đoạn |
| `trail.spread` | `0.03` | Độ lệch ngẫu nhiên của mỗi hạt |
| `effects.trail-particle` | `END_ROD` | Hạt của trail |
| `effects.impact-particle` | `SWEEP_ATTACK` | Hạt của cú chém |
| `effects.impact-sound` | `ENTITY_DROWNED_SHOOT` | Âm thanh của cú chém |
| `effects.launch-sounds` | beacon/deactivate, drowned shoot, table use ×3 | Âm thanh lúc phóng |

Mọi giá trị đều được kiểm lúc đọc file. Giá trị ngoài khoảng được kéo về mức hợp lệ gần nhất và một
dòng cảnh báo nêu tên key, giá trị đọc được và giá trị dùng. Chỉ lỗi cú pháp mới làm file bị từ chối:
cấu hình đang chạy vẫn giữ nguyên và `/galewing reload` báo lỗi ra.

Áp dụng thay đổi bằng `/galewing reload`. Bầy đang bay giữ nguyên damage và tuổi thọ lúc nó bắt đầu;
mật độ trail, tốc độ và các giá trị chọn đích có hiệu lực ngay.

## Đổi ngôn ngữ

Tin nhắn nằm trong `lang/en.yml` và `lang/vi.yml`. Để đổi:

1. Đặt `language: vi` trong `config.yml`.
2. Chạy `/galewing reload`.

Key thiếu ở ngôn ngữ đã chọn sẽ rơi về tiếng Anh, nên bản dịch thiếu không bao giờ hiện ra thành key
thô. Muốn thêm ngôn ngữ, đặt một file trong thư mục `lang/` của jar với đúng bộ key như `en.yml` và
đặt `language` bằng tên của nó.

## Build

```bash
./gradlew build
```

Jar ra ở `build/libs/Galewing-1.0.0.jar`. Push kèm tag sẽ build trên GitHub Actions và đính jar vào
release.

## Giấy phép

MIT — xem [LICENSE](LICENSE). Tác giả: hittake.
