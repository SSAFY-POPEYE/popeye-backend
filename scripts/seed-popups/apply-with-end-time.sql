-- Current development seed, generated together with one of the historical area batches.
-- UTC operation_ends_at and Seoul-local TIMESTAMP inputs use the same schedule.
-- Names, venues, descriptions, and organizer accounts are fictional fixtures.
SET @seed500_previous_zone = @@session.time_zone;
SET SESSION time_zone = '+09:00';
SET @seed500_today = CURRENT_DATE();

CREATE TEMPORARY TABLE seed500_concepts (
    id INT PRIMARY KEY,
    organizer VARCHAR(40) NOT NULL,
    title VARCHAR(80) NOT NULL,
    invitation VARCHAR(180) NOT NULL,
    visit_note VARCHAR(160) NOT NULL
);

INSERT INTO seed500_concepts (id, organizer, title, invitation, visit_note)
VALUES
    (1, '종이온실', '종이온실의 작은 편지국', '계절 식물을 본뜬 편지지와 실링 왁스로 한 통의 편지를 완성해요.', '편지는 현장에서 가져가거나 발송함에 넣을 수 있습니다.'),
    (2, '온도정원', '오늘의 온도를 담는 향', '시향 카드 네 장으로 취향을 찾고 10mL 룸 스프레이를 직접 블렌딩해요.', '향에 민감하신 분은 입장 전에 운영팀에 알려주세요.'),
    (3, '보통의 잔', '보통의 잔, 유약 견본실', '손에 쥐어보며 유약에 따라 달라지는 찻잔의 질감과 색을 비교해요.', '전시용 견본은 운영팀과 함께 들어볼 수 있습니다.'),
    (4, '밤의 선반', '밤의 선반 독립책방', '동네 산책, 요리, 여행을 주제로 고른 소규모 출판물과 제작 노트를 펼쳐두었어요.', '읽다 만 책은 자리에 두시면 운영팀이 정리합니다.'),
    (5, '사이로스터스', '한 잔의 로스팅 노트', '같은 산지의 원두를 로스팅 정도에 따라 세 가지 방식으로 맛보고 기록해요.', '시음은 소량으로 제공되며 디카페인은 현장에서 문의해 주세요.'),
    (6, '파도보관소', '파도보관소의 여름 소리', '포구와 방파제에서 채집한 소리를 헤드폰으로 듣고 나만의 트랙 목록을 만들어요.', '요청하시면 운영팀이 낮은 음량으로 재생해 드립니다.'),
    (7, '작은물결제본', '실로 묶는 나의 문장들', '속지와 표지를 고른 뒤 실 제본으로 손바닥 크기 노트를 만들어요.', '바늘을 사용하는 프로그램이라 어린이는 보호자와 함께 참여해 주세요.'),
    (8, '풀빛작업실', '다시 피는 식물 표본', '말린 잎과 꽃을 조합해 작은 프레임을 만들고 식물 이름을 라벨에 적어요.', '계절에 따라 사용할 수 있는 식물의 종류가 달라집니다.'),
    (9, '테이블연구소', '오늘의 브런치 견본실', '토스트에 곁들이기 좋은 스프레드와 절임을 작게 나눠 맛보는 시식회예요.', '알레르기나 식이 제한이 있으시면 시식 전에 성분표를 확인해 주세요.'),
    (10, '단추산책', '단추산책의 수선대', '오래 입은 옷에 새 단추를 달고 손바느질로 올 풀린 부분을 다듬어요.', '수선을 원하는 세탁된 옷 한 벌을 가져오시면 됩니다.'),
    (11, '모래렌즈', '모래렌즈의 필름 산책', '작동법을 익힌 뒤 골목의 빛과 그림자를 흑백 필름으로 기록하는 프로그램이에요.', '카메라 대여는 예약자 한 명당 한 대입니다.'),
    (12, '초록식탁', '잎차 한 잔의 계절', '찻잎이 우러나는 시간과 물 온도에 따라 향이 어떻게 바뀌는지 비교해요.', '뜨거운 물을 다루는 자리에서는 운영팀 안내에 따라 주세요.'),
    (13, '고요한 인쇄소', '활자로 찍는 한 줄', '낱자 활자를 골라 문장을 조판하고 소형 인쇄기로 책갈피를 찍어요.', '잉크가 마르는 동안 포장대와 전시 벽면을 둘러보실 수 있습니다.'),
    (14, '모퉁이 음반장', '모퉁이 음반장 청음회', '세 장의 독립 음반을 듣고 좋아하는 곡의 소개 카드를 함께 채워요.', '턴테이블 조작은 운영팀이 맡습니다.'),
    (15, '유리온실', '빛이 머무는 유리 조각', '색유리 조각을 조합해 창가에 걸 수 있는 작은 장식을 만듭니다.', '유리 가장자리 처리는 운영팀이 진행합니다.'),
    (16, '종달도구상', '책상 위 작업 도구전', '연필, 칼, 자 같은 도구를 실제로 써보고 작업 습관에 맞는 조합을 찾아요.', '절삭 도구는 체험 테이블에서만 사용해 주세요.'),
    (17, '온기직조', '온기직조의 실 타래', '두 가지 실을 골라 작은 직기에서 컵 받침을 짜는 체험이에요.', '직기와 가위는 현장에 준비되어 있습니다.'),
    (18, '느슨한 지도', '골목을 적는 지도방', '산책 중 본 가게와 건물의 특징을 스티커와 펜으로 지도에 남겨요.', '산책 동선은 자율이며 날씨가 좋지 않으면 실내에서 진행합니다.'),
    (19, '손끝제과', '작은 구움과자 실험실', '버터와 통밀 비율을 달리한 구움과자를 맛보고 나에게 맞는 식감을 찾아요.', '밀·우유·달걀을 사용하며 필요한 경우 운영팀에서 성분표를 제공해요.'),
    (20, '저녁목공소', '내가 쓰는 나무 손잡이', '원목을 직접 사포질하고 오일로 마감해 작은 손잡이를 완성해요.', '작업 앞치마와 사포는 현장에서 제공합니다.'),
    (21, '흰봉투상점', '봉투에 담는 동네 풍경', '동네를 그린 엽서를 고르고 여러 색의 종이로 봉투를 접어요.', '엽서와 봉투는 한 사람당 한 세트까지 체험할 수 있습니다.'),
    (22, '포근한 그릇장', '한 끼를 위한 그릇장', '일상에서 자주 쓰는 그릇을 비교하며 크기와 높이에 맞는 상차림을 같이 만들어 봐요.', '비치된 그릇을 옮길 때에는 양손으로 들어 주세요.'),
    (23, '달빛잉크', '달빛잉크의 컬러 바', '다섯 가지 잉크를 시험해 보고 가장 마음에 드는 색으로 짧은 일기를 남겨요.', '잉크가 묻어도 괜찮은 옷을 권해요. 앞치마를 빌려드립니다.'),
    (24, '여백식물관', '빛이 적은 방의 식물', '작은 실내에서도 키우기 쉬운 식물을 살펴보고 흙과 화분 배수의 차이를 알아봐요.', '식물 포장은 운영팀이 도와드리고 흙 배합표는 가져가실 수 있습니다.'),
    (25, '결의 향과 차', '나무 향 곁의 한 잔', '나무 조각에서 맡은 향을 기록하고 그 향과 어울리는 차 한 잔을 골라요.', '목재나 차에 민감하신 분은 방문 전 운영팀에 알려주세요.');

