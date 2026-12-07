/*
 * alur model: permintaan datang -> antre di cpu (fcfs, beberapa inti)
 *             -> antre di disk (fcfs, 1 pelayan) -> selesai.
 */
import java.awt.*;
import java.awt.geom.Line2D;
import java.awt.image.BufferedImage;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.List;
import java.util.zip.GZIPOutputStream;
import javax.imageio.ImageIO;

public class ModelKrs {

    // parameter eksperimen (satuan waktu: detik)
    // tiap percobaan: 30 s pemanasan + 240 s pengamatan = 270 s.
    // respons lebih dari 12 s dihitung gagal (timeout dari sisi pengguna).
    static final double WARM = 30, DURASI = 240, AKHIR = WARM + DURASI, TIMEOUT = 12;
    // tingkat beban yang diuji (permintaan per detik)
    static final int[] BEBAN = {12, 24, 36, 48, 54, 60, 66, 72};
    // a = kondisi awal, b = tambah 1 inti, c = validasi dipangkas 75%, d = disk 2x lebih cepat
    static final String[] SKENARIO = {"A", "B", "C", "D"};
    // isi tiap baris: {jumlah inti cpu, pengali waktu validasi, pengali waktu disk}
    // tiap skenario hanya mengubah satu angka dari kondisi awal
    static final double[][] PARAM = {{2, 1, 1}, {3, 1, 1}, {2, 0.25, 1}, {2, 1, 0.5}};
    // 40% transaksi adalah simpan krs, sisanya (60%) lihat jadwal
    static final double P_SIMPAN = 0.40;
    // rata-rata waktu layanan per jenis transaksi (detik), misalnya 0.014 = 14 ms.
    // rata-rata tertimbang cpu = 32,4 ms, jadi kapasitas 2 inti = 2 / 0,0324 = 61,73 req/s
    static final double CPU_DASAR_LIHAT = 0.014, CPU_DASAR_SIMPAN = 0.018;
    static final double VALID_LIHAT = 0.004, VALID_SIMPAN = 0.036;
    static final double DISK_LIHAT = 0.004, DISK_SIMPAN = 0.009;

    // nama kolom hasil satu percobaan; urutannya sama dengan isi array v di jalankan()
    static final String[] KOLOM = {"n", "lambda_aktual", "throughput", "throughput_sukses", "mean",
        "p50", "p95", "p99", "gagal", "lebih10", "cpu", "disk", "qcpu", "qdisk", "L", "L_sample",
        "mem_puncak", "tunggu_cpu", "tunggu_disk", "layanan_cpu", "layanan_disk",
        "layanan_validasi", "sisa"};

    // antrean fcfs (siapa datang duluan, dilayani duluan) dengan banyak pelayan.
    // tiap permintaan dilayani oleh pelayan (inti) yang paling cepat bebas.
    // priority queue menyimpan "jam bebas" tiap pelayan; yang paling kecil selalu di depan.
    // hasilnya: waktu mulai dan waktu selesai layanan untuk setiap permintaan.
    static void fcfs(double[] datang, double[] layanan, int server, double[] mulai, double[] selesai) {
        int n = datang.length;
        Integer[] urut = new Integer[n];
        for (int i = 0; i < n; i++) urut[i] = i;
        Arrays.sort(urut, Comparator.comparingDouble(i -> datang[i])); // urut waktu datang (stabil)
        PriorityQueue<Double> bebas = new PriorityQueue<>();
        for (int s = 0; s < server; s++) bebas.add(0.0); // awalnya semua pelayan bebas di detik 0
        for (int i : urut) {
            double siap = bebas.poll(); // ambil pelayan yang paling cepat bebas
            mulai[i] = Math.max(datang[i], siap); // kalau pelayan masih sibuk, permintaan harus menunggu
            selesai[i] = mulai[i] + layanan[i];
            bebas.add(selesai[i]);
        }
    }

    // fungsi bantu

    // total waktu interval [a,b] yang jatuh di dalam jendela pengamatan (detik 30 sampai 270).
    // dipakai untuk menghitung utilisasi dan panjang antrean rata-rata.
    static double luas(double[] a, double[] b) {
        double s = 0;
        for (int i = 0; i < a.length; i++)
            s += Math.max(0, Math.min(b[i], AKHIR) - Math.max(a[i], WARM));
        return s;
    }

