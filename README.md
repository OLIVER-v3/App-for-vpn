# BoxVPN

Android VPN app (Kotlin) powered by **sing-box**.
VLESS · VMess · Trojan · Shadowsocks · Hysteria2 · Reality/TLS · WS/gRPC/HTTPUpgrade

- ប៊ូតុង START / STOP ធំមួយ
- Import: paste link / QR / ឯកសារ `.v2box` / subscription / share ពី app ផ្សេង
- Hotspot sharing: proxy HTTP+SOCKS5 លើ `0.0.0.0:2080`
- UI ភាសាខ្មែរ + English

## Build ជាមួយ GitHub (គ្មានអ្វីត្រូវដំឡើងក្នុងកុំព្យូទ័រ)

1. បង្កើត repo ថ្មីលើ GitHub ហើយ upload / push ឯកសារទាំងអស់ក្នុង folder នេះទៅ branch `main`
   ```bash
   git init && git add . && git commit -m "init"
   git branch -M main
   git remote add origin https://github.com/<you>/BoxVPN.git
   git push -u origin main
   ```
2. ទៅ **Actions → Build APK** (វានឹងរត់ដោយស្វ័យប្រវត្តិ ឬចុច *Run workflow*)
3. រង់ចាំ ~10–15 នាទី (ដំបូងត្រូវ build sing-box core; លើកក្រោយប្រើ cache)
4. ទាញយក **BoxVPN-apk** ពី *Artifacts* → ដំឡើង `BoxVPN.apk`
5. ចង់បាន Release: `git tag v1.0.0 && git push --tags`

## Hotspot sharing

បើក switch "Share via hotspot" រួចចុច START។ លើឧបករណ៍ម្ខាងទៀតដែលភ្ជាប់ hotspot
ដាក់ Wi-Fi proxy = IP ដែលបង្ហាញក្នុង app : `2080` (Manual → HTTP ឬ SOCKS5)។
(Transparent sharing គ្រប់ឧបករណ៍ដោយមិនកំណត់ proxy ត្រូវការ root។)

## ឯកសារ `.v2box`

App អានឯកសារជា text/JSON/base64 ហើយទាញ link `vless:// vmess:// trojan:// ss:// hysteria2://` ចេញ។
ប្រសិនបើទម្រង់ពិតខុស សូមផ្ញើឯកសារគំរូ (លុប server ពិតចេញ) ដើម្បីកែ `LinkParser.extractLinks()`។

## កំណត់សម្គាល់

- Core integration ទាំងអស់នៅក្នុង `VpnCoreService.kt` (PlatformInterface) ហើយ version sing-box ត្រូវបានចាក់សោ
  (`SING_BOX_VERSION` ក្នុង `.github/workflows/build.yml`)។ បើប្តូរ version ត្រូវកែ block PlatformInterface តាម។
- Release APK ចុះហត្ថលេខាដោយ debug key; សម្រាប់ Play Store ប្រើ keystore ផ្ទាល់ខ្លួន។