CREATE TEMPORARY TABLE seed500_events AS
WITH event_plan AS (
    SELECT a.id AS area_id, a.neighborhood, a.venue, a.directions,
           c.id AS concept_id, c.organizer, c.title, c.invitation, c.visit_note,
           MOD(c.id + 3 * a.id, 25) AS phase,
           4 + MOD(c.id + a.id, 7) AS run_days,
           30 + 15 * MOD(c.id, 3) AS slot_minutes,
           8 + 4 * MOD(c.id, 6) AS weekday_capacity,
           MOD(c.id, 3) AS companions,
           CONVERT(CONCAT('popeye-seed500-organizer-', LPAD(c.id, 2, '0'), '@example.test') USING utf8mb4)
               COLLATE utf8mb4_0900_as_ci AS organizer_email
    FROM seed500_areas a CROSS JOIN seed500_concepts c
), dates AS (
    SELECT event_plan.*,
           CASE
               WHEN phase < 2 THEN -9 - run_days - MOD(area_id, 4)
               WHEN phase < 17 THEN MOD(concept_id + area_id, 10) - 3
               ELSE 14 + MOD(concept_id + area_id, 12)
           END AS start_offset
    FROM event_plan
)
SELECT area_id, concept_id, organizer_email, slot_minutes, weekday_capacity, companions,
       CONCAT(title, ' — ', neighborhood) AS name,
       CONCAT(neighborhood, ' ', venue) AS location,
       CONCAT(
           invitation, CHAR(10), CHAR(10),
           '[운영팀 안내] ', organizer, '입니다. ', visit_note, ' ',
           directions, ' 거리에 있으며 입구에서 예약자 성함을 확인해요. ',
           '시작 10분 전에 도착해 주세요. 회차는 ', slot_minutes, '분입니다.',
           IF(MOD(concept_id, 5) = 0, ' 화요일에는 정비로 쉬어갑니다.', ''),
           CASE
               WHEN companions = 0 THEN ' 한 예약당 예약자 1인만 참여할 수 있습니다.'
               ELSE CONCAT(' 예약자 외 동반 ', companions, '인까지 함께 입장할 수 있습니다.')
           END
       ) AS description,
       DATE_ADD(@seed500_today, INTERVAL start_offset DAY) AS operation_start,
       DATE_ADD(@seed500_today, INTERVAL (start_offset + run_days - 1) DAY) AS operation_end,
       TIMESTAMP(
           CASE
               WHEN phase < 2 OR phase >= 17
                   THEN DATE_ADD(@seed500_today, INTERVAL (start_offset - 7) DAY)
               ELSE DATE_ADD(@seed500_today, INTERVAL (-4 - MOD(concept_id + area_id, 7)) DAY)
           END,
           MAKETIME(10 + 2 * MOD(concept_id, 3), 0, 0)
       ) AS opens_at
