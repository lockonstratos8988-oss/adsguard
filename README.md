# AdsGuard

Pemblokir iklan dan pop-up untuk Android. **Tanpa root**, tanpa mengubah pengaturan DNS ponsel.

## Cara kerja

| Bagian | Teknik | Izin yang diminta |
|---|---|---|
| Filter iklan | `VpnService` lokal. Hanya pertanyaan DNS yang ditangkap (alamat DNS palsu `10.111.222.1`). Domain iklan dijawab "tidak ada", sisanya diteruskan ke DNS asli jaringanmu. Data tidak keluar ke server pihak ketiga. | Dialog persetujuan VPN (sekali) |
| Penutup pop-up | `AccessibilityService`. Mendeteksi layar iklan lalu menekan tombol "Tutup/Close/Skip ad/Lewati iklan/X", atau tombol Kembali kalau layarnya jelas Activity iklan. | Izin Aksesibilitas (sekali) |

## Build

1. Buka folder `AdsGuard` di Android Studio (versi terbaru, JDK 17 bawaan sudah cukup).
2. Tunggu Gradle sync. Kalau diminta upgrade plugin Android Gradle atau Gradle, setujui saja.
3. Colok ponsel (aktifkan USB debugging) lalu tekan Run, atau Build > Build APK(s) lalu pasang APK-nya.

## Pemakaian

1. Buka AdsGuard, tekan **Aktifkan filter iklan**, setujui dialog VPN.
2. Tekan **Perbarui daftar iklan** sekali untuk mengunduh daftar domain yang jauh lebih lengkap (StevenBlack hosts).
3. Tekan **Buka pengaturan Aksesibilitas**, pilih AdsGuard, aktifkan.
   Di Android 13 ke atas, kalau pilihannya abu-abu: Info aplikasi AdsGuard > menu titik tiga > **Izinkan setelan terbatas**, lalu ulangi.
4. Agar tidak dimatikan sistem: Pengaturan > Baterai > AdsGuard > **Tanpa pembatasan**.

## Keterbatasan (harap dibaca)

- **Pop-up di dalam situs di browser tidak bisa dihapus oleh filter DNS.** Kalau iklan dan kontennya berasal dari domain yang sama, tidak ada yang bisa diblokir lewat DNS. Untuk browser, pakai **Firefox + uBlock Origin** atau **Brave**, dan di Chrome aktifkan Setelan situs > Pop-up dan pengalihan = diblokir.
- Chrome dengan **"Gunakan DNS aman"** (DNS-over-HTTPS) dan **DNS Pribadi** mode nama host di pengaturan Android melewati filter ini. Kalau iklan browser tetap muncul, matikan salah satunya.
- Iklan yang disajikan dari domain yang sama dengan kontennya (mis. sebagian iklan YouTube) tidak bisa diblokir lewat DNS.
- DNS lewat TCP dan IPv6 tidak ditangani. Pada praktiknya hampir semua pencarian DNS memakai UDP/IPv4.
- Penutup pop-up memakai heuristik. Aplikasi yang tombol tutupnya hanya ikon tanpa label tidak akan terdeteksi, kecuali Activity iklannya dikenali. Aplikasi yang dikecualikan ada di `EXCLUDED_PREFIXES` pada `PopupBlockerService.kt`, tambahkan paket aplikasi (mis. bank) di situ kalau perlu.
- Pop-up yang muncul di luar aplikasi apa pun (layar kunci, notifikasi iklan) hampir selalu dari satu aplikasi yang terpasang. Cek Pengaturan > Aplikasi > Akses khusus > **Tampil di atas aplikasi lain**, dan copot aplikasi yang mencurigakan.

## Ubin Pengaturan Cepat dan jeda sementara

- **Ubin:** panel Pengaturan Cepat > ikon pensil > seret ubin *AdsGuard*. Ketuk untuk hidup/mati. Kalau izin VPN belum pernah disetujui, ketukan pertama membuka aplikasi untuk persetujuan.
- **Jeda:** *Jeda 15 menit* / *Jeda 1 jam* di layar utama, atau tombol *Jeda 15 menit* di notifikasi. VPN ditutup sepenuhnya selama jeda, lalu menyala lagi sendiri (atau tekan *Lanjutkan*). Kalau proses dimatikan sistem saat jeda, layanan yang dinyalakan ulang langsung memfilter lagi (bawaan aman).
- **Aplikasi dikecualikan:** ada pencarian dan tombol *Pilih otomatis bank dan dompet digital*. Pencocokan memakai nama aplikasi dan nama paket, jadi selalu periksa hasilnya.

## Pembaruan daftar dan mulai otomatis

