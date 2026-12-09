CREATE TABLE users (
                       id BIGINT AUTO_INCREMENT PRIMARY KEY,
                       email VARCHAR(254) COLLATE utf8mb4_0900_as_ci NOT NULL,
                       password_hash VARCHAR(255) NOT NULL,
                       name VARCHAR(100) NOT NULL,
                       birth_date DATE NOT NULL,
                       gender VARCHAR(16) NOT NULL,
                       phone VARCHAR(11) NOT NULL,
                       created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
                       CONSTRAINT uq_users_email UNIQUE (email),
                       CONSTRAINT ck_users_gender
                           CHECK (gender IN ('FEMALE', 'MALE', 'UNDISCLOSED'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE popups (
                        id BIGINT AUTO_INCREMENT PRIMARY KEY,
                        owner_id BIGINT NOT NULL,
                        name VARCHAR(200) NOT NULL,
                        location VARCHAR(255) NOT NULL,
                        description TEXT NOT NULL,
                        operation_start_date DATE NOT NULL,
                        operation_end_date DATE NOT NULL,
                        booking_opens_at TIMESTAMP(6) NOT NULL,
                        max_companions INT NOT NULL,
                        created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
                        INDEX ix_popups_booking_opens_at (booking_opens_at, id),
                        CONSTRAINT fk_popups_owner FOREIGN KEY (owner_id) REFERENCES users (id),
                        CONSTRAINT ck_popups_operation_dates
                            CHECK (operation_start_date <= operation_end_date),
                        CONSTRAINT ck_popups_max_companions CHECK (max_companions >= 0)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE popup_slots (
                             id BIGINT AUTO_INCREMENT PRIMARY KEY,
                             popup_id BIGINT NOT NULL,
                             starts_at TIMESTAMP(6) NOT NULL,
                             ends_at TIMESTAMP(6) NOT NULL,
                             capacity INT NOT NULL,
                             booked_count INT NOT NULL DEFAULT 0,
                             INDEX ix_popup_slots_start (popup_id, starts_at),
                             CONSTRAINT uq_popup_slots_popup_id UNIQUE (popup_id, id),
                             CONSTRAINT fk_popup_slots_popup
                                 FOREIGN KEY (popup_id) REFERENCES popups (id),
                             CONSTRAINT ck_popup_slots_times CHECK (starts_at < ends_at),
                             CONSTRAINT ck_popup_slots_capacity
                                 CHECK (capacity > 0 AND booked_count BETWEEN 0 AND capacity)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE reservations (
                              id BIGINT AUTO_INCREMENT PRIMARY KEY,
                              reservation_number VARCHAR(32) NOT NULL,
                              popup_id BIGINT NOT NULL,
                              slot_id BIGINT NOT NULL,
                              user_id BIGINT NOT NULL,
                              queue_ticket_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
                              idempotency_key VARCHAR(128) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
                              created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
                              CONSTRAINT uq_reservations_number UNIQUE (reservation_number),
                              CONSTRAINT uq_reservations_ticket UNIQUE (queue_ticket_id),
                              CONSTRAINT uq_reservations_popup_user UNIQUE (popup_id, user_id),
                              CONSTRAINT uq_reservations_request UNIQUE (user_id, idempotency_key),
                              CONSTRAINT fk_reservations_slot
                                  FOREIGN KEY (popup_id, slot_id) REFERENCES popup_slots (popup_id, id),
                              CONSTRAINT fk_reservations_user FOREIGN KEY (user_id) REFERENCES users (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;