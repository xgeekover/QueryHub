# ADR-024 비밀 값 암호 형식 v1, 키 id, 키 교체

- 상태: 승인됨 (사람의 승인 2026-12-19, 아래 「근거」)
- 날짜: 2026-11-23
- 구현: 구현됨 (P1-04, 037385b (2026-11-23)). 형식 v1, 키 id, 여러 키 복호화, `needsReencryption`, `reencrypt` 는 P1-04 가 구현했다. server 의 이전 키 입력과 기동 때의 일괄 재암호화(결정 7, 8)와 포트의 `keyId`(결정 1)는 P1-08c (e8d358a (2026-12-13))가 구현했다([BACKLOG](../BACKLOG.md) P104-4, P108-7 완료). desktop 의 교체(결정 9)는 계획이다(P104-5). P1-08b(1b04434 (2026-12-06))가 포트에 `char[]` 메서드 둘과 이유 `INVALID_PLAINTEXT` 를 더했고(결정 1), 연결 비밀번호의 recordId 를 접속 대상에 묶었다(결정 11, [ADR-028](ADR-028-connection-storage.md))

## 맥락

[ADR-006](ADR-006-password-aes-gcm-api-key-hmac.md)(승인됨)은 업무 DB 비밀번호를 AES-256-GCM 으로 암호화한다고 정했다. 설계는 저장 형식, AAD(함께 인증하는 데이터), 키 식별, 키 교체를 정하지 않았다. 다음 태스크(연결 저장)가 업무 DB 비밀번호를 저장한다. 행이 생기기 전에 형식을 고정해야 나중에 형식을 바꾸지 않아도 된다. 키를 받는 방법은 [ADR-023](ADR-023-master-key-delivery.md)에 있다.

## 결정

1. **포트 (`runtime/application`, 순수 Java):** `com.queryhub.application.secret.SecretCipher` 의 메서드는 네 개다.
   - `encrypt(plaintext, context)`
   - `decrypt(stored, context)`
   - `needsReencryption(stored)`: kid 가 현재 키가 아니면 true
   - `reencrypt(stored, context)`

   `SecretContext(purpose, recordId)` 는 만들 때 검사한다. purpose 는 `[a-z][a-z0-9_.]{0,63}` 이고 recordId 는 UTF-8 로 1-256 바이트다. 상수 `database_connection.password` 를 둔다. `SecretCipherException` 의 `Reason` 은 `MALFORMED`, `UNSUPPORTED_VERSION`, `UNKNOWN_KEY`, `AUTHENTICATION_FAILED`, `PLAINTEXT_TOO_LONG` 이다. 메시지는 고정된 한국어이고 키, 평문, 저장 값을 담지 않는다. 모듈은 여전히 `:domain` 만 선언한다.
   P1-08c (e8d358a (2026-12-13))부터 추상 메서드 `String keyId(String stored)` 가 더 있다(P108-7): 올바른 형식의 저장 값에서 kid 를 복호화 없이 읽어 돌려주고, 그 kid 가 키 목록에 있는지는 보지 않는다. 형식이 틀리면 `MALFORMED`, 모르는 버전이면 `UNSUPPORTED_VERSION` 이고, `needsReencryption` 이 `keyId` 를 부르므로 두 메서드는 정확히 같은 입력에서 던진다(`AesGcmSecretCipherTest.keyIdRefusesExactlyWhereNeedsReencryptionRefuses`). 그래서 application 은 저장 형식을 읽지 않는다(`ConnectionCatalog.keyReport` 가 이것을 쓰고, 전의 `keyIdOf`·`KEY_ID`·`UNKNOWN_KEY_ID` 는 없앴다).
   P1-08b 부터 추상 메서드 둘이 더 있다: `String encrypt(char[] plaintext, SecretContext context)`(String 경로와 같은 UTF-8 바이트를 암호화하고 호출자의 배열을 바꾸지 않는다. 호출자가 지운다)와 `char[] decryptChars(String stored, SecretContext context)`(부를 때마다 새 배열을 주고 호출자가 지운다). `decrypt` 는 `decryptChars` 위에, `reencrypt` 는 `encrypt(decryptChars(..))` 위에 있다. 이유에 `INVALID_PLAINTEXT`(짝이 맞지 않는 서로게이트처럼 올바른 유니코드가 아닌 평문)가 마지막에 더해졌다(다른 이유의 순번은 그대로). 전에는 `IllegalArgumentException` 이었다(BACKLOG P104-R1 완료). 포트 Javadoc 은 모든 예외를 적는다: 이유가 있는 `SecretCipherException`(null 저장 값은 `MALFORMED`), null 평문·문맥의 `NullPointerException`, AES-GCM 이 없는 JDK 의 `IllegalStateException`. 4096 자를 넘는 평문은 인코딩 전에 `PLAINTEXT_TOO_LONG` 이다. 어댑터는 인코더·디코더의 출력 버퍼를 한 번에 최대 크기로 잡고 쓰고 나면 0 으로 채운다. 최선 노력이다: `Cipher` 안의 사본, CharsetEncoder·Decoder 의 상태, String 경로의 String 은 지울 수 없다.
