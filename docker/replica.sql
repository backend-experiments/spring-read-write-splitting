-- 레플리카에서만 실행한다. 복제 설정만 저장하고, 초기화가 끝나 서버가 다시 시작할 때 복제가 시작된다
-- 소스의 초기 데이터가 준비될 때까지 2초마다 다시 연결한다
CHANGE REPLICATION SOURCE TO SOURCE_HOST='source', SOURCE_USER='repl', SOURCE_PASSWORD='repl',
  SOURCE_AUTO_POSITION=1, GET_SOURCE_PUBLIC_KEY=1, SOURCE_CONNECT_RETRY=2, SOURCE_RETRY_COUNT=300;
