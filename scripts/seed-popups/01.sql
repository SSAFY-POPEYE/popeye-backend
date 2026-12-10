-- Batch 1: four neighborhoods, 25 popups each. Pipe this file before apply.sql in one MySQL session.
CREATE TEMPORARY TABLE seed500_areas (
    id INT PRIMARY KEY,
    neighborhood VARCHAR(24) NOT NULL,
    venue VARCHAR(80) NOT NULL,
    directions VARCHAR(100) NOT NULL
);

INSERT INTO seed500_areas (id, neighborhood, venue, directions)
VALUES
    (1, '성수', '연무장길 작업실 2층', '성수역 3번 출구에서 도보 8분'),
    (2, '연남', '동교로 골목 전시장 1층', '홍대입구역 3번 출구에서 도보 7분'),
    (3, '한남', '이태원로 뒷길 스튜디오 2층', '한강진역 1번 출구에서 도보 7분'),
    (4, '망원', '포은로 안쪽 공동작업실 1층', '망원역 2번 출구에서 도보 6분');
