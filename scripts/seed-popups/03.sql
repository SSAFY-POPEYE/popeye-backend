-- Batch 3: four neighborhoods, 25 popups each. Pipe this file before apply.sql in one MySQL session.
CREATE TEMPORARY TABLE seed500_areas (
    id INT PRIMARY KEY,
    neighborhood VARCHAR(24) NOT NULL,
    venue VARCHAR(80) NOT NULL,
    directions VARCHAR(100) NOT NULL
);

INSERT INTO seed500_areas (id, neighborhood, venue, directions)
VALUES
    (9, '신당', '퇴계로 골목 작업실 2층', '신당역 7번 출구에서 도보 6분'),
    (10, '해방촌', '신흥로 언덕길 전시실 1층', '녹사평역 2번 출구에서 도보 15분'),
    (11, '압구정', '선릉로 가로변 쇼룸 2층', '압구정로데오역 5번 출구에서 도보 6분'),
    (12, '삼청', '삼청로 안쪽 마당 전시실', '안국역 1번 출구에서 도보 13분');
