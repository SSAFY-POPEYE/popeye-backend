-- Batch 5: four neighborhoods, 25 popups each. Pipe this file before apply.sql in one MySQL session.
CREATE TEMPORARY TABLE seed500_areas (
    id INT PRIMARY KEY,
    neighborhood VARCHAR(24) NOT NULL,
    venue VARCHAR(80) NOT NULL,
    directions VARCHAR(100) NOT NULL
);

INSERT INTO seed500_areas (id, neighborhood, venue, directions)
VALUES
    (17, '송도', '센트럴로 커뮤니티 전시실 1층', '센트럴파크역 3번 출구에서 도보 8분'),
    (18, '수원 행궁', '화서문로 한옥 작업실 사랑채', '화서문에서 도보 6분'),
    (19, '대전 소제동', '철갑길 철도관사 골목 작업실', '대전역 동광장에서 도보 9분'),
    (20, '부산 전포', '전포대로 공구골목 쇼룸 2층', '전포역 7번 출구에서 도보 5분');