FROM dates;

START TRANSACTION;

INSERT INTO users (email, password_hash, name, birth_date, gender, phone)
SELECT CONCAT('popeye-seed500-organizer-', LPAD(id, 2, '0'), '@example.test'),
       'seed-login-disabled', CONCAT(organizer, ' 운영팀'), '1990-01-01', 'UNDISCLOSED',
       CONCAT('000000000', LPAD(id, 2, '0'))
FROM seed500_concepts
ORDER BY id
ON DUPLICATE KEY UPDATE id = users.id;

-- Existing fixtures may have bookings or operator edits. Only create missing popups and their slots.
CREATE TEMPORARY TABLE seed500_new_events AS
SELECT e.*, u.id AS owner_id
FROM seed500_events e
JOIN users u ON u.email = e.organizer_email
WHERE NOT EXISTS (
    SELECT 1 FROM popups p WHERE p.owner_id = u.id AND p.name = e.name
);

INSERT INTO popups (owner_id, name, location, description, operation_start_date,
                    operation_ends_at, booking_opens_at, max_companions)
SELECT e.owner_id, e.name, e.location, e.description, e.operation_start,
       CASE
           WHEN WEEKDAY(e.operation_end) IN (4, 5) AND e.concept_id IN (4, 6, 14)
               THEN TIMESTAMP(DATE_ADD(e.operation_end, INTERVAL 1 DAY))
           WHEN WEEKDAY(e.operation_end) IN (4, 5) THEN TIMESTAMP(e.operation_end, '20:00:00')
           WHEN WEEKDAY(e.operation_end) = 6 THEN TIMESTAMP(e.operation_end, '18:00:00')
           ELSE TIMESTAMP(e.operation_end, '19:00:00')
       END - INTERVAL 9 HOUR,
       e.opens_at, e.companions
FROM seed500_new_events e
ORDER BY e.area_id, e.concept_id;

INSERT INTO popup_slots (popup_id, starts_at, ends_at, capacity, booked_count)
WITH RECURSIVE numbers AS (
    SELECT 0 AS n
    UNION ALL
    SELECT n + 1 FROM numbers WHERE n < 19
), calendar AS (
    SELECT p.id AS popup_id, e.concept_id, e.slot_minutes, e.weekday_capacity,
           DATE_ADD(p.operation_start_date, INTERVAL numbers.n DAY) AS visit_date
    FROM seed500_new_events e
    JOIN popups p ON p.owner_id = e.owner_id AND p.name = e.name
    JOIN numbers ON numbers.n <= DATEDIFF(e.operation_end, e.operation_start)
), opening_hours AS (
    SELECT calendar.*,
           IF(WEEKDAY(visit_date) >= 4, 11 * 60, 12 * 60) AS opening_minute,
           CASE WEEKDAY(visit_date)
               WHEN 4 THEN 20 * 60
               WHEN 5 THEN 20 * 60
               WHEN 6 THEN 18 * 60
               ELSE 19 * 60
           END AS closing_minute,
           weekday_capacity + IF(WEEKDAY(visit_date) >= 5, 4, 0) AS capacity
    FROM calendar
    WHERE MOD(concept_id, 5) <> 0 OR WEEKDAY(visit_date) <> 1
), planned_slots AS (
    SELECT popup_id, capacity, slot_minutes,
           DATE_ADD(visit_date, INTERVAL (opening_minute + numbers.n * slot_minutes) MINUTE) AS starts_at
    FROM opening_hours
    JOIN numbers ON opening_minute + (numbers.n + 1) * slot_minutes <= closing_minute
)
SELECT slot.popup_id, slot.starts_at, DATE_ADD(slot.starts_at, INTERVAL slot.slot_minutes MINUTE),
       slot.capacity, 0
FROM planned_slots slot;

COMMIT;

DROP TEMPORARY TABLE seed500_new_events, seed500_events, seed500_concepts, seed500_areas;
SET SESSION time_zone = @seed500_previous_zone;
