-- 소스에서만 실행한다. 레플리카는 복제로 같은 상태가 된다
-- 구성마다 스키마를 나눈다. 서버에 도착한 쿼리를 스키마 이름으로 구분해 집계한다
CREATE DATABASE single_db;
CREATE DATABASE read_split;

CREATE TABLE single_db.orders (
  id BIGINT AUTO_INCREMENT PRIMARY KEY,
  ordered_at DATETIME(6) NOT NULL,
  amount INT NOT NULL
);
CREATE TABLE read_split.orders LIKE single_db.orders;

-- 조회 한 번이 집계할 수 있는 최대 건수(200,000)만큼 미리 저장한다
SET SESSION cte_max_recursion_depth = 200000;
INSERT INTO single_db.orders (ordered_at, amount)
WITH RECURSIVE seq (n) AS (SELECT 1 UNION ALL SELECT n + 1 FROM seq WHERE n < 200000)
SELECT NOW(6) - INTERVAL (200000 - n) SECOND, 1000 + (n * 37) % 99000 FROM seq;
INSERT INTO read_split.orders (ordered_at, amount)
SELECT ordered_at, amount FROM single_db.orders ORDER BY id;

-- 앱 계정. 관리자 권한이 없으므로 레플리카(read_only)에는 쓸 수 없다
CREATE USER 'app'@'%' IDENTIFIED BY 'app';
GRANT SELECT, INSERT ON single_db.* TO 'app'@'%';
GRANT SELECT, INSERT ON read_split.* TO 'app'@'%';

CREATE USER 'repl'@'%' IDENTIFIED BY 'repl';
GRANT REPLICATION SLAVE ON *.* TO 'repl'@'%';