    static int batasAtas(double[] x, double t) { // pencarian biner: indeks pertama dengan nilai > t
        int lo = 0, hi = x.length;
        while (lo < hi) { int m = (lo + hi) >>> 1; if (x[m] <= t) lo = m + 1; else hi = m; }
        return lo;
    }

    // jumlah permintaan yang sudah masuk interval pada detik t, tetapi belum keluar
    static int cacah(double[] aUrut, double[] bUrut, double t) {
        return batasAtas(aUrut, t) - batasAtas(bUrut, t);
    }

    // persentil dengan interpolasi linear (hasilnya sama dengan numpy method="linear")
    static double persentil(double[] terurut, double p) {
        double idx = (terurut.length - 1) * p / 100.0;
        int lo = (int) Math.floor(idx), hi = (int) Math.ceil(idx);
        return terurut[lo] + (terurut[hi] - terurut[lo]) * (idx - lo);
    }

    // salin array lalu urutkan; array aslinya tidak ikut berubah
    static double[] urutSalin(double[] x) { double[] y = x.clone(); Arrays.sort(y); return y; }

    // satu percobaan = satu skenario, satu beban, satu ulangan.
    // benih acak = 73000 + 100 x beban + ulangan, jadi semua skenario mendapat pola kedatangan yang sama.
    static double[] jalankan(int beban, int ulangan, int sk, PrintWriter raw, PrintWriter sampel) {
        double cores = PARAM[sk][0], faktorValid = PARAM[sk][1], faktorDisk = PARAM[sk][2];
        SplittableRandom rng = new SplittableRandom(73000L + beban * 100L + ulangan);

        // langkah 1: waktu kedatangan (proses poisson).
        // jarak antarkedatangan diacak dari distribusi eksponensial dengan rata-rata 1/beban detik.
        // pembangkitan berhenti di detik 270.
        List<Double> tmp = new ArrayList<>();
        double t = 0;
        while (true) {
            t += -Math.log(1 - rng.nextDouble()) / beban;
            if (t >= AKHIR) break;
            tmp.add(t);
        }
        int n = tmp.size();
        double[] a = new double[n], cpu = new double[n], disk = new double[n], valid = new double[n];
        boolean[] simpan = new boolean[n];
        // langkah 2: tentukan jenis tiap permintaan (true = simpan krs, false = lihat jadwal)
        for (int i = 0; i < n; i++) {
            a[i] = tmp.get(i);
            simpan[i] = rng.nextDouble() < P_SIMPAN;
        }
        // langkah 3: waktu layanan cpu = bagian dasar + bagian validasi.
        // skenario c hanya mengecilkan bagian validasi (dikali 0,25).
        for (int i = 0; i < n; i++) {
            double f = -Math.log(1 - rng.nextDouble());            // pengali acak yang sama untuk dasar dan validasi
            double dasar = (simpan[i] ? CPU_DASAR_SIMPAN : CPU_DASAR_LIHAT) * f;
            double v = (simpan[i] ? VALID_SIMPAN : VALID_LIHAT) * f;
            valid[i] = v * faktorValid;
            cpu[i] = dasar + valid[i];
        }
        // langkah 4: waktu layanan disk (acak eksponensial); skenario d mengalikannya dengan 0,5
        for (int i = 0; i < n; i++) {
            double e = -Math.log(1 - rng.nextDouble());
            disk[i] = e * (simpan[i] ? DISK_SIMPAN : DISK_LIHAT) * faktorDisk;
        }

        // langkah 5: jalankan dua antrean berurutan.
        // cs/ce = mulai/selesai di cpu, ds/de = mulai/selesai di disk.
        // waktu selesai di cpu menjadi waktu datang di disk.
        double[] cs = new double[n], ce = new double[n], ds = new double[n], de = new double[n];
        fcfs(a, cpu, (int) cores, cs, ce);
        fcfs(ce, disk, 1, ds, de);

        // waktu respons = selesai di disk - waktu datang
        double[] r = new double[n];
        for (int i = 0; i < n; i++) r[i] = de[i] - a[i];

        // langkah 6: statistik hanya untuk permintaan yang datang setelah pemanasan (detik 30 ke atas)
        int m = 0;
        for (int i = 0; i < n; i++) if (a[i] >= WARM) m++;
        double[] rm = new double[m];
        double jml = 0, gagal = 0, l10 = 0, tCpu = 0, tDisk = 0, lCpu = 0, lDisk = 0, lVal = 0;
        int k = 0, selesaiJendela = 0, selesaiSukses = 0;
        for (int i = 0; i < n; i++) {
            if (a[i] >= WARM) {
                rm[k++] = r[i];
                jml += r[i];
                if (r[i] > TIMEOUT) gagal++;
                if (r[i] > 10) l10++;
                tCpu += cs[i] - a[i];
                tDisk += ds[i] - ce[i];
                lCpu += cpu[i]; lDisk += disk[i]; lVal += valid[i];
            }
            // throughput dihitung dari permintaan yang selesai di dalam jendela pengamatan
            if (de[i] >= WARM && de[i] < AKHIR) {
                selesaiJendela++;
                if (r[i] <= TIMEOUT) selesaiSukses++;
            }
        }
        double[] ru = urutSalin(rm);

        // langkah 7: catat keadaan sistem tiap detik ke sampel_per_detik.csv.
        // ram model hanya perkiraan: 2048 mb + 4 mb per permintaan yang masih di sistem.
        double[] aU = urutSalin(a), csU = urutSalin(cs), ceU = urutSalin(ce),
                 dsU = urutSalin(ds), deU = urutSalin(de);
        double Lsum = 0, Lmax = 0;
        int detik = (int) DURASI;
        for (int s = 1; s <= detik; s++) {
            double ts = WARM + s;
            int L = cacah(aU, deU, ts), Qc = cacah(aU, csU, ts), Qd = cacah(ceU, dsU, ts);
            int sibukCpu = cacah(csU, ceU, ts), sibukDisk = cacah(dsU, deU, ts);
            Lsum += L; Lmax = Math.max(Lmax, L);
            sampel.printf(Locale.ROOT, "%s,%d,%d,%d,%d,%d,%d,%d,%d,%d,%.0f%n", SKENARIO[sk], beban, ulangan,
                (int) ts, sibukCpu, (int) cores, sibukDisk, Qc, Qd, L, 2048 + 4.0 * L);
        }

        // langkah 8: catat setiap permintaan ke permintaan.csv.gz
        for (int i = 0; i < n; i++) {
            if (a[i] < WARM) continue;
            raw.printf(Locale.ROOT, "%s,%d,%d,%d,%s,%.6f,%.6f,%.6f,%.6f,%.6f,%.6f,%d%n", SKENARIO[sk], beban,
                ulangan, i, simpan[i] ? "simpan" : "lihat", a[i], cs[i], ce[i], ds[i], de[i], r[i],
                r[i] > TIMEOUT ? 1 : 0);
        }

        // langkah 9: kumpulkan hasil percobaan (urutannya sama dengan nama kolom di atas)
        double[] v = new double[KOLOM.length];
        v[0] = m;
        v[1] = m / DURASI;
        v[2] = selesaiJendela / DURASI;
        v[3] = selesaiSukses / DURASI;
        v[4] = jml / m;
        // persentil waktu respons: p50, p95, p99
        v[5] = persentil(ru, 50); v[6] = persentil(ru, 95); v[7] = persentil(ru, 99);
        // persen gagal (> 12 s) dan persen respons > 10 s
        v[8] = gagal / m * 100; v[9] = l10 / m * 100;
        // utilisasi (%) = waktu sibuk / (lama pengamatan x jumlah pelayan)
        v[10] = luas(cs, ce) / DURASI / cores * 100;
        v[11] = luas(ds, de) / DURASI * 100;
        // panjang antrean rata-rata cpu dan disk, lalu jumlah rata-rata di sistem (untuk hukum little)
        v[12] = luas(a, cs) / DURASI; v[13] = luas(ce, ds) / DURASI;
        v[14] = luas(a, de) / DURASI; v[15] = Lsum / detik;
        // memori puncak model dalam persen dari ram 8 gib
        v[16] = (2048 + 4 * Lmax) / 8192 * 100;
        v[17] = tCpu / m; v[18] = tDisk / m;
        v[19] = lCpu / m; v[20] = lDisk / m; v[21] = lVal / m;
        // permintaan yang belum selesai saat pengamatan berakhir
        v[22] = cacah(aU, deU, AKHIR);
        return v;
    }

