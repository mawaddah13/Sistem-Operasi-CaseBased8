# Sistem-Operasi-CaseBased8

Repositori ini berisi kode sumber simulator antrean transaksi Kartu Rencana Studi (KRS), data hasil eksperimen, serta grafik evaluasi kinerja sistem yang disusun untuk Asesmen Sumatif.

> **Catatan:** Seluruh angka berasal dari simulasi dengan parameter asumsi, bukan hasil pengukuran server SIAKAD.

## Anggota Kelompok 5
* Andi Talista Anindya
* Anita Aminarti H.
* Mawaddah Fajri Lahamuddin
* Rasyah Azizah Ode

---

## Ringkasan Skenario Eksperimen
Simulasi menjalankan model antrean FCFS (*First-Come, First-Served*) pada CPU multi-inti dan satu disk dengan beban kerja campuran (60% transaksi *Lihat jadwal* dan 40% *Simpan KRS*). Total terdapat **85 percobaan** (5 ulangan per kombinasi) dengan benih acak tetap (`73000 + 100 * beban + nomor_ulangan`) selama 270 detik waktu simulasi (30 detik pemanasan + 240 detik pengamatan).

| Kode | Konfigurasi | Tingkat Beban (req/s) | Hipotesis yang Diuji |
| :--- | :--- | :--- | :--- |
| **A** | 2 inti CPU, parameter layanan awal | 12, 24, 36, 48, 54, 60, 66, 72 | Kondisi awal (pembanding) |
| **B** | 3 inti CPU (+1 inti) | 12, 54, 72 | Kapasitas komputasi perlu ditambah |
| **C** | Waktu validasi × 0,25 (−75%) | 12, 54, 72 | Beban validasi aplikasi dapat dioptimasi |
| **D** | Waktu layanan disk × 0,50 (2× cepat) | 12, 54, 72 | Penyimpanan (I/O) perlu dipercepat |

---

## Struktur Repositori
```
├── README.md
├── ModelKrs.java            # kode simulator (satu file)
├── ModelKrs.class           # hasil kompilasi javac (dibuat otomatis)
├── ModelKrs$Grafik.class    # hasil kompilasi class Grafik (dibuat otomatis)
└── eksperimen_krs_java/     # hasil simulasi (dibuat otomatis saat program dijalankan)
    ├── per_ulangan.csv      # 1 baris = 1 percobaan (85 baris)
    ├── ringkasan.csv        # rerata 5 ulangan per kombinasi (17 baris)
    ├── sampel_per_detik.csv # keadaan antrean CPU/disk tiap detik
    ├── permintaan.csv.gz    # log 942.983 permintaan (terkompresi)
    ├── lingkungan.txt       # versi Java yang dipakai
    ├── g1.png               # waktu respons vs utilisasi CPU
    ├── g2.png               # utilisasi CPU dan disk vs beban
    └── g3.png               # p95 tiap skenario pada 72 req/s
```

---

## Cara Menjalankan Simulasi
Simulator memerlukan **JDK 11 atau lebih baru** (diuji pada OpenJDK 21) dan tidak memakai pustaka eksternal. Antrean memakai `PriorityQueue`, bilangan acak memakai `SplittableRandom`, dan grafik digambar dengan `Java2D`. Jalankan perintah berikut dari folder utama repositori:

```bash
java -version
java ModelKrs.java
```

Program akan mencetak ringkasan hasil di terminal dan menyimpan semua CSV serta grafik ke folder `eksperimen_krs_java/`. Karena benih acak tetap, hasilnya selalu sama setiap kali dijalankan.

File `permintaan.csv.gz` dapat dibuka dengan mengekstraknya terlebih dahulu (misalnya klik kanan → *Extract Here* di WinRAR/7-Zip).

---

## Hasil Utama (beban puncak 72 req/s)

| Skenario | p95 (detik) | Gagal (> 12 s) | CPU | Disk |
| :--- | ---: | ---: | ---: | ---: |
| A (awal) | 41,78 | 79,9% | 100,0% | 37,2% |
| B (+1 inti) | 0,237 | 0% | 77,4% | 43,3% |
| C (validasi −75%) | 0,140 | 0% | 70,9% | 43,3% |
| D (disk 2× cepat) | 41,77 | 79,9% | 100,0% | 18,6% |

Pembatas utama adalah **CPU**. Mempercepat disk tidak memperbaiki waktu respons, sedangkan menambah inti CPU atau mengoptimasi validasi memenuhi target p95 ≤ 1 detik.