2. **어댑터 (`runtime/adapter-crypto`, JDK 만):** 패키지는 `com.queryhub.adapter.crypto` 다.
   - `MasterKey`: 정확히 32 바이트를 방어적 복사로 들고, 바이트가 모두 같은 키를 거부한다. `toString` 은 kid 만 보인다.
   - `AesGcmSecretCipher(current, decryptOnly)`: 같은 kid 가 둘이면 거부한다. 호출마다 새 `Cipher` 를 만들므로(`AES/GCM/NoPadding`) 스레드에 안전하다. nonce 는 96 비트이고 SecureRandom 하나에서 받는다. 태그는 128 비트다.
   - ArchUnit R10 은 `javax.crypto..` 를 `com.queryhub.adapter.crypto..` 에서만 쓰게 한다. `ArchitectureRulesSelfTest` 가 위반 픽스처로 이 규칙이 실제로 실패하는지 확인한다.
3. **키 id (kid):** HMAC-SHA256(키, ASCII `queryhub master key id v1`)의 앞 8 바이트를 소문자 16진수 16 자로 쓴다. kid 는 키의 접두사가 아니고 키를 드러내지 않는다. 기동 로그는 kid 만 INFO 로 한 줄 남긴다.
4. **저장 형식 v1 (ASCII):** `qh1.` + kid + `.` + base64url(패딩 없음)(nonce 12 바이트 ‖ 암호문 ‖ 태그 16 바이트).
   - AAD 는 차례로 이어 붙인다: UTF-8 헤더 `qh1.<kid>.`, 4 바이트 빅엔디언 길이와 purpose 의 UTF-8, 같은 방식의 recordId.
   - 그래서 버전, kid, 문맥을 바꾸면 태그 검증이 실패한다. 다른 행이나 다른 용도로 옮긴 암호문은 풀리지 않는다.
   - 평문은 UTF-8 로 0-4096 바이트다.
   - 고정한 키, nonce, 평문, 문맥에서 나오는 고정 문자열을 알려진 답 시험(`AesGcmSecretCipherTest`)으로 고정한다. 시험 벡터는 시험 소스에만 있고 NOT A SECRET 으로 표시한다.
5. **복호화 오류:**
   - 모르는 버전 접두사: `UNSUPPORTED_VERSION`
   - 구조가 틀리거나, base64url 밖의 문자나 패딩이 있거나, 풀어 보니 28 바이트 미만: `MALFORMED`
   - kid 가 키 목록에 없음: `UNKNOWN_KEY`
   - 태그 실패(변조, 다른 문맥): `AUTHENTICATION_FAILED`

   어느 경우에도 평문을 돌려주지 않는다. 형식 v1 에는 길이 필드가 없다. 그래서 본문 안을 자르거나 덧붙여도 여전히 28 바이트 이상으로 풀리면 `MALFORMED` 가 아니라 `AUTHENTICATION_FAILED` 다.
