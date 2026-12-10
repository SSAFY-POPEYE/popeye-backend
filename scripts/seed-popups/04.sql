-- Batch 4: four neighborhoods, 25 popups each. Pipe this file before apply.sql in one MySQL session.
CREATE TEMPORARY TABLE seed500_areas (
    id INT PRIMARY KEY,
    neighborhood VARCHAR(24) NOT NULL,
    venue VARCHAR(80) NOT NULL,
    directions VARCHAR(100) NOT NULL
);

INSERT INTO seed500_areas (id, neighborhood, venue, directions)
VALUES
    (13, '잠실', '송파대로 골목 전시실 1층', '석촌호수 동호에서 도보 7분'),
    (14, '여의도', '국제금융로 복합공간 2층', '여의도역 3번 출구에서 도보 6분'),
    (15, '서래마을', '서래로 골목 쇼룸 1층', '신반포역 4번 출구에서 도보 12분'),
    (16, '사당', '동작대로 골목 창작실 2층', '이수역 13번 출구에서 도보 6분');
