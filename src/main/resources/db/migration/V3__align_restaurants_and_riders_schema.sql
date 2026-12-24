-- V3__align_restaurants_and_riders_schema.sql
-- Align restaurants and riders tables with Tomato Live Implementation Guide:
-- one-to-one shared PK/FK with users.id, coordinates DECIMAL(9,6), and rider capacity invariants.

DROP TABLE IF EXISTS riders;
DROP TABLE IF EXISTS restaurants;

CREATE TABLE restaurants (
    id BIGINT NOT NULL,
    name VARCHAR(150) NOT NULL,
    lat DECIMAL(9, 6) NOT NULL,
    lng DECIMAL(9, 6) NOT NULL,
    is_open BOOLEAN NOT NULL DEFAULT TRUE,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,

    CONSTRAINT pk_restaurants PRIMARY KEY (id),
    CONSTRAINT fk_restaurants_user FOREIGN KEY (id) REFERENCES users (id) ON DELETE CASCADE,
    CONSTRAINT chk_restaurants_lat CHECK (lat >= -90.000000 AND lat <= 90.000000),
    CONSTRAINT chk_restaurants_lng CHECK (lng >= -180.000000 AND lng <= 180.000000)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE riders (
    id BIGINT NOT NULL,
    capacity INT NOT NULL DEFAULT 2,
    active_count INT NOT NULL DEFAULT 0,
    reserved_count INT NOT NULL DEFAULT 0,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,

    CONSTRAINT pk_riders PRIMARY KEY (id),
    CONSTRAINT fk_riders_user FOREIGN KEY (id) REFERENCES users (id) ON DELETE CASCADE,
    CONSTRAINT chk_riders_capacity_positive CHECK (capacity > 0),
    CONSTRAINT chk_riders_active_non_negative CHECK (active_count >= 0),
    CONSTRAINT chk_riders_reserved_non_negative CHECK (reserved_count >= 0),
    CONSTRAINT chk_riders_capacity_invariant CHECK (active_count + reserved_count <= capacity)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;
