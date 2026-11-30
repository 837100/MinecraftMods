# K2 소총 (K2 Rifle)

커스텀 픽셀 아트 텍스처가 적용된 K2 소총 아이템(`my-first-mod:k2_rifle`)과 조정간(단발/3점사/연발), 탄창 재장전, 히트스캔 사격, 헤드샷 배율, 반동 시스템을 제공합니다.

## 구현 위치

- 아이템: [`K2RifleItem.java`](../../src/main/java/com/example/myfirstmod/feature/k2rifle/K2RifleItem.java)
- 서버 사격/탄약 로직: [`K2RifleFeature.java`](../../src/main/java/com/example/myfirstmod/feature/k2rifle/K2RifleFeature.java)
- 클라이언트 입력/반동 처리: [`K2RifleClientFeature.java`](../../src/client/java/com/example/myfirstmod/feature/k2rifle/K2RifleClientFeature.java)
- 리소스/레시피:
  - [`k2_rifle.png`](../../src/main/resources/assets/my-first-mod/textures/item/k2_rifle.png)
  - [`k2_rifle.json` (item definition)](../../src/main/resources/assets/my-first-mod/items/k2_rifle.json)
  - [`k2_rifle.json` (model)](../../src/main/resources/assets/my-first-mod/models/item/k2_rifle.json)
  - [`k2_rifle.json` (recipe)](../../src/main/resources/data/my-first-mod/recipe/k2_rifle.json)
- 공통 진입점: [`MyFirstMod.java`](../../src/main/java/com/example/myfirstmod/MyFirstMod.java), [`MyFirstModClient.java`](../../src/client/java/com/example/myfirstmod/client/MyFirstModClient.java)

## 동작

- **획득 방법**: 크리에이티브 `전투` 탭, `/give @s my-first-mod:k2_rifle`, 또는 조합(철 주괴, 철 조각, 레드스톤, 화약)으로 획득할 수 있습니다.
- **조작법**:
  - `우클릭`: 사격 (주 손에 들었을 때)
  - `Shift + 우클릭` 또는 `V` 키: 조정간 전환 (`단발` -> `3점사` -> `연발`)
  - `R` 키: 재장전 (재장전 시간 `36`틱 / 약 1.8초, 탄창이 비었을 때 발사 시도 시에도 자동 재장전)
- **전투 수치**:
  - 장탄수: `30`발 (아이템 내구도 바와 액션바에 현재 탄약 및 조정간 표시)
  - 유효 사거리: `128.0`블록 히트스캔 판정
  - 피해량: 기본 `8.0`, 엔티티 높이 상위 28% 이상 명중 시 헤드샷 `1.5`배(`12.0`)
  - 발사 간격: 연발 `2`틱, 단발 `4`틱, 3점사(`2`틱 간격 3발 발사 후 `6`틱 쿨다운)
  - 웅크리기 상태에서 정밀도 증가 및 반동 감소
- **연출**: 총구 화염·연기·탄도 트레이서 파티클, 블록/엔티티 피격 이펙트, 격발/재장전/조정간 사운드, 카메라 반동 패킷을 동기화합니다.
