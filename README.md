# gateway-service

**기능 명세서 작성 전 초안 · GitHub 저장소 생성 단계**

## 서비스 역할 초안

외부 요청의 진입점. 공개·인증 필요 경로를 구분하고 JWT와 경로 권한을 확인한 뒤 서비스로 라우팅한다.

세부 API와 예외 처리는 기능 명세에서 정한다.

## 레포 문서

- [서비스 설계](docs/architecture/overview.md) · 담당 범위, 연동 관계, 미정 사항과 명세 작성 기준
- [개발 및 팀 협업 규칙](AGENTS.md) · 코딩, WBS, 커밋, PR, 리뷰 기준
- [팀 협업규칙](docs/협업규칙.md) · 브랜치·커밋·PR·리뷰 규칙 상세
- [API 명세 준비](docs/api/README.md) · 기능 명세 단계에서 확정할 API 범위
- [의사결정 기록](docs/decisions/README.md) · 설계 결정을 남기는 형식