Saat filter dinyalakan, AdsGuard mengunduh daftar iklan terbaru di latar belakang kalau belum pernah diunduh atau sudah lebih dari 7 hari. Opsi *Mulai otomatis saat hp dinyalakan* menyalakan filter lagi setelah hp menyala (butuh izin VPN yang sudah disetujui; di sebagian merek hp juga perlu izin Autostart dan hemat baterai Tanpa batasan). Riwayat versi ada di `CHANGELOG.md`.

## Aplikasi dikecualikan

Kalau satu aplikasi (mis. absensi kantor atau bank) gagal login atau menolak jalan saat filter aktif, buka *Aplikasi dikecualikan* di layar utama dan centang aplikasinya. Aplikasi itu tidak lagi lewat VPN lokal AdsGuard: DNS-nya langsung dari jaringan, dan sistem tidak menganggapnya memakai VPN. Konsekuensinya iklan di dalam aplikasi itu tidak diblokir. Aplikasi yang memeriksa daftar antarmuka jaringan (mencari `tun0`) masih bisa mendeteksi VPN. Alternatifnya matikan filter selama login.

## AdGuard DNS sebagai filter tambahan

Setiap pertanyaan DNS yang lolos dari daftar lokal ditanyakan ke AdGuard DNS lewat HTTPS (`https://dns.adguard-dns.com/dns-query`, port 443). Jawaban "terblokir" dari AdGuard (REFUSED atau alamat 0.0.0.0) diubah jadi NXDOMAIN untuk aplikasi.

Beda dengan memasang DNS Pribadi di pengaturan Android (port 853, diputus kalau diblokir jaringan), di sini AdGuard hanya filter tambahan:
- AdGuard tidak terjangkau, atau jawabannya NXDOMAIN/SERVFAIL (mis. nama internal kantor): pertanyaan diteruskan ke DNS jaringan seperti biasa.
- Nama tanpa titik dan akhiran `.local`, `.lan`, `.internal`, `.intranet`, `.corp`, `.home` tidak pernah dikirim ke AdGuard.
- 3 kegagalan beruntun menjeda AdGuard 5 menit supaya tidak melambat.
- Domain yang diblokir salah bisa diizinkan lewat *Lihat aktivitas DNS* > *Izinkan*.
- Saklar di layar utama mematikan seluruh fitur ini.

## Kalau masih ada iklan yang lolos

1. **Cari domainnya.** Buka AdsGuard > *Lihat aktivitas DNS*. Buka aplikasi yang menampilkan iklan, kembali ke sini, tekan *Segarkan*, lalu tekan *Blokir* pada domain yang jelas milik iklan (mengandung ads, ad, track, banner, atau nama jaringan iklan). Tutup paksa aplikasinya lalu buka lagi supaya cache DNS hilang. Tombol *Izinkan* membatalkan blokir buatanmu.
2. **Rekam layar iklan.** Tekan *Rekam layar iklan (30 detik)*, buka aplikasi sampai iklan muncul, kembali, lalu *Bagikan hasil rekaman*. Isinya daftar elemen layar (jenis, id, teks, posisi). Periksa dulu sebelum dibagikan. Dipakai untuk membuat aturan penutup yang tepat.
3. Iklan yang memakai DNS sendiri (DNS-over-HTTPS di dalam aplikasi, alamat IP tertanam) atau Private DNS mode nama host tidak bisa diblokir oleh filter ini. Penutup pop-up tetap mencoba menutupnya.

## Cara penutup pop-up memilih layar iklan

Layar dianggap iklan layar penuh kalau ada lencana *Ad/Iklan/Advertisement* di bagian atas dan tombol ajakan (*Open, Install, Buka, ...*) di bagian bawah, atau nama jendelanya cocok dengan pola iklan. Di layar seperti itu AdsGuard menekan tombol tutup/lewati (berdasarkan label, id, atau ikon kecil di pojok atas) dan mengecek ulang tiap detik selama hitung mundur. Kalau tidak ada tombol tutup setelah sekitar 4 detik, AdsGuard menekan Kembali satu kali. Kalau ini salah menutup layar yang bukan iklan, tambahkan paket aplikasinya ke `EXCLUDED_PREFIXES`.

## Struktur

```
app/src/main/java/com/adshield/app/
  MainActivity.kt          layar utama (UI dibuat lewat kode, tanpa layout XML)
  AdBlockVpnService.kt     VPN lokal + penerusan DNS
  DnsPacket.kt             parser pertanyaan DNS + pembuat jawaban NXDOMAIN
  BlockList.kt             daftar domain iklan + pembaruan
  PopupBlockerService.kt   penutup pop-up
  AdDump.kt                perekam struktur layar untuk diagnosis
  LogActivity.kt           layar Aktivitas DNS (lihat dan blokir domain)
app/src/main/assets/blocklist.txt   daftar awal
```