6. **기동 거부:** 키가 없거나 틀리면 두 프로파일 모두 포트를 열기 전에 기동을 거부한다([ADR-023](ADR-023-master-key-delivery.md) 결정 2).
7. **교체의 기본 연산 (구현됨):** 형식 버전과 kid, 여러 키로 복호화, `needsReencryption`, `reencrypt`(풀어서 현재 키로 다시 암호화)를 구현했다. P1-08c (e8d358a (2026-12-13))부터 `keyId`(결정 1)도 있다. 키 목록은 현재 키 하나와 복호화 전용 이전 키 0 또는 1 개다([ADR-023](ADR-023-master-key-delivery.md) 결정 2 의 「이전 키」). 복호화는 kid 로 키를 고르고 시험 복호화를 하지 않는다. 어느 쪽에도 없는 kid 는 `UNKNOWN_KEY` 다. 암호화는 늘 현재 키로 한다. `needsReencryption` 은 kid 가 현재 키가 아닌 올바른 형식의 값이면 모두 true 다. 모르는 kid 도 true 이고, 그 값에 `reencrypt` 를 부르면 `UNKNOWN_KEY` 다.
8. **server 의 교체 절차 (구현됨, P1-08c (e8d358a (2026-12-13)), 사람의 결정 K1 「기동 때 자동 (권장)」과 K4 「기동은 막지 않음 (권장)」, [REQUIREMENTS](../REQUIREMENTS.md) AR-12):**
   1. 저장소와 지금의 키를 함께 백업한다(이전 키를 둔 기동은 저장소에 쓴다).
   2. 새 키를 만든다(`openssl rand -hex 32`).
   3. 새 키를 `QUERYHUB_MASTER_KEY`(또는 `_FILE`)로, 옛 키를 복호화 전용 이전 키 `QUERYHUB_MASTER_KEY_PREVIOUS`(또는 `_FILE`)로 둔다.
   4. 재시작한다. 이전 키가 있으면 런타임이 포트를 열기 전에 현재 키가 아닌 행을 모두 다시 암호화한다(관리 엔드포인트는 없다. 행마다 원자적인 비교 후 바꾸기, [ADR-028](ADR-028-connection-storage.md) 결정 9).
   5. 기동 로그의 재암호화 줄(수와 kid 만)을 본다. INFO 면 현재 키가 아닌 행이 남지 않았다. WARN 이면 남은 행이 있다. 수 대신 「…를 하지 못했다 (기동은 계속한다): <종류>」로 끝나는 WARN 이 STORE_BUSY·STORE_FAILED 로 끝나면 아무 행도 다시 암호화하지 않았다(행을 읽지 못했다). 그 밖의 종류(예외 클래스 이름)로 끝나면 이미 옮긴 행이 있을 수 있다(행마다 따로 커밋한다). 어느 쪽이든 저장소의 상태를 확인하고 이전 키를 둔 채 다시 시작한다(P1-08c 리뷰 B-R2, C2-R3).
   6. 남은 행이 없으면 이전 키 설정을 지우고 재시작한다.

   재암호화나 그 결과는 기동을 멈추지 않는다(K4). 이전 키로도 풀지 못한 행(다른 kid, 손상)은 그대로 남고 비밀번호를 다시 입력할 때까지 `PASSWORD_KEY_UNKNOWN` 이나 `PASSWORD_DAMAGED` 다. 규칙을 어긴 행은 건드리지 않고 `STORED_CONNECTION_INVALID` 그대로다([ADR-028](ADR-028-connection-storage.md) 결정 7). 현재 키가 아닌 행이 없으면 이전 키와 맞는 행이 하나도 없어도 INFO 다. 이전 키는 하나뿐이므로 다음 교체 전에 이 교체를 끝낸다. 운영 절차는 [DEPLOYMENT.md](../DEPLOYMENT.md) 「키 교체」에 있다.
9. **desktop 의 교체:** 후속이다(P104-5). 옛 키를 이전 키로 남겨 두고 키 파일을 바꾸는 방식이다. 셸은 셸 자신의 환경에 있는 `QUERYHUB_MASTER_KEY_PREVIOUS`·`_FILE` 을 런타임에 넘기지 않는다([ADR-023](ADR-023-master-key-delivery.md) 결정 5). 그래서 P1-08c 뒤에도 desktop 에는 이전 키를 주는 길이 없다.
10. **nonce 한도:** nonce 는 무작위 96 비트다. NIST SP 800-38D 는 한 키로 2^32 번까지 암호화하라고 한다. 예상하는 비밀번호 수는 이 한도보다 훨씬 적다.
11. **연결 비밀번호의 recordId (P1-08b):** 목적 `database_connection.password` 의 recordId 는 연결 id 만이 아니라 `<connection_id>:b1:<SHA-256(binding) 의 소문자 hex>` 다. binding 은 종류, 호스트, 포트, 데이터베이스 이름, 사용자, 모든 옵션의 이름과 값을 길이 접두 UTF-8 로 이은 것이다(인코딩은 [ADR-028](ADR-028-connection-storage.md) 결정 2). 저장 형식과 AAD 의 모양(결정 4)은 그대로이고, recordId 만 접속 대상에 묶였다. 그래서 행의 대상 필드를 저장소에서 바꾸면 복호화가 `AUTHENTICATION_FAILED` 다(BACKLOG P104-3 완료).

## 검토한 대안

