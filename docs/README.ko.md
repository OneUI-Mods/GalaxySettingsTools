# Galaxy Settings Tools

[日本語](../README.md) · [English](../README.en.md) · 한국어 · [简体中文](README.zh-CN.md) · [繁體中文](README.zh-TW.md) · [Русский](README.ru.md) · [Português (Brasil)](README.pt-BR.md) · [Bahasa Indonesia](README.id.md) · [Türkçe](README.tr.md) · [Español](README.es.md)

삼성 설정 앱을 확장하는 Vector 모듈입니다.

## 주요 기능

- **앱별 오디오 재생**: **소리 및 진동**에 앱별 오디오 재생 허용·음소거 관리 화면을 추가합니다. 순정 앱 목록을 사용해 개인/직장 프로필 전환과 **모든 앱 활성화** 일괄 해제를 지원합니다.
- **배터리 상세 정보**: **휴대전화 정보 → 배터리 정보**에 배터리 성능(%), 최대 용량(ASOC), 실질 배터리 건강도(`FullCapRep` ÷ 초기 최대 `CAP_MAX`·내부 계수 `batt_capacity_max`), 실사용 완충 용량(`FullCapRep`·당일 범위), 이론 완충 용량(`FullCapNom`), 충전 사이클 수, 제조일, 최초 사용일을 표시합니다.
- **실행 중인 서비스 수정**: 개발자 옵션 **실행 중인 서비스**의 시스템·앱/캐시·여유 메모리 합계를 `/proc/meminfo`와 목록 합계에 맞게 보정하고, 하단 잘림을 감지해 맨 아래까지 스크롤되도록 수정합니다. 모듈 화면에서 바로 열 수도 있습니다.
- **개발자 애니메이션 배율**: 개발자 옵션의 3가지 애니메이션 배율을 `0.01` 단위로 세밀하게 조정합니다.
- **순정 '애플리케이션' 목록 최적화**: 필터 적용 시 중복 작업을 줄이며, Android 17 이상에서는 용량 집계도 경량화합니다.
- **내비게이션·테마·실행 고속화**: 제스처/버튼 내비게이션 전환을 가속하고(System UI 활성화 시 기존 알림 뷰 재사용), 라이트/다크 전환 시 숨겨진 알림창 레이아웃 통합·엣지 패널 핸들 재사용 및 설정 앱 실행 부하 감소를 수행합니다.
- **크래시 보호(CrashGuard)**: 실행 직후 반복 충돌이 발생하는 호스트의 훅을 자동 중지합니다(백그라운드 ANR 제외). 모듈이나 호스트 업데이트 시 자동 초기화되며, 앱 내 **크래시 보호 초기화**로 실행 중인 호스트에서도 즉시 재활성화할 수 있습니다.
- **Material 3**: 지원 기기에서 **Material You** 스위치로 배경화면 기반 Dynamic Color와 기본 블루 테마를 즉시 전환합니다.
- **전체 화면 라이선스 뷰어**: 앱과 오픈소스 라이브러리 라이선스를 한 화면에서 검색하고 전문을 복사할 수 있습니다.

## 지원 환경

Android 15(API 35) 이상 `arm64-v8a` Samsung Galaxy와 Vector 등 libxposed API 102 매니저가 필요합니다(`targetSdk 37`).

- **Android 15 / One UI 7 및 Android 16 / One UI 8(8.5 포함)**: 개발자 애니메이션 배율 편집, 순정 앱 목록 필터 경량화, 배터리 상세 정보, 실행 중인 서비스 메모리·스크롤 수정을 지원하며, 설정 앱의 수동 라이트/다크 전환을 백그라운드에서 처리합니다.
- **Android 17 / One UI 9 이상**: 위 기능에 더해 용량 집계, 앱별 오디오 재생, 내비게이션 전환 가속, System UI·홈 테마 전환 최적화, 설정 앱 실행 경량화를 지원합니다.

기종과 펌웨어 차이를 흡수하기 위해 DexKit으로 기능별 훅 대상을 동적 탐색해 영구 캐시에 저장하며, 클래스·메서드·필드 시그니처가 확인된 기능만 활성화합니다.

## 지원 언어

앱 UI는 다음 **10개 언어**를 지원합니다.

- English (`en`), 日本語 (`ja`), 한국어 (`ko`), 简体中文 (`zh-CN`), 繁體中文 (`zh-TW`), Русский (`ru`), Português (Brasil) (`pt-BR`), Bahasa Indonesia (`id`), Türkçe (`tr`), Español (`es`)

기본값은 기기 언어를 따릅니다. Android 13 이상에서는 **설정 → 애플리케이션 → Galaxy Settings Tools → 언어**에서 앱별 언어를 변경할 수 있습니다.

## 설치 방법

[OneUI Mods Manager](https://github.com/OneUI-Mods/OneUIModsManager) 또는 [GitHub Releases](https://github.com/OneUI-Mods/GalaxySettingsTools/releases/latest)에서 안정 버전을 설치·업데이트합니다.

1. Vector에서 **설정**에 모듈을 활성화하고 설정 앱을 재시작합니다.
2. 내비게이션 전환 시 알림 재사용 최적화를 쓰려면 **System UI**도 활성화하고 처음 한 번 재시작합니다.
3. 엣지 패널 테마 전환 최적화를 쓰려면 **One UI 홈**도 활성화하고 홈을 재시작합니다.

One UI Home Tweaks에서 전환하는 경우 설정 훅이 분리된 0.21.279 이상(엣지 패널 최적화 포함 시 0.21.288 이상)으로 업데이트하세요. 앱별 오디오 재생 상태는 Android 시스템에 저장됩니다.

## 빌드 및 라이선스

저장소 외부(또는 Git 제외)의 서명 설정 파일을 `GALAXY_SETTINGS_SIGNING_PROPERTIES`로 지정한 뒤 `./gradlew :app:assembleRelease :app:testDebugUnitTest :app:lintRelease`를 실행합니다.

릴리스 APK는 R8 코드·리소스 축소, `arm64-v8a` 전용 ABI, 지원 10개 언어 한정 패키징으로 크기를 줄였습니다.

본 앱은 [MIT License](../LICENSE)로 배포됩니다.

## 개발 후원하기

이 프로젝트가 도움이 되었다면 [GitHub Sponsors](https://github.com/sponsors/ryuya0124)를 통해 개발을 후원해 주세요.

[![개발 후원하기](https://img.shields.io/badge/Sponsor-EA4AAA?style=for-the-badge&logo=githubsponsors&logoColor=white)](https://github.com/sponsors/ryuya0124)