    // program utama
    public static void main(String[] args) throws Exception {
        Path out = Paths.get("eksperimen_krs_java");
        Files.createDirectories(out); // buat folder hasil kalau belum ada

        // rencana: a di 8 beban; b, c, d di 12, 54, 72 req/s.
        // (8 + 3 x 3) kombinasi x 5 ulangan = 85 percobaan.
        List<int[]> rencana = new ArrayList<>();
        for (int b : BEBAN) rencana.add(new int[]{0, b});
        for (int s = 1; s < 4; s++) for (int b : new int[]{12, 54, 72}) rencana.add(new int[]{s, b});

        List<double[]> hasil = new ArrayList<>();
        List<int[]> kunci = new ArrayList<>();
        long totalPermintaan = 0;

        // jalankan semua percobaan sambil menulis log per permintaan dan sampel per detik
        try (PrintWriter raw = new PrintWriter(new OutputStreamWriter(new GZIPOutputStream(
                 new FileOutputStream(out.resolve("permintaan.csv.gz").toFile())), StandardCharsets.UTF_8));
             PrintWriter sampel = new PrintWriter(Files.newBufferedWriter(out.resolve("sampel_per_detik.csv")))) {
            raw.println("skenario,beban,ulangan,id,jenis,datang_s,mulai_cpu_s,selesai_cpu_s,mulai_disk_s,selesai_s,respons_s,gagal");
            sampel.println("skenario,beban,ulangan,detik,cpu_sibuk,cpu_total,disk_sibuk,antre_cpu,antre_disk,dalam_sistem,ram_model_mb");
            for (int[] p : rencana) {
                for (int u = 1; u <= 5; u++) {
                    double[] v = jalankan(p[1], u, p[0], raw, sampel);
                    hasil.add(v); kunci.add(new int[]{p[0], p[1], u});
                    totalPermintaan += (long) v[0];
                }
            }
        }

        // per_ulangan.csv: satu baris = satu percobaan (85 baris)
        try (PrintWriter w = new PrintWriter(Files.newBufferedWriter(out.resolve("per_ulangan.csv")))) {
            w.println("skenario,beban,ulangan," + String.join(",", KOLOM));
            for (int i = 0; i < hasil.size(); i++) {
                int[] k = kunci.get(i);
                StringBuilder sb = new StringBuilder(SKENARIO[k[0]] + "," + k[1] + "," + k[2]);
                for (double x : hasil.get(i)) sb.append(String.format(Locale.ROOT, ",%.9g", x));
                w.println(sb);
            }
        }

        // ringkasan.csv: rerata lima ulangan + simpangan baku p95 (17 baris)
        Map<String, double[]> rerata = new LinkedHashMap<>();
        Map<String, Double> sdP95 = new LinkedHashMap<>();
        for (int[] p : rencana) {
            double[] sum = new double[KOLOM.length];
            List<Double> p95 = new ArrayList<>();
            for (int i = 0; i < hasil.size(); i++) {
                int[] k = kunci.get(i);
                if (k[0] == p[0] && k[1] == p[1]) {
                    for (int j = 0; j < sum.length; j++) sum[j] += hasil.get(i)[j] / 5;
                    p95.add(hasil.get(i)[6]);
                }
            }
            double mu = p95.stream().mapToDouble(d -> d).average().orElse(0);
            double var = p95.stream().mapToDouble(d -> (d - mu) * (d - mu)).sum() / (p95.size() - 1);
            String key = SKENARIO[p[0]] + "|" + p[1];
            rerata.put(key, sum); sdP95.put(key, Math.sqrt(var));
        }
        try (PrintWriter w = new PrintWriter(Files.newBufferedWriter(out.resolve("ringkasan.csv")))) {
            w.println("skenario,beban," + String.join(",", KOLOM) + ",sd_p95");
            for (String key : rerata.keySet()) {
                String[] kp = key.split("\\|");
                StringBuilder sb = new StringBuilder(kp[0] + "," + kp[1]);
                for (double x : rerata.get(key)) sb.append(String.format(Locale.ROOT, ",%.9g", x));
                sb.append(String.format(Locale.ROOT, ",%.9g", sdP95.get(key)));
                w.println(sb);
            }
        }

        // grafik: ambil rerata skenario a di tiap tingkat beban
        double[] xb = new double[BEBAN.length];
        double[][] y = new double[7][BEBAN.length]; // baris 0-4: cpu, disk, p50, p95, p99
        for (int i = 0; i < BEBAN.length; i++) {
            double[] v = rerata.get("A|" + BEBAN[i]);
            xb[i] = BEBAN[i]; y[0][i] = v[10]; y[1][i] = v[11]; y[2][i] = v[5]; y[3][i] = v[6]; y[4][i] = v[7];
        }
        double[] cpuUtil = y[0];
        // g1: waktu respons vs utilisasi cpu (sumbu y skala log, garis batas 10 s)
        Grafik.garis(out.resolve("g1.png").toFile(), "Utilisasi CPU dalam model (%)", "Waktu respons (detik)",
            cpuUtil, new double[][]{y[2], y[3], y[4]}, new String[]{"p50", "p95", "p99"}, true,
            new double[]{0.01, 0.1, 1, 10, 100}, 10, "batas 10 s", new double[]{20, 40, 60, 80, 100}, 15, 105);
        // g2: utilisasi cpu dan disk vs beban (garis ambang 80%)
        Grafik.garis(out.resolve("g2.png").toFile(), "Beban target (permintaan/detik)", "Utilisasi (%)",
            xb, new double[][]{y[0], y[1]}, new String[]{"CPU", "Disk"}, false,
            new double[]{0, 20, 40, 60, 80, 100}, 80, "Ambang 80%", new double[]{12, 24, 36, 48, 60, 72}, 8, 76);
        // g3: p95 tiap skenario pada beban puncak 72 req/s, dengan simpangan baku
        double[] p95Puncak = new double[4], sdPuncak = new double[4];
        for (int s = 0; s < 4; s++) { p95Puncak[s] = rerata.get(SKENARIO[s] + "|72")[6]; sdPuncak[s] = sdP95.get(SKENARIO[s] + "|72"); }
        Grafik.batang(out.resolve("g3.png").toFile(), SKENARIO, p95Puncak, sdPuncak);

        // catat versi java yang dipakai
        Files.writeString(out.resolve("lingkungan.txt"), "Java " + System.getProperty("java.version")
            + "\n" + System.getProperty("java.vm.name") + "\n");
        // cetak ringkasan ke terminal (isinya sama dengan ringkasan.csv)
        System.out.printf(Locale.ROOT, "%d percobaan; %d permintaan pengamatan%n", hasil.size(), totalPermintaan);
        System.out.println("skenario beban   n  lambda  X  p50 p95 p99 gagal% cpu% disk%");
        for (String key : rerata.keySet()) {
            double[] v = rerata.get(key);
            System.out.printf(Locale.ROOT, "%s %s n=%.0f lam=%.2f X=%.2f p50=%.3f p95=%.3f p99=%.3f g=%.2f cpu=%.1f disk=%.1f%n",
                key.split("\\|")[0], key.split("\\|")[1], v[0], v[1], v[2], v[5], v[6], v[7], v[8], v[10], v[11]);
        }
    }