- **이진 형식, 운영자가 정하는 키 버전:** 이진 형식은 사람이 보기 어렵다. 운영자가 정하는 버전은 설정이 늘고 서로 겹칠 수 있다. 그래서 키에서 얻는 kid 와 텍스트 형식을 골랐다.
- **AAD 없음:** DB 에 쓸 수 있는 사람이 암호문을 다른 행으로 옮길 수 있다. 문맥(`SecretContext`)을 필수로 했다.
- **카운터 nonce:** 상태를 저장해야 하고 여러 인스턴스가 겹칠 수 있다. 무작위 nonce 를 골랐다.
- **구현을 app 이나 application 에 두기:** app 은 조립 모듈이고, application 에 두면 인프라가 들어간다. `adapter-crypto` 를 새로 만들었다.
- **이전 키 입력과 재암호화 명령을 지금 만들기:** 다시 암호화할 행이 아직 없다. 미뤘다(P104-4). P1-08c (e8d358a (2026-12-13))가 만들었다(결정 8).
- **재암호화를 관리 API 명령으로 (P1-08c):** `POST /admin/api/v1/connections/password-reencryption` 이나 기동 때 자동과 명령 둘 다. 사람이 K1 에서 고르지 않았다: 기동 때 자동은 새 API 면이 없고 포트를 열기 전에 끝나 관리 API 의 쓰기와 겹치지 않는다.
- **읽을 때 다시 암호화 (P1-08c 계획):** 열지 않는 행은 옛 키에 영영 남아 이전 키를 지울 수 없다.
- **이전 키가 행과 맞지 않거나 풀지 못한 행이 있으면 기동 거부 (P1-08c):** 사람이 K4 에서 고르지 않았다. 수를 WARN 으로 보이고 그 행만 다시 입력한다.

## 결과

- 키를 잃으면 저장한 비밀번호를 되살릴 수 없고 다시 입력해야 한다.
- 연결 하나를 어떤 필드로 묶을지(recordId 와 AAD)는 연결 저장 태스크가 정하기로 했고, P1-08b (1b04434 (2026-12-06))가 접속 대상 필드를 묶었다(결정 11, [BACKLOG](../BACKLOG.md) P104-3 완료). id 만 묶으면 DB 에 쓸 수 있는 사람이 같은 행의 호스트를 바꾸는 것은 막지 못한다. AAD 에 id 를 넣으려면 암호화 전에 id 가 있어야 한다(P104-3).
- 연결 저장 태스크는 `UNKNOWN_KEY` 를 사용자에게 보여야 한다고 적었다. P1-08b (1b04434 (2026-12-06))가 이것을 오류 코드 `PASSWORD_KEY_UNKNOWN` 으로 만들었다(화면은 P1-09 부터, P104-3 완료). 키를 잃었거나, 데스크톱마다 키가 다른 경우다(P104-3).
- 운영 절차는 [DEPLOYMENT.md](../DEPLOYMENT.md) 「마스터 키」에 있다.
- P1-08c (e8d358a (2026-12-13))부터: 교체 동안 이전 키도 런타임 프로세스에 있다(환경변수로 주면 같은 사용자의 프로세스와 root 가 프로세스 환경에서 읽을 수 있다. [ADR-023](ADR-023-master-key-delivery.md) 「결과」, BACKLOG P108C-1). 이전 키를 일찍 지우면 남은 행은 `PASSWORD_KEY_UNKNOWN` 이다. 옛 키가 있으면 다시 이전 키로 두고 재시작해 옮길 수 있고, 없으면 다시 입력해야 한다(P108C-2).

## 근거

- 사람의 승인 (2026-12-19, P2-02 에서 적음): Queen 이 「ADR 15건과 다섯 가지를 권장안대로 정하고, P2-02 후속 태스크를 시작해도 될까요?」라고 물었고 사람이 「네. 시작해주세요」라고 답했다([REQUIREMENTS.md](../REQUIREMENTS.md) AR-15). 이 ADR 은 A-1 「함께 승인해도 되는 10건」에 들어 있었고 권장안은 「한꺼번에 승인」이었다.
- AES-256-GCM: [ADR-006](ADR-006-password-aes-gcm-api-key-hmac.md)(승인됨, 2026-11-15 설계).
- 형식, AAD, kid, 교체의 기본 연산, 모듈 위치: P1-04 수정 계획(T-20261122-234625-5340). 그때 사용자가 따로 결정하지 않았고, 2026-12-19 에 사람이 승인했다(위 「사람의 승인」).
- 교체 도구를 Phase 1 안의 별도 태스크로: 사람의 결정 AR-8 Q5 「별도 태스크 P1-08c (권장)」(2026-12-08). 재암호화의 때와 실패의 처리: 사람의 결정 K1 「기동 때 자동 (권장)」, K4 「기동은 막지 않음 (권장)」(2026-12-13, [REQUIREMENTS.md](../REQUIREMENTS.md) AR-12). `keyId` 와 이전 키의 입력 규칙은 P1-08c(T-20261212-171619-e389)의 계획이다.
