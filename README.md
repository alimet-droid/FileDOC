# DriveDoc

Google Drive, WebDAV, NAS/SMB, Dahili Depolama ve şifreli USB diskler için Android dosya yöneticisi, döküman düzenleyici ve medya oynatıcı.

## APK İndirme Linkini Oluşturma ve Paylaşma (GitHub Releases)

Bu depo, kod GitHub'a gönderildiği anda otomatik olarak imzalı Android APK dosyasını derleyen ve **GitHub Releases** altında paylaşılabilir direkt indirme bağlantısı oluşturan bir **GitHub Actions** iş akışı (`.github/workflows/release-apk.yml`) içerir.

### 1. Projeyi GitHub'a Gönderin
- AI Studio içindeki **GitHub** panelini kullanarak projeyi yeni veya mevcut bir GitHub deposuna aktarın.
- Başkalarının giriş yapmadan APK indirebilmesi için deponun **Public (Herkese Açık)** olduğundan emin olun.

### 2. Otomatik APK Derlemesini Bekleyin
- `main` (veya `master`) dalına her gönderimde ya da `v*` etiketi (ör. `v25.0`) eklendiğinde **Build & Publish APK Release** iş akışı otomatik olarak çalışır.
- İsterseniz GitHub'da **Actions → Build & Publish APK Release → Run workflow** düğmesiyle de elle tetikleyebilirsiniz.

### 3. Paylaşılabilir Direkt İndirme Linkiniz
İş akışı tamamlandığında (yaklaşık 2–3 dakika), başkalarıyla doğrudan paylaşabileceğiniz sabit APK indirme linki hazır olur:

```text
https://github.com/<KULLANICI_ADINIZ>/<REPO_ADINIZ>/releases/latest/download/DriveDoc.apk
```

- Bu bağlantı her zaman en son yayınlanan sürümün `DriveDoc.apk` dosyasını doğrudan indirir.
- Tüm sürümler ve kurulum notları için: `https://github.com/<KULLANICI_ADINIZ>/<REPO_ADINIZ>/releases/latest`
- İş akışı tamamlandığında tam link, GitHub **Actions** çalışma özetinde de kopyalamaya hazır olarak görüntülenir.

### 4. Android Cihazda Kurulum
1. Paylaşılan `DriveDoc.apk` indirme linkine dokunun.
2. İndirilen dosyayı açın.
3. Gerekirse **Bilinmeyen uygulamalara izin ver** seçeneğini açıp **Yükle**'ye dokunun.

---

## İsteğe Bağlı: Kalıcı İmza Anahtarı (Üzerine Güncelleme İçin)

Ek bir ayar yapmazsanız iş akışı her derlemede otomatik olarak geçici bir release anahtarı oluşturup APK'yı imzalar ve yayınlar. Gelecekteki yeni sürümlerin kullanıcıların telefonunda uygulamayı silmeden doğrudan güncellenebilmesi için kendi `.jks` imza anahtarınızı **GitHub Repository Settings → Secrets and variables → Actions** altına ekleyebilirsiniz:

| Secret Adı | Açıklama |
| --- | --- |
| `KEYSTORE_BASE64` | `upload` takma adına (alias) sahip `.jks` dosyasının Base64 çıktısı (`base64 -w 0 my-upload-key.jks`) |
| `STORE_PASSWORD` | Keystore parolası |
| `KEY_PASSWORD` | `upload` anahtar parolası |
