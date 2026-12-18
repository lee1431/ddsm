# DDSM Android Hybrid App

`https://llsshh.com/ddsm/` 웹앱을 감싸고 백그라운드 GPS, 카메라 사진 촬영/업로드, 외부 내비/문자 연동, JS 브릿지를 제공하는 안드로이드 하이브리드 프로젝트입니다.

## GitHub Actions로 APK 빌드하기
1. `main` 브랜치에 Push하면 APK 빌드가 자동 실행됩니다.
2. 저장소 [Actions](https://github.com/lee1431/ddsm/actions) → **Build DDSM Android APK** 워크플로우에서 실행 결과를 확인합니다. (수동 실행 시 `Run workflow` 클릭)
3. 성공한 실행의 하단 **Artifacts**에서 `ddsm-debug-apk`를 다운로드하고 압축을 풀어 `app-debug.apk`를 스마트폰에 설치합니다.

빌드 환경은 JDK 17, Gradle 8.7, Android SDK 34이며 디버그 APK를 생성합니다. 아티팩트는 30일간 보관됩니다. 별도 서명 키를 설정하지 않았으므로 빌드 간 업데이트 설치 시 서명 불일치가 발생할 수 있습니다.

## 웹(`llsshh.com/ddsm/`)에서 쓸 수 있는 네이티브 JS 브릿지
웹 코드 수정 없이도 기본 웹뷰 + 카메라 + 파일 업로드 + 내비/문자 링크가 동작하며, 원하면 아래 JS로 네이티브 기능을 직접 호출할 수 있습니다.

```javascript
// 1. 앱 실행 여부 확인
if (window.DDSMAndroid && window.DDSMAndroid.isNativeApp()) {
  // 2. 마지막 GPS 좌표 즉시 조회
  const loc = JSON.parse(window.DDSMAndroid.getLastLocation());

  // 3. 스캔 성공 시 진동 피드백 (ms)
  window.DDSMAndroid.vibrate(80);

  // 4. 문자 앱 바로 열기
  window.DDSMAndroid.openSms("01012345678", "배송 완료되었습니다.");
}

// 5. 백그라운드 포그라운드 서비스에서 실시간 GPS 수신
window.addEventListener("ddsm-native-gps", (e) => {
  const { lat, lng, accuracy, speed, timestamp } = e.detail;
  console.log("Native GPS:", lat, lng);
});
```