    // grafik sederhana dengan java2d (tanpa library tambahan).
    // tiap grafik digambar manual di kanvas kosong, lalu disimpan sebagai file png.
    static class Grafik {
        // warna seri: biru, oranye, hijau
        static final Color[] WARNA = {new Color(31, 119, 180), new Color(255, 127, 14), new Color(44, 160, 44)};
        // ukuran kanvas dalam piksel: lebar, tinggi, margin kiri, kanan, atas, bawah
        static final int W = 1110, H = 525, KI = 95, KA = 25, AT = 25, BW = 85;

        // format angka di sumbu: bilangan bulat tanpa koma, desimal pakai koma (gaya indonesia)
        static String fmt(double v) {
            if (v == Math.rint(v)) return String.valueOf((long) v);
            return String.format(Locale.forLanguageTag("id-ID"), "%s", v).replace('.', ',');
        }

        // grafik garis: x = nilai sumbu datar, ys = satu atau beberapa seri data.
        // hgaris = posisi garis putus-putus horizontal (batas atau ambang).
        static void garis(File f, String xl, String yl, double[] x, double[][] ys, String[] nama, boolean logY,
                          double[] yTicks, double hGaris, String hNama, double[] xTicks, double xMin, double xMax) throws IOException {
            BufferedImage img = new BufferedImage(W, H, BufferedImage.TYPE_INT_RGB);
            Graphics2D g = img.createGraphics();
            siap(g);
            double yMin = yTicks[0], yMax = yTicks[yTicks.length - 1];
            if (logY) { yMin = Math.log10(yTicks[0]); yMax = Math.log10(yTicks[yTicks.length - 1]); }
            final double y0 = yMin, y1 = yMax;
            // px dan py mengubah nilai data menjadi posisi piksel di kanvas.
            // py dibalik karena piksel 0 ada di atas, padahal nilai kecil harus di bawah.
            java.util.function.DoubleUnaryOperator px = v -> KI + (v - xMin) / (xMax - xMin) * (W - KI - KA);
            java.util.function.DoubleUnaryOperator py = v -> {
                double q = logY ? Math.log10(v) : v;
                return H - BW - (q - y0) / (y1 - y0) * (H - BW - AT);
            };
            kerangka(g, xl, yl);
            g.setFont(new Font("SansSerif", Font.PLAIN, 20));
            for (double t : yTicks) { // garis bantu dan label sumbu y
                int yy = (int) py.applyAsDouble(t);
                g.setColor(new Color(225, 225, 225)); g.drawLine(KI, yy, W - KA, yy);
                g.setColor(Color.BLACK); String s = fmt(t); g.drawString(s, KI - 10 - g.getFontMetrics().stringWidth(s), yy + 7);
            }
            for (double t : xTicks) {
                int xx = (int) px.applyAsDouble(t);
                g.setColor(new Color(225, 225, 225)); g.drawLine(xx, AT, xx, H - BW);
                g.setColor(Color.BLACK); String s = fmt(t); g.drawString(s, xx - g.getFontMetrics().stringWidth(s) / 2, H - BW + 28);
            }
            // garis putus-putus horizontal (batas 10 s atau ambang 80%)
            g.setColor(Color.GRAY);
            g.setStroke(new BasicStroke(2f, BasicStroke.CAP_BUTT, BasicStroke.JOIN_MITER, 10f, new float[]{8, 6}, 0));
            int hy = (int) py.applyAsDouble(hGaris);
            g.drawLine(KI, hy, W - KA, hy);
            // tiap seri: gambar garis antar titik, lalu titik bulat di setiap data
            g.setStroke(new BasicStroke(3f));
            for (int s = 0; s < ys.length; s++) {
                g.setColor(WARNA[s]);
                for (int i = 0; i < x.length; i++) {
                    int cx = (int) px.applyAsDouble(x[i]), cy = (int) py.applyAsDouble(ys[s][i]);
                    if (i > 0) g.draw(new Line2D.Double(px.applyAsDouble(x[i - 1]), py.applyAsDouble(ys[s][i - 1]), cx, cy));
                }
                for (int i = 0; i < x.length; i++)
                    g.fillOval((int) px.applyAsDouble(x[i]) - 6, (int) py.applyAsDouble(ys[s][i]) - 6, 12, 12);
            }
            // legenda di kiri atas
            int lx = KI + 20, ly = AT + 15;
            g.setFont(new Font("SansSerif", Font.PLAIN, 19));
            String[] semua = Arrays.copyOf(nama, nama.length + 1); semua[nama.length] = hNama;
            g.setColor(Color.WHITE); g.fillRect(lx - 8, ly - 10, 120 + 105 * semua.length, 38);
            g.setColor(Color.LIGHT_GRAY); g.drawRect(lx - 8, ly - 10, 120 + 105 * semua.length, 38);
            int cx = lx;
            for (int s = 0; s < semua.length; s++) {
                if (s < nama.length) { g.setColor(WARNA[s]); g.setStroke(new BasicStroke(3f)); g.drawLine(cx, ly + 9, cx + 30, ly + 9); g.fillOval(cx + 9, ly + 3, 12, 12); }
                else { g.setColor(Color.GRAY); g.setStroke(new BasicStroke(2f, BasicStroke.CAP_BUTT, BasicStroke.JOIN_MITER, 10f, new float[]{8, 6}, 0)); g.drawLine(cx, ly + 9, cx + 30, ly + 9); }
                g.setColor(Color.BLACK); g.drawString(semua[s], cx + 38, ly + 16);
                cx += 38 + g.getFontMetrics().stringWidth(semua[s]) + 22;
            }
            g.dispose();
            ImageIO.write(img, "png", f); // simpan kanvas menjadi file png
        }

