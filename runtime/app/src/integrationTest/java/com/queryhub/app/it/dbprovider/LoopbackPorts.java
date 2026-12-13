package com.queryhub.app.it.dbprovider;

/**
 * 이 머신의 로컬 소켓 주소. 닫힌 로컬 포트, {@link SilentServer}, 닫힌 포트를 가리키는 Oracle tns 항목처럼 컨테이너가 아닌 상대에게만 쓴다.
 *
 * <p>컨테이너 포트의 바인딩과 컨테이너에 접속하는 주소는 P1-12f (K3) 부터 {@link SandboxContainers} 가 정한다: 로컬 Docker 데몬은
 * 지금처럼 127.0.0.1 (P1-07 AC19, BACKLOG P0B-R6), 원격 데몬은 그 데몬의 LAN 주소다 ({@link
 * SandboxContainers#connectHost()}).
 */
final class LoopbackPorts {

  static final String LOOPBACK = "127.0.0.1";

  private LoopbackPorts() {}
}
