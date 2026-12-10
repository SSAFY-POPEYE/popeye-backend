-- Batch 2: four neighborhoods, 25 popups each. Pipe this file before apply.sql in one MySQL session.
CREATE TEMPORARY TABLE seed500_areas (
    id INT PRIMARY KEY,
    neighborhood VARCHAR(24) NOT NULL,
    venue VARCHAR(80) NOT NULL,
    directions VARCHAR(100) NOT NULL
);

INSERT INTO seed500_areas (id, neighborhood, venue, directions)
VALUES
    (5, '익선', '수표로 한옥 골목 안채', '종로3가역 4번 출구에서 도보 5분'),
    (6, '서촌', '자하문로 골목 전시장 1층', '경복궁역 2번 출구에서 도보 7분'),
    (7, '을지로', '을지로 인쇄골목 작업동 3층', '을지로3가역 8번 출구에서 도보 5분'),
    (8, '문래', '도림로 창작촌 스튜디오 1층', '문래역 7번 출구에서 도보 8분');