        // grafik batang p95 per skenario; sumbu y skala log dari 0,1 sampai 100 detik
        static void batang(File f, String[] nama, double[] nilai, double[] sd) throws IOException {
            BufferedImage img = new BufferedImage(W, H, BufferedImage.TYPE_INT_RGB);
            Graphics2D g = img.createGraphics();
            siap(g);
            double[] ticks = {0.1, 1, 10, 100};
            double y0 = Math.log10(0.1), y1 = Math.log10(100);
            java.util.function.DoubleUnaryOperator py = v -> H - BW - (Math.log10(Math.max(v, 0.1)) - y0) / (y1 - y0) * (H - BW - AT);
            kerangka(g, "Skenario", "p95 (detik, skala log)");
            g.setFont(new Font("SansSerif", Font.PLAIN, 20));
            for (double t : ticks) {
                int yy = (int) py.applyAsDouble(t);
                g.setColor(new Color(225, 225, 225)); g.drawLine(KI, yy, W - KA, yy);
                g.setColor(Color.BLACK); String s = fmt(t); g.drawString(s, KI - 10 - g.getFontMetrics().stringWidth(s), yy + 7);
            }
            double lebar = (W - KI - KA) / (double) nama.length;
            for (int i = 0; i < nama.length; i++) {
                int bx = (int) (KI + i * lebar + lebar * 0.1), bw = (int) (lebar * 0.8);
                int top = (int) py.applyAsDouble(nilai[i]), dasar = H - BW;
                g.setColor(WARNA[0]); g.fillRect(bx, top, bw, dasar - top); // batang
                // garis simpangan baku (error bar) di ujung batang
                int cx = bx + bw / 2;
                int e1 = (int) py.applyAsDouble(nilai[i] + sd[i]), e2 = (int) py.applyAsDouble(Math.max(nilai[i] - sd[i], 0.1));
                g.setColor(Color.BLACK); g.setStroke(new BasicStroke(2f));
                g.drawLine(cx, e1, cx, e2); g.drawLine(cx - 8, e1, cx + 8, e1); g.drawLine(cx - 8, e2, cx + 8, e2);
                g.drawString(nama[i], cx - 6, H - BW + 28);
            }
            // garis target p95 = 1 s
            int hy = (int) py.applyAsDouble(1);
            g.setColor(Color.GRAY);
            g.setStroke(new BasicStroke(2f, BasicStroke.CAP_BUTT, BasicStroke.JOIN_MITER, 10f, new float[]{8, 6}, 0));
            g.drawLine(KI, hy, W - KA, hy);
            g.setFont(new Font("SansSerif", Font.PLAIN, 19));
            g.setColor(Color.BLACK);
            g.drawString("-- -- Target 1 s", W / 2 - 60, AT + 25);
            g.dispose();
            ImageIO.write(img, "png", f);
        }

        // haluskan garis dan tulisan (antialiasing), lalu cat latar putih
        static void siap(Graphics2D g) {
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
            g.setColor(Color.WHITE); g.fillRect(0, 0, W, H);
        }

        // bingkai grafik dan label sumbu (label sumbu y diputar 90 derajat)
        static void kerangka(Graphics2D g, String xl, String yl) {
            g.setColor(Color.BLACK); g.setStroke(new BasicStroke(1.5f));
            g.drawRect(KI, AT, W - KI - KA, H - BW - AT);
            g.setFont(new Font("SansSerif", Font.PLAIN, 22));
            g.drawString(xl, KI + (W - KI - KA) / 2 - g.getFontMetrics().stringWidth(xl) / 2, H - 15);
            java.awt.geom.AffineTransform at = g.getTransform();
            g.rotate(-Math.PI / 2, 26, AT + (H - BW - AT) / 2);
            g.drawString(yl, 26 - g.getFontMetrics().stringWidth(yl) / 2, AT + (H - BW - AT) / 2 + 8);
            g.setTransform(at);
        }
    }
}